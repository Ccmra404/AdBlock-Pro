package api

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"math"
	"net"
	"net/http"
	"sync"
)

const (
	maxAppSessions = 16
	appTokenBytes  = 32
)

var errTooManyAppSessions = errors.New("api: too many active app sessions")

type appSession struct {
	uid uint32
}

type appSessionStore struct {
	mu       sync.Mutex
	max      int
	random   io.Reader
	sessions map[[32]byte]appSession
}

func newAppSessionStore(max int) *appSessionStore {
	if max <= 0 {
		max = maxAppSessions
	}
	return &appSessionStore{
		max:      max,
		random:   rand.Reader,
		sessions: make(map[[32]byte]appSession),
	}
}

func (st *appSessionStore) issue(uid uint32) (string, error) {
	st.mu.Lock()
	if len(st.sessions) >= st.max {
		st.mu.Unlock()
		return "", errTooManyAppSessions
	}
	st.mu.Unlock()

	raw := make([]byte, appTokenBytes)
	if _, err := io.ReadFull(st.random, raw); err != nil {
		return "", fmt.Errorf("api: generate app session token: %w", err)
	}
	token := hex.EncodeToString(raw)
	digest := sha256.Sum256([]byte(token))

	st.mu.Lock()
	defer st.mu.Unlock()
	if len(st.sessions) >= st.max {
		return "", errTooManyAppSessions
	}
	st.sessions[digest] = appSession{uid: uid}
	return token, nil
}

// lookup finds the session by comparing the SHA-256 of token against every
// stored digest with subtle.ConstantTimeCompare. The plaintext token is never
// retained in memory.
func (st *appSessionStore) lookup(token string) (appSession, bool) {
	if token == "" || len(token) > 256 {
		return appSession{}, false
	}
	digest := sha256.Sum256([]byte(token))
	st.mu.Lock()
	defer st.mu.Unlock()
	var (
		found appSession
		ok    bool
	)
	for hash, session := range st.sessions {
		if subtle.ConstantTimeCompare(hash[:], digest[:]) == 1 {
			found = session
			ok = true
		}
	}
	return found, ok
}

func (st *appSessionStore) clear() {
	st.mu.Lock()
	st.sessions = make(map[[32]byte]appSession)
	st.mu.Unlock()
}

type appSessionRequest struct {
	UID *int64 `json:"uid"`
}

type appSessionResponse struct {
	Port  int    `json:"port"`
	Token string `json:"token"`
}

// handleAppSession is mounted only on the main control mux (Unix socket or
// Basic Auth TCP) so the app itself can request a loopback bearer session.
func (s *Server) handleAppSession(w http.ResponseWriter, r *http.Request) {
	if s.opts.AppListen == "" {
		writeError(w, http.StatusNotFound, "app control is not enabled")
		return
	}
	if s.appListener == nil {
		writeError(w, http.StatusServiceUnavailable, "app control listener is not available")
		return
	}
	var req appSessionRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid app session request: "+err.Error())
		return
	}
	if req.UID == nil {
		writeError(w, http.StatusBadRequest, "uid is required")
		return
	}
	if *req.UID < 0 || *req.UID > math.MaxUint32 {
		writeError(w, http.StatusBadRequest, "uid is out of range")
		return
	}
	uid := uint32(*req.UID)
	if s.appVerifier == nil || s.appVerifier.Verify(uid) != nil {
		writeError(w, http.StatusForbidden, "caller is not an authorized app")
		return
	}
	token, err := s.appSessions.issue(uid)
	if err != nil {
		if errors.Is(err, errTooManyAppSessions) {
			writeError(w, http.StatusTooManyRequests, "too many active app sessions")
			return
		}
		writeError(w, http.StatusInternalServerError, "cannot issue app session")
		return
	}
	addr, ok := s.appListener.Addr().(*net.TCPAddr)
	if !ok || addr.Port <= 0 {
		writeError(w, http.StatusInternalServerError, "app control listener address is invalid")
		return
	}
	writeJSON(w, http.StatusOK, appSessionResponse{Port: addr.Port, Token: token})
}
