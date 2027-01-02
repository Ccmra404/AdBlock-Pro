package api

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/fetcher"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
)

const (
	testUser = "admin"
	testPass = "secret"
)

type testEnv struct {
	t      *testing.T
	api    *Server
	store  *config.Store
	qlog   *querylog.Log
	server *httptest.Server
	auth   string
}

func newTestEnv(t *testing.T, opts func(*Options)) *testEnv {
	t.Helper()
	dir := t.TempDir()
	path := filepath.Join(dir, "abp-dns.json")
	cfg := config.Default()
	cfg.CacheDir = filepath.Join(dir, "cache")
	if err := config.Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := config.Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	qlog := querylog.New(64)
	authPath := filepath.Join(dir, "admin.auth")
	if err := os.WriteFile(authPath, []byte(testUser+":"+testPass+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	options := Options{
		Listen:   "127.0.0.1:3000",
		AuthFile: authPath,
		Store:    store,
		QueryLog: qlog,
		Version:  "test",
	}
	if opts != nil {
		opts(&options)
	}
	apiServer, err := New(options)
	if err != nil {
		t.Fatalf("api.New: %v", err)
	}
	ts := httptest.NewServer(apiServer.Handler())
	t.Cleanup(ts.Close)
	return &testEnv{t: t, api: apiServer, store: store, qlog: qlog, server: ts, auth: testUser + ":" + testPass}
}

func (e *testEnv) request(method, path string, body any, auth string) (int, []byte, http.Header) {
	e.t.Helper()
	var reader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			e.t.Fatalf("marshal body: %v", err)
		}
		reader = bytes.NewReader(raw)
	}
	req, err := http.NewRequest(method, e.server.URL+path, reader)
	if err != nil {
		e.t.Fatalf("new request: %v", err)
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if auth != "" {
		user, pass, _ := strings.Cut(auth, ":")
		req.SetBasicAuth(user, pass)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatalf("%s %s: %v", method, path, err)
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		e.t.Fatalf("read body: %v", err)
	}
	return resp.StatusCode, raw, resp.Header
}

func (e *testEnv) json(method, path string, body any) (int, []byte) {
	e.t.Helper()
	status, raw, _ := e.request(method, path, body, e.auth)
	return status, raw
}

func (e *testEnv) mustJSON(method, path string, body any, target any) {
	e.t.Helper()
	status, raw := e.json(method, path, body)
	if status != http.StatusOK {
		e.t.Fatalf("%s %s = %d: %s", method, path, status, raw)
	}
	if target != nil {
		if err := json.Unmarshal(raw, target); err != nil {
			e.t.Fatalf("decode %s %s: %v (%s)", method, path, err, raw)
		}
	}
}

func TestBasicAuth(t *testing.T) {
	env := newTestEnv(t, nil)

	status, _, header := env.request(http.MethodGet, "/control/status", nil, "")
	if status != http.StatusUnauthorized {
		t.Fatalf("no auth status = %d, want 401", status)
	}
	if header.Get("WWW-Authenticate") == "" {
		t.Fatal("missing WWW-Authenticate header")
	}
	if status, _, _ := env.request(http.MethodGet, "/control/status", nil, "admin:wrong"); status != http.StatusUnauthorized {
		t.Fatalf("wrong password status = %d, want 401", status)
	}
	if status, raw, _ := env.request(http.MethodGet, "/control/status", nil, env.auth); status != http.StatusOK {
		t.Fatalf("valid auth status = %d: %s", status, raw)
	}
	if status, _, _ := env.request(http.MethodGet, "/api/v1/health", nil, ""); status != http.StatusOK {
		t.Fatalf("health without auth = %d, want 200", status)
	}
	if status, _, _ := env.request(http.MethodGet, "/api/v1/status", nil, ""); status != http.StatusUnauthorized {
		t.Fatalf("native status without auth = %d, want 401", status)
	}
}

func TestNewValidation(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "abp-dns.json")
	cfg := config.Default()
	if err := config.Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := config.Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	qlog := querylog.New(8)

	if _, err := New(Options{Listen: "0.0.0.0:3000", Store: store, QueryLog: qlog, AllowNoAuth: true}); err == nil {
		t.Fatal("non-loopback listen accepted")
	}
	if _, err := New(Options{Listen: "127.0.0.1:3000", Store: store, QueryLog: qlog}); err == nil {
		t.Fatal("missing credentials accepted")
	}
	if _, err := New(Options{Listen: "127.0.0.1:3000", AuthFile: filepath.Join(dir, "missing.auth"), Store: store, QueryLog: qlog}); err == nil {
		t.Fatal("missing auth file accepted without AllowNoAuth")
	}
	anonymous, err := New(Options{Listen: "127.0.0.1:3000", Store: store, QueryLog: qlog, AllowNoAuth: true})
	if err != nil {
		t.Fatalf("anonymous New: %v", err)
	}
	ts := httptest.NewServer(anonymous.Handler())
	defer ts.Close()
	resp, err := http.Get(ts.URL + "/control/status")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("anonymous status = %d", resp.StatusCode)
	}
}

func TestStatusAndNative(t *testing.T) {
	env := newTestEnv(t, func(o *Options) { o.CacheLen = func() int { return 7 } })

	var status statusResponse
	env.mustJSON(http.MethodGet, "/control/status", nil, &status)
	if status.APIVersion != APIVersion || status.Engine != EngineName || status.Version != "test" || !status.Running {
		t.Fatalf("status = %+v", status)
	}
	if len(status.DNSAddresses) != 1 || status.DNSPort == 0 {
		t.Fatalf("dns addresses = %+v", status.DNSAddresses)
	}
	if !status.FilteringEnabled || !status.ProtectionEnabled {
		t.Fatalf("filtering flags = %+v", status)
	}
	if len(status.Capabilities) == 0 {
		t.Fatalf("/control/status missing capabilities: %+v", status)
	}

	var native nativeStatusResponse
	env.mustJSON(http.MethodGet, "/api/v1/status", nil, &native)
	if native.APIVersion != APIVersion || native.Engine != EngineName || native.CacheEntries != 7 {
		t.Fatalf("native = %+v", native)
	}
	capSet := make(map[string]bool, len(native.Capabilities))
	for _, c := range native.Capabilities {
		capSet[c] = true
	}
	for _, want := range []string{"verdict_filter", "querylog_config", "querylog_clear", "filtering_status", "check_host", "network_reset", "duplicate_rules", "filter_hits", "aaaa_ipv4_preferred", "upstream_health", "top_blocked_uids", "dns_info", "test_upstream_dns", "retry_storms", "app_rules"} {
		if !capSet[want] {
			t.Fatalf("/api/v1/status missing capability %q: %+v", want, native.Capabilities)
		}
	}
	if native.DisplayName != DisplayName {
		t.Fatalf("display_name = %q, want %q", native.DisplayName, DisplayName)
	}
	if native.DNS.ListenUDP == "" || native.DNS.Upstream == nil {
		t.Fatalf("native dns = %+v", native.DNS)
	}
	if native.DNS.Bootstrap == nil || native.DNS.Fallback == nil {
		t.Fatalf("native dns arrays must not be null: %+v", native.DNS)
	}
}

