//go:build linux

package api

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
)

func testServerOptions(t *testing.T, socket string) Options {
	t.Helper()
	dir := t.TempDir()
	cfgPath := filepath.Join(dir, "abp-dns.json")
	cfg := config.Default()
	cfg.CacheDir = filepath.Join(dir, "cache")
	if err := config.Save(cfgPath, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := config.Open(cfgPath, nil)
	if err != nil {
		t.Fatal(err)
	}
	authPath := filepath.Join(dir, "admin.auth")
	if err := os.WriteFile(authPath, []byte(testUser+":"+testPass+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	return Options{
		Listen:     "127.0.0.1:0",
		UnixSocket: socket,
		AuthFile:   authPath,
		Store:      store,
		QueryLog:   querylog.New(64),
		Version:    "test",
	}
}

func startUnixServer(t *testing.T, socket string) *Server {
	t.Helper()
	server, err := New(testServerOptions(t, socket))
	if err != nil {
		t.Fatalf("api.New: %v", err)
	}
	if err := server.Start(); err != nil {
		t.Fatalf("api.Start: %v", err)
	}
	t.Cleanup(func() {
		http.DefaultClient.CloseIdleConnections()
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		if err := server.Shutdown(ctx); err != nil {
			t.Errorf("shutdown: %v", err)
		}
	})
	return server
}

func newUnixEnv(t *testing.T) (*Server, string) {
	t.Helper()
	socket := filepath.Join(t.TempDir(), "run", "abp-dns.sock")
	return startUnixServer(t, socket), socket
}

func unixClient(socket string) *http.Client {
	return &http.Client{Transport: &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			var dialer net.Dialer
			return dialer.DialContext(ctx, "unix", socket)
		},
	}}
}

func unixDo(t *testing.T, client *http.Client, method, path string, body any) (int, []byte) {
	t.Helper()
	var reader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			t.Fatal(err)
		}
		reader = bytes.NewReader(raw)
	}
	req, err := http.NewRequest(method, "http://abp-dns"+path, reader)
	if err != nil {
		t.Fatal(err)
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	// No Authorization header on purpose: SO_PEERCRED is the authentication.
	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("%s %s: %v", method, path, err)
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatal(err)
	}
	return resp.StatusCode, raw
}

func TestUnixSocketPeerCredentialsAndNativeAPI(t *testing.T) {
	server, socket := newUnixEnv(t)
	client := unixClient(socket)

	info, err := os.Lstat(socket)
	if err != nil {
		t.Fatalf("lstat socket: %v", err)
	}
	if info.Mode()&os.ModeSocket == 0 {
		t.Fatalf("control path is not a socket: %v", info.Mode())
	}
	if perm := info.Mode().Perm(); perm != 0o600 {
		t.Fatalf("socket perm = %o, want 600", perm)
	}
	dirInfo, err := os.Stat(filepath.Dir(socket))
	if err != nil {
		t.Fatalf("stat socket dir: %v", err)
	}
	if perm := dirInfo.Mode().Perm(); perm != 0o700 {
		t.Fatalf("socket dir perm = %o, want 700", perm)
	}

	status, raw := unixDo(t, client, http.MethodGet, "/api/v1/status", nil)
	if status != http.StatusOK {
		t.Fatalf("unix status = %d: %s", status, raw)
	}
	var native nativeStatusResponse
	if err := json.Unmarshal(raw, &native); err != nil {
		t.Fatalf("decode status: %v (%s)", err, raw)
	}
	if native.Engine != EngineName || native.Version != "test" {
		t.Fatalf("native status = %+v", native)
	}
	if native.RSSBytes == 0 {
		t.Fatalf("rss_bytes = 0, status = %s", raw)
	}

	status, raw = unixDo(t, client, http.MethodGet, "/api/v1/stats", nil)
	if status != http.StatusOK {
		t.Fatalf("unix stats = %d: %s", status, raw)
	}
	var stats map[string]json.RawMessage
	if err := json.Unmarshal(raw, &stats); err != nil {
		t.Fatalf("decode stats: %v (%s)", err, raw)
	}
	for _, key := range []string{
		"num_dns_queries", "num_blocked_filtering", "avg_processing_time",
		"top_queried_domains", "top_blocked_domains",
	} {
		if _, ok := stats[key]; !ok {
			t.Fatalf("stats missing %q: %s", key, raw)
		}
	}

	status, raw = unixDo(t, client, http.MethodPost, "/api/v1/filtering", map[string]bool{"enabled": false})
	if status != http.StatusOK {
		t.Fatalf("unix filtering off = %d: %s", status, raw)
	}
	var filtering filteringStatusJSON
	if err := json.Unmarshal(raw, &filtering); err != nil {
		t.Fatalf("decode filtering: %v (%s)", err, raw)
	}
	if filtering.Enabled {
		t.Fatalf("filtering still enabled after off: %s", raw)
	}
	if server.opts.Store.Snapshot().FilteringEnabled {
		t.Fatal("store still reports filtering enabled")
	}

	status, raw = unixDo(t, client, http.MethodPost, "/api/v1/filtering", map[string]bool{"enabled": true})
	if status != http.StatusOK {
		t.Fatalf("unix filtering on = %d: %s", status, raw)
	}
	if err := json.Unmarshal(raw, &filtering); err != nil {
		t.Fatalf("decode filtering: %v (%s)", err, raw)
	}
	if !filtering.Enabled {
		t.Fatalf("filtering not re-enabled: %s", raw)
	}

	status, raw = unixDo(t, client, http.MethodPost, "/api/v1/cache/clear", struct{}{})
	if status != http.StatusOK || string(bytes.TrimSpace(raw)) != `{"ok":true}` {
		t.Fatalf("unix cache clear = %d: %s", status, raw)
	}
}

