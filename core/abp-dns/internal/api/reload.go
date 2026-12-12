package api

import (
	"net/http"
	"time"
)

// reloadResponse is the wire format of POST /api/v1/reload.
type reloadResponse struct {
	OK         bool  `json:"ok"`
	Rules      int   `json:"rules"`
	DurationMS int64 `json:"duration_ms"`
}

// handleReload swaps in a freshly compiled rule engine read from disk. The
// engine is built before the swap, so a compile/parse failure returns an error
// while the resolver keeps answering with the previous rules (zero downtime).
// The reload callback also clears the stale upstream response cache.
func (s *Server) handleReload(w http.ResponseWriter, r *http.Request) {
	if s.opts.Reload == nil {
		writeError(w, http.StatusNotImplemented, "reload is not supported")
		return
	}
	start := time.Now()
	rules, err := s.opts.Reload()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "reload failed: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, reloadResponse{
		OK:         true,
		Rules:      rules,
		DurationMS: time.Since(start).Milliseconds(),
	})
}

// handleNetworkReset drops upstream connections, cached answers and breaker
// state that belong to the previous network so a Wi-Fi <-> mobile switch does
// not keep resolving through a captive portal.
func (s *Server) handleNetworkReset(w http.ResponseWriter, r *http.Request) {
	if s.opts.NetworkReset == nil {
		writeError(w, http.StatusNotImplemented, "network reset is not supported")
		return
	}
	s.opts.NetworkReset()
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}