func TestStatusReportsDuplicateRules(t *testing.T) {
	env := newTestEnv(t, nil)
	cacheDir := env.store.Snapshot().CacheDir
	if err := os.MkdirAll(cacheDir, 0o700); err != nil {
		t.Fatal(err)
	}

	subA, err := env.store.AddFilter("SubA", "https://lists.test/sub-a.txt", false)
	if err != nil {
		t.Fatal(err)
	}
	subB, err := env.store.AddFilter("SubB", "https://lists.test/sub-b.txt", false)
	if err != nil {
		t.Fatal(err)
	}
	allow, err := env.store.AddFilter("Allow", "https://lists.test/allow.txt", true)
	if err != nil {
		t.Fatal(err)
	}

	writeList := func(id int64, body string) {
		t.Helper()
		p := filepath.Join(cacheDir, fmt.Sprintf("filter-%d.txt", id))
		if err := os.WriteFile(p, []byte(body), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	writeList(subA.ID, "||dup-ad.example^\n0.0.0.0 dup-host.example\n||only-a.example^\n")
	writeList(subB.ID, "||dup-ad.example^\n127.0.0.1 DUP-HOST.example\n||only-b.example^\n")
	writeList(allow.ID, "dup-ad.example\n")
	if _, err := env.store.Reload(); err != nil {
		t.Fatal(err)
	}

	code, raw := env.json(http.MethodGet, "/control/status", nil)
	if code != http.StatusOK {
		t.Fatalf("/control/status = %d: %s", code, raw)
	}
	if !strings.Contains(string(raw), `"duplicate_rules":2`) {
		t.Fatalf("/control/status missing duplicate_rules=2: %s", raw)
	}
	var status statusResponse
	if err := json.Unmarshal(raw, &status); err != nil {
		t.Fatalf("unmarshal /control/status: %v", err)
	}
	if status.APIVersion != APIVersion || status.DuplicateRules != 2 {
		t.Fatalf("/control/status = %+v, want api_version=%d duplicate_rules=2", status, APIVersion)
	}

	code, raw = env.json(http.MethodGet, "/api/v1/status", nil)
	if code != http.StatusOK {
		t.Fatalf("/api/v1/status = %d: %s", code, raw)
	}
	if !strings.Contains(string(raw), `"duplicate_rules":2`) {
		t.Fatalf("/api/v1/status missing duplicate_rules=2: %s", raw)
	}
	var native nativeStatusResponse
	if err := json.Unmarshal(raw, &native); err != nil {
		t.Fatalf("unmarshal /api/v1/status: %v", err)
	}
	if native.APIVersion != APIVersion || native.Rules != 5 || native.DuplicateRules != 2 {
		t.Fatalf("/api/v1/status = %+v, want api_version=%d rules=5 duplicate_rules=2", native, APIVersion)
	}

	// Disabling filtering installs a nil engine; both endpoints stay nil-safe and report 0.
	if err := env.store.SetFilteringEnabled(false); err != nil {
		t.Fatal(err)
	}
	var disabledStatus statusResponse
	env.mustJSON(http.MethodGet, "/control/status", nil, &disabledStatus)
	if disabledStatus.DuplicateRules != 0 {
		t.Fatalf("disabled /control/status duplicate_rules = %d, want 0", disabledStatus.DuplicateRules)
	}
	var disabledNative nativeStatusResponse
	env.mustJSON(http.MethodGet, "/api/v1/status", nil, &disabledNative)
	if disabledNative.DuplicateRules != 0 || disabledNative.Rules != 0 {
		t.Fatalf("disabled /api/v1/status = %+v, want rules=0 duplicate_rules=0", disabledNative)
	}
}

func TestDNSInfoAndConfig(t *testing.T) {
	var applied config.DNS
	env := newTestEnv(t, func(o *Options) {
		o.ApplyDNS = func(d config.DNS) error {
			applied = d
			return nil
		}
	})

	status, raw := env.json(http.MethodGet, "/control/dns_info", nil)
	if status != http.StatusOK {
		t.Fatalf("dns_info = %d: %s", status, raw)
	}
	if !strings.Contains(string(raw), `"upstream_dns":[`) {
		t.Fatalf("upstream_dns is not an array: %s", raw)
	}
	if !strings.Contains(string(raw), `"upstream_dns_file":""`) {
		t.Fatalf("missing upstream_dns_file: %s", raw)
	}
	var info dnsInfoJSON
	if err := json.Unmarshal(raw, &info); err != nil {
		t.Fatal(err)
	}
	if len(info.Upstream) == 0 {
		t.Fatal("no default upstream")
	}

	update := dnsSettingsJSON{
		Upstream:  []string{"9.9.9.9:53"},
		Bootstrap: []string{},
		Fallback:  []string{"1.1.1.1:53"},
		Mode:      config.ModeParallel,
	}
	if status, body := env.json(http.MethodPost, "/control/dns_config", update); status != http.StatusOK {
		t.Fatalf("dns_config = %d: %s", status, body)
	}
	if applied.Upstream[0] != "9.9.9.9:53" || applied.UpstreamMode != config.ModeParallel {
		t.Fatalf("ApplyDNS got %+v", applied)
	}
	var updated dnsInfoJSON
	env.mustJSON(http.MethodGet, "/control/dns_info", nil, &updated)
	if updated.Upstream[0] != "9.9.9.9:53" || updated.Fallback[0] != "1.1.1.1:53" || updated.Mode != config.ModeParallel {
		t.Fatalf("updated = %+v", updated)
	}

	// The revision the bootstrap helper computes must be stable while the
	// configuration does not change.
	_, first := env.json(http.MethodGet, "/control/dns_info", nil)
	_, second := env.json(http.MethodGet, "/control/dns_info", nil)
	if !bytes.Equal(first, second) {
		t.Fatalf("dns_info is not stable:\n%s\n%s", first, second)
	}

	for name, body := range map[string]dnsSettingsJSON{
		"no upstream": {Upstream: []string{}, Mode: config.ModeLoadBalance},
		"bad mode":    {Upstream: []string{"9.9.9.9:53"}, Mode: "round_robin"},
		"loopback":    {Upstream: []string{"127.0.0.1:53"}, Mode: config.ModeLoadBalance},
	} {
		if status, _ := env.json(http.MethodPost, "/control/dns_config", body); status != http.StatusBadRequest {
			t.Errorf("%s status = %d, want 400", name, status)
		}
	}
	if got := env.store.Snapshot().DNS.Upstream[0]; got != "9.9.9.9:53" {
		t.Fatalf("failed request changed upstream to %q", got)
	}
}

func TestDNSConfigRollbackOnApplyFailure(t *testing.T) {
	env := newTestEnv(t, func(o *Options) {
		o.ApplyDNS = func(config.DNS) error { return fmt.Errorf("boom") }
	})
	before := env.store.Snapshot().DNS
	update := dnsSettingsJSON{Upstream: []string{"9.9.9.9:53"}, Mode: config.ModeLoadBalance}
	status, raw := env.json(http.MethodPost, "/control/dns_config", update)
	if status != http.StatusInternalServerError {
		t.Fatalf("status = %d: %s", status, raw)
	}
	after := env.store.Snapshot().DNS
	if after.Upstream[0] != before.Upstream[0] {
		t.Fatalf("configuration not rolled back: %+v", after)
	}
}

func startTestDNS(t *testing.T) string {
	t.Helper()
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	handler := dns.HandlerFunc(func(w dns.ResponseWriter, req *dns.Msg) {
		resp := new(dns.Msg)
		resp.SetReply(req)
		if len(req.Question) > 0 {
			resp.Answer = append(resp.Answer, &dns.A{
				Hdr: dns.RR_Header{Name: req.Question[0].Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60},
				A:   net.IPv4(93, 184, 216, 34),
			})
		}
		_ = w.WriteMsg(resp)
	})
	srv := &dns.Server{PacketConn: pc, Net: "udp", Handler: handler}
	go func() { _ = srv.ActivateAndServe() }()
	t.Cleanup(func() { _ = srv.Shutdown() })
	return pc.LocalAddr().String()
}

func TestTestUpstreamDNS(t *testing.T) {
	env := newTestEnv(t, nil)
	good := startTestDNS(t)
	scopedGood := "[/corp.lan/]" + good
	dead := "127.0.0.1:1"
	status, raw := env.json(http.MethodPost, "/control/test_upstream_dns", testUpstreamRequest{
		Upstream: []string{good, scopedGood, dead},
	})
	if status != http.StatusOK {
		t.Fatalf("test_upstream = %d: %s", status, raw)
	}
	var results map[string]string
	if err := json.Unmarshal(raw, &results); err != nil {
		t.Fatal(err)
	}
	if results[good] != "OK" {
		t.Fatalf("good result = %q", results[good])
	}
	if results[scopedGood] != "OK" {
		t.Fatalf("scoped good result = %q", results[scopedGood])
	}
	if results[dead] == "OK" || results[dead] == "" {
		t.Fatalf("dead result = %q", results[dead])
	}
	if status, _ := env.json(http.MethodPost, "/control/test_upstream_dns", testUpstreamRequest{}); status != http.StatusBadRequest {
		t.Fatalf("empty upstream test status = %d", status)
	}
	tooMany := make([]string, 25)
	for i := range tooMany {
		tooMany[i] = fmt.Sprintf("223.5.5.%d", i+1)
	}
	if status, _ := env.json(http.MethodPost, "/control/test_upstream_dns", testUpstreamRequest{Upstream: tooMany}); status != http.StatusBadRequest {
		t.Fatalf(">24 upstream test status = %d, want 400", status)
	}
	if got := dnsTestResultKey("[/corp.lan/]https://dns.example/a/]b"); got != "[/corp.lan/]https://dns.example:443/a/]b" {
		t.Fatalf("dnsTestResultKey with /] in path = %q", got)
	}

	// Clearing bootstrap_dns to [] in a test request must not fall back to the
	// stored bootstrap list (otherwise a broken saved bootstrap traps validation).
	if err := env.store.SetDNS(config.DNS{
		ListenUDP:    ":5591",
		Upstream:     []string{"223.5.5.5"},
		Bootstrap:    []string{"192.0.2.1"},
		UpstreamMode: config.ModeLoadBalance,
	}); err != nil {
		t.Fatalf("SetDNS broken bootstrap: %v", err)
	}
	if got := env.api.resolveTestBootstrap(nil, false); len(got) != 1 || got[0] != "192.0.2.1" {
		t.Fatalf("omitted bootstrap fell back = %v, want [192.0.2.1]", got)
	}
	if got := env.api.resolveTestBootstrap([]string{}, true); len(got) != 0 {
		t.Fatalf("explicit empty bootstrap fell back to %v, want []", got)
	}
	emptyBoot := []string{}
	status, raw = env.json(http.MethodPost, "/control/test_upstream_dns", testUpstreamRequest{
		Upstream:  []string{good},
		Bootstrap: &emptyBoot,
	})
	if status != http.StatusOK {
		t.Fatalf("explicit empty bootstrap test status = %d: %s", status, raw)
	}
}

// fakeSubscriptions is an in-process subscription host used by the API tests.
// It never touches the network from the test's point of view.
type fakeSubscriptions struct {
	mu       sync.Mutex
	status   int
	block    bool
	files    map[string]string
	requests int
}

func (f *fakeSubscriptions) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	status, block := f.status, f.block
	body, ok := f.files[r.URL.Path]
	f.requests++
	f.mu.Unlock()

	if block {
		<-r.Context().Done()
		return
	}
	if status != 0 {
		http.Error(w, "subscription failure", status)
		return
	}
	if !ok {
		http.NotFound(w, r)
		return
	}
	fmt.Fprint(w, body)
}

func (f *fakeSubscriptions) setFile(path, body string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.files == nil {
		f.files = make(map[string]string)
	}
	f.files[path] = body
}

func (f *fakeSubscriptions) setStatus(code int) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.status = code
}

func (f *fakeSubscriptions) setBlock(block bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.block = block
}

func (f *fakeSubscriptions) requestCount() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.requests
}

// serveSubscriptions starts an https host and makes the store use a fetcher
// that trusts it. Loopback is allowed only through this test option.
func (e *testEnv) serveSubscriptions(subs *fakeSubscriptions) *httptest.Server {
	e.t.Helper()
	ts := httptest.NewTLSServer(subs)
	e.t.Cleanup(ts.Close)
	e.store.SetFetcher(fetcher.New(fetcher.Options{Client: ts.Client(), AllowLoopback: true}))
	return ts
}

