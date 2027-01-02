package api

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
)

type appTestEnv struct {
	t        *testing.T
	server   *Server
	base     string
	appBase  string
	auth     string
	peerUID  atomic.Uint32
	peerFail atomic.Bool
	allow    atomic.Bool
	client   *http.Client
}

func newTestStore(t *testing.T) *config.Store {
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
	return store
}

func newAppTestEnv(t *testing.T, modify func(*Options)) *appTestEnv {
	t.Helper()
	dir := t.TempDir()
	authPath := filepath.Join(dir, "admin.auth")
	if err := os.WriteFile(authPath, []byte(testUser+":"+testPass+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	env := &appTestEnv{t: t, auth: testUser + ":" + testPass}
	env.allow.Store(true)
	env.peerUID.Store(10123)
	opts := Options{
		Listen:       "127.0.0.1:0",
		AppListen:    "127.0.0.1:0",
		AuthFile:     authPath,
		Store:        newTestStore(t),
		QueryLog:     querylog.New(64),
		Version:      "test",
		Reload:       func() (int, error) { return 3, nil },
		StatsReset:   func() error { return nil },
		NetworkReset: func() {},
		ClearCache:   func() {},
		SNIStart:     func(int) error { return nil },
		SNIStop:      func() error { return nil },
		SNIStatus:    func() (bool, int) { return false, DefaultSNIQueue },
		AppPeerLookup: func(local, remote *net.TCPAddr) (uint32, error) {
			if env.peerFail.Load() {
				return 0, errors.New("peer lookup failed")
			}
			return env.peerUID.Load(), nil
		},
		AppCallerVerifier: func(uid uint32) error {
			if !env.allow.Load() {
				return errors.New("rejected by test verifier")
			}
			return nil
		},
	}
	if modify != nil {
		modify(&opts)
	}
	server, err := New(opts)
	if err != nil {
		t.Fatalf("api.New: %v", err)
	}
	if err := server.Start(); err != nil {
		t.Fatalf("api.Start: %v", err)
	}
	env.server = server
	env.base = "http://" + server.Addr().String()
	if server.AppAddr() == nil {
		t.Fatal("app listener was not started")
	}
	env.appBase = "http://" + server.AppAddr().String()
	env.client = &http.Client{Transport: &http.Transport{DisableKeepAlives: true}}
	t.Cleanup(func() {
		env.client.CloseIdleConnections()
		http.DefaultClient.CloseIdleConnections()
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		if err := server.Shutdown(ctx); err != nil {
			t.Errorf("shutdown: %v", err)
		}
	})
	return env
}

func doJSONRequest(t *testing.T, client *http.Client, method, url string, body any, setup func(*http.Request)) (int, []byte, http.Header) {
	t.Helper()
	var reader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			t.Fatal(err)
		}
		reader = bytes.NewReader(raw)
	}
	req, err := http.NewRequest(method, url, reader)
	if err != nil {
		t.Fatal(err)
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if setup != nil {
		setup(req)
	}
	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("%s %s: %v", method, url, err)
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatal(err)
	}
	return resp.StatusCode, raw, resp.Header
}

func (e *appTestEnv) mainRequest(method, path string, body any, auth bool) (int, []byte) {
	e.t.Helper()
	status, raw, _ := doJSONRequest(e.t, e.client, method, e.base+path, body, func(req *http.Request) {
		if auth {
			req.SetBasicAuth(testUser, testPass)
		}
	})
	return status, raw
}

func (e *appTestEnv) appRequest(method, path string, body any, token string) (int, []byte) {
	e.t.Helper()
	status, raw, _ := doJSONRequest(e.t, e.client, method, e.appBase+path, body, func(req *http.Request) {
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
	})
	return status, raw
}

