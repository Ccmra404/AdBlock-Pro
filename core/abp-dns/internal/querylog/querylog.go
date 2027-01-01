// Package querylog implements the in-memory DNS query log used by abp-dns.
//
// The log is a fixed-size ring buffer: it never touches the disk and keeps the
// newest entries, overwriting the oldest once the capacity is reached. It is
// safe for concurrent use.
package querylog

import (
	"encoding/json"
	"fmt"
	"net"
	"os"
	"sort"
	"strings"
	"sync"
	"time"
)

// Verdict is the filtering outcome recorded for a query.
type Verdict string

const (
	// VerdictAll matches every entry when used as a Query.Verdict filter.
	VerdictAll Verdict = "all"
	// VerdictAllowed marks a query that was not blocked.
	VerdictAllowed Verdict = "allowed"
	// VerdictBlocked marks a query that was blocked by a rule.
	VerdictBlocked Verdict = "blocked"
	// VerdictWhitelisted filters for queries explicitly allowed by a whitelist rule.
	VerdictWhitelisted Verdict = "whitelisted"
	// VerdictRewritten filters for queries answered by a local DNS rewrite rule.
	VerdictRewritten Verdict = "rewritten"
)

// ParseVerdictFilter validates and normalizes a query verdict filter value.
// Empty values and "all" normalize to "" (no filtering).
func ParseVerdictFilter(raw string) (Verdict, bool) {
	switch Verdict(strings.ToLower(strings.TrimSpace(raw))) {
	case "", VerdictAll:
		return "", true
	case VerdictBlocked:
		return VerdictBlocked, true
	case VerdictAllowed:
		return VerdictAllowed, true
	case VerdictWhitelisted:
		return VerdictWhitelisted, true
	case VerdictRewritten:
		return VerdictRewritten, true
	default:
		return "", false
	}
}

// DefaultCapacity is the ring buffer size used when New receives no size.
const DefaultCapacity = 2000

// MaxTrackedDomains bounds the per-domain query/block counters. When the map
// grows past this limit the least frequent domains are evicted.
const MaxTrackedDomains = 4096

// MaxTrackedFilters caps the distinct subscription IDs tracked in filterHits.
const MaxTrackedFilters = 256

// MaxTrackedUIDs caps the distinct Android app UIDs tracked in uidBlocked.
const MaxTrackedUIDs = 256

// DomainCount is one entry of the top-domains ranking.
type DomainCount struct {
	Domain string
	Count  uint64
}

// UIDCount is one entry of the top blocked apps (by client UID) ranking.
type UIDCount struct {
	UID   int
	Count uint64
}

// Entry is one query log record. It intentionally holds only primitives so
// that callers can copy it freely. ClientUID carries the owner UID of the
// querying socket when the transport can identify it (per-app TPROXY); zero is
// "unknown" and is omitted from the JSON so the WebUI can attribute a domain to
// an exact Android app.
type Entry struct {
	Time       time.Time `json:"time"`
	QName      string    `json:"qname"`
	QType      uint16    `json:"qtype"`
	ClientIP   string    `json:"client_ip,omitempty"`
	ClientUID  int       `json:"client_uid,omitempty"`
	Proto      string    `json:"proto,omitempty"`
	Verdict    Verdict   `json:"verdict"`
	Rule       string    `json:"rule,omitempty"`
	ListID     string    `json:"list_id,omitempty"`
	CNAME      string    `json:"cname,omitempty"`
	RCode      int       `json:"rcode"`
	DurationMS int64     `json:"duration_ms"`
	Upstream   string    `json:"upstream,omitempty"`
	// Source distinguishes DNS answers (empty or "dns") from observe-only
	// TLS SNI observations ("sni") recorded by the NFQUEUE sniffer.
	Source string `json:"source,omitempty"`
}

// Stats is a cumulative snapshot of the queries handled since the log was
// created (Clear does not reset it).
type Stats struct {
	Total         uint64
	Blocked       uint64
	Allowed       uint64
	Dropped       uint64
	AvgDurationMS float64
}