func TestFilteringLifecycle(t *testing.T) {
	env := newTestEnv(t, nil)
	subs := &fakeSubscriptions{}
	subs.setFile("/ads.txt", "||remoteads.example^\n")
	remote := env.serveSubscriptions(subs)
	remoteURL := remote.URL + "/ads.txt"

	dir := t.TempDir()
	localBlock := filepath.Join(dir, "local-block.txt")
	if err := os.WriteFile(localBlock, []byte("||localads.example^\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	localAllow := filepath.Join(dir, "local-allow.txt")
	if err := os.WriteFile(localAllow, []byte("safe.example\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	status, raw := env.json(http.MethodGet, "/control/filtering/status", nil)
	if status != http.StatusOK {
		t.Fatalf("status = %d: %s", status, raw)
	}
	if !strings.Contains(string(raw), `"filters":[]`) || !strings.Contains(string(raw), `"whitelist_filters":[]`) {
		t.Fatalf("empty filter arrays must be []: %s", raw)
	}

	status, raw = env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Ads", URL: remoteURL})
	if status != http.StatusOK {
		t.Fatalf("add remote = %d: %s", status, raw)
	}
	var added map[string]any
	if err := json.Unmarshal(raw, &added); err != nil {
		t.Fatal(err)
	}
	if added["id"] == nil || added["id"].(float64) <= 0 {
		t.Fatalf("added = %+v", added)
	}
	if added["rules_count"].(float64) != 1 {
		t.Fatalf("rules_count = %v", added["rules_count"])
	}
	if added["last_updated"] == "" {
		t.Fatalf("last_updated missing: %+v", added)
	}
	// The downloaded rules are active immediately.
	if got := env.store.Engine().Match("remoteads.example", dns.TypeA).Verdict.String(); got != "block" {
		t.Fatalf("remote verdict = %q, want block", got)
	}
	if status, _ := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Dup", URL: remoteURL}); status != http.StatusConflict {
		t.Fatalf("duplicate add = %d, want 409", status)
	}
	for name, req := range map[string]addFilterRequest{
		"empty name": {Name: "", URL: remote.URL + "/other.txt"},
		"bad scheme": {Name: "Ftp", URL: "ftp://example.test/list.txt"},
		"plain http": {Name: "Http", URL: "http://example.test/list.txt"},
		"relative":   {Name: "Rel", URL: "list.txt"},
	} {
		if status, _ := env.json(http.MethodPost, "/control/filtering/add_url", req); status != http.StatusBadRequest {
			t.Errorf("%s add = %d, want 400", name, status)
		}
	}

	if status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Local", URL: localBlock}); status != http.StatusOK {
		t.Fatalf("add local = %d: %s", status, raw)
	}
	if got := env.store.Engine().Match("localads.example", dns.TypeA).Verdict; got == 0 {
		t.Fatalf("local rules were not loaded")
	}

	status, raw = env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Allow", URL: localAllow, Whitelist: true})
	if status != http.StatusOK {
		t.Fatalf("add whitelist = %d: %s", status, raw)
	}
	var filtering filteringStatusJSON
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &filtering)
	if len(filtering.Filters) != 2 || len(filtering.WhitelistFilters) != 1 {
		t.Fatalf("filtering = %+v", filtering)
	}
	if filtering.Filters[1].RulesCount != 1 {
		t.Fatalf("local RulesCount = %d", filtering.Filters[1].RulesCount)
	}
	if got := env.store.Engine().Match("safe.example", dns.TypeA).Verdict; got.String() != "allow" {
		t.Fatalf("whitelist verdict = %v", got)
	}

	enabled := false
	if status, raw := env.json(http.MethodPost, "/control/filtering/set_url", setFilterRequest{
		URL: remoteURL,
		Data: struct {
			Name    string `json:"name"`
			URL     string `json:"url"`
			Enabled *bool  `json:"enabled"`
		}{Name: "Ads renamed", Enabled: &enabled},
	}); status != http.StatusOK {
		t.Fatalf("set_url = %d: %s", status, raw)
	}
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &filtering)
	if filtering.Filters[0].Enabled || filtering.Filters[0].Name != "Ads renamed" {
		t.Fatalf("set_url not applied: %+v", filtering.Filters[0])
	}

	// A refresh downloads the new subscription content and swaps the engine.
	subs.setFile("/ads.txt", "||remoteads.example^\n||newremote.example^\n")
	enabled = true
	if status, raw := env.json(http.MethodPost, "/control/filtering/set_url", setFilterRequest{
		URL: remoteURL,
		Data: struct {
			Name    string `json:"name"`
			URL     string `json:"url"`
			Enabled *bool  `json:"enabled"`
		}{Enabled: &enabled},
	}); status != http.StatusOK {
		t.Fatalf("re-enable = %d: %s", status, raw)
	}
	var refreshed refreshResponse
	env.mustJSON(http.MethodPost, "/control/filtering/refresh", refreshFilterRequest{}, &refreshed)
	// One remote download plus the local list whose file is readable.
	if refreshed.Updated != 2 {
		t.Fatalf("updated = %d, want 2 (errors: %+v)", refreshed.Updated, refreshed.Errors)
	}
	if len(refreshed.Errors) != 0 {
		t.Fatalf("refresh errors = %+v", refreshed.Errors)
	}
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &filtering)
	if filtering.Filters[0].RulesCount != 2 || filtering.Filters[0].LastUpdated == "" {
		t.Fatalf("refresh did not update metadata: %+v", filtering.Filters[0])
	}
	if got := env.store.Engine().Match("newremote.example", dns.TypeA).Verdict.String(); got != "block" {
		t.Fatalf("refreshed rule verdict = %q, want block", got)
	}

	// Personal rules are hot-applied.
	if status, raw := env.json(http.MethodPost, "/control/filtering/set_rules", setRulesRequest{Rules: &[]string{"||personal.example^", "@@||trusted.example^"}}); status != http.StatusOK {
		t.Fatalf("set_rules = %d: %s", status, raw)
	}
	if got := env.store.Engine().Match("personal.example", dns.TypeA).Verdict.String(); got != "block" {
		t.Fatalf("personal verdict = %q", got)
	}
	if got := env.store.Engine().Match("trusted.example", dns.TypeA).Verdict.String(); got != "allow" {
		t.Fatalf("trusted verdict = %q", got)
	}
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &filtering)
	if len(filtering.UserRules) != 2 {
		t.Fatalf("user rules = %+v", filtering.UserRules)
	}

	// Filtering can be disabled and re-enabled.
	if status, raw := env.json(http.MethodPost, "/control/filtering/config", filteringConfigRequest{Enabled: &enabled}); status != http.StatusOK {
		t.Fatalf("filtering/config = %d: %s", status, raw)
	}
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &filtering)
	if !filtering.Enabled {
		t.Fatal("filtering not enabled")
	}
	enabled = false
	env.mustJSON(http.MethodPost, "/control/filtering/config", filteringConfigRequest{Enabled: &enabled}, nil)
	if env.store.Engine() != nil {
		t.Fatal("engine must be nil while filtering is disabled")
	}

	// Removal works for both list kinds.
	if status, raw := env.json(http.MethodPost, "/control/filtering/remove_url", filterURLRequest{URL: localBlock}); status != http.StatusOK {
		t.Fatalf("remove = %d: %s", status, raw)
	}
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &filtering)
	if len(filtering.Filters) != 1 {
		t.Fatalf("filters after remove = %+v", filtering.Filters)
	}
	if status, _ := env.json(http.MethodPost, "/control/filtering/remove_url", filterURLRequest{URL: "https://missing.test/x"}); status != http.StatusNotFound {
		t.Fatalf("missing remove = %d, want 404", status)
	}
}

func TestFilteringAddRemoteRollback(t *testing.T) {
	env := newTestEnv(t, nil)
	subs := &fakeSubscriptions{}
	subs.setFile("/ads.txt", "||remoteads.example^\n")
	remote := env.serveSubscriptions(subs)
	remoteURL := remote.URL + "/ads.txt"

	// A 500 response must not register the subscription at all.
	subs.setStatus(http.StatusInternalServerError)
	status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Ads", URL: remoteURL})
	if status != http.StatusBadRequest {
		t.Fatalf("add failing remote = %d: %s", status, raw)
	}
	if !strings.Contains(string(raw), "download") {
		t.Fatalf("error is not explicit: %s", raw)
	}
	var filtering filteringStatusJSON
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &filtering)
	if len(filtering.Filters) != 0 {
		t.Fatalf("failed add left a subscription: %+v", filtering.Filters)
	}
	entries, err := os.ReadDir(env.store.Snapshot().CacheDir)
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		t.Fatal(err)
	}
	if len(entries) != 0 {
		t.Fatalf("failed add left cache files: %v", entries)
	}

	// The same URL works as soon as the host recovers.
	subs.setStatus(0)
	if status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Ads", URL: remoteURL}); status != http.StatusOK {
		t.Fatalf("add recovered remote = %d: %s", status, raw)
	}
	if got := env.store.Engine().Match("remoteads.example", dns.TypeA).Verdict.String(); got != "block" {
		t.Fatalf("verdict = %q, want block", got)
	}
}

func TestFilteringAddRemoteRejectsOversizedList(t *testing.T) {
	env := newTestEnv(t, nil)
	subs := &fakeSubscriptions{}
	subs.setFile("/big.txt", strings.Repeat("||host.example^\n", 32))
	remote := env.serveSubscriptions(subs)
	env.store.SetFetcher(fetcher.New(fetcher.Options{
		Client:        remote.Client(),
		AllowLoopback: true,
		MaxSize:       64,
	}))

	status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Big", URL: remote.URL + "/big.txt"})
	if status != http.StatusBadRequest {
		t.Fatalf("oversized add = %d: %s", status, raw)
	}
	if !strings.Contains(strings.ToLower(string(raw)), "size limit") {
		t.Fatalf("error does not mention the size limit: %s", raw)
	}
	var filtering filteringStatusJSON
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &filtering)
	if len(filtering.Filters) != 0 {
		t.Fatalf("oversized list was registered: %+v", filtering.Filters)
	}
}

func TestFilteringRefreshKeepsCacheOnFailure(t *testing.T) {
	env := newTestEnv(t, nil)
	subs := &fakeSubscriptions{}
	subs.setFile("/ads.txt", "||remoteads.example^\n")
	remote := env.serveSubscriptions(subs)
	remoteURL := remote.URL + "/ads.txt"

	if status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Ads", URL: remoteURL}); status != http.StatusOK {
		t.Fatalf("add = %d: %s", status, raw)
	}
	var before filteringStatusJSON
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &before)

	subs.setStatus(http.StatusInternalServerError)
	var report refreshResponse
	env.mustJSON(http.MethodPost, "/control/filtering/refresh", refreshFilterRequest{}, &report)
	if report.Updated != 0 {
		t.Fatalf("updated = %d, want 0", report.Updated)
	}
	if _, ok := report.Errors[remoteURL]; !ok {
		t.Fatalf("failure summary = %+v, want %s", report.Errors, remoteURL)
	}

	// Old cache, rules and metadata survive the failed refresh.
	if got := env.store.Engine().Match("remoteads.example", dns.TypeA).Verdict.String(); got != "block" {
		t.Fatalf("verdict after failed refresh = %q, want block", got)
	}
	var after filteringStatusJSON
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &after)
	if after.Filters[0].RulesCount != before.Filters[0].RulesCount {
		t.Fatalf("rules_count changed: %d -> %d", before.Filters[0].RulesCount, after.Filters[0].RulesCount)
	}
	if after.Filters[0].LastUpdated != before.Filters[0].LastUpdated {
		t.Fatalf("last_updated changed: %q -> %q", before.Filters[0].LastUpdated, after.Filters[0].LastUpdated)
	}
}