func assertErrorJSON(t *testing.T, raw []byte) {
	t.Helper()
	var payload map[string]any
	if err := json.Unmarshal(raw, &payload); err != nil {
		t.Fatalf("error body is not JSON: %v (%s)", err, raw)
	}
	msg, ok := payload["error"].(string)
	if !ok || msg == "" {
		t.Fatalf("missing error field: %s", raw)
	}
}

func (e *appTestEnv) issueSession(uid int64) appSessionResponse {
	e.t.Helper()
	status, raw := e.mainRequest(http.MethodPost, "/api/v1/app/session", map[string]any{"uid": uid}, true)
	if status != http.StatusOK {
		e.t.Fatalf("issue session = %d: %s", status, raw)
	}
	var resp appSessionResponse
	if err := json.Unmarshal(raw, &resp); err != nil {
		e.t.Fatalf("decode session: %v (%s)", err, raw)
	}
	return resp
}

func TestAppSessionAndListenerWhitelist(t *testing.T) {
	env := newAppTestEnv(t, nil)
	resp := env.issueSession(10123)
	if resp.Port <= 0 {
		t.Fatalf("session port = %d", resp.Port)
	}
	appTCP, ok := env.server.AppAddr().(*net.TCPAddr)
	if !ok || resp.Port != appTCP.Port {
		t.Fatalf("session port = %d, want actual listener port %v", resp.Port, env.server.AppAddr())
	}
	if len(resp.Token) != 64 {
		t.Fatalf("token length = %d, want 64 hex chars", len(resp.Token))
	}
	if _, ok := env.server.appSessions.sessions[sha256.Sum256([]byte(resp.Token))]; !ok {
		t.Fatal("session is not indexed by sha256(token)")
	}
	if _, ok := env.server.appSessions.lookup(resp.Token); !ok {
		t.Fatal("issued token not found")
	}

	// Missing or invalid bearer tokens are 401 JSON errors.
	for name, token := range map[string]string{
		"missing": "",
		"wrong":   strings.Repeat("0", 64),
		"junk":    "not-a-token",
	} {
		status, raw := env.appRequest(http.MethodGet, "/api/v1/health", nil, token)
		if status != http.StatusUnauthorized {
			t.Fatalf("%s token status = %d, want 401 (%s)", name, status, raw)
		}
		assertErrorJSON(t, raw)
	}
	// Basic auth is not accepted on the app listener.
	status, raw, _ := doJSONRequest(t, env.client, http.MethodGet, env.appBase+"/api/v1/health", nil, func(req *http.Request) {
		req.SetBasicAuth(testUser, testPass)
	})
	if status != http.StatusUnauthorized {
		t.Fatalf("basic auth on app listener = %d, want 401 (%s)", status, raw)
	}
	assertErrorJSON(t, raw)

	// All whitelisted routes work with a valid token and matching peer UID.
	routes := []struct {
		method string
		path   string
		body   any
	}{
		{http.MethodGet, "/api/v1/health", nil},
		{http.MethodGet, "/api/v1/status", nil},
		{http.MethodGet, "/api/v1/stats", nil},
		{http.MethodGet, "/api/v1/dns_info", nil},
		{http.MethodGet, "/api/v1/querylog_config", nil},
		{http.MethodPost, "/api/v1/querylog_config", map[string]any{"enabled": false}},
		{http.MethodPost, "/api/v1/querylog/clear", struct{}{}},
		{http.MethodGet, "/api/v1/filtering/status", nil},
		{http.MethodGet, "/api/v1/filtering/check_host?name=example.com", nil},
		{http.MethodPost, "/api/v1/filtering", map[string]any{"enabled": false}},
		{http.MethodPost, "/api/v1/cache/clear", struct{}{}},
		{http.MethodPost, "/api/v1/reload", struct{}{}},
		{http.MethodPost, "/api/v1/stats-reset", struct{}{}},
		{http.MethodPost, "/api/v1/network-reset", struct{}{}},
		{http.MethodGet, "/api/v1/sni-observe", nil},
		{http.MethodPost, "/api/v1/sni-observe", map[string]any{"enabled": false}},
		{http.MethodGet, "/api/v1/sni-block", nil},
		{http.MethodPost, "/api/v1/sni-block", map[string]any{"enabled": false}},
	}
	for _, route := range routes {
		status, raw := env.appRequest(route.method, route.path, route.body, resp.Token)
		if status != http.StatusOK {
			t.Errorf("%s %s = %d: %s", route.method, route.path, status, raw)
		}
	}

	// /control/* and session issuance are strict 404s on the app listener,
	// even with a valid token (and also without one).
	for _, path := range []string{"/control/status", "/control/dns_info", "/api/v1/app/session"} {
		for _, route := range []struct {
			method string
			token  string
		}{
			{http.MethodGet, resp.Token},
			{http.MethodPost, resp.Token},
			{http.MethodPost, ""},
		} {
			status, raw := env.appRequest(route.method, path, map[string]any{}, route.token)
			if status != http.StatusNotFound {
				t.Fatalf("%s %s token=%v = %d, want 404 (%s)", route.method, path, route.token != "", status, raw)
			}
			assertErrorJSON(t, raw)
		}
	}
	if status, raw := env.appRequest(http.MethodGet, "/api/v1/unknown", nil, resp.Token); status != http.StatusNotFound {
		t.Fatalf("unknown app route = %d: %s", status, raw)
	}
}