// Settings controls recording. Capacity is fixed at construction time.
type Settings struct {
	Enabled           bool
	AnonymizeClientIP bool
	Ignored           []string
}

// Query selects and pages entries. Zero values mean "no restriction".
type Query struct {
	Search    string
	Verdict   Verdict
	UID       int
	OlderThan time.Time
	Limit     int
	Offset    int
}

// Log is a concurrency-safe in-memory query log.
type Log struct {
	mu sync.RWMutex

	// saveMu serializes whole save operations (snapshot + file write) so that
	// snapshots always reach disk in the order they were taken. It is held
	// across the write, but never together with mu for longer than the snapshot
	// copy, keeping the hot statistics lock short.
	saveMu sync.Mutex

	// dirty is set whenever the in-memory counters change and cleared only
	// after a snapshot of the current week has reached disk. savedTotal stays
	// for observability, but the flag is what decides a save: comparing two
	// fields made "0 == 0" look persisted after a failed reset.
	dirty bool

	savedTotal    uint64
	savedWeek     string
	week          string
	weekCachedFor string
	weekStart     time.Time
	weekEnd       time.Time

	buf   []Entry
	start int
	n     int

	enabled   bool
	anonymize bool
	ignored   []string

	total       uint64
	blocked     uint64
	allowed     uint64
	dropped     uint64
	durationSum time.Duration

	queried        map[string]uint64
	blockedDomains map[string]uint64
	unblockedSDK   map[string]uint64
	filterHits     map[string]uint64
	uidBlocked     map[int]uint64
	storms         map[stormKey]*stormEntry
}

// New creates a log with the given ring capacity. A capacity <= 0 selects
// DefaultCapacity.
func New(capacity int) *Log {
	if capacity <= 0 {
		capacity = DefaultCapacity
	}
	return &Log{
		buf:            make([]Entry, capacity),
		queried:        make(map[string]uint64),
		blockedDomains: make(map[string]uint64),
		unblockedSDK:   make(map[string]uint64),
		filterHits:     make(map[string]uint64),
		uidBlocked:     make(map[int]uint64),
	}
}

// Configure updates the recording settings. Existing entries are kept.
func (l *Log) Configure(s Settings) {
	if l == nil {
		return
	}
	ignored := make([]string, 0, len(s.Ignored))
	for _, domain := range s.Ignored {
		domain = normalizeDomain(domain)
		if domain != "" {
			ignored = append(ignored, domain)
		}
	}

	l.mu.Lock()
	defer l.mu.Unlock()
	l.enabled = s.Enabled
	l.anonymize = s.AnonymizeClientIP
	l.ignored = ignored
}

// Enabled reports whether recording is currently enabled.
func (l *Log) Enabled() bool {
	if l == nil {
		return false
	}
	l.mu.RLock()
	defer l.mu.RUnlock()
	return l.enabled
}

