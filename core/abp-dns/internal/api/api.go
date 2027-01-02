// Package api implements the local control plane of the abp-dns core.
//
// It exposes an AdGuard Home compatible read/write subset under /control/*
// (used by the existing shell scripts and bootstrap helper) and a small native
// API under /api/v1/* intended for the future standalone application.
//
// The TCP listener is restricted to a loopback address and, unless the server
// is explicitly started without credentials, every control request must pass
// HTTP Basic authentication. The optional Unix domain socket is restricted at
// the connection layer with SO_PEERCRED, so requests arriving through it are
// already authenticated and skip Basic Auth.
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
	"path/filepath"
	"strings"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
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
	// UnixSocket is an optional Unix domain socket path for the control API.
	// Peers are authenticated with SO_PEERCRED (Linux) and skip Basic Auth.
	UnixSocket string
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
	// UpstreamHealth reports per-upstream live latency and penalty snapshots.
	UpstreamHealth func() []upstream.EndpointHealth
	// Reload rebuilds the rule engine from disk without restarting the
	// resolver and returns the new rule count. On failure the previous engine
	// stays active. It backs POST /api/v1/reload and the SIGHUP handler.
	Reload func() (int, error)
	// StatsReset zeroes the cumulative query counters and persists the reset
	// statistics file. It backs POST /api/v1/stats-reset and the WebUI
	// maintenance action.
	StatsReset func() error
	// NetworkReset re-arms the upstream client after a network switch. It
	// backs POST /api/v1/network-reset and the SIGUSR1 handler.
	NetworkReset func()
	// SNIStart starts the observe-only SNI sniffer on the given NFQUEUE queue
	// number. Nil means the build cannot observe SNI.
	SNIStart func(queue int) error
	// SNIStop stops the SNI observer. Nil is treated as a no-op.
	SNIStop func() error
	// SNIStatus reports whether the observer is running and its queue number.
	// Nil reports disabled.
	SNIStatus func() (enabled bool, queue int)
	// SNIBlockStart starts the fail-open SNI/QUIC enforcement NFQUEUE listener.
	SNIBlockStart func(queue int) error
	// SNIBlockStop stops the SNI/QUIC enforcement listener.
	SNIBlockStop func() error
	// SNIBlockStatus reports whether SNI enforcement is running, its queue, and
	// cumulative packet counters.
	SNIBlockStatus func() (enabled bool, queue int, stats SNIBlockStats)
	// UpdateTPROXYExcludeUIDs hot-updates the kernel per-app TPROXY policy
	// routing UID ranges when app exclusions change. Nil when TPROXY is off.
	UpdateTPROXYExcludeUIDs func(uids []uint32) error
	// TestDNS overrides the upstream probing implementation (tests only).
	TestDNS func(ctx context.Context, servers []string) map[string]string
	// SelfCheckLocal overrides the local listener UDP probe (tests only).
	SelfCheckLocal func(ctx context.Context) error
	// TestTimeout bounds one upstream probe. Defaults to 3s.
	TestTimeout time.Duration
	// ProbeName is the name resolved when testing upstreams. Defaults to
	// "example.com.".
	ProbeName string
	// AppListen is the optional loopback listen address for the companion app
	// control API. Empty disables the app listener.
	AppListen string
	// AppSignersFile lists trusted APK signer fingerprints. Defaults to
	// DefaultAppSignersFile.
	AppSignersFile string
	// AppPeerLookup resolves the peer TCP UID for an accepted app connection.
	// Defaults to INET_DIAG lookup (Linux only); tests can inject a fake.
	AppPeerLookup func(local, remote *net.TCPAddr) (uint32, error)
	// AppCallerVerifier overrides the Android app identity/signature check.
	AppCallerVerifier func(uid uint32) error
}