func TestAppListenerUIDAndSignatureChecks(t *testing.T) {
	env := newAppTestEnv(t, nil)
	resp := env.issueSession(10123)

	env.peerUID.Store(10200)
	status, raw := env.appRequest(http.MethodGet, "/api/v1/status", nil, resp.Token)
	if status != http.StatusForbidden {
		t.Fatalf("uid mismatch status = %d, want 403 (%s)", status, raw)
	}
	assertErrorJSON(t, raw)

	env.peerUID.Store(10123)
	env.allow.Store(false)
	status, raw = env.appRequest(http.MethodGet, "/api/v1/status", nil, resp.Token)
	if status != http.StatusForbidden {
		t.Fatalf("verifier reject status = %d, want 403 (%s)", status, raw)
	}
	assertErrorJSON(t, raw)

	env.allow.Store(true)
	env.peerFail.Store(true)
	status, raw = env.appRequest(http.MethodGet, "/api/v1/status", nil, resp.Token)
	if status != http.StatusForbidden {
		t.Fatalf("peer lookup failure status = %d, want 403 (%s)", status, raw)
	}
	assertErrorJSON(t, raw)

	env.peerFail.Store(false)
	status, raw = env.appRequest(http.MethodGet, "/api/v1/status", nil, resp.Token)
	if status != http.StatusOK {
		t.Fatalf("valid app request status = %d: %s", status, raw)
	}
}