func TestFilteringRefreshTimeoutKeepsCache(t *testing.T) {
	env := newTestEnv(t, nil)
	subs := &fakeSubscriptions{}
	subs.setFile("/ads.txt", "||remoteads.example^\n")
	remote := env.serveSubscriptions(subs)
	remoteURL := remote.URL + "/ads.txt"

	if status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Ads", URL: remoteURL}); status != http.StatusOK {
		t.Fatalf("add = %d: %s", status, raw)
	}

	// The host stops answering; the fetcher client gives up quickly instead of
	// waiting for the 30s production timeout.
	subs.setBlock(true)
	client := remote.Client()
	client.Timeout = 150 * time.Millisecond
	env.store.SetFetcher(fetcher.New(fetcher.Options{Client: client, AllowLoopback: true}))

	var report refreshResponse
	env.mustJSON(http.MethodPost, "/control/filtering/refresh", refreshFilterRequest{}, &report)
	if report.Updated != 0 {
		t.Fatalf("updated = %d, want 0", report.Updated)
	}
	if len(report.Errors) == 0 {
		t.Fatal("timeout was not reported")
	}
	if got := env.store.Engine().Match("remoteads.example", dns.TypeA).Verdict.String(); got != "block" {
		t.Fatalf("verdict after timeout = %q, want block", got)
	}
	subs.setBlock(false)
}

func (e *testEnv) addEntry(entry querylog.Entry) {
	e.t.Helper()
	if !e.qlog.Add(entry) {
		e.t.Fatalf("querylog.Add rejected %+v", entry)
	}
}

func TestQueryLogHTTP(t *testing.T) {
	env := newTestEnv(t, nil)
	enabledSetting := true
	if err := env.store.SetQueryLog(config.QueryLogUpdate{Enabled: &enabledSetting}); err != nil {
		t.Fatal(err)
	}
	env.qlog.Configure(querylog.Settings{Enabled: true})
	base := time.Now().Add(-time.Minute)
	env.addEntry(querylog.Entry{Time: base, QName: "ok.example", QType: dns.TypeA, ClientIP: "10.0.0.5", Proto: "udp", Verdict: querylog.VerdictAllowed, RCode: dns.RcodeSuccess, DurationMS: 4, Upstream: "load_balance 223.5.5.5:53"})
	env.addEntry(querylog.Entry{Time: base.Add(15 * time.Second), QName: "github.com", QType: dns.TypeA, ClientIP: "10.0.0.5", Proto: "udp", Verdict: querylog.VerdictAllowed, Rule: "140.82.114.4 github.com", ListID: "7", RCode: dns.RcodeSuccess, Upstream: "rewrite"})
	env.addEntry(querylog.Entry{Time: base.Add(30 * time.Second), QName: "ads.example", QType: dns.TypeA, ClientIP: "10.0.0.6", ClientUID: 10123, Proto: "tcp", Verdict: querylog.VerdictBlocked, Rule: "||ads.example^", ListID: "42", CNAME: "cdn.example", RCode: dns.RcodeSuccess, DurationMS: 2})

	var page queryLogResponse
	env.mustJSON(http.MethodGet, "/control/querylog?limit=10", nil, &page)
	if len(page.Data) != 3 {
		t.Fatalf("data = %d", len(page.Data))
	}
	rewritten := page.Data[1]
	if rewritten.Question.Name != "github.com" || rewritten.Reason != "Rewrite" || rewritten.FilterID != 7 || rewritten.Rule != "140.82.114.4 github.com" {
		t.Fatalf("rewritten = %+v", rewritten)
	}
	blocked := page.Data[0]
	if blocked.Question.Name != "ads.example" || blocked.Question.Type != "A" {
		t.Fatalf("question = %+v", blocked.Question)
	}
	if blocked.Reason != "FilteredBlackList" || blocked.FilterID != 42 || blocked.Rule == "" {
		t.Fatalf("blocked = %+v", blocked)
	}
	if len(blocked.Rules) != 1 || blocked.Rules[0].FilterListID != 42 {
		t.Fatalf("rules = %+v", blocked.Rules)
	}
	if blocked.ElapsedMS != "2" || blocked.Client != "10.0.0.6" || blocked.ClientProto != "tcp" {
		t.Fatalf("metadata = %+v", blocked)
	}
	if blocked.ClientUID != 10123 {
		t.Fatalf("client_uid = %d, want 10123", blocked.ClientUID)
	}
	if page.Data[2].ClientUID != 0 {
		t.Fatalf("unexpected client_uid on unknown client: %+v", page.Data[2])
	}
	var rawBlocked struct {
		Data []map[string]any `json:"data"`
	}
	if _, raw := env.json(http.MethodGet, "/control/querylog?limit=1", nil); raw != nil {
		if err := json.Unmarshal(raw, &rawBlocked); err != nil {
			t.Fatalf("raw querylog: %v", err)
		}
		if len(rawBlocked.Data) != 1 || rawBlocked.Data[0]["client_uid"] != float64(10123) {
			t.Fatalf("raw client_uid = %+v", rawBlocked.Data)
		}
	}
	if _, err := time.Parse(time.RFC3339Nano, blocked.Time); err != nil {
		t.Fatalf("time %q: %v", blocked.Time, err)
	}
	if blocked.CNAME != "cdn.example" {
		t.Fatalf("cname = %q", blocked.CNAME)
	}
	if page.Oldest == "" {
		t.Fatal("oldest cursor is empty")
	}

	var search queryLogResponse
	env.mustJSON(http.MethodGet, "/control/querylog?search=ads", nil, &search)
	if len(search.Data) != 1 || search.Data[0].Question.Name != "ads.example" {
		t.Fatalf("search = %+v", search.Data)
	}

	var first queryLogResponse
	env.mustJSON(http.MethodGet, "/control/querylog?limit=1", nil, &first)
	if len(first.Data) != 1 || first.Oldest == "" {
		t.Fatalf("first page = %+v", first)
	}
	var second queryLogResponse
	env.mustJSON(http.MethodGet, "/control/querylog?limit=1&older_than="+first.Oldest, nil, &second)
	if len(second.Data) != 1 || second.Data[0].Question.Name != "github.com" {
		t.Fatalf("second page = %+v", second.Data)
	}
	var third queryLogResponse
	env.mustJSON(http.MethodGet, "/control/querylog?limit=1&older_than="+second.Oldest, nil, &third)
	if len(third.Data) != 1 || third.Data[0].Question.Name != "ok.example" {
		t.Fatalf("third page = %+v", third.Data)
	}
	var empty queryLogResponse
	env.mustJSON(http.MethodGet, "/control/querylog?older_than="+third.Oldest, nil, &empty)
	if len(empty.Data) != 0 {
		t.Fatalf("fourth page = %+v", empty.Data)
	}

	var qlc queryLogConfigJSON
	env.mustJSON(http.MethodGet, "/control/querylog_config", nil, &qlc)
	if !qlc.Enabled {
		t.Fatal("query log config enabled = false")
	}
	if _, raw := env.json(http.MethodGet, "/control/querylog/config", nil); !json.Valid(raw) {
		t.Fatalf("querylog/config alias invalid: %s", raw)
	}
	if status, raw := env.json(http.MethodPost, "/control/querylog_config", map[string]any{"enabled": false}); status != http.StatusOK {
		t.Fatalf("disable query log = %d: %s", status, raw)
	}
	if env.qlog.Enabled() {
		t.Fatal("qlog still enabled after disabling")
	}

	// AdGuard Home style update with unknown fields, re-enabling and
	// anonymizing.
	if status, raw := env.json(http.MethodPut, "/control/querylog/config/update", map[string]any{
		"enabled":             true,
		"anonymize_client_ip": true,
		"interval":            1000,
		"ignored":             []string{"private.example"},
		"future":              map[string]any{"value": 1},
	}); status != http.StatusOK {
		t.Fatalf("put update = %d: %s", status, raw)
	}
	if !env.qlog.Enabled() {
		t.Fatal("qlog not re-enabled")
	}
	if env.qlog.Add(querylog.Entry{QName: "host.private.example", ClientIP: "10.1.2.3"}) {
		t.Fatal("ignored domain was recorded")
	}
	env.addEntry(querylog.Entry{QName: "public.example", ClientIP: "10.1.2.3"})
	env.mustJSON(http.MethodGet, "/control/querylog?search=public", nil, &page)
	if len(page.Data) != 1 || page.Data[0].Client != "10.1.2.0" {
		t.Fatalf("anonymized = %+v", page.Data)
	}

	if status, raw := env.json(http.MethodPost, "/control/querylog_clear", map[string]any{}); status != http.StatusOK {
		t.Fatalf("clear = %d: %s", status, raw)
	}
	env.mustJSON(http.MethodGet, "/control/querylog", nil, &page)
	if len(page.Data) != 0 {
		t.Fatalf("log not cleared: %+v", page.Data)
	}
}