// Server is the control plane HTTP server.
type Server struct {
	opts         Options
	username     string
	password     string
	requireAuth  bool
	started      time.Time
	mux          *http.ServeMux
	http         *http.Server
	listener     net.Listener
	unixHTTP     *http.Server
	unixListener net.Listener
	unixPath     string
	appHTTP      *http.Server
	appListener  net.Listener
	appVerifier  appCallerVerifier
	appSessions  *appSessionStore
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
	if opts.AppListen != "" {
		if err := validateLoopback(opts.AppListen); err != nil {
			return nil, err
		}
	}
	if opts.AppSignersFile == "" {
		opts.AppSignersFile = DefaultAppSignersFile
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

	s := &Server{opts: opts, started: time.Now(), mux: http.NewServeMux(), appSessions: newAppSessionStore(maxAppSessions)}
	if opts.AppCallerVerifier != nil {
		s.appVerifier = appVerifierFunc(opts.AppCallerVerifier)
	} else {
		s.appVerifier = newDefaultAppVerifier(opts.AppSignersFile)
	}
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
	mux.HandleFunc("POST /control/self_check", s.handleSelfCheck)

	mux.HandleFunc("GET /control/filtering/status", s.handleFilteringStatus)
	mux.HandleFunc("POST /control/filtering/config", s.handleFilteringConfig)
	mux.HandleFunc("POST /control/filtering/add_url", s.handleFilteringAdd)
	mux.HandleFunc("POST /control/filtering/remove_url", s.handleFilteringRemove)
	mux.HandleFunc("POST /control/filtering/set_url", s.handleFilteringSet)
	mux.HandleFunc("POST /control/filtering/refresh", s.handleFilteringRefresh)
	mux.HandleFunc("POST /control/filtering/set_rules", s.handleFilteringSetRules)
	mux.HandleFunc("GET /control/filtering/app_rules", s.handleFilteringAppRulesGet)
	mux.HandleFunc("POST /control/filtering/set_app_rules", s.handleFilteringSetAppRules)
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
	mux.HandleFunc("POST /control/tproxy/exclude_uids", s.handleTPROXYExcludeUIDs)

	mux.HandleFunc("GET /api/v1/health", s.handleHealth)
	mux.HandleFunc("GET /api/v1/status", s.handleNativeStatus)
	mux.HandleFunc("GET /api/v1/stats", s.handleStats)
	mux.HandleFunc("GET /api/v1/dns_info", s.handleDNSInfo)
	mux.HandleFunc("POST /api/v1/test_upstream_dns", s.handleTestUpstream)
	mux.HandleFunc("POST /api/v1/self-check", s.handleSelfCheck)
	mux.HandleFunc("GET /api/v1/querylog", s.handleQueryLog)
	mux.HandleFunc("GET /api/v1/querylog_config", s.handleQueryLogConfigGet)
	mux.HandleFunc("POST /api/v1/querylog_config", s.handleQueryLogConfigPost)
	mux.HandleFunc("POST /api/v1/querylog/clear", s.handleQueryLogClear)
	mux.HandleFunc("GET /api/v1/filtering/status", s.handleFilteringStatus)
	mux.HandleFunc("GET /api/v1/filtering/app_rules", s.handleFilteringAppRulesGet)
	mux.HandleFunc("POST /api/v1/filtering/set_app_rules", s.handleFilteringSetAppRules)
	mux.HandleFunc("GET /api/v1/filtering/check_host", s.handleFilteringCheckHost)
	mux.HandleFunc("POST /api/v1/filtering", s.handleNativeFiltering)
	mux.HandleFunc("POST /api/v1/cache/clear", s.handleCacheClear)
	mux.HandleFunc("POST /api/v1/reload", s.handleReload)
	mux.HandleFunc("POST /api/v1/stats-reset", s.handleStatsReset)
	mux.HandleFunc("POST /api/v1/network-reset", s.handleNetworkReset)
	mux.HandleFunc("GET /api/v1/sni-observe", s.handleSNIObserveGet)
	mux.HandleFunc("POST /api/v1/sni-observe", s.handleSNIObservePost)
	mux.HandleFunc("GET /api/v1/sni-block", s.handleSNIBlockGet)
	mux.HandleFunc("POST /api/v1/sni-block", s.handleSNIBlockPost)
	// App session issuance is only reachable through the main control mux
	// (Unix socket or Basic Auth TCP), never through the app loopback listener.
	mux.HandleFunc("POST /api/v1/app/session", s.handleAppSession)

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

// Start binds the TCP control listener (and the optional Unix socket) and
// serves in the background.
func (s *Server) Start() error {
	if s.listener != nil {
		return errors.New("api: already started")
	}
	ln, err := net.Listen("tcp", s.opts.Listen)
	if err != nil {
		return fmt.Errorf("api: listen %s: %w", s.opts.Listen, err)
	}
	s.listener = ln
	s.http = s.newHTTPServer(s.Handler())
	go s.serve(s.http, ln, s.opts.Listen)

	if s.opts.UnixSocket != "" {
		if err := s.startUnix(); err != nil {
			// Leave no half-started server behind: Start is all or nothing.
			_ = s.http.Close()
			s.listener = nil
			s.http = nil
			return err
		}
	}
	s.startApp()
	return nil
}

func (s *Server) newHTTPServer(handler http.Handler) *http.Server {
	return &http.Server{
		Handler:           handler,
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		// A refresh request downloads up to four subscriptions (fetcher total
		// timeout 30s each), so the write deadline must outlive one download.
		WriteTimeout: 45 * time.Second,
		IdleTimeout:  60 * time.Second,
	}
}

func (s *Server) serve(srv *http.Server, ln net.Listener, name string) {
	if err := srv.Serve(ln); err != nil && !errors.Is(err, http.ErrServerClosed) {
		// The DNS core keeps running even if the UI socket fails.
		fmt.Fprintf(os.Stderr, "abp-dns control %s: %v\n", name, err)
	}
}

func (s *Server) startUnix() error {
	path := s.opts.UnixSocket
	if !filepath.IsAbs(path) {
		return fmt.Errorf("api: unix socket path %q must be absolute", path)
	}
	if err := prepareSocketPath(path); err != nil {
		return err
	}
	ln, err := net.Listen("unix", path)
	if err != nil {
		return fmt.Errorf("api: listen unix %s: %w", path, err)
	}
	if err := os.Chmod(path, 0o600); err != nil {
		_ = ln.Close()
		_ = os.Remove(path)
		return fmt.Errorf("api: chmod unix socket %s: %w", path, err)
	}
	s.unixPath = path
	// The peer listener authenticates the connecting UID before the connection
	// reaches net/http, so the UDS handler serves the mux without Basic Auth.
	peerLn := newPeerListener(ln)
	s.unixListener = peerLn
	s.unixHTTP = s.newHTTPServer(s.mux)
	go s.serve(s.unixHTTP, peerLn, path)
	return nil
}

// prepareSocketPath creates the 0700 parent directory and clears a stale
// socket. Symlinks and non-socket files are refused: either could redirect the
// control plane somewhere an attacker controls.
func prepareSocketPath(path string) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return fmt.Errorf("api: create socket directory %s: %w", dir, err)
	}
	if err := os.Chmod(dir, 0o700); err != nil {
		return fmt.Errorf("api: set socket directory mode %s: %w", dir, err)
	}
	info, err := os.Lstat(path)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return nil
		}
		return fmt.Errorf("api: inspect unix socket %s: %w", path, err)
	}
	if info.Mode()&os.ModeSymlink != 0 {
		return fmt.Errorf("api: unix socket path %s is a symlink", path)
	}
	if info.Mode()&os.ModeSocket == 0 {
		return fmt.Errorf("api: unix socket path %s exists and is not a socket", path)
	}
	if err := os.Remove(path); err != nil {
		return fmt.Errorf("api: remove stale unix socket %s: %w", path, err)
	}
	return nil
}

// Addr reports the bound control address (nil before Start).
func (s *Server) Addr() net.Addr {
	if s.listener == nil {
		return nil
	}
	return s.listener.Addr()
}

// Shutdown stops the control listeners, waits for in-flight requests, clears
// in-memory app sessions and removes the Unix socket file.
func (s *Server) Shutdown(ctx context.Context) error {
	if s.appSessions != nil {
		s.appSessions.clear()
	}
	var errs []error
	if s.http != nil {
		errs = append(errs, s.http.Shutdown(ctx))
	}
	if s.unixHTTP != nil {
		errs = append(errs, s.unixHTTP.Shutdown(ctx))
	}
	if appErr := s.shutdownApp(ctx); appErr != nil {
		errs = append(errs, appErr)
	}
	if s.unixListener != nil {
		if err := s.unixListener.Close(); err != nil && !errors.Is(err, net.ErrClosed) {
			errs = append(errs, err)
		}
		s.unixListener = nil
	}
	if s.unixPath != "" {
		if err := os.Remove(s.unixPath); err != nil && !errors.Is(err, os.ErrNotExist) {
			errs = append(errs, err)
		}
		s.unixPath = ""
	}
	return errors.Join(errs...)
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
