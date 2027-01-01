package api

import (
	"encoding/json"
	"fmt"
	"net/http"
	"strconv"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
)

type queryLogQuestionJSON struct {
	Name  string `json:"name"`
	Type  string `json:"type"`
	Class string `json:"class"`
}

type queryLogRuleJSON struct {
	Text         string `json:"text"`
	FilterListID int64  `json:"filter_list_id"`
}

type queryLogEntryJSON struct {
	Answer      []any                `json:"answer,omitempty"`
	Client      string               `json:"client,omitempty"`
	ClientUID   int                  `json:"client_uid,omitempty"`
	ClientProto string               `json:"client_proto,omitempty"`
	ElapsedMS   string               `json:"elapsedMs,omitempty"`
	Question    queryLogQuestionJSON `json:"question"`
	Reason      string               `json:"reason"`
	Rule        string               `json:"rule,omitempty"`
	Rules       []queryLogRuleJSON   `json:"rules,omitempty"`
	Status      string               `json:"status"`
	Time        string               `json:"time"`
	Upstream    string               `json:"upstream,omitempty"`
	FilterID    int64                `json:"filterId,omitempty"`
	CNAME       string               `json:"cname,omitempty"`
	Source      string               `json:"source,omitempty"`
}

type queryLogResponse struct {
	Oldest string              `json:"oldest"`
	Data   []queryLogEntryJSON `json:"data"`
}

func (s *Server) handleQueryLog(w http.ResponseWriter, r *http.Request) {
	values := r.URL.Query()
	limit := parsePositiveInt(values.Get("limit"), 1000, 10000)
	offset := parsePositiveInt(values.Get("offset"), 0, 1<<30)
	query := querylog.Query{
		Search: values.Get("search"),
		Limit:  limit,
		Offset: offset,
	}
	if rawVerdict := values.Get("verdict"); rawVerdict != "" {
		verdict, ok := querylog.ParseVerdictFilter(rawVerdict)
		if !ok {
			writeError(w, http.StatusBadRequest, "invalid verdict filter")
			return
		}
		query.Verdict = verdict
	}
	if rawUID := values.Get("uid"); rawUID != "" {
		uid, err := strconv.Atoi(rawUID)
		if err != nil || uid <= 0 {
			writeError(w, http.StatusBadRequest, "invalid uid filter")
			return
		}
		query.UID = uid
	}
	if cursor := values.Get("older_than"); cursor != "" {
		if ts, err := parseCursor(cursor); err == nil {
			query.OlderThan = ts
		}
	}

	entries := s.opts.QueryLog.Entries(query)
	data := make([]queryLogEntryJSON, 0, len(entries))
	for _, entry := range entries {
		data = append(data, queryLogEntryToJSON(entry))
	}
	oldest := ""
	if len(entries) > 0 {
		oldest = entries[len(entries)-1].Time.UTC().Format(time.RFC3339Nano)
	}
	writeJSON(w, http.StatusOK, queryLogResponse{Oldest: oldest, Data: data})
}

func queryLogEntryToJSON(entry querylog.Entry) queryLogEntryJSON {
	out := queryLogEntryJSON{
		Client:      entry.ClientIP,
		ClientUID:   entry.ClientUID,
		ClientProto: entry.Proto,
		Question: queryLogQuestionJSON{
			Name:  entry.QName,
			Type:  typeName(entry.QType),
			Class: "IN",
		},
		Status:   rcodeName(entry.RCode),
		Time:     entry.Time.UTC().Format(time.RFC3339Nano),
		Upstream: entry.Upstream,
		CNAME:    entry.CNAME,
		Source:   entry.Source,
	}
	if entry.DurationMS > 0 {
		out.ElapsedMS = strconv.FormatInt(entry.DurationMS, 10)
	}
	switch {
	case entry.Source == "sni":
		out.Reason = "SNI"
	case entry.Verdict == querylog.VerdictBlocked:
		out.Reason = "FilteredBlackList"
	case entry.Upstream == "rewrite":
		out.Reason = "Rewrite"
	case entry.Rule == "dns-rebind-guard":
		out.Reason = "NotFilteredNotFound"
	case entry.Verdict != querylog.VerdictBlocked && entry.Rule != "":
		out.Reason = "NotFilteredWhiteList"
	default:
		out.Reason = "NotFilteredNotFound"
	}
	if entry.Rule != "" {
		out.Rule = entry.Rule
		rule := queryLogRuleJSON{Text: entry.Rule}
		if id, err := strconv.ParseInt(entry.ListID, 10, 64); err == nil && id > 0 {
			rule.FilterListID = id
			out.FilterID = id
		}
		out.Rules = []queryLogRuleJSON{rule}
	}
	return out
}

func typeName(qtype uint16) string {
	if name, ok := dns.TypeToString[qtype]; ok {
		return name
	}
	return fmt.Sprintf("TYPE%d", qtype)
}