func TestStatsAndCacheClear(t *testing.T) {
	cleared := 0
	env := newTestEnv(t, func(o *Options) {
		o.CacheLen = func() int { return 3 }
		o.ClearCache = func() { cleared++ }
	})
	env.qlog.Configure(querylog.Settings{Enabled: true})
	env.addEntry(querylog.Entry{QName: "a.example", DurationMS: 10})
	env.addEntry(querylog.Entry{QName: "b.example", Verdict: querylog.VerdictBlocked, DurationMS: 30})
	env.addEntry(querylog.Entry{QName: "sdk.sigmob.cn", Verdict: querylog.VerdictAllowed, DurationMS: 5})

	var stats statsResponse
	env.mustJSON(http.MethodGet, "/control/stats", nil, &stats)
	if stats.NumDNSQueries != 3 || stats.NumBlockedFiltering != 1 {
		t.Fatalf("stats = %+v", stats)
	}
	if stats.UnblockedSDKCounts["sigmob"] != 1 {
		t.Fatalf("unblocked_sdk_counts = %v, want sigmob=1", stats.UnblockedSDKCounts)
	}
	if stats.AvgProcessingTime <= 0 {
		t.Fatalf("avg_processing_time = %f", stats.AvgProcessingTime)
	}
	if len(stats.DNSQueries) != 24 {
		t.Fatalf("dns_queries len = %d", len(stats.DNSQueries))
	}
	if len(stats.TopQueriedDomains) != 3 {
		t.Fatalf("top_queried_domains = %v", stats.TopQueriedDomains)
	}
	if got := topCount(stats.TopQueriedDomains, "a.example"); got != 1 {
		t.Fatalf("top_queried a.example = %v", stats.TopQueriedDomains)
	}
	if len(stats.TopBlockedDomains) != 1 {
		t.Fatalf("top_blocked_domains = %v", stats.TopBlockedDomains)
	}
	if got := topCount(stats.TopBlockedDomains, "b.example"); got != 1 {
		t.Fatalf("top_blocked b.example = %v", stats.TopBlockedDomains)
	}
	if status, raw := env.json(http.MethodPost, "/control/cache_clear", nil); status != http.StatusOK {
		t.Fatalf("cache_clear = %d: %s", status, raw)
	}
	if cleared != 1 {
		t.Fatalf("cleared = %d", cleared)
	}
}

func TestStatsReset(t *testing.T) {
	calls := 0
	env := newTestEnv(t, func(o *Options) {
		o.StatsReset = func() error { calls++; return nil }
	})
	var resp map[string]bool
	env.mustJSON(http.MethodPost, "/api/v1/stats-reset", map[string]any{}, &resp)
	if !resp["ok"] {
		t.Fatalf("stats-reset response = %+v", resp)
	}
	if calls != 1 {
		t.Fatalf("StatsReset calls = %d, want 1", calls)
	}

	// A server without the callback still succeeds; the endpoint only reports
	// what the core did.
	plain := newTestEnv(t, nil)
	if status, raw := plain.json(http.MethodPost, "/api/v1/stats-reset", map[string]any{}); status != http.StatusOK || !strings.Contains(string(raw), `"ok":true`) {
		t.Fatalf("stats-reset without callback = %d: %s", status, raw)
	}

	failing := newTestEnv(t, func(o *Options) {
		o.StatsReset = func() error { return errors.New("disk full") }
	})
	status, raw := failing.json(http.MethodPost, "/api/v1/stats-reset", map[string]any{})
	if status != http.StatusInternalServerError || !strings.Contains(string(raw), "disk full") {
		t.Fatalf("failing stats-reset = %d: %s", status, raw)
	}

	if status, _, _ := env.request(http.MethodGet, "/api/v1/stats-reset", nil, env.auth); status != http.StatusMethodNotAllowed && status != http.StatusNotFound {
		t.Fatalf("GET stats-reset = %d, want method not allowed or not found", status)
	}
}

func topCount(entries []any, domain string) float64 {
	for _, entry := range entries {
		if values, ok := entry.(map[string]any); ok {
			if count, ok := values[domain].(float64); ok {
				return count
			}
		}
	}
	return 0
}

func TestConcurrentHTTP(t *testing.T) {
	env := newTestEnv(t, nil)
	env.qlog.Configure(querylog.Settings{Enabled: true})
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			for j := 0; j < 40; j++ {
				env.qlog.Add(querylog.Entry{QName: fmt.Sprintf("h%d.example", j%5), ClientIP: "10.0.0.1"})
				for _, path := range []string{"/control/status", "/control/filtering/status", "/control/querylog?limit=10", "/control/querylog_config", "/control/stats", "/api/v1/status"} {
					req, _ := http.NewRequest(http.MethodGet, env.server.URL+path, nil)
					req.SetBasicAuth(testUser, testPass)
					resp, err := http.DefaultClient.Do(req)
					if err != nil {
						t.Errorf("GET %s: %v", path, err)
						return
					}
					io.Copy(io.Discard, resp.Body)
					resp.Body.Close()
				}
				if j%10 == 0 {
					req, _ := http.NewRequest(http.MethodPost, env.server.URL+"/control/querylog_clear", strings.NewReader("{}"))
					req.SetBasicAuth(testUser, testPass)
					resp, err := http.DefaultClient.Do(req)
					if err != nil {
						t.Errorf("clear: %v", err)
						return
					}
					io.Copy(io.Discard, resp.Body)
					resp.Body.Close()
				}
			}
		}(i)
	}
	wg.Wait()
}

func TestFilteringCheckHost(t *testing.T) {
	env := newTestEnv(t, nil)
	if err := env.store.SetUserRules([]string{"||ads.example^", "@@||allowed.example^"}); err != nil {
		t.Fatal(err)
	}
	cases := []struct {
		domain string
		reason string
	}{
		{"ads.example", "FilteredBlackList"},
		{"sub.ads.example", "FilteredBlackList"},
		{"allowed.example", "NotFilteredWhiteList"},
		{"clean.example", "NotFilteredNotFound"},
	}
	for _, tc := range cases {
		code, body, _ := env.request(http.MethodGet, "/control/filtering/check_host?name="+tc.domain, nil, env.auth)
		if code != http.StatusOK {
			t.Fatalf("%s: status %d: %s", tc.domain, code, body)
		}
		var got checkHostResponse
		if err := json.Unmarshal(body, &got); err != nil {
			t.Fatal(err)
		}
		if got.Reason != tc.reason {
			t.Fatalf("%s: reason %q, want %q", tc.domain, got.Reason, tc.reason)
		}
	}
	if code, _, _ := env.request(http.MethodGet, "/control/filtering/check_host?name=bad/domain", nil, env.auth); code != http.StatusBadRequest {
		t.Fatalf("invalid name status = %d", code)
	}
}

func TestNativeReloadEndpoint(t *testing.T) {
	var calls int
	env := newTestEnv(t, func(o *Options) {
		o.Reload = func() (int, error) {
			calls++
			return 7, nil
		}
	})
	status, raw := env.json(http.MethodPost, "/api/v1/reload", nil)
	if status != http.StatusOK {
		t.Fatalf("reload status = %d: %s", status, raw)
	}
	var out struct {
		OK         bool  `json:"ok"`
		Rules      int   `json:"rules"`
		DurationMS int64 `json:"duration_ms"`
	}
	if err := json.Unmarshal(raw, &out); err != nil {
		t.Fatalf("decode reload: %v (%s)", err, raw)
	}
	if !out.OK || out.Rules != 7 {
		t.Fatalf("reload response = %+v", out)
	}
	if !strings.Contains(string(raw), `"duration_ms"`) {
		t.Fatalf("reload response lacks duration_ms: %s", raw)
	}
	if calls != 1 {
		t.Fatalf("reload callback called %d times, want 1", calls)
	}
}

func TestNativeReloadFailureReturnsError(t *testing.T) {
	env := newTestEnv(t, func(o *Options) {
		o.Reload = func() (int, error) { return 0, errors.New("broken filter list") }
	})
	status, raw := env.json(http.MethodPost, "/api/v1/reload", nil)
	if status != http.StatusInternalServerError {
		t.Fatalf("reload failure status = %d, want 500: %s", status, raw)
	}
	if !strings.Contains(string(raw), "reload failed") {
		t.Fatalf("reload failure body = %s", raw)
	}
}

func TestNativeNetworkResetEndpoint(t *testing.T) {
	var calls int
	env := newTestEnv(t, func(o *Options) {
		o.NetworkReset = func() { calls++ }
	})
	var out map[string]bool
	env.mustJSON(http.MethodPost, "/api/v1/network-reset", nil, &out)
	if !out["ok"] {
		t.Fatalf("network-reset response = %v", out)
	}
	if calls != 1 {
		t.Fatalf("network reset callback called %d times, want 1", calls)
	}
}

