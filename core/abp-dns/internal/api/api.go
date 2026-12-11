// Package api implements the local control plane of the abp-dns core.
//
// It exposes an AdGuard Home compatible read/write subset under /control/*
// (used by the existing shell scripts and bootstrap helper) and a small native
// API under /api/v1/* intended for the future standalone application.
//
// The listener is restricted to a loopback address and, unless the server is
// explicitly started without credentials, every control request must pass
// HTTP Basic authentication.
package api

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"strings"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
)

const (
	// DefaultListen is the default control API address.
	DefaultListen = "127.0.0.1:3000"
	// DefaultAuthFile is the default credentials file.
	DefaultAuthFile = "/data/adb/adblockpro/admin.auth"
	// EngineName identifies this DNS core in native API responses.
	EngineName = "abp-dns"
	// DisplayName is the user-facing product name of this DNS core.
	DisplayName = "AdBlockPro DNS"

	maxRequestBody = 1 << 20
)

// Options configures the control API.
type Options struct {
	// Listen is the loopback listen address. Defaults to DefaultListen.
	Listen string
	// AuthFile points at a "user:password" credentials file.
	AuthFile string
	// Username and Password override AuthFile when set.
	Username string
	Password string
	// AllowNoAuth starts the API without authentication. Only for local
	// development; the main binary only enables it when no credentials file
	// exists at all.
	AllowNoAuth bool
	// Store is required and provides the configuration and rule engine.
	Store *config.Store
	// QueryLog is required and backs the query log endpoints.
	QueryLog *querylog.Log
	// Version is the reported core version.
	Version string
	// ApplyDNS applies new DNS settings to the running resolver. When nil the
	// settings are only persisted.
	ApplyDNS func(config.DNS) error
	// CacheLen reports the number of cached upstream responses.
	CacheLen func() int
	// ClearCache drops cached upstream responses.
	ClearCache func()
	// TestDNS overrides the upstream probing implementation (tests only).
	TestDNS func(ctx context.Context, servers []string) map[string]string
	// TestTimeout bounds one upstream probe. Defaults to 3s.
	TestTimeout time.Duration
	// ProbeName is the name resolved when testing upstreams. Defaults to
	// "example.com.".
	ProbeName string
}

// Server is the control plane HTTP server.
type Server struct {
	opts        Options
	username    string
	password    string
	requireAuth bool
	started     time.Time
	mux         *http.ServeMux
	http        *http.Server
	listener    net.Listener
}

// New validates opts and builds the HTTP server (without binding it).
func New(opts Options) (*Server, error) {
	if opts.Store == nil {
		return nil, errors.New("api: store is required")
	}
	if opts.Listen == "" {
		opts.Listen = DefaultListen
	}
	if err := validateLoopback(opts.Listen); err != nil {
		return nil, err
	}
	if opts.Version == "" {
		opts.Version = "0.0.0"
	}
	if opts.TestTimeout <= 0 {
		opts.TestTimeout = 3 * time.Second
	}
	if opts.ProbeName == "" {
		opts.ProbeName = "example.com."
	}

	s := &Server{opts: opts, started: time.Now(), mux: http.NewServeMux()}
	if err := s.loadCredentials(); err != nil {
		return nil, err
	}
	s.routes()
	return s, nil
}

func validateLoopback(addr string) error {
	host, _, err := net.SplitHostPort(addr)
	if err != nil {
		return fmt.Errorf("api: invalid listen address %q: %w", addr, err)
	}
	ip := net.ParseIP(host)
	if ip == nil || !ip.IsLoopback() {
		return fmt.Errorf("api: control API must bind to a loopback address, got %q", addr)
	}
	return nil
}

func (s *Server) loadCredentials() error {
	if s.opts.Username != "" || s.opts.Password != "" {
		if s.opts.Username == "" {
			return errors.New("api: username is required with password")
		}
		s.username = s.opts.Username
		s.password = s.opts.Password
		s.requireAuth = true
		return nil
	}
	if s.opts.AuthFile != "" {
		raw, err := os.ReadFile(s.opts.AuthFile)
		if err == nil {
			user, pass, ok := strings.Cut(strings.TrimRight(string(raw), "\r\n"), ":")
			if !ok || user == "" {
				return fmt.Errorf("api: invalid credentials file %s", s.opts.AuthFile)
			}
			s.username = user
			s.password = pass
			s.requireAuth = true
			return nil
		}
		if !s.opts.AllowNoAuth {
			return fmt.Errorf("api: read credentials %s: %w", s.opts.AuthFile, err)
		}
	}
	if !s.opts.AllowNoAuth {
		return errors.New("api: no credentials configured; set AuthFile or AllowNoAuth")
	}
	s.requireAuth = false
	return nil
}