func rcodeName(rcode int) string {
	if name, ok := dns.RcodeToString[rcode]; ok {
		return name
	}
	return fmt.Sprintf("RCODE%d", rcode)
}

func parsePositiveInt(raw string, fallback, max int) int {
	if raw == "" {
		return fallback
	}
	n, err := strconv.Atoi(raw)
	if err != nil || n < 0 {
		return fallback
	}
	if n > max {
		return max
	}
	return n
}

func parseCursor(raw string) (time.Time, error) {
	for _, layout := range []string{time.RFC3339Nano, time.RFC3339, "2006-01-02T15:04:05.999999999Z07:00"} {
		if ts, err := time.Parse(layout, raw); err == nil {
			return ts, nil
		}
	}
	return time.Time{}, fmt.Errorf("invalid cursor %q", raw)
}

type queryLogConfigJSON struct {
	Enabled           bool     `json:"enabled"`
	Interval          uint64   `json:"interval"`
	AnonymizeClientIP bool     `json:"anonymize_client_ip"`
	Ignored           []string `json:"ignored"`
}

func queryLogConfigFrom(cfg config.QueryLog) queryLogConfigJSON {
	ignored := cfg.Ignored
	if ignored == nil {
		ignored = []string{}
	}
	interval := cfg.Interval
	if interval == 0 {
		interval = 86400000
	}
	return queryLogConfigJSON{
		Enabled:           cfg.Enabled,
		Interval:          interval,
		AnonymizeClientIP: cfg.AnonymizeClientIP,
		Ignored:           append([]string{}, ignored...),
	}
}

func (s *Server) handleQueryLogConfigGet(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, queryLogConfigFrom(s.opts.Store.Snapshot().QueryLog))
}

type queryLogConfigRequest struct {
	Enabled           *bool     `json:"enabled"`
	Interval          *uint64   `json:"interval"`
	AnonymizeClientIP *bool     `json:"anonymize_client_ip"`
	Ignored           *[]string `json:"ignored"`
}

func (s *Server) handleQueryLogConfigPost(w http.ResponseWriter, r *http.Request) {
	var req queryLogConfigRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid query log configuration: "+err.Error())
		return
	}
	update := config.QueryLogUpdate{
		Enabled:           req.Enabled,
		Interval:          req.Interval,
		AnonymizeClientIP: req.AnonymizeClientIP,
		Ignored:           req.Ignored,
	}
	if err := s.applyQueryLog(update); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, queryLogConfigFrom(s.opts.Store.Snapshot().QueryLog))
}

// handleQueryLogConfigUpdate implements the AdGuard Home
// PUT /control/querylog/config/update contract: unknown fields sent by newer
// clients are tolerated and only the known settings are applied.
func (s *Server) handleQueryLogConfigUpdate(w http.ResponseWriter, r *http.Request) {
	var raw map[string]json.RawMessage
	if err := decodeOptional(w, r, &raw, false); err != nil {
		writeError(w, http.StatusBadRequest, "invalid query log configuration: "+err.Error())
		return
	}
	if raw == nil {
		raw = map[string]json.RawMessage{}
	}
	update := config.QueryLogUpdate{}
	if value, ok := raw["enabled"]; ok {
		var v bool
		if err := json.Unmarshal(value, &v); err != nil {
			writeError(w, http.StatusBadRequest, "invalid enabled value")
			return
		}
		update.Enabled = &v
	}
	if value, ok := raw["interval"]; ok {
		var v uint64
		if err := json.Unmarshal(value, &v); err != nil {
			writeError(w, http.StatusBadRequest, "invalid interval value")
			return
		}
		update.Interval = &v
	}
	if value, ok := raw["anonymize_client_ip"]; ok {
		var v bool
		if err := json.Unmarshal(value, &v); err != nil {
			writeError(w, http.StatusBadRequest, "invalid anonymize_client_ip value")
			return
		}
		update.AnonymizeClientIP = &v
	}
	if value, ok := raw["ignored"]; ok {
		var v []string
		if err := json.Unmarshal(value, &v); err != nil || v == nil {
			writeError(w, http.StatusBadRequest, "invalid ignored domains")
			return
		}
		update.Ignored = &v
	}
	if err := s.applyQueryLog(update); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, queryLogConfigFrom(s.opts.Store.Snapshot().QueryLog))
}

func (s *Server) handleQueryLogClear(w http.ResponseWriter, r *http.Request) {
	s.opts.QueryLog.Clear()
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

func (s *Server) applyQueryLog(update config.QueryLogUpdate) error {
	if err := s.opts.Store.SetQueryLog(update); err != nil {
		return err
	}
	cfg := s.opts.Store.Snapshot().QueryLog
	s.opts.QueryLog.Configure(querylog.Settings{
		Enabled:           cfg.Enabled,
		AnonymizeClientIP: cfg.AnonymizeClientIP,
		Ignored:           cfg.Ignored,
	})
	return nil
}
