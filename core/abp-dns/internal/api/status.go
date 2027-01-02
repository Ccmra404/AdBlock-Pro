package api

import (
	"net"
	"net/http"
	"strconv"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
)

// APIVersion identifies the control API contract shared between abp-dns and clients.
const APIVersion = 1

var apiCapabilities = []string{
	"verdict_filter",
	"querylog_config",
	"querylog_clear",
	"filtering_status",
	"check_host",
	"network_reset",
	"duplicate_rules",
	"filter_hits",
	"aaaa_ipv4_preferred",
	"upstream_health",
	"top_blocked_uids",
	"dns_info",
	"test_upstream_dns",
	"retry_storms",
	"app_rules",
	"app_rule_packages",
	"badfilter",
	"dnsrewrite",
	"sni_block",
	"self_check",
	"split_dns",
}

func currentCapabilities() []string {
	return append([]string(nil), apiCapabilities...)
}

type statusResponse struct {
	APIVersion        int      `json:"api_version"`
	Capabilities      []string `json:"capabilities"`
	DNSAddresses      []string `json:"dns_addresses"`
	DNSPort           int      `json:"dns_port"`
	HTTPPort          int      `json:"http_port"`
	ProtectionEnabled bool     `json:"protection_enabled"`
	FilteringEnabled  bool     `json:"filtering_enabled"`
	QueryLogEnabled   bool     `json:"query_log_enabled"`
	Running           bool     `json:"running"`
	Version           string   `json:"version"`
	Engine            string   `json:"engine"`
	DuplicateRules    int      `json:"duplicate_rules"`
}

func (s *Server) handleStatus(w http.ResponseWriter, r *http.Request) {
	cfg := s.opts.Store.Snapshot()
	host, port := splitHostPort(cfg.DNS.ListenUDP, 53)
	_, httpPort := splitHostPort(s.opts.Listen, 3000)
	writeJSON(w, http.StatusOK, statusResponse{
		APIVersion:        APIVersion,
		Capabilities:      currentCapabilities(),
		DNSAddresses:      []string{host},
		DNSPort:           port,
		HTTPPort:          httpPort,
		ProtectionEnabled: cfg.FilteringEnabled,
		FilteringEnabled:  cfg.FilteringEnabled,
		QueryLogEnabled:   cfg.QueryLog.Enabled,
		Running:           true,
		Version:           s.opts.Version,
		Engine:            EngineName,
		DuplicateRules:    s.opts.Store.Engine().DuplicateCount(),
	})
}

type healthResponse struct {
	APIVersion int    `json:"api_version"`
	Status     string `json:"status"`
	Engine     string `json:"engine"`
	Version    string `json:"version"`
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, healthResponse{APIVersion: APIVersion, Status: "ok", Engine: EngineName, Version: s.opts.Version})
}

type nativeStatusResponse struct {
	APIVersion       int             `json:"api_version"`
	Capabilities     []string        `json:"capabilities"`
	Engine           string          `json:"engine"`
	DisplayName      string          `json:"display_name"`
	Version          string          `json:"version"`
	UptimeSeconds    int64           `json:"uptime_seconds"`
	Rules            int             `json:"rules"`
	DuplicateRules   int             `json:"duplicate_rules"`
	CacheEntries     int             `json:"cache_entries"`
	FilteringEnabled bool            `json:"filtering_enabled"`
	QueryLogEnabled  bool            `json:"querylog_enabled"`
	RSSBytes         uint64          `json:"rss_bytes"`
	DNS              nativeDNSStatus           `json:"dns"`
	UpstreamHealth   []upstream.EndpointHealth `json:"upstream_health,omitempty"`
	Queries          nativeQueryStat           `json:"queries"`
}

type nativeDNSStatus struct {
	ListenUDP    string   `json:"listen_udp"`
	Upstream     []string `json:"upstream_dns"`
	Bootstrap    []string `json:"bootstrap_dns"`
	Fallback     []string `json:"fallback_dns"`
	UpstreamMode string   `json:"upstream_mode"`
}

type nativeQueryStat struct {
	Total         uint64  `json:"total"`
	Blocked       uint64  `json:"blocked"`
	Allowed       uint64  `json:"allowed"`
	AvgDurationMS float64 `json:"avg_duration_ms"`
}

func (s *Server) handleNativeStatus(w http.ResponseWriter, r *http.Request) {
	cfg := s.opts.Store.Snapshot()
	stats := s.opts.QueryLog.Stats()
	writeJSON(w, http.StatusOK, nativeStatusResponse{
		APIVersion:       APIVersion,
		Capabilities:     currentCapabilities(),
		Engine:           EngineName,
		DisplayName:      DisplayName,
		Version:          s.opts.Version,
		UptimeSeconds:    int64(time.Since(s.started) / time.Second),
		Rules:            s.opts.Store.RuleCount(),
		DuplicateRules:   s.opts.Store.Engine().DuplicateCount(),
		CacheEntries:     s.cacheLen(),
		FilteringEnabled: cfg.FilteringEnabled,
		QueryLogEnabled:  cfg.QueryLog.Enabled,
		RSSBytes:         readRSSBytes(),
		DNS: nativeDNSStatus{
			ListenUDP:    cfg.DNS.ListenUDP,
			Upstream:     cfg.DNS.Upstream,
			Bootstrap:    cfg.DNS.Bootstrap,
			Fallback:     cfg.DNS.Fallback,
			UpstreamMode: cfg.DNS.UpstreamMode,
		},
		UpstreamHealth: s.upstreamHealth(),
		Queries: nativeQueryStat{
			Total:         stats.Total,
			Blocked:       stats.Blocked,
			Allowed:       stats.Allowed,
			AvgDurationMS: stats.AvgDurationMS,
		},
	})
}

