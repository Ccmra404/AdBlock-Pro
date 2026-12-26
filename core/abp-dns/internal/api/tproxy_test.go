package api

import (
	"encoding/json"
	"errors"
	"net/http"
	"reflect"
	"testing"
)

func TestTPROXYExcludeUIDsEndpoint(t *testing.T) {
	var got []uint32
	var failUpdate bool
	env := newTestEnv(t, func(opts *Options) {
		opts.UpdateTPROXYExcludeUIDs = func(uids []uint32) error {
			if failUpdate {
				return errors.New("netlink busy")
			}
			got = append([]uint32(nil), uids...)
			return nil
		}
	})

	status, raw := env.json(http.MethodPost, "/control/tproxy/exclude_uids", map[string]any{
		"uids": []uint32{10123, 10200},
	})
	if status != http.StatusOK {
		t.Fatalf("status = %d (%s)", status, raw)
	}
	if !reflect.DeepEqual(got, []uint32{10123, 10200}) {
		t.Fatalf("got uids = %v, want [10123 10200]", got)
	}
	var resp map[string]any
	if err := json.Unmarshal(raw, &resp); err != nil {
		t.Fatalf("decode response: %v", err)
	}
	if resp["ok"] != true || resp["active"] != true {
		t.Fatalf("unexpected response: %+v", resp)
	}

	// Clearing exclusions passes an empty list cleanly.
	status, raw = env.json(http.MethodPost, "/control/tproxy/exclude_uids", map[string]any{"uids": []uint32{}})
	if status != http.StatusOK || len(got) != 0 {
		t.Fatalf("clear exclusions status=%d got=%v (%s)", status, got, raw)
	}

	// Reserved UID 0xFFFFFFFF is rejected.
	if st, _ := env.json(http.MethodPost, "/control/tproxy/exclude_uids", map[string]any{
		"uids": []uint32{0xFFFFFFFF},
	}); st != http.StatusBadRequest {
		t.Fatalf("reserved UID status = %d, want 400", st)
	}

	// Callback failure returns 500 so callers can roll back.
	failUpdate = true
	if st, _ := env.json(http.MethodPost, "/control/tproxy/exclude_uids", map[string]any{
		"uids": []uint32{10123},
	}); st != http.StatusInternalServerError {
		t.Fatalf("callback failure status = %d, want 500", st)
	}

	// Endpoint is never exposed on the companion app loopback listener.
	appEnv := newAppTestEnv(t, nil)
	session := appEnv.issueSession(10123)
	if st, _ := appEnv.appRequest(http.MethodPost, "/control/tproxy/exclude_uids", map[string]any{"uids": []uint32{}}, session.Token); st != http.StatusNotFound {
		t.Fatalf("app listener status = %d, want 404", st)
	}
}