// Add records e. It returns false when the entry was dropped because logging
// is disabled or its QNAME is ignored. The incoming entry is not modified.
func (l *Log) Add(e Entry) bool {
	if l == nil {
		return false
	}

	l.mu.Lock()
	defer l.mu.Unlock()
	l.ensureCurrentWeekLocked()
	if e.Verdict == "" {
		e.Verdict = VerdictAllowed
	}
	l.total++
	l.dirty = true
	if e.Verdict == VerdictBlocked {
		l.blocked++
	} else {
		l.allowed++
	}
	if l.queried == nil {
		l.queried = make(map[string]uint64)
	}
	if l.blockedDomains == nil {
		l.blockedDomains = make(map[string]uint64)
	}
	if l.unblockedSDK == nil {
		l.unblockedSDK = make(map[string]uint64)
	}
	if l.filterHits == nil {
		l.filterHits = make(map[string]uint64)
	}
	if l.uidBlocked == nil {
		l.uidBlocked = make(map[int]uint64)
	}
	if e.Source != "sni" {
		if id := strings.TrimSpace(e.ListID); id != "" {
			if _, exists := l.filterHits[id]; exists || len(l.filterHits) < MaxTrackedFilters {
				l.filterHits[id]++
			}
		}
		if e.Verdict == VerdictBlocked && e.ClientUID > 0 {
			if _, exists := l.uidBlocked[e.ClientUID]; exists || len(l.uidBlocked) < MaxTrackedUIDs {
				l.uidBlocked[e.ClientUID]++
			}
		}
	}
	// Per-domain counters feed /control/stats and stay active even when the
	// query log itself is disabled or the domain is ignored.
	if name := normalizeDomain(e.QName); name != "" {
		l.queried[name]++
		trimDomainCounters(l.queried)
		if e.Verdict == VerdictBlocked {
			l.blockedDomains[name]++
			trimDomainCounters(l.blockedDomains)
			if e.Source != "sni" {
				ts := e.Time
				if ts.IsZero() {
					ts = time.Now()
				}
				l.recordBlockedBurstLocked(ts, e.ClientUID, name)
			}
		} else if isCountableUnblockedSDK(e) {
			if cat := matchSDKCategory(name); cat != "" {
				l.unblockedSDK[cat]++
			}
		}
	}
	if e.DurationMS > 0 {
		l.durationSum += time.Duration(e.DurationMS) * time.Millisecond
	}
	if !l.enabled {
		l.dropped++
		return false
	}
	if l.isIgnored(e.QName) {
		l.dropped++
		return false
	}
	if e.Time.IsZero() {
		e.Time = time.Now()
	}
	if l.anonymize {
		e.ClientIP = AnonymizeIP(e.ClientIP)
	}

	if l.n < len(l.buf) {
		l.buf[(l.start+l.n)%len(l.buf)] = e
		l.n++
	} else {
		l.buf[l.start] = e
		l.start = (l.start + 1) % len(l.buf)
	}
	return true
}

// Entries returns matching entries newest first.
func (l *Log) Entries(q Query) []Entry {
	if l == nil {
		return nil
	}
	l.mu.RLock()
	defer l.mu.RUnlock()

	if q.Limit < 0 {
		q.Limit = 0
	}
	if q.Offset < 0 {
		q.Offset = 0
	}
	search := strings.ToLower(strings.TrimSpace(q.Search))
	verdict := Verdict(strings.ToLower(strings.TrimSpace(string(q.Verdict))))
	if verdict == VerdictAll {
		verdict = ""
	}
	out := make([]Entry, 0)
	skipped := 0
	for i := 0; i < l.n; i++ {
		idx := (l.start + l.n - 1 - i) % len(l.buf)
		e := l.buf[idx]
		if !q.OlderThan.IsZero() && !e.Time.Before(q.OlderThan) {
			continue
		}
		if verdict != "" && !matchesVerdict(e, verdict) {
			continue
		}
		if q.UID > 0 && e.ClientUID != q.UID {
			continue
		}
		if search != "" && !matches(e, search) {
			continue
		}
		if skipped < q.Offset {
			skipped++
			continue
		}
		out = append(out, e)
		if q.Limit > 0 && len(out) >= q.Limit {
			break
		}
	}
	return out
}

// Len reports the number of stored entries.
func (l *Log) Len() int {
	if l == nil {
		return 0
	}
	l.mu.RLock()
	defer l.mu.RUnlock()
	return l.n
}

// Cap reports the fixed ring buffer capacity.
func (l *Log) Cap() int {
	if l == nil {
		return 0
	}
	return len(l.buf)
}

