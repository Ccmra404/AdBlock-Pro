package api

import (
	"errors"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
)

type filterJSON struct {
	ID          int64  `json:"id"`
	Name        string `json:"name"`
	URL         string `json:"url"`
	Enabled     bool   `json:"enabled"`
	RulesCount  int    `json:"rules_count"`
	LastUpdated string `json:"last_updated,omitempty"`
	// Status is the outcome of the last load attempt. Omitted for disabled
	// lists and for older persisted state, so clients can keep using
	// rules_count alone.
	Status string `json:"status,omitempty"`
}

type filteringStatusJSON struct {
	Enabled          bool         `json:"enabled"`
	Interval         uint64       `json:"interval"`
	Filters          []filterJSON `json:"filters"`
	WhitelistFilters []filterJSON `json:"whitelist_filters"`
	UserRules        []string     `json:"user_rules"`
	// ActiveRulesCount is the number of rules in the running engine. It is
	// the authoritative count: the per-filter rules_count is metadata that
	// does not include user rules and stays at 0 for lists that are disabled
	// or whose cache is missing.
	ActiveRulesCount int `json:"active_rules_count"`
}

func filtersToJSON(lists []config.FilterList) []filterJSON {
	out := make([]filterJSON, 0, len(lists))
	for _, list := range lists {
		entry := filterJSON{
			ID:         list.ID,
			Name:       list.Name,
			URL:        list.URL,
			Enabled:    list.Enabled,
			RulesCount: list.RulesCount,
			Status:     list.Status,
		}
		if !list.LastUpdated.IsZero() {
			entry.LastUpdated = list.LastUpdated.UTC().Format(time.RFC3339)
		}
		out = append(out, entry)
	}
	return out
}

func (s *Server) handleFilteringStatus(w http.ResponseWriter, r *http.Request) {
	cfg := s.opts.Store.Snapshot()
	writeJSON(w, http.StatusOK, filteringStatusJSON{
		Enabled:          cfg.FilteringEnabled,
		Interval:         1,
		Filters:          filtersToJSON(cfg.Filters),
		WhitelistFilters: filtersToJSON(cfg.WhitelistFilters),
		UserRules:        append([]string{}, cfg.UserRules...),
		ActiveRulesCount: s.opts.Store.RuleCount(),
	})
}

type filteringConfigRequest struct {
	Enabled  *bool   `json:"enabled"`
	Interval *uint64 `json:"interval"`
}

func (s *Server) handleFilteringConfig(w http.ResponseWriter, r *http.Request) {
	var req filteringConfigRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid filtering configuration: "+err.Error())
		return
	}
	if req.Enabled == nil {
		writeError(w, http.StatusBadRequest, "enabled is required")
		return
	}
	if err := s.opts.Store.SetFilteringEnabled(*req.Enabled); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"enabled": *req.Enabled})
}

// handleNativeFiltering toggles filtering for the standalone app and returns
// the full filtering state so one round trip is enough.
func (s *Server) handleNativeFiltering(w http.ResponseWriter, r *http.Request) {
	var req filteringConfigRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid filtering configuration: "+err.Error())
		return
	}
	if req.Enabled == nil {
		writeError(w, http.StatusBadRequest, "enabled is required")
		return
	}
	if err := s.opts.Store.SetFilteringEnabled(*req.Enabled); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	s.handleFilteringStatus(w, r)
}

type addFilterRequest struct {
	Name      string `json:"name"`
	URL       string `json:"url"`
	Whitelist bool   `json:"whitelist"`
}

