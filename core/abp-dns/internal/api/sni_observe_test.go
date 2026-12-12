package api

import (
	"net/http"
	"sync"
	"testing"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
)

func TestSNIObserveEndpoints(t *testing.T) {
	var (
		mu       sync.Mutex
		enabled  bool
		queue    = DefaultSNIQueue
		startErr error
	)
	env := newTestEnv(t, func(o *Options) {
		o.SNIStart = func(q int) error {
			mu.Lock()
			defer mu.Unlock()
			if startErr != nil {
				return startErr
			}
			enabled = true
			queue = q
			return nil
		}
		o.SNIStop = func() error {
			mu.Lock()
			defer mu.Unlock()
			enabled = false
			return nil
		}
		o.SNIStatus = func() (bool, int) {
			mu.Lock()
			defer mu.Unlock()
			return enabled, queue
		}
	})

	var status sniObserveStatus
	env.mustJSON(http.MethodGet, "/api/v1/sni-observe", nil, &status)
	if status.Enabled || status.Queue != DefaultSNIQueue {
		t.Fatalf("initial status = %+v", status)
	}

	env.mustJSON(http.MethodPost, "/api/v1/sni-observe", map[string]any{"enabled": true, "queue": 5400}, &status)
	if !status.Enabled || status.Queue != 5400 {
		t.Fatalf("enabled status = %+v", status)
	}

	// Omitting queue keeps the active one.
	env.mustJSON(http.MethodPost, "/api/v1/sni-observe", map[string]any{"enabled": true}, &status)
	if !status.Enabled || status.Queue != 5400 {
		t.Fatalf("re-enabled status = %+v", status)
	}

	env.mustJSON(http.MethodPost, "/api/v1/sni-observe", map[string]any{"enabled": false}, &status)
	if status.Enabled {
		t.Fatalf("disabled status = %+v", status)
	}

	// Invalid requests.
	for name, body := range map[string]any{
		"missing enabled": map[string]any{"queue": 5353},
		"queue zero":      map[string]any{"enabled": true, "queue": 0},
		"queue too large": map[string]any{"enabled": true, "queue": 70000},
	} {
		if code, raw := env.json(http.MethodPost, "/api/v1/sni-observe", body); code != http.StatusBadRequest {
			t.Errorf("%s: status = %d, want 400 (%s)", name, code, raw)
		}
	}

	// A start failure surfaces as 500 and leaves the observer stopped.
	mu.Lock()
	startErr = errTestObserver
	mu.Unlock()
	if code, raw := env.json(http.MethodPost, "/api/v1/sni-observe", map[string]any{"enabled": true}); code != http.StatusInternalServerError {
		t.Fatalf("failed start status = %d, want 500 (%s)", code, raw)
	}
	mu.Lock()
	startErr = nil
	mu.Unlock()
}

type testObserverError struct{}

func (testObserverError) Error() string { return "observer unavailable" }

var errTestObserver = testObserverError{}

func TestSNIObserveUnsupported(t *testing.T) {
	env := newTestEnv(t, nil)
	if code, raw := env.json(http.MethodPost, "/api/v1/sni-observe", map[string]any{"enabled": true}); code != http.StatusNotImplemented {
		t.Fatalf("unsupported start status = %d, want 501 (%s)", code, raw)
	}
}

func TestQueryLogSNISource(t *testing.T) {
	env := newTestEnv(t, nil)
	env.qlog.Configure(querylog.Settings{Enabled: true})
	if !env.qlog.Add(querylog.Entry{
		QName:     "example.com",
		QType:     dns.TypeHTTPS,
		ClientUID: 10123,
		Verdict:   querylog.VerdictAllowed,
		Source:    "sni",
	}) {
		t.Fatal("Add SNI entry failed")
	}

	var resp struct {
		Data []struct {
			ClientUID int    `json:"client_uid"`
			Reason    string `json:"reason"`
			Source    string `json:"source"`
			Question  struct {
				Name string `json:"name"`
				Type string `json:"type"`
			} `json:"question"`
		} `json:"data"`
	}
	env.mustJSON(http.MethodGet, "/control/querylog", nil, &resp)
	if len(resp.Data) != 1 {
		t.Fatalf("entries = %d, want 1", len(resp.Data))
	}
	entry := resp.Data[0]
	if entry.Reason != "SNI" || entry.Source != "sni" {
		t.Fatalf("reason/source = %q/%q", entry.Reason, entry.Source)
	}
	if entry.Question.Name != "example.com" || entry.Question.Type != "HTTPS" {
		t.Fatalf("question = %+v", entry.Question)
	}
	if entry.ClientUID != 10123 {
		t.Fatalf("client_uid = %d, want 10123", entry.ClientUID)
	}
}