// Clear removes every stored entry. Cumulative statistics are preserved.
func (l *Log) Clear() {
	if l == nil {
		return
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	l.start = 0
	l.n = 0
	for i := range l.buf {
		l.buf[i] = Entry{}
	}
}

// Stats returns a snapshot of the cumulative query counters.
func (l *Log) Stats() Stats {
	if l == nil {
		return Stats{}
	}
	l.mu.RLock()
	defer l.mu.RUnlock()
	if l.week != "" && l.week != isoWeekNow() {
		return Stats{}
	}
	stats := Stats{
		Total:   l.total,
		Blocked: l.blocked,
		Allowed: l.allowed,
		Dropped: l.dropped,
	}
	if l.total > 0 {
		stats.AvgDurationMS = float64(l.durationSum.Microseconds()) / 1000 / float64(l.total)
	}
	return stats
}

type persistedStats struct {
	Week       string            `json:"week,omitempty"`
	Total      uint64            `json:"total"`
	Blocked    uint64            `json:"blocked"`
	Allowed    uint64            `json:"allowed"`
	FilterHits map[string]uint64 `json:"filter_hits,omitempty"`
	UIDBlocked map[int]uint64    `json:"uid_blocked,omitempty"`
}

// isoWeekStart returns the local Monday 00:00 of the ISO week named by week
// ("2026-W50"). ok is false for an empty or malformed value.
func isoWeekStart(week string) (time.Time, bool) {
	var year, number int
	if _, err := fmt.Sscanf(week, "%d-W%d", &year, &number); err != nil {
		return time.Time{}, false
	}
	if number < 1 || number > 53 {
		return time.Time{}, false
	}
	// 4 January always falls in ISO week 1, and ISO weeks start on Monday.
	jan4 := time.Date(year, time.January, 4, 0, 0, 0, 0, time.Local)
	monday := jan4.AddDate(0, 0, -((int(jan4.Weekday()) + 6) % 7))
	return monday.AddDate(0, 0, (number-1)*7), true
}

// shouldRollOver reports whether current is a strictly later week than stored.
// Anything else (same week, an earlier week after a timezone change, or an
// unparsable value) must keep the accumulated counters.
func shouldRollOver(stored, current string) bool {
	if current == stored {
		return false
	}
	newStart, okNew := isoWeekStart(current)
	if !okNew {
		return false
	}
	oldStart, okOld := isoWeekStart(stored)
	if !okOld {
		return true
	}
	return newStart.After(oldStart)
}

func isoWeekNow() string {
	y, w := time.Now().ISOWeek()
	return fmt.Sprintf("%04d-W%02d", y, w)
}

func (l *Log) ensureCurrentWeekLocked() {
	now := time.Now()
	if l.week != "" && l.week == l.weekCachedFor && !now.Before(l.weekStart) && now.Before(l.weekEnd) {
		return
	}
	y, w := now.ISOWeek()
	cur := fmt.Sprintf("%04d-W%02d", y, w)
	if start, ok := isoWeekStart(cur); ok {
		l.weekCachedFor = cur
		l.weekStart = start
		l.weekEnd = start.AddDate(0, 0, 7)
	} else {
		l.weekCachedFor = ""
	}
	if l.week == "" {
		l.week = cur
		return
	}
	if l.week == cur {
		return
	}
	if !shouldRollOver(l.week, cur) {
		// A timezone change (or a clock that stepped backwards) can produce an
		// earlier week string. The counters still describe what the overview is
		// showing, so relabel the week instead of wiping them.
		l.week = cur
		return
	}
	l.total = 0
	l.blocked = 0
	l.allowed = 0
	l.dropped = 0
	l.savedTotal = 0
	l.durationSum = 0
	// The per-domain rankings describe the same ISO week as the counters,
	// so they must roll over together. Otherwise domains from the previous
	// week keep showing up in the current week's top lists.
	clear(l.queried)
	clear(l.blockedDomains)
	clear(l.unblockedSDK)
	clear(l.filterHits)
	clear(l.uidBlocked)
	l.week = cur
	l.dirty = true
}

// LoadStats restores cumulative counters from path if it exists. Missing files are ignored.
func (l *Log) LoadStats(path string) error {
	if l == nil || path == "" {
		return nil
	}
	// Reading a file that a concurrent save is about to replace would load a
	// value the save then overwrites, so the read joins the save sequence.
	l.saveMu.Lock()
	defer l.saveMu.Unlock()

	data, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			return nil
		}
		return err
	}
	var s persistedStats
	if err := json.Unmarshal(data, &s); err != nil {
		return err
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	cur := isoWeekNow()
	l.week = cur
	if s.Week != "" && s.Week != cur {
		// A file from another week is not our baseline: the current week still
		// has to be written.
		l.dirty = true
		return nil
	}
	if s.Total > l.total {
		l.total = s.Total
	}
	if s.Blocked > l.blocked {
		l.blocked = s.Blocked
	}
	if s.Allowed > l.allowed {
		l.allowed = s.Allowed
	}
	if len(s.FilterHits) > 0 {
		if l.filterHits == nil {
			l.filterHits = make(map[string]uint64, len(s.FilterHits))
		}
		for id, count := range s.FilterHits {
			id = strings.TrimSpace(id)
			if id == "" || count == 0 {
				continue
			}
			if _, exists := l.filterHits[id]; !exists && len(l.filterHits) >= MaxTrackedFilters {
				continue
			}
			if count > l.filterHits[id] {
				l.filterHits[id] = count
			}
		}
	}
	if len(s.UIDBlocked) > 0 {
		if l.uidBlocked == nil {
			l.uidBlocked = make(map[int]uint64, len(s.UIDBlocked))
		}
		for uid, count := range s.UIDBlocked {
			if uid <= 0 || count == 0 {
				continue
			}
			if _, exists := l.uidBlocked[uid]; !exists && len(l.uidBlocked) >= MaxTrackedUIDs {
				continue
			}
			if count > l.uidBlocked[uid] {
				l.uidBlocked[uid] = count
			}
		}
	}
	l.savedTotal = s.Total
	l.savedWeek = s.Week
	l.dirty = l.total != s.Total || l.blocked != s.Blocked || l.allowed != s.Allowed
	return nil
}