func (s *Server) handleFilteringAdd(w http.ResponseWriter, r *http.Request) {
	var req addFilterRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid filter: "+err.Error())
		return
	}
	req.Name = strings.TrimSpace(req.Name)
	req.URL = strings.TrimSpace(req.URL)
	if req.Name == "" || len(req.Name) > 256 {
		writeError(w, http.StatusBadRequest, "filter name is required")
		return
	}
	if !validFilterURL(req.URL) {
		writeError(w, http.StatusBadRequest, "filter URL is invalid")
		return
	}

	var (
		added config.FilterList
		err   error
	)
	if config.IsRemoteURL(req.URL) {
		// Remote subscriptions are downloaded before they are registered: the
		// AdGuard Home contract is that a broken list is not added at all.
		added, err = s.opts.Store.AddRemoteFilter(r.Context(), req.Name, req.URL, req.Whitelist)
	} else {
		added, err = s.opts.Store.AddFilter(req.Name, req.URL, req.Whitelist)
	}
	if err != nil {
		if errors.Is(err, config.ErrFilterExists) {
			writeStoreError(w, err)
			return
		}
		if config.IsRemoteURL(req.URL) {
			writeError(w, http.StatusBadRequest, "filter download failed: "+err.Error())
			return
		}
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}

	entry := filterJSON{
		ID:         added.ID,
		Name:       added.Name,
		URL:        added.URL,
		Enabled:    added.Enabled,
		RulesCount: added.RulesCount,
	}
	if !added.LastUpdated.IsZero() {
		entry.LastUpdated = added.LastUpdated.UTC().Format(time.RFC3339)
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"id":           entry.ID,
		"name":         entry.Name,
		"url":          entry.URL,
		"enabled":      entry.Enabled,
		"whitelist":    req.Whitelist,
		"rules_count":  entry.RulesCount,
		"last_updated": entry.LastUpdated,
	})
}

type filterURLRequest struct {
	URL       string `json:"url"`
	Whitelist bool   `json:"whitelist"`
}

func (s *Server) handleFilteringRemove(w http.ResponseWriter, r *http.Request) {
	var req filterURLRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid filter request: "+err.Error())
		return
	}
	if strings.TrimSpace(req.URL) == "" {
		writeError(w, http.StatusBadRequest, "filter URL is required")
		return
	}
	if err := s.opts.Store.RemoveFilter(req.URL, req.Whitelist); err != nil {
		writeStoreError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

type setFilterRequest struct {
	URL       string `json:"url"`
	Whitelist bool   `json:"whitelist"`
	Data      struct {
		Name    string `json:"name"`
		URL     string `json:"url"`
		Enabled *bool  `json:"enabled"`
	} `json:"data"`
}

func (s *Server) handleFilteringSet(w http.ResponseWriter, r *http.Request) {
	var req setFilterRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid filter update: "+err.Error())
		return
	}
	if strings.TrimSpace(req.URL) == "" {
		writeError(w, http.StatusBadRequest, "filter URL is required")
		return
	}
	if req.Data.URL != "" && !validFilterURL(strings.TrimSpace(req.Data.URL)) {
		writeError(w, http.StatusBadRequest, "new filter URL is invalid")
		return
	}
	update := config.FilterUpdate{
		Name:    strings.TrimSpace(req.Data.Name),
		URL:     strings.TrimSpace(req.Data.URL),
		Enabled: req.Data.Enabled,
	}
	if err := s.opts.Store.UpdateFilter(req.URL, req.Whitelist, update); err != nil {
		writeStoreError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

type refreshFilterRequest struct {
	Whitelist *bool `json:"whitelist"`
}

// refreshConcurrency bounds parallel subscription downloads per refresh.
const refreshConcurrency = 4

type refreshResponse struct {
	Updated int               `json:"updated"`
	Errors  map[string]string `json:"errors,omitempty"`
}

func (s *Server) handleFilteringRefresh(w http.ResponseWriter, r *http.Request) {
	var req refreshFilterRequest
	if err := decodeOptional(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid refresh request: "+err.Error())
		return
	}
	whitelist := false
	if req.Whitelist != nil {
		whitelist = *req.Whitelist
	}
	report, err := s.opts.Store.RefreshRemote(r.Context(), whitelist, refreshConcurrency)
	if err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, refreshResponse{Updated: report.Updated, Errors: report.Failures})
}

type setRulesRequest struct {
	Rules *[]string `json:"rules"`
}

func (s *Server) handleFilteringSetRules(w http.ResponseWriter, r *http.Request) {
	var req setRulesRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid rules: "+err.Error())
		return
	}
	if req.Rules == nil {
		writeError(w, http.StatusBadRequest, "rules is required")
		return
	}
	if len(*req.Rules) > 100000 {
		writeError(w, http.StatusBadRequest, "too many rules")
		return
	}
	total := 0
	for _, line := range *req.Rules {
		total += len(line)
		if total > maxRequestBody {
			writeError(w, http.StatusBadRequest, "rules are too large")
			return
		}
	}
	if err := s.opts.Store.SetUserRules(*req.Rules); err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]int{"rules_count": s.opts.Store.RuleCount()})
}

