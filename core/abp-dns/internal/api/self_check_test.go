package api

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
)

func runSelfCheckReq(t *testing.T, env *testEnv, path string) selfCheckResponse {
	t.Helper()
	req := httptest.NewRequest(http.MethodPost, path, nil)
	req.SetBasicAuth(testUser, testPass)
	rec := httptest.NewRecorder()
	env.api.Handler().ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("%s status = %d body=%s", path, rec.Code, rec.Body.String())
	}
	var out selfCheckResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatalf("decode self-check response: %v", err)
	}
	return out
}

func TestSelfCheckVerdicts(t *testing.T) {
	dnsCfg := config.DNS{
		ListenUDP:    "127.0.0.1:5591",
		Upstream:     []string{"https://dns.alidns.com/dns-query"},
		Bootstrap:    []string{"223.5.5.5"},
		Fallback:     []string{"119.29.29.29"},
		UpstreamMode: config.ModeLoadBalance,
	}

	makeEnv := func(localErr error, testDNS func(context.Context, []string) map[string]string) *testEnv {
		env := newTestEnv(t, func(o *Options) {
			o.SelfCheckLocal = func(context.Context) error { return localErr }
			o.TestDNS = testDNS
		})
		if err := env.store.SetDNS(dnsCfg); err != nil {
			t.Fatalf("SetDNS: %v", err)
		}
		return env
	}

	okRes := runSelfCheckReq(t, makeEnv(nil, func(_ context.Context, servers []string) map[string]string {
		out := make(map[string]string, len(servers))
		for _, s := range servers {
			out[s] = "OK"
		}
		return out
	}), "/api/v1/self-check")
	if !okRes.OK || okRes.Verdict != "ok" || okRes.UpstreamOK != 1 || okRes.BootstrapOK != 1 {
		t.Fatalf("ok verdict = %+v", okRes)
	}

	bootBlocked := runSelfCheckReq(t, makeEnv(nil, func(_ context.Context, servers []string) map[string]string {
		out := make(map[string]string, len(servers))
		for _, s := range servers {
			if s == "119.29.29.29" {
				out[s] = "OK"
			} else {
				out[s] = "i/o timeout"
			}
		}
		return out
	}), "/control/self_check")
	if bootBlocked.OK || bootBlocked.Verdict != "bootstrap_blocked" {
		t.Fatalf("bootstrap_blocked verdict = %+v", bootBlocked)
	}

	degraded := runSelfCheckReq(t, makeEnv(nil, func(_ context.Context, servers []string) map[string]string {
		out := make(map[string]string, len(servers))
		for _, s := range servers {
			if s == "https://dns.alidns.com/dns-query" {
				out[s] = "connection refused"
			} else {
				out[s] = "OK"
			}
		}
		return out
	}), "/api/v1/self-check")
	if !degraded.OK || degraded.Verdict != "degraded_with_fallback" {
		t.Fatalf("degraded verdict = %+v", degraded)
	}

	localDown := runSelfCheckReq(t, makeEnv(errors.New("connection refused"), func(_ context.Context, servers []string) map[string]string {
		out := make(map[string]string, len(servers))
		for _, s := range servers {
			out[s] = "OK"
		}
		return out
	}), "/control/self_check")
	if localDown.OK || localDown.Verdict != "local_listener_failed" {
		t.Fatalf("local_listener_failed verdict = %+v", localDown)
	}

	scopedEnv := newTestEnv(t, func(o *Options) {
		o.SelfCheckLocal = func(context.Context) error { return nil }
		o.TestDNS = func(_ context.Context, servers []string) map[string]string {
			out := make(map[string]string, len(servers))
			for _, s := range servers {
				out[s] = "OK"
			}
			return out
		}
	})
	if err := scopedEnv.store.SetDNS(config.DNS{
		ListenUDP:    "127.0.0.1:5591",
		Upstream:     []string{"223.5.5.5", "[/corp.lan/]192.168.1.1"},
		UpstreamMode: config.ModeLoadBalance,
	}); err != nil {
		t.Fatalf("SetDNS scoped: %v", err)
	}
	scopedRes := runSelfCheckReq(t, scopedEnv, "/api/v1/self-check")
	if !scopedRes.OK || scopedRes.UpstreamTotal != 1 || scopedRes.UpstreamOK != 1 {
		t.Fatalf("scoped self-check = %+v, want UpstreamTotal=1", scopedRes)
	}
}