// SaveStats atomically writes cumulative counters to path if changed since last
// save. The snapshot is copied under mu; the file write and rename happen
// outside it. saveMu serializes the whole operation, so an older snapshot can
// never land after (and overwrite) a newer one, and a concurrent ResetStats can
// never be undone by a snapshot taken before the reset.
func (l *Log) SaveStats(path string) error {
	return l.saveStats(path, writeStatsFile)
}

// saveStats carries the save logic with the writer injected. Tests use it to
// hold a snapshot inside the write phase; production always passes
// writeStatsFile and keeps no test-only state on the Log.
func (l *Log) saveStats(path string, write func(string, persistedStats) error) error {
	if l == nil || path == "" {
		return nil
	}
	if write == nil {
		write = writeStatsFile
	}
	l.saveMu.Lock()
	defer l.saveMu.Unlock()

	l.mu.Lock()
	l.ensureCurrentWeekLocked()
	if !l.dirty {
		l.mu.Unlock()
		return nil
	}
	var filterHits map[string]uint64
	if len(l.filterHits) > 0 {
		filterHits = make(map[string]uint64, len(l.filterHits))
		for id, count := range l.filterHits {
			if count > 0 {
				filterHits[id] = count
			}
		}
	}
	var uidBlocked map[int]uint64
	if len(l.uidBlocked) > 0 {
		uidBlocked = make(map[int]uint64, len(l.uidBlocked))
		for uid, count := range l.uidBlocked {
			if uid > 0 && count > 0 {
				uidBlocked[uid] = count
			}
		}
	}
	s := persistedStats{
		Week:       l.week,
		Total:      l.total,
		Blocked:    l.blocked,
		Allowed:    l.allowed,
		FilterHits: filterHits,
		UIDBlocked: uidBlocked,
	}
	l.mu.Unlock()

	if err := write(path, s); err != nil {
		return err
	}

	l.mu.Lock()
	// A rollover or a new query during the write must leave the state dirty so
	// the newest counters are persisted by the next call.
	if l.week == s.Week && l.total == s.Total {
		l.dirty = false
	}
	l.savedTotal = s.Total
	l.savedWeek = s.Week
	l.mu.Unlock()
	return nil
}