type checkHostRuleJSON struct {
	Text         string `json:"text"`
	FilterListID int64  `json:"filter_list_id"`
}

type checkHostResponse struct {
	Reason   string              `json:"reason"`
	Rule     string              `json:"rule,omitempty"`
	FilterID int64               `json:"filter_id,omitempty"`
	Rules    []checkHostRuleJSON `json:"rules,omitempty"`
}

// handleFilteringCheckHost implements the read-only domain lookup the WebUI
// uses. The response keeps the AdGuard Home reason vocabulary so the existing
// interface needs no special case for the new engine.
func (s *Server) handleFilteringCheckHost(w http.ResponseWriter, r *http.Request) {
	name := strings.TrimSpace(r.URL.Query().Get("name"))
	name = strings.TrimSuffix(name, ".")
	if name == "" || len(name) > 253 || strings.ContainsAny(name, " \t\r\n\x00/") {
		writeError(w, http.StatusBadRequest, "invalid domain name")
		return
	}
	engine := s.opts.Store.Engine()
	if engine == nil {
		writeJSON(w, http.StatusOK, checkHostResponse{Reason: "NotFilteredNotFound"})
		return
	}
	match := engine.Match(name, dns.TypeA)
	if match.Verdict.String() == "none" {
		writeJSON(w, http.StatusOK, checkHostResponse{Reason: "NotFilteredNotFound"})
		return
	}
	response := checkHostResponse{Reason: "FilteredBlackList"}
	if match.Verdict.String() == "allow" {
		response.Reason = "NotFilteredWhiteList"
	}
	rule := checkHostRuleJSON{Text: match.Rule}
	if id, err := strconv.ParseInt(match.ListID, 10, 64); err == nil && id > 0 {
		rule.FilterListID = id
		response.FilterID = id
		response.Rule = match.Rule
	}
	response.Rules = []checkHostRuleJSON{rule}
	writeJSON(w, http.StatusOK, response)
}

func validFilterURL(rawURL string) bool {
	if rawURL == "" || len(rawURL) > 2048 {
		return false
	}
	if strings.ContainsAny(rawURL, " \t\r\n\x00") {
		return false
	}
	// Local userfilter files are absolute paths and are never downloaded.
	if strings.HasPrefix(rawURL, "/") {
		return true
	}
	// Remote subscriptions must be https; plain http, file:// and friends are
	// rejected. internal/fetcher re-checks the scheme and the host policy
	// before anything is downloaded.
	u, err := url.Parse(rawURL)
	if err != nil || u.Opaque != "" || u.Hostname() == "" || u.User != nil {
		return false
	}
	return strings.EqualFold(u.Scheme, "https")
}

func writeStoreError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, config.ErrFilterNotFound):
		writeError(w, http.StatusNotFound, err.Error())
	case errors.Is(err, config.ErrFilterExists):
		writeError(w, http.StatusConflict, err.Error())
	default:
		writeError(w, http.StatusBadRequest, err.Error())
	}
}
