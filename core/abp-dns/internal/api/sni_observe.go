package api

import "net/http"

// DefaultSNIQueue is the NFQUEUE number used when the request omits one.
const DefaultSNIQueue = 5353

// DefaultSNIBlockQueue is the dedicated NFQUEUE number used by fail-open
// TCP TLS + UDP QUIC SNI enforcement.
const DefaultSNIBlockQueue = 5595

// SNIBlockStats reports cumulative counters from the SNI enforcer.
type SNIBlockStats struct {
	Inspected   uint64 `json:"inspected"`
	BlockedTCP  uint64 `json:"blocked_tcp"`
	BlockedQUIC uint64 `json:"blocked_quic"`
}

type sniObserveStatus struct {
	Enabled bool `json:"enabled"`
	Queue   int  `json:"queue"`
}

type sniBlockStatus struct {
	Enabled     bool   `json:"enabled"`
	Queue       int    `json:"queue"`
	Inspected   uint64 `json:"inspected"`
	BlockedTCP  uint64 `json:"blocked_tcp"`
	BlockedQUIC uint64 `json:"blocked_quic"`
}

type sniObserveRequest struct {
	Enabled *bool `json:"enabled"`
	Queue   *int  `json:"queue"`
}

func (s *Server) sniStatus() sniObserveStatus {
	status := sniObserveStatus{Queue: DefaultSNIQueue}
	if s.opts.SNIStatus != nil {
		status.Enabled, status.Queue = s.opts.SNIStatus()
		if status.Queue <= 0 {
			status.Queue = DefaultSNIQueue
		}
	}
	return status
}

func (s *Server) sniBlockStatus() sniBlockStatus {
	status := sniBlockStatus{Queue: DefaultSNIBlockQueue}
	if s.opts.SNIBlockStatus != nil {
		var stats SNIBlockStats
		status.Enabled, status.Queue, stats = s.opts.SNIBlockStatus()
		if status.Queue <= 0 {
			status.Queue = DefaultSNIBlockQueue
		}
		status.Inspected = stats.Inspected
		status.BlockedTCP = stats.BlockedTCP
		status.BlockedQUIC = stats.BlockedQUIC
	}
	return status
}

// handleSNIObserveGet reports whether the observe-only SNI sniffer is active.
func (s *Server) handleSNIObserveGet(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.sniStatus())
}

// handleSNIObservePost starts or stops the observe-only SNI sniffer. The
// sniffer never drops traffic; disabling it closes the NFQUEUE socket.
func (s *Server) handleSNIObservePost(w http.ResponseWriter, r *http.Request) {
	var req sniObserveRequest
	if err := decodeJSON(w, r, &req, false); err != nil {
		writeError(w, http.StatusBadRequest, "invalid SNI observe request: "+err.Error())
		return
	}
	if req.Enabled == nil {
		writeError(w, http.StatusBadRequest, "enabled is required")
		return
	}
	status := s.sniStatus()
	queue := status.Queue
	if req.Queue != nil {
		queue = *req.Queue
	}

	if *req.Enabled {
		if queue < 1 || queue > 65535 {
			writeError(w, http.StatusBadRequest, "queue must be between 1 and 65535")
			return
		}
		if s.opts.SNIStart == nil {
			writeError(w, http.StatusNotImplemented, "SNI observation is not supported by this build")
			return
		}
		if err := s.opts.SNIStart(queue); err != nil {
			writeError(w, http.StatusInternalServerError, "start SNI observer: "+err.Error())
			return
		}
	} else if s.opts.SNIStop != nil {
		if err := s.opts.SNIStop(); err != nil {
			writeError(w, http.StatusInternalServerError, "stop SNI observer: "+err.Error())
			return
		}
	}
	writeJSON(w, http.StatusOK, s.sniStatus())
}

// handleSNIBlockGet reports whether the fail-open SNI/QUIC enforcer is active.
func (s *Server) handleSNIBlockGet(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.sniBlockStatus())
}

// handleSNIBlockPost starts or stops the fail-open SNI/QUIC enforcer.
func (s *Server) handleSNIBlockPost(w http.ResponseWriter, r *http.Request) {
	var req sniObserveRequest
	if err := decodeJSON(w, r, &req, false); err != nil {
		writeError(w, http.StatusBadRequest, "invalid SNI block request: "+err.Error())
		return
	}
	if req.Enabled == nil {
		writeError(w, http.StatusBadRequest, "enabled is required")
		return
	}
	status := s.sniBlockStatus()
	queue := status.Queue
	if req.Queue != nil {
		queue = *req.Queue
	}

	if *req.Enabled {
		if queue < 1 || queue > 65535 {
			writeError(w, http.StatusBadRequest, "queue must be between 1 and 65535")
			return
		}
		if s.opts.SNIBlockStart == nil {
			writeError(w, http.StatusNotImplemented, "SNI enforcement is not supported by this build")
			return
		}
		if err := s.opts.SNIBlockStart(queue); err != nil {
			writeError(w, http.StatusInternalServerError, "start SNI blocker: "+err.Error())
			return
		}
	} else if s.opts.SNIBlockStop != nil {
		if err := s.opts.SNIBlockStop(); err != nil {
			writeError(w, http.StatusInternalServerError, "stop SNI blocker: "+err.Error())
			return
		}
	}
	writeJSON(w, http.StatusOK, s.sniBlockStatus())
}
