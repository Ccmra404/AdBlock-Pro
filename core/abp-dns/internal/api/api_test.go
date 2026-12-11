package api

import (
	"bytes"
	"encoding/json"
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
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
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
	if status.Engine != EngineName || status.Version != "test" || !status.Running {
		t.Fatalf("status = %+v", status)
	}
	if len(status.DNSAddresses) != 1 || status.DNSPort == 0 {
		t.Fatalf("dns addresses = %+v", status.DNSAddresses)
	}
	if !status.FilteringEnabled || !status.ProtectionEnabled {
		t.Fatalf("filtering flags = %+v", status)
	}

	var native nativeStatusResponse
	env.mustJSON(http.MethodGet, "/api/v1/status", nil, &native)
	if native.Engine != EngineName || native.CacheEntries != 7 {
		t.Fatalf("native = %+v", native)
	}
	if native.DNS.ListenUDP == "" || native.DNS.Upstream == nil {
		t.Fatalf("native dns = %+v", native.DNS)
	}
	if native.DNS.Bootstrap == nil || native.DNS.Fallback == nil {
		t.Fatalf("native dns arrays must not be null: %+v", native.DNS)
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
	dead := "127.0.0.1:1"
	status, raw := env.json(http.MethodPost, "/control/test_upstream_dns", testUpstreamRequest{
		Upstream: []string{good, dead},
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
	if results[dead] == "OK" || results[dead] == "" {
		t.Fatalf("dead result = %q", results[dead])
	}
	if status, _ := env.json(http.MethodPost, "/control/test_upstream_dns", testUpstreamRequest{}); status != http.StatusBadRequest {
		t.Fatalf("empty upstream test status = %d", status)
	}
}

func TestFilteringLifecycle(t *testing.T) {
	env := newTestEnv(t, nil)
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

	status, raw = env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Ads", URL: "https://example.test/ads.txt"})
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
	if status, _ := env.json(http.MethodPost, "/control/filtering/add_url", addFilterRequest{Name: "Dup", URL: "https://example.test/ads.txt"}); status != http.StatusConflict {
		t.Fatalf("duplicate add = %d, want 409", status)
	}
	for name, req := range map[string]addFilterRequest{
		"empty name": {Name: "", URL: "https://example.test/other.txt"},
		"bad scheme": {Name: "Ftp", URL: "ftp://example.test/list.txt"},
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
		URL: "https://example.test/ads.txt",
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

	// Simulate a downloaded subscription and refresh it.
	cacheFile := filepath.Join(env.store.Snapshot().CacheDir, fmt.Sprintf("filter-%d.txt", filtering.Filters[0].ID))
	if err := os.MkdirAll(filepath.Dir(cacheFile), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(cacheFile, []byte("||remoteads.example^\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	enabled = true
	if status, raw := env.json(http.MethodPost, "/control/filtering/set_url", setFilterRequest{
		URL: "https://example.test/ads.txt",
		Data: struct {
			Name    string `json:"name"`
			URL     string `json:"url"`
			Enabled *bool  `json:"enabled"`
		}{Enabled: &enabled},
	}); status != http.StatusOK {
		t.Fatalf("re-enable = %d: %s", status, raw)
	}
	var refreshed map[string]int
	env.mustJSON(http.MethodPost, "/control/filtering/refresh", refreshFilterRequest{}, &refreshed)
	if refreshed["updated"] < 1 {
		t.Fatalf("updated = %d", refreshed["updated"])
	}
	env.mustJSON(http.MethodGet, "/control/filtering/status", nil, &filtering)
	if filtering.Filters[0].RulesCount != 1 || filtering.Filters[0].LastUpdated == "" {
		t.Fatalf("refresh did not update metadata: %+v", filtering.Filters[0])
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
	env.addEntry(querylog.Entry{Time: base.Add(30 * time.Second), QName: "ads.example", QType: dns.TypeA, ClientIP: "10.0.0.6", Proto: "tcp", Verdict: querylog.VerdictBlocked, Rule: "||ads.example^", ListID: "42", CNAME: "cdn.example", RCode: dns.RcodeSuccess, DurationMS: 2})

	var page queryLogResponse
	env.mustJSON(http.MethodGet, "/control/querylog?limit=10", nil, &page)
	if len(page.Data) != 2 {
		t.Fatalf("data = %d", len(page.Data))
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
	if len(second.Data) != 1 || second.Data[0].Question.Name != "ok.example" {
		t.Fatalf("second page = %+v", second.Data)
	}
	var empty queryLogResponse
	env.mustJSON(http.MethodGet, "/control/querylog?older_than="+second.Oldest, nil, &empty)
	if len(empty.Data) != 0 {
		t.Fatalf("third page = %+v", empty.Data)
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

	var stats statsResponse
	env.mustJSON(http.MethodGet, "/control/stats", nil, &stats)
	if stats.NumDNSQueries != 2 || stats.NumBlockedFiltering != 1 {
		t.Fatalf("stats = %+v", stats)
	}
	if stats.AvgProcessingTime <= 0 {
		t.Fatalf("avg_processing_time = %f", stats.AvgProcessingTime)
	}
	if len(stats.DNSQueries) != 24 {
		t.Fatalf("dns_queries len = %d", len(stats.DNSQueries))
	}
	if status, raw := env.json(http.MethodPost, "/control/cache_clear", nil); status != http.StatusOK {
		t.Fatalf("cache_clear = %d: %s", status, raw)
	}
	if cleared != 1 {
		t.Fatalf("cleared = %d", cleared)
	}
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