func (s *Server) routes() {
	mux := s.mux
	mux.HandleFunc("GET /control/status", s.handleStatus)

	mux.HandleFunc("GET /control/dns_info", s.handleDNSInfo)
	mux.HandleFunc("POST /control/dns_config", s.handleDNSConfig)
	mux.HandleFunc("POST /control/test_upstream_dns", s.handleTestUpstream)

	mux.HandleFunc("GET /control/filtering/status", s.handleFilteringStatus)
	mux.HandleFunc("POST /control/filtering/config", s.handleFilteringConfig)
	mux.HandleFunc("POST /control/filtering/add_url", s.handleFilteringAdd)
	mux.HandleFunc("POST /control/filtering/remove_url", s.handleFilteringRemove)
	mux.HandleFunc("POST /control/filtering/set_url", s.handleFilteringSet)
	mux.HandleFunc("POST /control/filtering/refresh", s.handleFilteringRefresh)
	mux.HandleFunc("POST /control/filtering/set_rules", s.handleFilteringSetRules)
	mux.HandleFunc("GET /control/filtering/check_host", s.handleFilteringCheckHost)

	mux.HandleFunc("GET /control/querylog", s.handleQueryLog)
	mux.HandleFunc("GET /control/querylog_config", s.handleQueryLogConfigGet)
	mux.HandleFunc("POST /control/querylog_config", s.handleQueryLogConfigPost)
	mux.HandleFunc("GET /control/querylog/config", s.handleQueryLogConfigGet)
	mux.HandleFunc("PUT /control/querylog/config/update", s.handleQueryLogConfigUpdate)
	mux.HandleFunc("GET /control/querylog_info", s.handleQueryLogConfigGet)
	mux.HandleFunc("POST /control/querylog_clear", s.handleQueryLogClear)

	mux.HandleFunc("GET /control/stats", s.handleStats)
	mux.HandleFunc("POST /control/cache_clear", s.handleCacheClear)

	mux.HandleFunc("GET /api/v1/health", s.handleHealth)
	mux.HandleFunc("GET /api/v1/status", s.handleNativeStatus)

	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		writeError(w, http.StatusNotFound, "not found")
	})
}

// Handler returns the authentication-wrapped HTTP handler. It is exported so
// tests can use httptest without binding a port.
func (s *Server) Handler() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !s.requireAuth || r.URL.Path == "/api/v1/health" || s.authenticated(r) {
			s.mux.ServeHTTP(w, r)
			return
		}
		w.Header().Set("WWW-Authenticate", `Basic realm="abp-dns"`)
		writeError(w, http.StatusUnauthorized, "authentication required")
	})
}

func (s *Server) authenticated(r *http.Request) bool {
	user, pass, ok := r.BasicAuth()
	if !ok {
		return false
	}
	userOK := subtle.ConstantTimeCompare([]byte(user), []byte(s.username)) == 1
	passOK := subtle.ConstantTimeCompare([]byte(pass), []byte(s.password)) == 1
	return userOK && passOK
}

// Start binds the control listener and serves in the background.
func (s *Server) Start() error {
	if s.listener != nil {
		return errors.New("api: already started")
	}
	ln, err := net.Listen("tcp", s.opts.Listen)
	if err != nil {
		return fmt.Errorf("api: listen %s: %w", s.opts.Listen, err)
	}
	s.listener = ln
	s.http = &http.Server{
		Handler:           s.Handler(),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		// A refresh request downloads up to four subscriptions (fetcher total
		// timeout 30s each), so the write deadline must outlive one download.
		WriteTimeout: 45 * time.Second,
		IdleTimeout:  60 * time.Second,
	}
	go func() {
		if err := s.http.Serve(ln); err != nil && !errors.Is(err, http.ErrServerClosed) {
			// The DNS core keeps running even if the UI socket fails.
			fmt.Fprintf(os.Stderr, "abp-dns control: %v\n", err)
		}
	}()
	return nil
}

// Addr reports the bound control address (nil before Start).
func (s *Server) Addr() net.Addr {
	if s.listener == nil {
		return nil
	}
	return s.listener.Addr()
}

// Shutdown stops the control listener and waits for in-flight requests.
func (s *Server) Shutdown(ctx context.Context) error {
	if s.http == nil {
		return nil
	}
	return s.http.Shutdown(ctx)
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	if value == nil {
		return
	}
	_ = json.NewEncoder(w).Encode(value)
}

func writeError(w http.ResponseWriter, status int, message string) {
	writeJSON(w, status, map[string]string{"error": message})
}

func decodeJSON(w http.ResponseWriter, r *http.Request, target any, strict bool) error {
	r.Body = http.MaxBytesReader(w, r.Body, maxRequestBody)
	dec := json.NewDecoder(r.Body)
	if strict {
		dec.DisallowUnknownFields()
	}
	if err := dec.Decode(target); err != nil {
		return err
	}
	if err := dec.Decode(new(any)); !errors.Is(err, io.EOF) {
		return errors.New("unexpected trailing JSON")
	}
	return nil
}

// decodeOptional is like decodeJSON but tolerates a completely empty body.
func decodeOptional(w http.ResponseWriter, r *http.Request, target any, strict bool) error {
	r.Body = http.MaxBytesReader(w, r.Body, maxRequestBody)
	dec := json.NewDecoder(r.Body)
	if strict {
		dec.DisallowUnknownFields()
	}
	if err := dec.Decode(target); err != nil {
		if errors.Is(err, io.EOF) {
			return nil
		}
		return err
	}
	if err := dec.Decode(new(any)); !errors.Is(err, io.EOF) {
		return errors.New("unexpected trailing JSON")
	}
	return nil
}