// ResetStats zeroes the cumulative counters (and the per-domain rankings) and
// atomically writes the zeroed snapshot to path when path is non-empty. Query
// log entries are kept: only the counters shown on the overview are reset.
func (l *Log) ResetStats(path string) error {
	return l.resetStats(path, writeStatsFile)
}

// resetStats carries the reset logic with the writer injected, mirroring
// saveStats so a test can hold the write phase without a production test field.
func (l *Log) resetStats(path string, write func(string, persistedStats) error) error {
	if l == nil {
		return nil
	}
	if write == nil {
		write = writeStatsFile
	}
	l.saveMu.Lock()
	defer l.saveMu.Unlock()

	l.mu.Lock()
	l.total = 0
	l.blocked = 0
	l.allowed = 0
	l.dropped = 0
	l.durationSum = 0
	clear(l.queried)
	clear(l.blockedDomains)
	clear(l.unblockedSDK)
	clear(l.filterHits)
	clear(l.uidBlocked)
	clear(l.storms)
	l.week = isoWeekNow()
	// The zeroed counters are not on disk yet: stay dirty until a write
	// succeeds, whatever path this call got (an empty path used to record the
	// reset as persisted without writing anything).
	l.dirty = true
	if path == "" {
		l.mu.Unlock()
		return nil
	}
	s := persistedStats{Week: l.week}
	l.mu.Unlock()

	if err := write(path, s); err != nil {
		return err
	}
	l.mu.Lock()
	l.savedTotal = 0
	l.savedWeek = s.Week
	l.dirty = false
	l.mu.Unlock()
	return nil
}

// writeStatsFile commits s to path through a temporary file so readers never
// observe a partially written stats.json.
func writeStatsFile(path string, s persistedStats) error {
	data, err := json.Marshal(s)
	if err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, 0600); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}

func (l *Log) isIgnored(qname string) bool {
	if len(l.ignored) == 0 {
		return false
	}
	name := normalizeDomain(qname)
	if name == "" {
		return false
	}
	for _, domain := range l.ignored {
		if matchesDomainSuffix(name, domain) {
			return true
		}
	}
	return false
}

// TopQueried returns the most frequently queried domains, limited to limit
// entries (<= 0 means all tracked domains).
func (l *Log) TopQueried(limit int) []DomainCount {
	if l == nil {
		return nil
	}
	l.mu.RLock()
	defer l.mu.RUnlock()
	if l.week != "" && l.week != isoWeekNow() {
		return []DomainCount{}
	}
	return topDomains(l.queried, limit)
}

// FilterHits returns a snapshot of weekly rule-hit counts keyed by filter list ID.
func (l *Log) FilterHits() map[string]uint64 {
	if l == nil {
		return nil
	}
	l.mu.RLock()
	defer l.mu.RUnlock()
	if l.week != "" {
		if cur := isoWeekNow(); l.week != cur && shouldRollOver(l.week, cur) {
			return nil
		}
	}
	if len(l.filterHits) == 0 {
		return nil
	}
	out := make(map[string]uint64, len(l.filterHits))
	for id, count := range l.filterHits {
		if count > 0 {
			out[id] = count
		}
	}
	if len(out) == 0 {
		return nil
	}
	return out
}

// TopBlockedUIDs returns the most frequently blocked client UIDs for the
// current ISO week, sorted descending by block count (<= 0 means all tracked).
func (l *Log) TopBlockedUIDs(limit int) []UIDCount {
	if l == nil {
		return nil
	}
	l.mu.RLock()
	defer l.mu.RUnlock()
	if l.week != "" {
		if cur := isoWeekNow(); l.week != cur && shouldRollOver(l.week, cur) {
			return nil
		}
	}
	if len(l.uidBlocked) == 0 {
		return nil
	}
	out := make([]UIDCount, 0, len(l.uidBlocked))
	for uid, count := range l.uidBlocked {
		if uid > 0 && count > 0 {
			out = append(out, UIDCount{UID: uid, Count: count})
		}
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].Count != out[j].Count {
			return out[i].Count > out[j].Count
		}
		return out[i].UID < out[j].UID
	})
	if limit > 0 && len(out) > limit {
		out = out[:limit]
	}
	return out
}

