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
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
)

type filterJSON struct {
	ID             int64  `json:"id"`
	Name           string `json:"name"`
	URL            string `json:"url"`
	Enabled        bool   `json:"enabled"`
	RulesCount     int    `json:"rules_count"`
	DuplicateRules int    `json:"duplicate_rules,omitempty"`
	LastUpdated    string `json:"last_updated,omitempty"`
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
	RewriteFilters   []filterJSON `json:"rewrite_filters"`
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
			ID:             list.ID,
			Name:           list.Name,
			URL:            list.URL,
			Enabled:        list.Enabled,
			RulesCount:     list.RulesCount,
			DuplicateRules: list.DuplicateRules,
			Status:         list.Status,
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
		RewriteFilters:   filtersToJSON(cfg.RewriteFilters),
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

func resolveListKind(kind string, whitelist bool) (string, bool) {
	switch strings.ToLower(strings.TrimSpace(kind)) {
	case "":
		if whitelist {
			return config.ListAllow, true
		}
		return config.ListBlock, true
	case config.ListBlock:
		return config.ListBlock, true
	case config.ListAllow:
		return config.ListAllow, true
	case config.ListRewrite:
		return config.ListRewrite, true
	default:
		return "", false
	}
}

type addFilterRequest struct {
	Name      string `json:"name"`
	URL       string `json:"url"`
	Whitelist bool   `json:"whitelist"`
	Kind      string `json:"kind"`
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
	listKind, ok := resolveListKind(req.Kind, req.Whitelist)
	if !ok {
		writeError(w, http.StatusBadRequest, "filter kind is invalid")
		return
	}

	var (
		added config.FilterList
		err   error
	)
	if config.IsRemoteURL(req.URL) {
		// Remote subscriptions are downloaded before they are registered: the
		// AdGuard Home contract is that a broken list is not added at all.
		added, err = s.opts.Store.AddRemoteFilterKind(r.Context(), req.Name, req.URL, listKind)
	} else {
		added, err = s.opts.Store.AddFilterKind(req.Name, req.URL, listKind)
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
		"whitelist":    listKind == config.ListAllow,
		"kind":         listKind,
		"rules_count":  entry.RulesCount,
		"last_updated": entry.LastUpdated,
	})
}