func TestUnixSocketReplacesStaleSocket(t *testing.T) {
	socket := filepath.Join(t.TempDir(), "run", "abp-dns.sock")
	if err := os.MkdirAll(filepath.Dir(socket), 0o700); err != nil {
		t.Fatal(err)
	}
	ln, err := net.Listen("unix", socket)
	if err != nil {
		t.Fatalf("seed stale socket: %v", err)
	}
	unixLn := ln.(*net.UnixListener)
	// Keep the filesystem entry after Close so it mimics a crashed process.
	unixLn.SetUnlinkOnClose(false)
	if err := unixLn.Close(); err != nil {
		t.Fatalf("close seed listener: %v", err)
	}
	info, err := os.Lstat(socket)
	if err != nil || info.Mode()&os.ModeSocket == 0 {
		t.Fatalf("stale socket missing after seed close: %v (%v)", err, info)
	}

	startUnixServer(t, socket)
	client := unixClient(socket)
	if status, raw := unixDo(t, client, http.MethodGet, "/api/v1/health", nil); status != http.StatusOK {
		t.Fatalf("unix health after stale cleanup = %d: %s", status, raw)
	}
}

func TestUnixSocketRejectsSymlink(t *testing.T) {
	dir := t.TempDir()
	socket := filepath.Join(dir, "run", "abp-dns.sock")
	if err := os.MkdirAll(filepath.Dir(socket), 0o700); err != nil {
		t.Fatal(err)
	}
	target := filepath.Join(dir, "target")
	if err := os.WriteFile(target, []byte("keep"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(target, socket); err != nil {
		t.Fatal(err)
	}

	server, err := New(testServerOptions(t, socket))
	if err != nil {
		t.Fatalf("api.New: %v", err)
	}
	if err := server.Start(); err == nil {
		t.Fatal("symlink socket path accepted")
	}
	raw, err := os.ReadFile(target)
	if err != nil || string(raw) != "keep" {
		t.Fatalf("symlink target changed: %q (%v)", raw, err)
	}
	if _, err := os.Lstat(socket); err != nil {
		t.Fatalf("symlink removed despite rejection: %v", err)
	}
	// Start is all or nothing, so a failed start must not need cleanup.
	if err := server.Shutdown(context.Background()); err != nil {
		t.Fatalf("shutdown after failed start: %v", err)
	}
}

func TestUnixSocketKeepsTCPBasicAuth(t *testing.T) {
	server, _ := newUnixEnv(t)
	base := "http://" + server.Addr().String()

	resp, err := http.Get(base + "/api/v1/status")
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("TCP status without auth = %d, want 401", resp.StatusCode)
	}

	req, err := http.NewRequest(http.MethodGet, base+"/api/v1/status", nil)
	if err != nil {
		t.Fatal(err)
	}
	req.SetBasicAuth(testUser, testPass)
	resp, err = http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("TCP status with auth = %d, want 200", resp.StatusCode)
	}
}

func TestUnixSocketRemovedOnShutdown(t *testing.T) {
	server, socket := newUnixEnv(t)
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	if err := server.Shutdown(ctx); err != nil {
		t.Fatalf("shutdown: %v", err)
	}
	if _, err := os.Lstat(socket); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("socket file left behind: %v", err)
	}
}