// TopBlocked returns the most frequently blocked domains, limited to limit
// entries (<= 0 means all tracked domains).
func (l *Log) TopBlocked(limit int) []DomainCount {
	if l == nil {
		return nil
	}
	l.mu.RLock()
	defer l.mu.RUnlock()
	if l.week != "" && l.week != isoWeekNow() {
		return []DomainCount{}
	}
	return topDomains(l.blockedDomains, limit)
}

func topDomains(counters map[string]uint64, limit int) []DomainCount {
	if len(counters) == 0 {
		return []DomainCount{}
	}
	out := make([]DomainCount, 0, len(counters))
	for domain, count := range counters {
		out = append(out, DomainCount{Domain: domain, Count: count})
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].Count != out[j].Count {
			return out[i].Count > out[j].Count
		}
		return out[i].Domain < out[j].Domain
	})
	if limit > 0 && len(out) > limit {
		out = out[:limit]
	}
	return out
}

// trimDomainCounters keeps the bounded domain maps from growing without limit
// by dropping the least frequent entries once the hard cap is exceeded.
func trimDomainCounters(counters map[string]uint64) {
	if len(counters) <= MaxTrackedDomains {
		return
	}
	target := MaxTrackedDomains - MaxTrackedDomains/8
	keys := make([]string, 0, len(counters))
	for domain := range counters {
		keys = append(keys, domain)
	}
	sort.Slice(keys, func(i, j int) bool {
		if counters[keys[i]] != counters[keys[j]] {
			return counters[keys[i]] < counters[keys[j]]
		}
		return keys[i] > keys[j]
	})
	for _, domain := range keys[:len(counters)-target] {
		delete(counters, domain)
	}
}

func matchesVerdict(e Entry, verdict Verdict) bool {
	switch verdict {
	case "", VerdictAll:
		return true
	case VerdictBlocked:
		return e.Source != "sni" && e.Verdict == VerdictBlocked
	case VerdictAllowed:
		return e.Verdict == VerdictAllowed
	case VerdictWhitelisted:
		return e.Source != "sni" && e.Verdict != VerdictBlocked && e.Upstream != "rewrite" && e.Rule != "" && e.Rule != "dns-rebind-guard"
	case VerdictRewritten:
		return e.Source != "sni" && e.Verdict != VerdictBlocked && e.Upstream == "rewrite"
	default:
		return false
	}
}

func matches(e Entry, search string) bool {
	for _, field := range []string{e.QName, e.ClientIP, e.Rule, e.ListID, e.CNAME, e.Upstream} {
		if field != "" && strings.Contains(strings.ToLower(field), search) {
			return true
		}
	}
	return false
}

func normalizeDomain(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	s = strings.TrimSuffix(s, ".")
	s = strings.TrimPrefix(s, ".")
	return s
}

// AnonymizeIP masks the host part of an IP address so that the query log can
// be exported safely: IPv4 keeps its /24 prefix, IPv6 keeps its /64 prefix.
// Non-IP values intentionally yield an empty string.
func AnonymizeIP(value string) string {
	ip := net.ParseIP(strings.TrimSpace(value))
	if ip == nil {
		return ""
	}
	if v4 := ip.To4(); v4 != nil {
		masked := net.IPv4(v4[0], v4[1], v4[2], 0)
		return masked.String()
	}
	v6 := ip.To16()
	if v6 == nil {
		return ""
	}
	masked := make(net.IP, net.IPv6len)
	copy(masked, v6[:8])
	return masked.String()
}