// TestFilteringStatusReportsActiveRuleCount pins the contract the shell and the
// WebUI rely on: active_rules_count is the engine size, never a sum of stale
// per-filter metadata.
func TestFilteringStatusReportsActiveRuleCount(t *testing.T) {
	env := newTestEnv(t, nil)
	cacheDir := env.store.Snapshot().CacheDir
	if err := os.MkdirAll(cacheDir, 0o700); err != nil {
		t.Fatal(err)
	}
	good, err := env.store.AddFilter("Good", "https://lists.test/good.txt", false)
	if err != nil {
		t.Fatal(err)
	}
	pending, err := env.store.AddFilter("Pending", "https://lists.test/pending.txt", false)
	if err != nil {
		t.Fatal(err)
	}
	cacheFile := filepath.Join(cacheDir, fmt.Sprintf("filter-%d.txt", good.ID))
	writeCache := func() {
		t.Helper()
		if err := os.WriteFile(cacheFile, []byte("||good-a.example^\n||good-b.example^\n"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	readStatus := func() (filteringStatusJSON, map[int64]filterJSON) {
		t.Helper()
		var status filteringStatusJSON
		env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &status)
		byID := make(map[int64]filterJSON, len(status.Filters))
		for _, entry := range status.Filters {
			byID[entry.ID] = entry
		}
		return status, byID
	}

	// No cache file exists yet: nothing is loaded and no stale count survives.
	status, byID := readStatus()
	if status.ActiveRulesCount != 0 || env.store.RuleCount() != 0 {
		t.Fatalf("active_rules_count = %d, want 0", status.ActiveRulesCount)
	}
	for _, id := range []int64{good.ID, pending.ID} {
		if byID[id].Status != config.FilterStatusCacheMissing || byID[id].RulesCount != 0 {
			t.Fatalf("filter %d = %+v, want cache_missing/0", id, byID[id])
		}
	}

	// Once the cache arrives the active count matches the engine exactly.
	writeCache()
	if _, err := env.store.Reload(); err != nil {
		t.Fatal(err)
	}
	status, byID = readStatus()
	if status.ActiveRulesCount != 2 || env.store.RuleCount() != 2 {
		t.Fatalf("active_rules_count = %d, want 2", status.ActiveRulesCount)
	}
	if byID[good.ID].Status != config.FilterStatusOK || byID[good.ID].RulesCount != 2 {
		t.Fatalf("loaded filter = %+v, want ok/2", byID[good.ID])
	}
	if byID[pending.ID].Status != config.FilterStatusCacheMissing {
		t.Fatalf("pending filter = %+v, want cache_missing", byID[pending.ID])
	}

	// Personal rules are part of the engine, so they are part of the count.
	if err := env.store.SetUserRules([]string{"||personal.example^"}); err != nil {
		t.Fatal(err)
	}
	status, _ = readStatus()
	if status.ActiveRulesCount != 3 {
		t.Fatalf("active_rules_count = %d, want 3 with one personal rule", status.ActiveRulesCount)
	}

	// Losing the cache zeroes that list instead of keeping 2.
	if err := os.Remove(cacheFile); err != nil {
		t.Fatal(err)
	}
	if _, err := env.store.Reload(); err != nil {
		t.Fatal(err)
	}
	status, byID = readStatus()
	if status.ActiveRulesCount != 1 {
		t.Fatalf("active_rules_count = %d, want 1 after the cache loss", status.ActiveRulesCount)
	}
	if byID[good.ID].Status != config.FilterStatusCacheMissing || byID[good.ID].RulesCount != 0 {
		t.Fatalf("filter after cache loss = %+v", byID[good.ID])
	}

	// Disabling the whole engine zeroes the count and hides per-list status.
	writeCache()
	if _, err := env.store.Reload(); err != nil {
		t.Fatal(err)
	}
	if err := env.store.SetFilteringEnabled(false); err != nil {
		t.Fatal(err)
	}
	status, byID = readStatus()
	if status.Enabled || status.ActiveRulesCount != 0 {
		t.Fatalf("disabled status = %+v", status)
	}
	for id, entry := range byID {
		if entry.Status != "" {
			t.Fatalf("filter %d keeps status %q while filtering is off", id, entry.Status)
		}
	}
}

func TestFilteringCheckHostMultiQType(t *testing.T) {
	env := newTestEnv(t, nil)
	listA := filepath.Join(t.TempDir(), "list-a.txt")
	listB := filepath.Join(t.TempDir(), "list-b.txt")
	if err := os.WriteFile(listA, []byte(strings.Join([]string{
		"||all-types.example^",
		"||https-only.example^$dnstype=HTTPS",
		"||aaaa-only.example^$dnstype=AAAA",
		"||not-a.example^$dnstype=~A",
		"||mixed.example^",
		"@@||mixed.example^$dnstype=HTTPS",
		"||diff-rules.example^$dnstype=A",
		"||txt-only.example^$dnstype=TXT",
	}, "\n")+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(listB, []byte(strings.Join([]string{
		"||diff-rules.example^$dnstype=AAAA",
		"||diff-rules.example^$dnstype=HTTPS",
	}, "\n")+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	fa, err := env.store.AddFilter("List A", listA, false)
	if err != nil {
		t.Fatal(err)
	}
	fb, err := env.store.AddFilter("List B", listB, false)
	if err != nil {
		t.Fatal(err)
	}

	check := func(query string) checkHostResponse {
		t.Helper()
		var resp checkHostResponse
		env.mustJSON(http.MethodGet, "/control/filtering/check_host?"+query, nil, &resp)
		return resp
	}
	byType := func(resp checkHostResponse) map[string]checkHostTypeResultJSON {
		out := make(map[string]checkHostTypeResultJSON, len(resp.TypeResults))
		for _, item := range resp.TypeResults {
			out[item.QType] = item
		}
		return out
	}

	// 1. Uniform all-types block: A/AAAA/HTTPS all match the same rule.
	all := check("name=all-types.example")
	if all.Reason != "FilteredBlackList" || all.OtherTypeRule != nil || len(all.TypeResults) != 3 {
		t.Fatalf("all-types = %+v", all)
	}
	for _, qt := range []string{"A", "AAAA", "HTTPS"} {
		got := byType(all)[qt]
		if got.Reason != "FilteredBlackList" || got.FilterListID != fa.ID {
			t.Fatalf("all-types[%s] = %+v", qt, got)
		}
	}

	// 2. HTTPS-only rule: top-level TypeA stays NotFilteredNotFound (no OR merge).
	httpsOnly := check("name=https-only.example")
	if httpsOnly.Reason != "NotFilteredNotFound" || httpsOnly.OtherTypeRule != nil {
		t.Fatalf("https-only top-level = %+v, want NotFilteredNotFound", httpsOnly)
	}
	hm := byType(httpsOnly)
	if hm["A"].Reason != "NotFilteredNotFound" || hm["AAAA"].Reason != "NotFilteredNotFound" ||
		hm["HTTPS"].Reason != "FilteredBlackList" || hm["HTTPS"].FilterListID != fa.ID {
		t.Fatalf("https-only type_results = %+v", httpsOnly.TypeResults)
	}

	// 3. AAAA-only rule.
	aaaaOnly := check("name=aaaa-only.example")
	if aaaaOnly.Reason != "NotFilteredNotFound" || byType(aaaaOnly)["AAAA"].Reason != "FilteredBlackList" ||
		byType(aaaaOnly)["HTTPS"].Reason != "NotFilteredNotFound" {
		t.Fatalf("aaaa-only = %+v", aaaaOnly)
	}

	// 4. Negated $dnstype=~A: A misses while AAAA and HTTPS are blocked.
	notA := check("name=not-a.example")
	if notA.Reason != "NotFilteredNotFound" {
		t.Fatalf("not-a top-level = %+v, want NotFilteredNotFound", notA)
	}
	nm := byType(notA)
	if nm["A"].Reason != "NotFilteredNotFound" || nm["AAAA"].Reason != "FilteredBlackList" || nm["HTTPS"].Reason != "FilteredBlackList" {
		t.Fatalf("not-a type_results = %+v", notA.TypeResults)
	}

	// 5. Mixed block + HTTPS allow exception.
	mixed := check("name=mixed.example")
	if mixed.Reason != "FilteredBlackList" {
		t.Fatalf("mixed top-level = %+v", mixed)
	}
	mm := byType(mixed)
	if mm["A"].Reason != "FilteredBlackList" || mm["AAAA"].Reason != "FilteredBlackList" || mm["HTTPS"].Reason != "NotFilteredWhiteList" {
		t.Fatalf("mixed type_results = %+v", mixed.TypeResults)
	}

	// 6. Same verdict across all 3 types, but different matched rules/lists.
	diff := check("name=diff-rules.example")
	dm := byType(diff)
	if dm["A"].FilterListID != fa.ID || dm["AAAA"].FilterListID != fb.ID || dm["HTTPS"].FilterListID != fb.ID {
		t.Fatalf("diff-rules type_results = %+v (fa=%d fb=%d)", diff.TypeResults, fa.ID, fb.ID)
	}

	// 7. TXT-only rule: A/AAAA/HTTPS all miss, top-level stays NotFilteredNotFound,
	//    and other_type_rule is reported strictly as auxiliary info.
	txt := check("name=txt-only.example")
	if txt.Reason != "NotFilteredNotFound" {
		t.Fatalf("txt-only top-level = %+v, want NotFilteredNotFound", txt)
	}
	if txt.OtherTypeRule == nil || !txt.OtherTypeRule.Auxiliary || txt.OtherTypeRule.Text != "||txt-only.example^$dnstype=TXT" || txt.OtherTypeRule.FilterListID != fa.ID {
		t.Fatalf("txt-only other_type_rule = %+v", txt.OtherTypeRule)
	}

	// 8. Explicit qtype returns top-level semantics for that requested type; invalid qtype returns 400.
	expHTTPS := check("name=https-only.example&qtype=https")
	if expHTTPS.QType != "HTTPS" || expHTTPS.Reason != "FilteredBlackList" || expHTTPS.FilterID != fa.ID || len(expHTTPS.TypeResults) != 0 {
		t.Fatalf("explicit HTTPS = %+v", expHTTPS)
	}
	expTXT := check("name=txt-only.example&qtype=TXT")
	if expTXT.QType != "TXT" || expTXT.Reason != "FilteredBlackList" || expTXT.Rule != "||txt-only.example^$dnstype=TXT" {
		t.Fatalf("explicit TXT = %+v", expTXT)
	}
	if status, _ := env.json(http.MethodGet, "/control/filtering/check_host?name=all-types.example&qtype=INVALID", nil); status != http.StatusBadRequest {
		t.Fatalf("invalid qtype status = %d, want 400", status)
	}
}

func TestRewriteFilterLifecycleAndCheckHost(t *testing.T) {
	env := newTestEnv(t, nil)
	dir := t.TempDir()
	rewriteFile := filepath.Join(dir, "github-hosts.txt")
	if err := os.WriteFile(rewriteFile, []byte("140.82.114.4 github.com\n140.82.114.5 blocked.example\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	blockFile := filepath.Join(dir, "ads.txt")
	if err := os.WriteFile(blockFile, []byte("||blocked.example^\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{
		Name: "GitHub Hosts",
		URL:  rewriteFile,
		Kind: config.ListRewrite,
	})
	if status != http.StatusOK {
		t.Fatalf("add rewrite = %d: %s", status, raw)
	}
	var added map[string]any
	if err := json.Unmarshal(raw, &added); err != nil {
		t.Fatal(err)
	}
	if added["kind"] != config.ListRewrite || added["rules_count"].(float64) != 2 {
		t.Fatalf("added rewrite = %+v", added)
	}
	if status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{
		Name: "Block",
		URL:  blockFile,
	}); status != http.StatusOK {
		t.Fatalf("add block = %d: %s", status, raw)
	}

	// Status exposes rewrite_filters separately.
	status, raw = env.json(http.MethodGet, "/control/filtering/status", nil)
	if status != http.StatusOK {
		t.Fatalf("status = %d: %s", status, raw)
	}
	var st filteringStatusJSON
	if err := json.Unmarshal(raw, &st); err != nil {
		t.Fatal(err)
	}
	if len(st.RewriteFilters) != 1 || st.RewriteFilters[0].RulesCount != 2 {
		t.Fatalf("rewrite_filters = %+v", st.RewriteFilters)
	}

	// check_host reports Rewrite + ip_addrs for github.com, FilteredBlackList for blocked.example (block wins).
	status, raw = env.json(http.MethodGet, "/control/filtering/check_host?name=github.com", nil)
	if status != http.StatusOK {
		t.Fatalf("check_host github.com = %d: %s", status, raw)
	}
	var ch checkHostResponse
	if err := json.Unmarshal(raw, &ch); err != nil {
		t.Fatal(err)
	}
	if ch.Reason != "Rewrite" || ch.Rule != "140.82.114.4 github.com" || ch.FilterID != st.RewriteFilters[0].ID || len(ch.IPAddrs) != 1 || ch.IPAddrs[0] != "140.82.114.4" {
		t.Fatalf("check_host github.com = %+v", ch)
	}

	status, raw = env.json(http.MethodGet, "/control/filtering/check_host?name=blocked.example", nil)
	if status != http.StatusOK {
		t.Fatalf("check_host blocked.example = %d: %s", status, raw)
	}
	ch = checkHostResponse{}
	if err := json.Unmarshal(raw, &ch); err != nil {
		t.Fatal(err)
	}
	if ch.Reason != "FilteredBlackList" {
		t.Fatalf("blocked.example must report FilteredBlackList, got %+v", ch)
	}

	// Disable and remove rewrite filter.
	disabled := false
	setReq := setFilterRequest{URL: rewriteFile, Kind: config.ListRewrite}
	setReq.Data.Name = "GitHub Hosts v2"
	setReq.Data.Enabled = &disabled
	if status, raw := env.json(http.MethodPost, "/control/filtering/set_url", setReq); status != http.StatusOK {
		t.Fatalf("set rewrite = %d: %s", status, raw)
	}
	if env.store.Engine().MatchRewrite("github.com").Matched {
		t.Fatalf("disabled rewrite list must not match")
	}
	if status, raw := env.json(http.MethodPost, "/control/filtering/remove_url", filterURLRequest{URL: rewriteFile, Kind: config.ListRewrite}); status != http.StatusOK {
		t.Fatalf("remove rewrite = %d: %s", status, raw)
	}
}

func TestQueryLogWhiteListReason(t *testing.T) {
	env := newTestEnv(t, nil)
	enabled := true
	if err := env.store.SetQueryLog(config.QueryLogUpdate{Enabled: &enabled}); err != nil {
		t.Fatal(err)
	}
	env.qlog.Configure(querylog.Settings{Enabled: true})
	env.addEntry(querylog.Entry{
		Time:     time.Now(),
		QName:    "allow.example",
		QType:    dns.TypeA,
		Verdict:  querylog.VerdictAllowed,
		Rule:     "@@||allow.example^",
		ListID:   "12",
		RCode:    dns.RcodeSuccess,
		Upstream: "load_balance 223.5.5.5:53",
	})
	var page queryLogResponse
	env.mustJSON(http.MethodGet, "/control/querylog?limit=5", nil, &page)
	if len(page.Data) != 1 {
		t.Fatalf("data = %d, want 1", len(page.Data))
	}
	got := page.Data[0]
	if got.Reason != "NotFilteredWhiteList" || got.FilterID != 12 || got.Rule != "@@||allow.example^" {
		t.Fatalf("whitelist entry = %+v", got)
	}
}

func TestFilteringRefreshAllKinds(t *testing.T) {
	env := newTestEnv(t, nil)
	subs := &fakeSubscriptions{}
	subs.setFile("/ads.txt", "||ads-v1.example^\n")
	subs.setFile("/allow.txt", "allow-v1.example\n")
	subs.setFile("/rewrite.txt", "140.82.114.4 rw-v1.example\n")
	remote := env.serveSubscriptions(subs)

	dir := t.TempDir()
	localRewrite := filepath.Join(dir, "local-rewrite.txt")
	if err := os.WriteFile(localRewrite, []byte("140.82.114.10 local-v1.example\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	if status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{
		Name: "Ads",
		URL:  remote.URL + "/ads.txt",
	}); status != http.StatusOK {
		t.Fatalf("add block = %d: %s", status, raw)
	}
	if status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{
		Name: "Allow",
		URL:  remote.URL + "/allow.txt",
		Kind: config.ListAllow,
	}); status != http.StatusOK {
		t.Fatalf("add allow = %d: %s", status, raw)
	}
	if status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{
		Name: "Remote Rewrite",
		URL:  remote.URL + "/rewrite.txt",
		Kind: config.ListRewrite,
	}); status != http.StatusOK {
		t.Fatalf("add remote rewrite = %d: %s", status, raw)
	}
	status, raw := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{
		Name: "Local Rewrite",
		URL:  localRewrite,
		Kind: config.ListRewrite,
	})
	if status != http.StatusOK {
		t.Fatalf("add local rewrite = %d: %s", status, raw)
	}
	var addedLocal map[string]any
	if err := json.Unmarshal(raw, &addedLocal); err != nil {
		t.Fatal(err)
	}
	if addedLocal["last_updated"] == "" {
		t.Fatalf("local rewrite add_url missing last_updated: %+v", addedLocal)
	}

	// Backdate LastUpdated on all lists so refresh timestamp changes are deterministic.
	oldTime := time.Now().UTC().Add(-2 * time.Hour).Truncate(time.Second)
	oldStamp := oldTime.Format(time.RFC3339)
	if err := env.store.Update(func(c *config.Config) error {
		for i := range c.Filters {
			c.Filters[i].LastUpdated = oldTime
		}
		for i := range c.WhitelistFilters {
			c.WhitelistFilters[i].LastUpdated = oldTime
		}
		for i := range c.RewriteFilters {
			c.RewriteFilters[i].LastUpdated = oldTime
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}

	subs.setFile("/ads.txt", "||ads-v2.example^\n")
	subs.setFile("/allow.txt", "allow-v2.example\n")
	subs.setFile("/rewrite.txt", "140.82.114.5 rw-v2.example\n")
	if err := os.WriteFile(localRewrite, []byte("140.82.114.11 local-v2.example\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	// Default no-kind request (whitelist=false) keeps existing block-only semantics.
	wlFalse := false
	var blockOnly refreshResponse
	env.mustJSON(http.MethodPost, "/control/filtering/refresh", refreshFilterRequest{Whitelist: &wlFalse}, &blockOnly)
	if blockOnly.Updated != 1 || len(blockOnly.Errors) != 0 {
		t.Fatalf("block-only refresh = %+v, want updated=1", blockOnly)
	}
	var afterBlock filteringStatusJSON
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &afterBlock)
	if afterBlock.Filters[0].LastUpdated == oldStamp {
		t.Fatalf("block LastUpdated did not advance: %+v", afterBlock.Filters[0])
	}
	if afterBlock.WhitelistFilters[0].LastUpdated != oldStamp {
		t.Fatalf("allow LastUpdated changed on block-only refresh: %+v", afterBlock.WhitelistFilters[0])
	}
	if afterBlock.RewriteFilters[0].LastUpdated != oldStamp || afterBlock.RewriteFilters[1].LastUpdated != oldStamp {
		t.Fatalf("rewrite LastUpdated changed on block-only refresh: %+v", afterBlock.RewriteFilters)
	}
	if env.store.Engine().MatchRewrite("rw-v2.example").Matched {
		t.Fatal("block-only refresh must not update remote rewrite rules")
	}

	// Reset block LastUpdated and bump block content again before testing kind=all.
	if err := env.store.Update(func(c *config.Config) error {
		c.Filters[0].LastUpdated = oldTime
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	subs.setFile("/ads.txt", "||ads-v3.example^\n")

	var mu sync.Mutex
	swaps := 0
	env.store.SetEngineSink(func(*rules.Engine) {
		mu.Lock()
		swaps++
		mu.Unlock()
	})

	var allReport refreshResponse
	env.mustJSON(http.MethodPost, "/control/filtering/refresh", refreshFilterRequest{Kind: config.ListAll}, &allReport)
	if allReport.Updated != 4 || len(allReport.Errors) != 0 {
		t.Fatalf("kind=all refresh = %+v, want updated=4", allReport)
	}
	mu.Lock()
	gotSwaps := swaps
	mu.Unlock()
	if gotSwaps != 1 {
		t.Fatalf("engine swaps on kind=all = %d, want 1", gotSwaps)
	}
	if got := env.store.Engine().Match("ads-v3.example", dns.TypeA).Verdict.String(); got != "block" {
		t.Fatalf("ads-v3 verdict = %q, want block", got)
	}
	if got := env.store.Engine().Match("allow-v2.example", dns.TypeA).Verdict.String(); got != "allow" {
		t.Fatalf("allow-v2 verdict = %q, want allow", got)
	}
	if !env.store.Engine().MatchRewrite("rw-v2.example").Matched {
		t.Fatal("remote rewrite not refreshed by kind=all")
	}
	if !env.store.Engine().MatchRewrite("local-v2.example").Matched {
		t.Fatal("local rewrite not refreshed by kind=all")
	}

	var afterAll filteringStatusJSON
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &afterAll)
	if afterAll.Filters[0].LastUpdated == oldStamp {
		t.Fatalf("block LastUpdated not updated by kind=all: %+v", afterAll.Filters[0])
	}
	if afterAll.WhitelistFilters[0].LastUpdated == oldStamp {
		t.Fatalf("allow LastUpdated not updated by kind=all: %+v", afterAll.WhitelistFilters[0])
	}
	if afterAll.RewriteFilters[0].LastUpdated == oldStamp || afterAll.RewriteFilters[1].LastUpdated == oldStamp {
		t.Fatalf("rewrite LastUpdated not updated by kind=all: %+v", afterAll.RewriteFilters)
	}

	// Partial failure: remote lists fail with 500 while local rewrite still succeeds.
	subs.setStatus(http.StatusInternalServerError)
	var partial refreshResponse
	env.mustJSON(http.MethodPost, "/control/filtering/refresh", refreshFilterRequest{Kind: config.ListAll}, &partial)
	if partial.Updated != 1 {
		t.Fatalf("partial updated = %d, want 1 (errors=%+v)", partial.Updated, partial.Errors)
	}
	if len(partial.Errors) != 3 {
		t.Fatalf("partial errors = %+v, want 3 remote failures", partial.Errors)
	}
	for _, failedURL := range []string{remote.URL + "/ads.txt", remote.URL + "/allow.txt", remote.URL + "/rewrite.txt"} {
		if _, ok := partial.Errors[failedURL]; !ok {
			t.Fatalf("partial errors missing %s: %+v", failedURL, partial.Errors)
		}
	}
	subs.setStatus(0)

	// Invalid kind returns 400; kind=all is rejected on non-refresh endpoints.
	if status, _ := env.json(http.MethodPost, "/control/filtering/refresh", refreshFilterRequest{Kind: "bogus"}); status != http.StatusBadRequest {
		t.Fatalf("invalid refresh kind = %d, want 400", status)
	}
	if status, _ := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Bad", URL: localRewrite, Kind: config.ListAll}); status != http.StatusBadRequest {
		t.Fatalf("add_url kind=all = %d, want 400", status)
	}
	if status, _ := env.json(http.MethodPost, "/control/filtering/set_url", setFilterRequest{URL: localRewrite, Kind: config.ListAll}); status != http.StatusBadRequest {
		t.Fatalf("set_url kind=all = %d, want 400", status)
	}
	if status, _ := env.json(http.MethodPost, "/control/filtering/remove_url", filterURLRequest{URL: localRewrite, Kind: config.ListAll}); status != http.StatusBadRequest {
		t.Fatalf("remove_url kind=all = %d, want 400", status)
	}
}

func TestQueryLogVerdictFilter(t *testing.T) {
	qlog := querylog.New(512)
	qlog.Configure(querylog.Settings{Enabled: true})
	env := newTestEnv(t, func(o *Options) { o.QueryLog = qlog })

	base := time.Now().Add(-10 * time.Minute)
	add := func(e querylog.Entry) {
		t.Helper()
		if !qlog.Add(e) {
			t.Fatalf("qlog.Add rejected %+v", e)
		}
	}

	// Seed 6 older blocked entries for UID 10123 and 1 for UID 10999.
	for i := 0; i < 6; i++ {
		add(querylog.Entry{
			Time:      base.Add(time.Duration(i) * time.Second),
			QName:     fmt.Sprintf("ad-%d.example", i),
			QType:     dns.TypeA,
			ClientUID: 10123,
			Verdict:   querylog.VerdictBlocked,
			Rule:      "||ad.example^",
			ListID:    "1",
		})
	}
	add(querylog.Entry{
		Time:      base.Add(10 * time.Second),
		QName:     "other-ad.example",
		QType:     dns.TypeA,
		ClientUID: 10999,
		Verdict:   querylog.VerdictBlocked,
		Rule:      "||other-ad.example^",
		ListID:    "1",
	})
	add(querylog.Entry{
		Time:      base.Add(20 * time.Second),
		QName:     "white.example",
		QType:     dns.TypeA,
		ClientUID: 10123,
		Verdict:   querylog.VerdictAllowed,
		Rule:      "@@||white.example^",
		ListID:    "2",
		Upstream:  "load_balance 223.5.5.5:53",
	})
	add(querylog.Entry{
		Time:      base.Add(30 * time.Second),
		QName:     "rewrite.example",
		QType:     dns.TypeA,
		ClientUID: 10123,
		Verdict:   querylog.VerdictAllowed,
		Rule:      "140.82.114.4 rewrite.example",
		ListID:    "3",
		Upstream:  "rewrite",
	})
	// Flood with 220 newer allowed entries for UID 10123 so an unfiltered limit=200 hides old blocks.
	for i := 0; i < 220; i++ {
		add(querylog.Entry{
			Time:      base.Add(time.Minute + time.Duration(i)*time.Second),
			QName:     fmt.Sprintf("ok-%d.example", i),
			QType:     dns.TypeA,
			ClientUID: 10123,
			Verdict:   querylog.VerdictAllowed,
			Upstream:  "load_balance 223.5.5.5:53",
		})
	}

	const totalEntries = 6 + 1 + 1 + 1 + 220

	for _, endpoint := range []string{"/control/querylog", "/api/v1/querylog"} {
		// Default (no verdict) and verdict=all return all entries.
		for _, suffix := range []string{"?limit=500", "?verdict=all&limit=500", "?verdict=%20ALL%20&limit=500"} {
			var page queryLogResponse
			env.mustJSON(http.MethodGet, endpoint+suffix, nil, &page)
			if len(page.Data) != totalEntries {
				t.Fatalf("GET %s%s len = %d, want %d", endpoint, suffix, len(page.Data), totalEntries)
			}
		}

		// verdict=blocked (case-insensitive + trimmed).
		var blocked queryLogResponse
		env.mustJSON(http.MethodGet, endpoint+"?verdict=%20BLOCKED%20&limit=50", nil, &blocked)
		if len(blocked.Data) != 7 {
			t.Fatalf("GET %s blocked len = %d, want 7", endpoint, len(blocked.Data))
		}
		for _, item := range blocked.Data {
			if item.Reason != "FilteredBlackList" {
				t.Fatalf("GET %s blocked returned unexpected reason %+v", endpoint, item)
			}
		}

		// verdict=allowed includes all non-blocked entries (plain + whitelisted + rewritten).
		var allowed queryLogResponse
		env.mustJSON(http.MethodGet, endpoint+"?verdict=allowed&limit=500", nil, &allowed)
		if len(allowed.Data) != 222 {
			t.Fatalf("GET %s allowed len = %d, want 222", endpoint, len(allowed.Data))
		}
		for _, item := range allowed.Data {
			if item.Reason == "FilteredBlackList" {
				t.Fatalf("GET %s allowed returned blocked entry %+v", endpoint, item)
			}
		}

		// verdict=whitelisted excludes rewritten entries even though both carry Rule.
		var white queryLogResponse
		env.mustJSON(http.MethodGet, endpoint+"?verdict=whitelisted&limit=50", nil, &white)
		if len(white.Data) != 1 || white.Data[0].Question.Name != "white.example" || white.Data[0].Reason != "NotFilteredWhiteList" {
			t.Fatalf("GET %s whitelisted = %+v", endpoint, white.Data)
		}

		// verdict=rewritten returns only DNS rewrites.
		var rw queryLogResponse
		env.mustJSON(http.MethodGet, endpoint+"?verdict=rewritten&limit=50", nil, &rw)
		if len(rw.Data) != 1 || rw.Data[0].Question.Name != "rewrite.example" || rw.Data[0].Reason != "Rewrite" {
			t.Fatalf("GET %s rewritten = %+v", endpoint, rw.Data)
		}

		// Core regression: uid + verdict=blocked + limit=5 recovers old blocked entries buried under 220 allowed entries.
		var buried queryLogResponse
		env.mustJSON(http.MethodGet, endpoint+"?uid=10123&verdict=blocked&limit=5", nil, &buried)
		if len(buried.Data) != 5 {
			t.Fatalf("GET %s uid+blocked len = %d, want 5", endpoint, len(buried.Data))
		}
		for i, want := range []string{"ad-5.example", "ad-4.example", "ad-3.example", "ad-2.example", "ad-1.example"} {
			if buried.Data[i].Question.Name != want || buried.Data[i].ClientUID != 10123 {
				t.Fatalf("GET %s uid+blocked[%d] = %+v, want %s (uid 10123)", endpoint, i, buried.Data[i], want)
			}
		}

		// Invalid verdict returns 400 Bad Request with JSON error.
		status, raw := env.json(http.MethodGet, endpoint+"?verdict=bogus", nil)
		if status != http.StatusBadRequest {
			t.Fatalf("GET %s?verdict=bogus = %d, want 400 (%s)", endpoint, status, raw)
		}
		assertErrorJSON(t, raw)
	}
}

func TestCheckHostAdGuardDNSRewriteAndBadFilter(t *testing.T) {
	env := newTestEnv(t, nil)

	var st statusResponse
	env.mustJSON(http.MethodGet, "/api/v1/status", nil, &st)
	capSet := make(map[string]bool, len(st.Capabilities))
	for _, c := range st.Capabilities {
		capSet[c] = true
	}
	if !capSet["badfilter"] || !capSet["dnsrewrite"] {
		t.Fatalf("capabilities missing badfilter/dnsrewrite: %v", st.Capabilities)
	}

	if err := env.store.SetUserRules([]string{
		"||overblock.example^",
		"||overblock.example^$badfilter",
		"||lan.example^$dnsrewrite=192.0.2.55",
		"||dead.example^$dnsrewrite=NXDOMAIN",
		"||empty.example^$dnsrewrite=NOERROR",
	}); err != nil {
		t.Fatal(err)
	}

	var bfGot checkHostResponse
	env.mustJSON(http.MethodGet, "/control/filtering/check_host?name=sub.overblock.example", nil, &bfGot)
	if bfGot.Reason != "NotFilteredNotFound" {
		t.Fatalf("$badfilter check_host = %+v, want NotFilteredNotFound", bfGot)
	}

	var rwGot checkHostResponse
	env.mustJSON(http.MethodGet, "/control/filtering/check_host?name=nas.lan.example", nil, &rwGot)
	if rwGot.Reason != "Rewrite" || len(rwGot.IPAddrs) != 1 || rwGot.IPAddrs[0] != "192.0.2.55" {
		t.Fatalf("$dnsrewrite IP check_host = %+v", rwGot)
	}

	var nxGot checkHostResponse
	env.mustJSON(http.MethodGet, "/control/filtering/check_host?name=a.dead.example&qtype=TXT", nil, &nxGot)
	if nxGot.Reason != "Rewrite" || len(nxGot.IPAddrs) != 1 || nxGot.IPAddrs[0] != "NXDOMAIN" {
		t.Fatalf("$dnsrewrite NXDOMAIN check_host = %+v", nxGot)
	}

	var ndGot checkHostResponse
	env.mustJSON(http.MethodGet, "/control/filtering/check_host?name=a.empty.example", nil, &ndGot)
	if ndGot.Reason != "Rewrite" || len(ndGot.IPAddrs) != 1 || ndGot.IPAddrs[0] != "NODATA" {
		t.Fatalf("$dnsrewrite NODATA check_host = %+v", ndGot)
	}
}