func TestAppSessionValidationAndLimits(t *testing.T) {
	env := newAppTestEnv(t, nil)

	// Session issuance requires main control authentication.
	status, raw := env.mainRequest(http.MethodPost, "/api/v1/app/session", map[string]any{"uid": 10123}, false)
	if status != http.StatusUnauthorized {
		t.Fatalf("session without auth = %d: %s", status, raw)
	}

	for name, body := range map[string]any{
		"missing uid": map[string]any{},
		"negative":    map[string]any{"uid": -1},
		"overflow":    map[string]any{"uid": int64(1) << 40},
		"wrong type":  map[string]any{"uid": "10123"},
		"unknown key": map[string]any{"uid": 10123, "extra": true},
	} {
		status, raw := env.mainRequest(http.MethodPost, "/api/v1/app/session", body, true)
		if status != http.StatusBadRequest {
			t.Errorf("%s status = %d, want 400 (%s)", name, status, raw)
		}
		assertErrorJSON(t, raw)
	}

	env.allow.Store(false)
	status, raw = env.mainRequest(http.MethodPost, "/api/v1/app/session", map[string]any{"uid": 10123}, true)
	if status != http.StatusForbidden {
		t.Fatalf("unauthorized session uid = %d, want 403 (%s)", status, raw)
	}
	assertErrorJSON(t, raw)
	env.allow.Store(true)

	// Repeated launches for the same UID must evict older sessions for that UID
	// instead of hitting 429 after maxAppSessions launches.
	var lastTokens []string
	for i := 0; i < maxAppSessions+5; i++ {
		resp := env.issueSession(10504)
		lastTokens = append(lastTokens, resp.Token)
	}
	if _, ok := env.server.appSessions.lookup(lastTokens[0]); ok {
		t.Fatal("oldest session for repeated UID should have been evicted")
	}
	if _, ok := env.server.appSessions.lookup(lastTokens[len(lastTokens)-1]); !ok {
		t.Fatal("newest session for repeated UID must remain valid")
	}
	env.server.appSessions.clear()

	var tokens []string
	for i := 0; i < maxAppSessions; i++ {
		resp := env.issueSession(int64(10123 + i))
		tokens = append(tokens, resp.Token)
	}
	status, raw = env.mainRequest(http.MethodPost, "/api/v1/app/session", map[string]any{"uid": 19999}, true)
	if status != http.StatusTooManyRequests {
		t.Fatalf("session over limit = %d, want 429 (%s)", status, raw)
	}
	assertErrorJSON(t, raw)

	// Shutdown clears every active session.
	if _, ok := env.server.appSessions.lookup(tokens[0]); !ok {
		t.Fatal("session missing before shutdown")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	if err := env.server.Shutdown(ctx); err != nil {
		t.Fatalf("shutdown: %v", err)
	}
	if _, ok := env.server.appSessions.lookup(tokens[0]); ok {
		t.Fatal("session survived shutdown")
	}
	if env.server.AppAddr() != nil {
		t.Fatal("app listener still reported after shutdown")
	}
}

func TestAppSessionDisabledWithoutAppListen(t *testing.T) {
	dir := t.TempDir()
	authPath := filepath.Join(dir, "admin.auth")
	if err := os.WriteFile(authPath, []byte(testUser+":"+testPass+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	server, err := New(Options{
		Listen:   "127.0.0.1:0",
		AuthFile: authPath,
		Store:    newTestStore(t),
		QueryLog: querylog.New(8),
		Version:  "test",
	})
	if err != nil {
		t.Fatalf("api.New: %v", err)
	}
	if server.AppAddr() != nil {
		t.Fatal("app address reported while AppListen is empty")
	}
	if err := server.Start(); err != nil {
		t.Fatalf("api.Start: %v", err)
	}
	t.Cleanup(func() {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		_ = server.Shutdown(ctx)
	})
	status, raw, _ := doJSONRequest(t, http.DefaultClient, http.MethodPost,
		"http://"+server.Addr().String()+"/api/v1/app/session",
		map[string]any{"uid": 10123},
		func(req *http.Request) { req.SetBasicAuth(testUser, testPass) })
	if status != http.StatusNotFound {
		t.Fatalf("session without AppListen = %d, want 404 (%s)", status, raw)
	}
	assertErrorJSON(t, raw)
	if server.AppAddr() != nil {
		t.Fatal("app listener started without AppListen")
	}
}

func TestAppListenRejectsNonLoopback(t *testing.T) {
	dir := t.TempDir()
	authPath := filepath.Join(dir, "admin.auth")
	if err := os.WriteFile(authPath, []byte(testUser+":"+testPass+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	for _, addr := range []string{"0.0.0.0:3001", ":3001", "192.0.2.1:3001"} {
		if _, err := New(Options{
			Listen:    "127.0.0.1:3000",
			AppListen: addr,
			AuthFile:  authPath,
			Store:     newTestStore(t),
			QueryLog:  querylog.New(8),
		}); err == nil {
			t.Fatalf("non-loopback AppListen %q accepted", addr)
		}
	}
}

func TestAppListenBindFailureIsNonFatal(t *testing.T) {
	occupied, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer occupied.Close()
	dir := t.TempDir()
	authPath := filepath.Join(dir, "admin.auth")
	if err := os.WriteFile(authPath, []byte(testUser+":"+testPass+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	server, err := New(Options{
		Listen:            "127.0.0.1:0",
		AppListen:         occupied.Addr().String(),
		AuthFile:          authPath,
		Store:             newTestStore(t),
		QueryLog:          querylog.New(8),
		Version:           "test",
		AppPeerLookup:     func(*net.TCPAddr, *net.TCPAddr) (uint32, error) { return 10123, nil },
		AppCallerVerifier: func(uint32) error { return nil },
	})
	if err != nil {
		t.Fatalf("api.New: %v", err)
	}
	if err := server.Start(); err != nil {
		t.Fatalf("Start must not fail when app listener bind fails: %v", err)
	}
	t.Cleanup(func() {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		_ = server.Shutdown(ctx)
	})
	if server.AppAddr() != nil {
		t.Fatalf("app address = %v after bind failure", server.AppAddr())
	}
	// Main control API still serves.
	resp, err := http.Get("http://" + server.Addr().String() + "/api/v1/health")
	if err != nil {
		t.Fatalf("main control after app bind failure: %v", err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("main health = %d", resp.StatusCode)
	}
	// Session issuance reports the app listener as unavailable.
	status, raw, _ := doJSONRequest(t, http.DefaultClient, http.MethodPost,
		"http://"+server.Addr().String()+"/api/v1/app/session",
		map[string]any{"uid": 10123},
		func(req *http.Request) { req.SetBasicAuth(testUser, testPass) })
	if status != http.StatusServiceUnavailable {
		t.Fatalf("session after bind failure = %d, want 503 (%s)", status, raw)
	}
	assertErrorJSON(t, raw)
}

func TestAppControlQueryLogUIDFilter(t *testing.T) {
	env := newAppTestEnv(t, nil)
	env.server.opts.QueryLog.Configure(querylog.Settings{Enabled: true})
	env.server.opts.QueryLog.Add(querylog.Entry{QName: "a.example", ClientUID: 10123, Verdict: querylog.VerdictBlocked})
	env.server.opts.QueryLog.Add(querylog.Entry{QName: "b.example", ClientUID: 10999, Verdict: querylog.VerdictAllowed})

	session := env.issueSession(10123)
	status, raw, _ := doJSONRequest(t, env.client, http.MethodGet,
		env.appBase+"/api/v1/querylog?uid=10123", nil,
		func(req *http.Request) { req.Header.Set("Authorization", "Bearer "+session.Token) })
	if status != http.StatusOK {
		t.Fatalf("GET /api/v1/querylog?uid=10123 = %d (%s)", status, raw)
	}
	var resp queryLogResponse
	if err := json.Unmarshal(raw, &resp); err != nil {
		t.Fatalf("decode querylog: %v", err)
	}
	if len(resp.Data) != 1 || resp.Data[0].Question.Name != "a.example" || resp.Data[0].ClientUID != 10123 {
		t.Fatalf("filtered querylog = %+v, want only a.example for uid 10123", resp.Data)
	}

	// Malformed or non-positive uid must return 400 rather than leaking all entries.
	for _, bad := range []string{"0", "-5", "abc"} {
		status, raw, _ = doJSONRequest(t, env.client, http.MethodGet,
			env.appBase+"/api/v1/querylog?uid="+bad, nil,
			func(req *http.Request) { req.Header.Set("Authorization", "Bearer "+session.Token) })
		if status != http.StatusBadRequest {
			t.Fatalf("GET /api/v1/querylog?uid=%s = %d, want 400 (%s)", bad, status, raw)
		}
		assertErrorJSON(t, raw)
	}
}

func TestAppControlQueryLogVerdictFilter(t *testing.T) {
	qlog := querylog.New(512)
	qlog.Configure(querylog.Settings{Enabled: true})
	env := newAppTestEnv(t, func(o *Options) { o.QueryLog = qlog })

	base := time.Now().Add(-5 * time.Minute)
	for i := 0; i < 6; i++ {
		qlog.Add(querylog.Entry{
			Time:      base.Add(time.Duration(i) * time.Second),
			QName:     fmt.Sprintf("ad-%d.app.example", i),
			ClientUID: 10123,
			Verdict:   querylog.VerdictBlocked,
			Rule:      "||app.example^",
		})
	}
	qlog.Add(querylog.Entry{
		Time:      base.Add(20 * time.Second),
		QName:     "white.app.example",
		ClientUID: 10123,
		Verdict:   querylog.VerdictAllowed,
		Rule:      "@@||white.app.example^",
		Upstream:  "load_balance 223.5.5.5:53",
	})
	qlog.Add(querylog.Entry{
		Time:      base.Add(30 * time.Second),
		QName:     "rewrite.app.example",
		ClientUID: 10123,
		Verdict:   querylog.VerdictAllowed,
		Rule:      "140.82.114.4 rewrite.app.example",
		Upstream:  "rewrite",
	})
	for i := 0; i < 210; i++ {
		qlog.Add(querylog.Entry{
			Time:      base.Add(time.Minute + time.Duration(i)*time.Second),
			QName:     fmt.Sprintf("ok-%d.app.example", i),
			ClientUID: 10123,
			Verdict:   querylog.VerdictAllowed,
			Upstream:  "load_balance 223.5.5.5:53",
		})
	}

	session := env.issueSession(10123)
	get := func(query string) (int, []byte) {
		t.Helper()
		status, raw, _ := doJSONRequest(t, env.client, http.MethodGet,
			env.appBase+"/api/v1/querylog?"+query, nil,
			func(req *http.Request) { req.Header.Set("Authorization", "Bearer "+session.Token) })
		return status, raw
	}

	status, raw := get("uid=10123&verdict=blocked&limit=5")
	if status != http.StatusOK {
		t.Fatalf("app querylog uid+blocked = %d (%s)", status, raw)
	}
	var blocked queryLogResponse
	if err := json.Unmarshal(raw, &blocked); err != nil {
		t.Fatalf("decode blocked: %v", err)
	}
	if len(blocked.Data) != 5 || blocked.Data[0].Question.Name != "ad-5.app.example" || blocked.Data[4].Question.Name != "ad-1.app.example" {
		t.Fatalf("app querylog uid+blocked = %+v", blocked.Data)
	}

	for _, tc := range []struct {
		verdict string
		want    string
	}{
		{"whitelisted", "white.app.example"},
		{"rewritten", "rewrite.app.example"},
	} {
		status, raw = get("verdict=" + tc.verdict)
		if status != http.StatusOK {
			t.Fatalf("app querylog verdict=%s = %d (%s)", tc.verdict, status, raw)
		}
		var page queryLogResponse
		if err := json.Unmarshal(raw, &page); err != nil {
			t.Fatalf("decode %s: %v", tc.verdict, err)
		}
		if len(page.Data) != 1 || page.Data[0].Question.Name != tc.want {
			t.Fatalf("app querylog verdict=%s = %+v, want [%s]", tc.verdict, page.Data, tc.want)
		}
	}

	status, raw = get("verdict=bogus")
	if status != http.StatusBadRequest {
		t.Fatalf("app querylog verdict=bogus = %d, want 400 (%s)", status, raw)
	}
	assertErrorJSON(t, raw)
}

func TestAppListenerFilteringCheckHostAndQueryLogConfig(t *testing.T) {
	env := newAppTestEnv(t, nil)
	if err := env.server.opts.Store.SetUserRules([]string{"||ads.example.com^"}); err != nil {
		t.Fatalf("SetUserRules: %v", err)
	}
	env.server.opts.QueryLog.Configure(querylog.Settings{Enabled: true})
	env.server.opts.QueryLog.Add(querylog.Entry{
		Time:      time.Now(),
		QName:     "seen.example.com",
		QType:     1,
		ClientUID: 10123,
		Verdict:   querylog.VerdictAllowed,
	})
	if env.server.opts.QueryLog.Len() != 1 {
		t.Fatalf("querylog len before clear = %d, want 1", env.server.opts.QueryLog.Len())
	}
	resp := env.issueSession(10123)

	// GET /api/v1/filtering/status returns enabled + user_rules.
	status, raw := env.appRequest(http.MethodGet, "/api/v1/filtering/status", nil, resp.Token)
	if status != http.StatusOK {
		t.Fatalf("filtering/status = %d (%s)", status, raw)
	}
	var fs map[string]any
	if err := json.Unmarshal(raw, &fs); err != nil {
		t.Fatalf("decode filtering/status: %v", err)
	}
	if enabled, ok := fs["enabled"].(bool); !ok || !enabled {
		t.Fatalf("filtering/status enabled = %v", fs["enabled"])
	}

	// GET /api/v1/filtering/check_host returns FilteredBlackList / NotFilteredNotFound / 400.
	status, raw = env.appRequest(http.MethodGet, "/api/v1/filtering/check_host?name=ads.example.com", nil, resp.Token)
	if status != http.StatusOK {
		t.Fatalf("check_host blocked = %d (%s)", status, raw)
	}
	var blocked checkHostResponse
	if err := json.Unmarshal(raw, &blocked); err != nil {
		t.Fatalf("decode check_host: %v", err)
	}
	if blocked.Reason != "FilteredBlackList" {
		t.Fatalf("check_host blocked reason = %q, want FilteredBlackList", blocked.Reason)
	}

	status, raw = env.appRequest(http.MethodGet, "/api/v1/filtering/check_host?name=ok.example.com", nil, resp.Token)
	if status != http.StatusOK {
		t.Fatalf("check_host allowed = %d (%s)", status, raw)
	}
	var allowed checkHostResponse
	if err := json.Unmarshal(raw, &allowed); err != nil {
		t.Fatalf("decode check_host allowed: %v", err)
	}
	if allowed.Reason != "NotFilteredNotFound" {
		t.Fatalf("check_host allowed reason = %q, want NotFilteredNotFound", allowed.Reason)
	}

	status, raw = env.appRequest(http.MethodGet, "/api/v1/filtering/check_host", nil, resp.Token)
	if status != http.StatusBadRequest {
		t.Fatalf("check_host missing name = %d, want 400 (%s)", status, raw)
	}
	assertErrorJSON(t, raw)

	// GET/POST /api/v1/querylog_config toggles enabled state over loopback.
	status, raw = env.appRequest(http.MethodPost, "/api/v1/querylog_config", map[string]any{"enabled": true}, resp.Token)
	if status != http.StatusOK {
		t.Fatalf("POST querylog_config = %d (%s)", status, raw)
	}
	status, raw = env.appRequest(http.MethodGet, "/api/v1/querylog_config", nil, resp.Token)
	if status != http.StatusOK {
		t.Fatalf("GET querylog_config = %d (%s)", status, raw)
	}
	var qlCfg map[string]any
	if err := json.Unmarshal(raw, &qlCfg); err != nil {
		t.Fatalf("decode querylog_config: %v", err)
	}
	if enabled, ok := qlCfg["enabled"].(bool); !ok || !enabled {
		t.Fatalf("querylog_config enabled = %v, want true", qlCfg["enabled"])
	}

	// POST /api/v1/querylog/clear empties the in-memory log.
	status, raw = env.appRequest(http.MethodPost, "/api/v1/querylog/clear", struct{}{}, resp.Token)
	if status != http.StatusOK {
		t.Fatalf("POST querylog/clear = %d (%s)", status, raw)
	}
	if got := env.server.opts.QueryLog.Len(); got != 0 {
		t.Fatalf("querylog still has %d entries after clear", got)
	}

	// Unauthenticated and wrong-UID callers remain blocked on the new routes.
	for _, tc := range []struct {
		method string
		path   string
		body   any
	}{
		{http.MethodGet, "/api/v1/filtering/status", nil},
		{http.MethodGet, "/api/v1/filtering/check_host?name=ads.example.com", nil},
		{http.MethodGet, "/api/v1/querylog_config", nil},
		{http.MethodPost, "/api/v1/querylog_config", map[string]any{"enabled": false}},
		{http.MethodPost, "/api/v1/querylog/clear", struct{}{}},
	} {
		if st, _ := env.appRequest(tc.method, tc.path, tc.body, ""); st != http.StatusUnauthorized {
			t.Fatalf("no token %s %s = %d, want 401", tc.method, tc.path, st)
		}
		env.peerUID.Store(10999)
		if st, _ := env.appRequest(tc.method, tc.path, tc.body, resp.Token); st != http.StatusForbidden {
			t.Fatalf("wrong uid %s %s = %d, want 403", tc.method, tc.path, st)
		}
		env.peerUID.Store(10123)
	}
}

func TestAppListenerDNSInfoAndTestUpstream(t *testing.T) {
	env := newAppTestEnv(t, func(opts *Options) {
		opts.TestDNS = func(_ context.Context, servers []string) map[string]string {
			out := make(map[string]string, len(servers))
			for _, s := range servers {
				out[s] = "OK"
			}
			return out
		}
	})
	resp := env.issueSession(10123)

	status, raw := env.appRequest(http.MethodGet, "/api/v1/dns_info", nil, resp.Token)
	if status != http.StatusOK {
		t.Fatalf("GET /api/v1/dns_info = %d (%s)", status, raw)
	}
	var info dnsInfoJSON
	if err := json.Unmarshal(raw, &info); err != nil {
		t.Fatalf("decode dns_info: %v", err)
	}
	if len(info.Upstream) == 0 || info.Mode == "" {
		t.Fatalf("unexpected dns_info payload: %+v", info)
	}

	status, raw = env.appRequest(http.MethodPost, "/api/v1/test_upstream_dns", testUpstreamRequest{
		Upstream:  []string{"223.5.5.5"},
		Bootstrap: &[]string{"119.29.29.29"},
	}, resp.Token)
	if status != http.StatusOK {
		t.Fatalf("POST /api/v1/test_upstream_dns = %d (%s)", status, raw)
	}
	var results map[string]string
	if err := json.Unmarshal(raw, &results); err != nil {
		t.Fatalf("decode test_upstream_dns: %v", err)
	}
	if results["223.5.5.5"] != "OK" || results["223.5.5.5:53"] != "OK" {
		t.Fatalf("unexpected test results: %+v", results)
	}

	if st, _ := env.appRequest(http.MethodPost, "/api/v1/test_upstream_dns", testUpstreamRequest{}, resp.Token); st != http.StatusBadRequest {
		t.Fatalf("empty upstream test = %d, want 400", st)
	}
	if st, _ := env.appRequest(http.MethodGet, "/api/v1/dns_info", nil, ""); st != http.StatusUnauthorized {
		t.Fatalf("unauthenticated dns_info = %d, want 401", st)
	}
	env.peerUID.Store(10999)
	if st, _ := env.appRequest(http.MethodPost, "/api/v1/test_upstream_dns", testUpstreamRequest{Upstream: []string{"223.5.5.5"}}, resp.Token); st != http.StatusForbidden {
		t.Fatalf("wrong uid test_upstream_dns = %d, want 403", st)
	}
}