type filterURLRequest struct {
	URL       string `json:"url"`
	Whitelist bool   `json:"whitelist"`
	Kind      string `json:"kind"`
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
	listKind, ok := resolveListKind(req.Kind, req.Whitelist)
	if !ok {
		writeError(w, http.StatusBadRequest, "filter kind is invalid")
		return
	}
	if err := s.opts.Store.RemoveFilterKind(req.URL, listKind); err != nil {
		writeStoreError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

type setFilterRequest struct {
	URL       string `json:"url"`
	Whitelist bool   `json:"whitelist"`
	Kind      string `json:"kind"`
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
	listKind, ok := resolveListKind(req.Kind, req.Whitelist)
	if !ok {
		writeError(w, http.StatusBadRequest, "filter kind is invalid")
		return
	}
	update := config.FilterUpdate{
		Name:    strings.TrimSpace(req.Data.Name),
		URL:     strings.TrimSpace(req.Data.URL),
		Enabled: req.Data.Enabled,
	}
	if err := s.opts.Store.UpdateFilterKind(req.URL, listKind, update); err != nil {
		writeStoreError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

type refreshFilterRequest struct {
	Whitelist *bool  `json:"whitelist"`
	Kind      string `json:"kind"`
}

// refreshConcurrency bounds parallel subscription downloads per refresh.
const refreshConcurrency = 4

type refreshResponse struct {
	Updated     int               `json:"updated"`
	NotModified int               `json:"not_modified,omitempty"`
	Errors      map[string]string `json:"errors,omitempty"`
}

func resolveRefreshKind(kind string, whitelist bool) (string, bool) {
	if strings.EqualFold(strings.TrimSpace(kind), config.ListAll) {
		return config.ListAll, true
	}
	return resolveListKind(kind, whitelist)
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
	listKind, ok := resolveRefreshKind(req.Kind, whitelist)
	if !ok {
		writeError(w, http.StatusBadRequest, "filter kind is invalid")
		return
	}
	report, err := s.opts.Store.RefreshRemoteKind(r.Context(), listKind, refreshConcurrency)
	if err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, refreshResponse{
		Updated:     report.Updated,
		NotModified: report.NotModified,
		Errors:      report.Failures,
	})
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

type setAppRulesRequest struct {
	UID     uint32    `json:"uid"`
	Package string    `json:"package,omitempty"`
	Rules   *[]string `json:"rules"`
}

func (s *Server) handleFilteringAppRulesGet(w http.ResponseWriter, r *http.Request) {
	snap := s.opts.Store.Snapshot()
	appRules := snap.AppRules
	if appRules == nil {
		appRules = map[string][]string{}
	}
	resp := map[string]any{"app_rules": appRules}
	if len(snap.AppRulePackages) > 0 {
		resp["app_rule_packages"] = snap.AppRulePackages
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) handleFilteringSetAppRules(w http.ResponseWriter, r *http.Request) {
	var req setAppRulesRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid app rules: "+err.Error())
		return
	}
	if req.UID == 0 {
		writeError(w, http.StatusBadRequest, "positive uid is required")
		return
	}
	if req.Rules == nil {
		writeError(w, http.StatusBadRequest, "rules is required")
		return
	}
	if len(*req.Rules) > 2000 {
		writeError(w, http.StatusBadRequest, "too many rules for one app")
		return
	}
	total := 0
	for _, line := range *req.Rules {
		total += len(line)
		if total > 64*1024 {
			writeError(w, http.StatusBadRequest, "app rules payload is too large")
			return
		}
	}
	if err := s.opts.Store.SetAppRulesWithPackage(req.UID, req.Package, *req.Rules); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":          true,
		"uid":         req.UID,
		"rules_count": s.opts.Store.RuleCount(),
	})
}

type checkHostRuleJSON struct {
	Text         string `json:"text"`
	FilterListID int64  `json:"filter_list_id"`
}

type checkHostTypeResultJSON struct {
	QType        string `json:"qtype"`
	Reason       string `json:"reason"`
	Rule         string `json:"rule,omitempty"`
	FilterListID int64  `json:"filter_list_id,omitempty"`
}

type checkHostOtherTypeRuleJSON struct {
	Text         string `json:"text"`
	FilterListID int64  `json:"filter_list_id,omitempty"`
	Verdict      string `json:"verdict"`
	Auxiliary    bool   `json:"auxiliary"`
}

type checkHostResponse struct {
	QType         string                      `json:"qtype,omitempty"`
	Reason        string                      `json:"reason"`
	Rule          string                      `json:"rule,omitempty"`
	FilterID      int64                       `json:"filter_id,omitempty"`
	IPAddrs       []string                    `json:"ip_addrs,omitempty"`
	Rules         []checkHostRuleJSON         `json:"rules,omitempty"`
	TypeResults   []checkHostTypeResultJSON   `json:"type_results,omitempty"`
	OtherTypeRule *checkHostOtherTypeRuleJSON `json:"other_type_rule,omitempty"`
}

var defaultCheckQTypes = []struct {
	name  string
	qtype uint16
}{
	{name: "A", qtype: dns.TypeA},
	{name: "AAAA", qtype: dns.TypeAAAA},
	{name: "HTTPS", qtype: dns.TypeHTTPS},
}

func checkHostReason(match rules.Result) (reason string, filterID int64) {
	switch match.Verdict {
	case rules.VerdictBlock:
		reason = "FilteredBlackList"
	case rules.VerdictAllow:
		reason = "NotFilteredWhiteList"
	default:
		return "NotFilteredNotFound", 0
	}
	if id, err := strconv.ParseInt(match.ListID, 10, 64); err == nil && id > 0 {
		filterID = id
	}
	return reason, filterID
}

func formatRewriteOutcome(rw rules.RewriteResult) (id int64, ips []string) {
	if parsed, err := strconv.ParseInt(rw.ListID, 10, 64); err == nil && parsed > 0 {
		id = parsed
	}
	if rw.Rcode != dns.RcodeSuccess {
		if label := dns.RcodeToString[rw.Rcode]; label != "" {
			return id, []string{label}
		}
		return id, nil
	}
	if rw.NoData {
		return id, []string{"NODATA"}
	}
	ips = make([]string, 0, len(rw.IPv4)+len(rw.IPv6))
	for _, ip := range rw.IPv4 {
		ips = append(ips, ip.String())
	}
	for _, ip := range rw.IPv6 {
		ips = append(ips, ip.String())
	}
	return id, ips
}

func checkHostOutcome(engine *rules.Engine, uid uint32, name string, qtype uint16) (reason string, rule string, filterID int64, ipAddrs []string) {
	match := engine.MatchForUID(uid, name, qtype)
	isRWType := qtype == dns.TypeA || qtype == dns.TypeAAAA || qtype == dns.TypeHTTPS || qtype == dns.TypeSVCB
	rw := engine.MatchRewriteForUID(uid, name, qtype)
	rwApplicable := rw.Matched && (rw.Rcode != dns.RcodeSuccess || rw.NoData || isRWType)

	if rwApplicable && rw.OverridesBlock(match) {
		id, ips := formatRewriteOutcome(rw)
		return "Rewrite", rw.Rule, id, ips
	}
	if match.Verdict == rules.VerdictBlock {
		r, id := checkHostReason(match)
		return r, match.Rule, id, nil
	}
	if rwApplicable {
		id, ips := formatRewriteOutcome(rw)
		return "Rewrite", rw.Rule, id, ips
	}
	r, id := checkHostReason(match)
	return r, match.Rule, id, nil
}

func buildCheckHostResponseFromOutcome(reason, rule string, id int64, ipAddrs []string) checkHostResponse {
	resp := checkHostResponse{Reason: reason, IPAddrs: ipAddrs}
	if reason == "NotFilteredNotFound" {
		return resp
	}
	entry := checkHostRuleJSON{Text: rule, FilterListID: id}
	if id > 0 {
		resp.FilterID = id
		resp.Rule = rule
	}
	resp.Rules = []checkHostRuleJSON{entry}
	return resp
}

// handleFilteringCheckHost implements the read-only domain lookup the WebUI
// uses. Without qtype it keeps top-level TypeA semantics for backwards
// compatibility while returning independent per-type results for A, AAAA and
// HTTPS (never OR-merged). With an explicit qtype it evaluates only that type.
func (s *Server) handleFilteringCheckHost(w http.ResponseWriter, r *http.Request) {
	name := strings.TrimSpace(r.URL.Query().Get("name"))
	name = strings.TrimSuffix(name, ".")
	if name == "" || len(name) > 253 || strings.ContainsAny(name, " \t\r\n\x00/") {
		writeError(w, http.StatusBadRequest, "invalid domain name")
		return
	}
	rawQType := strings.TrimSpace(r.URL.Query().Get("qtype"))
	var explicitQType uint16
	var explicitQTypeName string
	if rawQType != "" {
		explicitQTypeName = strings.ToUpper(rawQType)
		qt, ok := dns.StringToType[explicitQTypeName]
		if !ok || qt == 0 {
			writeError(w, http.StatusBadRequest, "invalid DNS query type")
			return
		}
		explicitQType = qt
	}

	rawUID := strings.TrimSpace(r.URL.Query().Get("uid"))
	var clientUID uint32
	if rawUID != "" {
		parsed, err := strconv.ParseUint(rawUID, 10, 32)
		if err != nil {
			writeError(w, http.StatusBadRequest, "invalid uid")
			return
		}
		clientUID = uint32(parsed)
	}

	engine := s.opts.Store.Engine()
	if explicitQType != 0 {
		if engine == nil {
			writeJSON(w, http.StatusOK, checkHostResponse{QType: explicitQTypeName, Reason: "NotFilteredNotFound"})
			return
		}
		reason, rule, id, ips := checkHostOutcome(engine, clientUID, name, explicitQType)
		resp := buildCheckHostResponseFromOutcome(reason, rule, id, ips)
		resp.QType = explicitQTypeName
		writeJSON(w, http.StatusOK, resp)
		return
	}

	if engine == nil {
		results := make([]checkHostTypeResultJSON, 0, len(defaultCheckQTypes))
		for _, qt := range defaultCheckQTypes {
			results = append(results, checkHostTypeResultJSON{QType: qt.name, Reason: "NotFilteredNotFound"})
		}
		writeJSON(w, http.StatusOK, checkHostResponse{Reason: "NotFilteredNotFound", TypeResults: results})
		return
	}

	typeResults := make([]checkHostTypeResultJSON, 0, len(defaultCheckQTypes))
	var reasonA, ruleA string
	var idA int64
	var ipsA []string
	allNone := true
	for _, qt := range defaultCheckQTypes {
		reason, rule, id, ips := checkHostOutcome(engine, clientUID, name, qt.qtype)
		if qt.qtype == dns.TypeA {
			reasonA, ruleA, idA, ipsA = reason, rule, id, ips
		}
		if reason != "NotFilteredNotFound" {
			allNone = false
		}
		typeResults = append(typeResults, checkHostTypeResultJSON{
			QType:        qt.name,
			Reason:       reason,
			Rule:         rule,
			FilterListID: id,
		})
	}
	resp := buildCheckHostResponseFromOutcome(reasonA, ruleA, idA, ipsA)
	resp.TypeResults = typeResults
	// qtype=0 ignores $dnstype filters; use it strictly as an auxiliary hint
	// when A/AAAA/HTTPS all missed so non-standard types (e.g. TXT) remain
	// visible without misreporting TypeA as blocked.
	if allNone {
		if anyMatch := engine.MatchForUID(clientUID, name, 0); anyMatch.Verdict != rules.VerdictNone {
			_, id := checkHostReason(anyMatch)
			resp.OtherTypeRule = &checkHostOtherTypeRuleJSON{
				Text:         anyMatch.Rule,
				FilterListID: id,
				Verdict:      anyMatch.Verdict.String(),
				Auxiliary:    true,
			}
		}
	}
	writeJSON(w, http.StatusOK, resp)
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