type topUIDJSON struct {
	UID   int    `json:"uid"`
	Count uint64 `json:"count"`
}

type retryStormJSON struct {
	UID           int    `json:"uid,omitempty"`
	Domain        string `json:"domain"`
	Count         uint64 `json:"count"`
	WindowSeconds int    `json:"window_seconds"`
}

type statsResponse struct {
	TimeUnits               string            `json:"time_units"`
	TopQueriedDomains       []any             `json:"top_queried_domains"`
	TopBlockedDomains       []any             `json:"top_blocked_domains"`
	TopBlockedUIDs          []topUIDJSON      `json:"top_blocked_uids,omitempty"`
	RetryStorms             []retryStormJSON  `json:"retry_storms,omitempty"`
	TopClients              []any             `json:"top_clients"`
	DNSQueries              []uint64          `json:"dns_queries"`
	BlockedFiltering        []uint64          `json:"blocked_filtering"`
	NumDNSQueries           uint64            `json:"num_dns_queries"`
	NumBlockedFiltering     uint64            `json:"num_blocked_filtering"`
	NumReplacedSafebrowsing int               `json:"num_replaced_safebrowsing"`
	NumReplacedParental     int               `json:"num_replaced_parental"`
	AvgProcessingTime       float64           `json:"avg_processing_time"`
	UnblockedSDKCounts      map[string]uint64 `json:"unblocked_sdk_counts,omitempty"`
	FilterHits              map[string]uint64 `json:"filter_hits,omitempty"`
}

func uidCountsJSON(entries []querylog.UIDCount) []topUIDJSON {
	if len(entries) == 0 {
		return nil
	}
	out := make([]topUIDJSON, 0, len(entries))
	for _, entry := range entries {
		out = append(out, topUIDJSON{UID: entry.UID, Count: entry.Count})
	}
	return out
}

func retryStormsJSON(entries []querylog.RetryStorm) []retryStormJSON {
	if len(entries) == 0 {
		return nil
	}
	out := make([]retryStormJSON, 0, len(entries))
	for _, entry := range entries {
		out = append(out, retryStormJSON{
			UID:           entry.UID,
			Domain:        entry.Domain,
			Count:         entry.Count,
			WindowSeconds: entry.WindowSeconds,
		})
	}
	return out
}

func (s *Server) handleStats(w http.ResponseWriter, r *http.Request) {
	stats := s.opts.QueryLog.Stats()
	// The WebUI sums the two series if the scalar fields are missing, so both
	// are provided: a 24 bucket series and the cumulative totals.
	series := make([]uint64, 24)
	blockedSeries := make([]uint64, 24)
	series[23] = stats.Total
	blockedSeries[23] = stats.Blocked
	writeJSON(w, http.StatusOK, statsResponse{
		TimeUnits:               "seconds",
		TopQueriedDomains:       domainCountsJSON(s.opts.QueryLog.TopQueried(20)),
		TopBlockedDomains:       domainCountsJSON(s.opts.QueryLog.TopBlocked(20)),
		TopBlockedUIDs:          uidCountsJSON(s.opts.QueryLog.TopBlockedUIDs(20)),
		RetryStorms:             retryStormsJSON(s.opts.QueryLog.RetryStorms(time.Now(), 5)),
		TopClients:              []any{},
		DNSQueries:              series,
		BlockedFiltering:        blockedSeries,
		NumDNSQueries:           stats.Total,
		NumBlockedFiltering:     stats.Blocked,
		NumReplacedSafebrowsing: 0,
		NumReplacedParental:     0,
		AvgProcessingTime:       stats.AvgDurationMS / 1000,
		UnblockedSDKCounts:      s.opts.QueryLog.UnblockedSDKCounts(),
		FilterHits:              s.opts.QueryLog.FilterHits(),
	})
}

func (s *Server) handleCacheClear(w http.ResponseWriter, r *http.Request) {
	if s.opts.ClearCache != nil {
		s.opts.ClearCache()
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

// handleStatsReset zeroes the cumulative query counters. Unlike the query log
// clear endpoint it also resets the persisted stats.json so a restart does not
// bring the old totals back.
func (s *Server) handleStatsReset(w http.ResponseWriter, r *http.Request) {
	if s.opts.StatsReset != nil {
		if err := s.opts.StatsReset(); err != nil {
			writeError(w, http.StatusInternalServerError, "reset statistics: "+err.Error())
			return
		}
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

func (s *Server) cacheLen() int {
	if s.opts.CacheLen == nil {
		return 0
	}
	return s.opts.CacheLen()
}

func (s *Server) upstreamHealth() []upstream.EndpointHealth {
	if s.opts.UpstreamHealth == nil {
		return nil
	}
	return s.opts.UpstreamHealth()
}

// domainCountsJSON renders the top-domain ranking in the AdGuard Home wire
// format: [{"example.com": 12}, ...].
func domainCountsJSON(counts []querylog.DomainCount) []any {
	out := make([]any, 0, len(counts))
	for _, item := range counts {
		out = append(out, map[string]uint64{item.Domain: item.Count})
	}
	return out
}

func splitHostPort(addr string, defaultPort int) (string, int) {
	host, port, err := net.SplitHostPort(addr)
	if err != nil {
		return addr, defaultPort
	}
	n, err := strconv.Atoi(port)
	if err != nil {
		return host, defaultPort
	}
	return host, n
}
