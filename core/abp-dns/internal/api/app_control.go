package api

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"os"
	"strings"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/sockdiag"
)

type appPeerInfo struct {
	uid uint32
	ok  bool
}

type appPeerContextKey struct{}

func appPeerFromContext(ctx context.Context) (appPeerInfo, bool) {
	peer, ok := ctx.Value(appPeerContextKey{}).(appPeerInfo)
	if !ok || !peer.ok {
		return appPeerInfo{}, false
	}
	return peer, true
}

type appRouteKey struct {
	method string
	path   string
}

// appHandler exposes only the minimal whitelist required by the companion app.
// /control/* and /api/v1/app/session are deliberately absent, so they fall
// through to the JSON 404 handler.
func (s *Server) appHandler() http.Handler {
	routes := map[appRouteKey]http.HandlerFunc{
		{http.MethodGet, "/api/v1/health"}:               s.handleHealth,
		{http.MethodGet, "/api/v1/status"}:               s.handleNativeStatus,
		{http.MethodGet, "/api/v1/stats"}:                s.handleStats,
		{http.MethodGet, "/api/v1/dns_info"}:             s.handleDNSInfo,
		{http.MethodPost, "/api/v1/test_upstream_dns"}:   s.handleTestUpstream,
		{http.MethodGet, "/api/v1/querylog"}:             s.handleQueryLog,
		{http.MethodGet, "/api/v1/querylog_config"}:      s.handleQueryLogConfigGet,
		{http.MethodPost, "/api/v1/querylog_config"}:     s.handleQueryLogConfigPost,
		{http.MethodPost, "/api/v1/querylog/clear"}:      s.handleQueryLogClear,
		{http.MethodGet, "/api/v1/filtering/status"}:         s.handleFilteringStatus,
		{http.MethodGet, "/api/v1/filtering/app_rules"}:      s.handleFilteringAppRulesGet,
		{http.MethodPost, "/api/v1/filtering/set_app_rules"}: s.handleFilteringSetAppRules,
		{http.MethodGet, "/api/v1/filtering/check_host"}:     s.handleFilteringCheckHost,
		{http.MethodPost, "/api/v1/filtering"}:           s.handleNativeFiltering,
		{http.MethodPost, "/api/v1/cache/clear"}:         s.handleCacheClear,
		{http.MethodPost, "/api/v1/reload"}:              s.handleReload,
		{http.MethodPost, "/api/v1/stats-reset"}:         s.handleStatsReset,
		{http.MethodPost, "/api/v1/network-reset"}:       s.handleNetworkReset,
		{http.MethodGet, "/api/v1/sni-observe"}:          s.handleSNIObserveGet,
		{http.MethodPost, "/api/v1/sni-observe"}:         s.handleSNIObservePost,
		{http.MethodGet, "/api/v1/sni-block"}:            s.handleSNIBlockGet,
		{http.MethodPost, "/api/v1/sni-block"}:           s.handleSNIBlockPost,
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		handler, ok := routes[appRouteKey{method: r.Method, path: r.URL.Path}]
		if !ok {
			writeError(w, http.StatusNotFound, "not found")
			return
		}
		s.appAuthenticate(handler)(w, r)
	})
}

func (s *Server) appAuthenticate(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		token, ok := bearerToken(r)
		if !ok {
			writeError(w, http.StatusUnauthorized, "authentication required")
			return
		}
		session, ok := s.appSessions.lookup(token)
		if !ok {
			writeError(w, http.StatusUnauthorized, "authentication required")
			return
		}
		peer, ok := appPeerFromContext(r.Context())
		if !ok {
			writeError(w, http.StatusForbidden, "caller uid is unavailable")
			return
		}
		if peer.uid != session.uid {
			writeError(w, http.StatusForbidden, "caller uid does not match token")
			return
		}
		if s.appVerifier == nil || s.appVerifier.Verify(peer.uid) != nil {
			writeError(w, http.StatusForbidden, "caller is not an authorized app")
			return
		}
		next(w, r)
	}
}

func bearerToken(r *http.Request) (string, bool) {
	values := r.Header.Values("Authorization")
	if len(values) != 1 {
		return "", false
	}
	parts := strings.Fields(values[0])
	if len(parts) != 2 || !strings.EqualFold(parts[0], "Bearer") {
		return "", false
	}
	if len(parts[1]) == 0 || len(parts[1]) > 256 {
		return "", false
	}
	return parts[1], true
}

func (s *Server) startApp() {
	if s.opts.AppListen == "" {
		return
	}
	ln, err := net.Listen("tcp", s.opts.AppListen)
	if err != nil {
		// The app listener is optional: DNS and the main control API must
		// keep starting even if the app port cannot be bound.
		fmt.Fprintf(os.Stderr, "abp-dns app control %s: %v\n", s.opts.AppListen, err)
		return
	}
	s.appListener = ln
	srv := s.newHTTPServer(s.appHandler())
	srv.ConnContext = func(ctx context.Context, conn net.Conn) context.Context {
		lookup := s.opts.AppPeerLookup
		if lookup == nil {
			lookup = sockdiag.LookupTCPPeerUID
		}
		peer := appPeerInfo{}
		local, localOK := conn.LocalAddr().(*net.TCPAddr)
		remote, remoteOK := conn.RemoteAddr().(*net.TCPAddr)
		if localOK && remoteOK {
			if uid, err := lookup(local, remote); err == nil {
				peer = appPeerInfo{uid: uid, ok: true}
			}
		}
		return context.WithValue(ctx, appPeerContextKey{}, peer)
	}
	s.appHTTP = srv
	go s.serve(srv, ln, "app "+s.opts.AppListen)
}

func (s *Server) shutdownApp(ctx context.Context) error {
	var errs []error
	if s.appHTTP != nil {
		if err := s.appHTTP.Shutdown(ctx); err != nil {
			errs = append(errs, err)
		}
		s.appHTTP = nil
	}
	if s.appListener != nil {
		if err := s.appListener.Close(); err != nil && !errors.Is(err, net.ErrClosed) {
			errs = append(errs, err)
		}
		s.appListener = nil
	}
	return errors.Join(errs...)
}

// AppAddr reports the bound app loopback address (nil when disabled, not yet
// started, or binding failed).
func (s *Server) AppAddr() net.Addr {
	if s.appListener == nil {
		return nil
	}
	return s.appListener.Addr()
}
