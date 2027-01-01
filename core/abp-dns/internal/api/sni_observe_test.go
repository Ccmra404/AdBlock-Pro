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

func TestSNIBlockEndpoints(t *testing.T) {
	var (
		mu       sync.Mutex
		enabled  bool
		queue    = DefaultSNIBlockQueue
		stats    = SNIBlockStats{Inspected: 12, BlockedTCP: 3, BlockedQUIC: 2}
		startErr error
	)
	env := newTestEnv(t, func(o *Options) {
		o.SNIBlockStart = func(q int) error {
			mu.Lock()
			defer mu.Unlock()
			if startErr != nil {
				return startErr
			}
			enabled = true
			queue = q
			return nil
		}
		o.SNIBlockStop = func() error {
			mu.Lock()
			defer mu.Unlock()
			enabled = false
			return nil
		}
		o.SNIBlockStatus = func() (bool, int, SNIBlockStats) {
			mu.Lock()
			defer mu.Unlock()
			return enabled, queue, stats
		}
	})

	var status sniBlockStatus
	env.mustJSON(http.MethodGet, "/api/v1/sni-block", nil, &status)
	if status.Enabled || status.Queue != DefaultSNIBlockQueue || status.Inspected != 12 || status.BlockedTCP != 3 || status.BlockedQUIC != 2 {
		t.Fatalf("initial block status = %+v", status)
	}

	env.mustJSON(http.MethodPost, "/api/v1/sni-block", map[string]any{"enabled": true}, &status)
	if !status.Enabled || status.Queue != DefaultSNIBlockQueue {
		t.Fatalf("enabled block status = %+v", status)
	}

	env.mustJSON(http.MethodPost, "/api/v1/sni-block", map[string]any{"enabled": true, "queue": 5600}, &status)
	if !status.Enabled || status.Queue != 5600 {
		t.Fatalf("custom queue status = %+v", status)
	}

	env.mustJSON(http.MethodPost, "/api/v1/sni-block", map[string]any{"enabled": false}, &status)
	if status.Enabled {
		t.Fatalf("disabled block status = %+v", status)
	}

	for name, body := range map[string]any{
		"missing enabled": map[string]any{"queue": 5595},
		"queue zero":      map[string]any{"enabled": true, "queue": 0},
		"queue too large": map[string]any{"enabled": true, "queue": 70000},
	} {
		if code, raw := env.json(http.MethodPost, "/api/v1/sni-block", body); code != http.StatusBadRequest {
			t.Errorf("%s: status = %d, want 400 (%s)", name, code, raw)
		}
	}

	mu.Lock()
	startErr = errTestObserver
	mu.Unlock()
	if code, raw := env.json(http.MethodPost, "/api/v1/sni-block", map[string]any{"enabled": true}); code != http.StatusInternalServerError {
		t.Fatalf("failed block start status = %d, want 500 (%s)", code, raw)
	}
}

func TestSNIBlockUnsupportedAndQueryLog(t *testing.T) {
	env := newTestEnv(t, nil)
	if code, raw := env.json(http.MethodPost, "/api/v1/sni-block", map[string]any{"enabled": true}); code != http.StatusNotImplemented {
		t.Fatalf("unsupported start status = %d, want 501 (%s)", code, raw)
	}

	env.qlog.Configure(querylog.Settings{Enabled: true})
	if !env.qlog.Add(querylog.Entry{
		QName:     "ad.example.com",
		QType:     dns.TypeHTTPS,
		ClientUID: 10200,
		Proto:     "quic",
		Verdict:   querylog.VerdictBlocked,
		Rule:      "||ad.example.com^",
		ListID:    "10007",
		Source:    "sni_block",
	}) {
		t.Fatal("Add sni_block entry failed")
	}

	var resp struct {
		Data []struct {
			ClientUID   int    `json:"client_uid"`
			ClientProto string `json:"client_proto"`
			Reason      string `json:"reason"`
			Rule        string `json:"rule"`
			Source      string `json:"source"`
		} `json:"data"`
	}
	env.mustJSON(http.MethodGet, "/api/v1/querylog?verdict=blocked", nil, &resp)
	if len(resp.Data) != 1 {
		t.Fatalf("blocked entries = %d, want 1", len(resp.Data))
	}
	entry := resp.Data[0]
	if entry.Reason != "FilteredBlackList" || entry.Source != "sni_block" || entry.ClientProto != "quic" || entry.Rule != "||ad.example.com^" {
		t.Fatalf("unexpected sni_block querylog entry: %+v", entry)
	}

	// Rebind-guard stripped entries must never masquerade as whitelist entries.
	env.qlog.Add(querylog.Entry{
		QName:   "rebind-stripped.example",
		QType:   dns.TypeA,
		Verdict: querylog.VerdictAllowed,
		Rule:    "dns-rebind-guard",
	})
	var rebindResp struct {
		Data []struct {
			Reason   string `json:"reason"`
			Rule     string `json:"rule"`
			Question struct {
				Name string `json:"name"`
			} `json:"question"`
		} `json:"data"`
	}
	env.mustJSON(http.MethodGet, "/api/v1/querylog?search=rebind-stripped.example", nil, &rebindResp)
	if len(rebindResp.Data) != 1 || rebindResp.Data[0].Reason != "NotFilteredNotFound" {
		t.Fatalf("rebind guard entry = %+v, want NotFilteredNotFound", rebindResp.Data)
	}
	env.mustJSON(http.MethodGet, "/api/v1/querylog?verdict=whitelisted&search=rebind-stripped.example", nil, &rebindResp)
	if len(rebindResp.Data) != 0 {
		t.Fatalf("rebind guard leaked into whitelisted filter: %+v", rebindResp.Data)
	}
}
