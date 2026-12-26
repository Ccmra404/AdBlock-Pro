package api

import "net/http"

type tproxyExcludeUIDsRequest struct {
	UIDs []uint32 `json:"uids"`
}

func (s *Server) handleTPROXYExcludeUIDs(w http.ResponseWriter, r *http.Request) {
	var req tproxyExcludeUIDsRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid tproxy exclude_uids request: "+err.Error())
		return
	}
	if len(req.UIDs) > 512 {
		writeError(w, http.StatusBadRequest, "too many excluded UIDs")
		return
	}
	for _, uid := range req.UIDs {
		if uid == 0xFFFFFFFF {
			writeError(w, http.StatusBadRequest, "reserved UID 4294967295 is not allowed")
			return
		}
	}
	if s.opts.UpdateTPROXYExcludeUIDs == nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "active": false, "uids": len(req.UIDs)})
		return
	}
	if err := s.opts.UpdateTPROXYExcludeUIDs(req.UIDs); err != nil {
		writeError(w, http.StatusInternalServerError, "update tproxy exclude_uids: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "active": true, "uids": len(req.UIDs)})
}
