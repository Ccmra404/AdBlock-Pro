package api

import "net/http"

// DefaultSNIQueue is the NFQUEUE number used when the request omits one.
const DefaultSNIQueue = 5353

type sniObserveStatus struct {
	Enabled bool `json:"enabled"`
	Queue   int  `json:"queue"`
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
