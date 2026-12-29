// Package rules implements the DNS-level filtering rule engine used by
// abp-dns.
//
// Supported input:
//   - hosts lines ("0.0.0.0 domain", "127.0.0.1 domain ...")
//   - plain domains ("example.com", matches the domain and its subdomains)
//   - AdBlock domain anchors ("||example.com^", "|exact.com^", "||ads*.example.com^")
//   - exceptions ("@@||example.com^", "@@||example.com^$dnsrewrite")
//   - "$important", "$badfilter", "$dnsrewrite=...", "$dnstype=..." and "$denyallow=..." modifiers
//   - simple "*" wildcards
//
// Comments ("!", "#"), cosmetic rules ("##"), regex rules ("/.../") and
// URL/path rules are ignored safely. Rules carrying any other modifier
// (for example "$domain=", "$third-party", "$client=") or an invalid
// "$dnstype=" or "$denyallow=" value are ignored in full, so an unsupported
// or malformed modifier can never widen a scoped rule into a global one.
//
// Precedence (highest first):
//
//	personal $important > personal allow > personal block >
//	subscription $important > subscription allow > subscription block
package rules

import (
	"bufio"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"unsafe"

	"github.com/miekg/dns"
)

// Verdict is the outcome of matching a query against the rule engine.
type Verdict int

const (
	// VerdictNone means that no rule matched.
	VerdictNone Verdict = iota
	// VerdictBlock means that the query should be blocked.
	VerdictBlock
	// VerdictAllow means that the query is explicitly allowed.
	VerdictAllow
)

// String implements fmt.Stringer.
func (v Verdict) String() string {
	switch v {
	case VerdictBlock:
		return "block"
	case VerdictAllow:
		return "allow"
	default:
		return "none"
	}
}

// Result is returned by Engine.Match.
type Result struct {
	Verdict Verdict
	// Rule is the original rule text that won the match.
	Rule string
	// ListID identifies the list the winning rule was loaded from.
	ListID string
	// Matched is the normalized pattern that the query matched.
	Matched string
	prio    int
}

// RewriteResult is returned by Engine.MatchRewrite / MatchRewriteForUID for
// AdGuard $dnsrewrite rules and exact domain -> IP hosts mappings.
type RewriteResult struct {
	Matched bool
	Rcode   int
	NoData  bool
	Rule    string
	ListID  string
	Domain  string
	IPv4    []net.IP
	IPv6    []net.IP
	prio    int
}

type rewriteEntry struct {
	listIdx uint16
	rule    string
	ipv4    []net.IP
	ipv6    []net.IP
}

// LoadStats summarizes one LoadList call.
type LoadStats struct {
	Lines      int
	Added      int
	Skipped    int
	Duplicates int
}

type priority int

const (
	prioSubBlock priority = iota + 1
	prioSubAllow
	prioSubImportant
	prioPersonalBlock
	prioPersonalAllow
	prioPersonalImportant
	numPriorities = int(prioPersonalImportant)
)

type matchKind uint8

const (
	matchExact matchKind = iota
	matchSuffix
	matchWildcard
)

// rawKind encodes canonical rule text forms so 99%+ of rules do not need to
// store a separate copy of the original raw line alongside their map key.
type rawKind uint8

const (
	rawPlain            rawKind = iota // "<pattern>"
	rawAdBlock                         // "||<pattern>^"
	rawAdBlockAllow                    // "@@||<pattern>^"
	rawAdBlockImportant                // "||<pattern>^$important"
	rawHosts0                          // "0.0.0.0 <pattern>"
	rawHosts127                        // "127.0.0.1 <pattern>"
	rawCustom                          // stored verbatim in entry.raw
)

// Inline uint32 layout stored directly in bucket exact/suffix maps (zero pointers):
//   - bit 31:     0 = inline rule, 1 = index into bucket.overflow
//   - bits 0..15: interned listID index (uint16)
//   - bits 16..18: rawKind (0..5)
//   - bit 19:     allow flag
const (
	overflowBit      uint32 = 1 << 31
	inlineRawShift          = 16
	inlineRawMask    uint32 = 0x7 << inlineRawShift
	inlineAllowBit   uint32 = 1 << 19
	maxInlineListIdx        = 0xffff
)

func packInline(listIdx uint16, rk rawKind, allow bool) uint32 {
	v := uint32(listIdx) | (uint32(rk) << inlineRawShift)
	if allow {
		v |= inlineAllowBit
	}
	return v
}

func unpackInline(v uint32) (listIdx uint16, rk rawKind, allow bool) {
	return uint16(v & 0xffff), rawKind((v & inlineRawMask) >> inlineRawShift), (v & inlineAllowBit) != 0
}

type typeFilter struct {
	neg   bool
	mask  uint16
	extra []uint16
}

func (f typeFilter) empty() bool {
	return f.mask == 0 && len(f.extra) == 0
}

func (f typeFilter) equal(other typeFilter) bool {
	if f.neg != other.neg || f.mask != other.mask || len(f.extra) != len(other.extra) {
		return false
	}
	for _, t := range f.extra {
		found := false
		for _, ot := range other.extra {
			if ot == t {
				found = true
				break
			}
		}
		if !found {
			return false
		}
	}
	return true
}

func sameStringSlice(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

func qtypeBit(qtype uint16) uint16 {
	switch qtype {
	case dns.TypeA:
		return 1 << 0
	case dns.TypeAAAA:
		return 1 << 1
	case dns.TypeHTTPS:
		return 1 << 2
	case dns.TypeSVCB:
		return 1 << 3
	case dns.TypeCNAME:
		return 1 << 4
	case dns.TypeTXT:
		return 1 << 5
	case dns.TypePTR:
		return 1 << 6
	case dns.TypeMX:
		return 1 << 7
	case dns.TypeSRV:
		return 1 << 8
	case dns.TypeNS:
		return 1 << 9
	case dns.TypeSOA:
		return 1 << 10
	case dns.TypeANY:
		return 1 << 11
	default:
		return 0
	}
}

func (f typeFilter) matches(qtype uint16) bool {
	if qtype == 0 || f.empty() {
		return true
	}
	hit := false
	if bit := qtypeBit(qtype); bit != 0 {
		hit = (f.mask & bit) != 0
	} else {
		for _, t := range f.extra {
			if t == qtype {
				hit = true
				break
			}
		}
	}
	if f.neg {
		return !hit
	}
	return hit
}

// overflowEntry stores rules that carry modifiers ($dnstype/$denyallow),
// non-canonical raw text, or share a domain key with another rule in the same
// priority bucket. Entries live in a flat slice linked by next (-1 = end).
type overflowEntry struct {
	raw       string
	listIdx   uint16
	rk        rawKind
	allow     bool
	tf        typeFilter
	denyAllow []string
	next      int32
}

type wildcardRule struct {
	raw       string
	pattern   string
	listIdx   uint16
	rk        rawKind
	allow     bool
	tf        typeFilter
	wildParts []string
	denyAllow []string
}

// stringArena packs immutable normalized domain/rule strings into 64 KiB slabs
// so loading 100k+ rules produces ~50 heap slabs instead of 200k+ tiny string
// objects for the Go GC to track.
const arenaSlabSize = 64 * 1024

type stringArena struct {
	slabs [][]byte
	cur   []byte
}

func (a *stringArena) intern(s string) string {
	if s == "" {
		return ""
	}
	n := len(s)
	if n > arenaSlabSize/4 {
		return strings.Clone(s)
	}
	if cap(a.cur)-len(a.cur) < n {
		a.cur = make([]byte, 0, arenaSlabSize)
		a.slabs = append(a.slabs, a.cur)
	}
	start := len(a.cur)
	a.cur = append(a.cur, s...)
	return unsafe.String(&a.cur[start], n)
}

type bucket struct {
	exact     map[string]uint32
	suffix    map[string]uint32
	overflow  []overflowEntry
	wildcards []wildcardRule
	count     int
}

func (b *bucket) addDomain(arena *stringArena, target *map[string]uint32, pattern string, listIdx uint16, rk rawKind, raw string, allow bool, tf typeFilter, denyAllow []string) bool {
	m := *target
	if m == nil {
		m = make(map[string]uint32)
		*target = m
	}

	unconditional := tf.empty() && len(denyAllow) == 0
	canInline := unconditional && rk != rawCustom
	cur, exists := m[pattern]
	if !exists {
		b.count++
		key := arena.intern(pattern)
		if canInline {
			m[key] = packInline(listIdx, rk, allow)
			return true
		}
		idx := b.appendOverflow(arena, listIdx, rk, raw, allow, tf, denyAllow)
		m[key] = overflowBit | uint32(idx)
		return true
	}

	// Duplicate rule on the same normalized domain in the same bucket (same
	// verdict, priority band and modifiers): skip without promoting to
	// overflow or double-counting.
	if cur&overflowBit == 0 {
		if unconditional {
			return false
		}
	} else {
		for idx := int32(cur &^ overflowBit); idx >= 0; idx = b.overflow[idx].next {
			ent := &b.overflow[idx]
			if ent.tf.equal(tf) && sameStringSlice(ent.denyAllow, denyAllow) {
				return false
			}
		}
	}

	b.count++
	newIdx := b.appendOverflow(arena, listIdx, rk, raw, allow, tf, denyAllow)
	if cur&overflowBit == 0 {
		oldList, oldRK, oldAllow := unpackInline(cur)
		headIdx := int32(len(b.overflow))
		b.overflow = append(b.overflow, overflowEntry{
			listIdx: oldList,
			rk:      oldRK,
			allow:   oldAllow,
			next:    int32(newIdx),
		})
		m[pattern] = overflowBit | uint32(headIdx)
		return true
	}

	tail := int32(cur &^ overflowBit)
	for b.overflow[tail].next >= 0 {
		tail = b.overflow[tail].next
	}
	b.overflow[tail].next = int32(newIdx)
	return true
}

func (b *bucket) appendOverflow(arena *stringArena, listIdx uint16, rk rawKind, raw string, allow bool, tf typeFilter, denyAllow []string) int {
	var storedRaw string
	if rk == rawCustom {
		storedRaw = arena.intern(raw)
	}
	var storedDA []string
	if len(denyAllow) > 0 {
		storedDA = make([]string, len(denyAllow))
		for i, d := range denyAllow {
			storedDA[i] = arena.intern(d)
		}
	}
	idx := len(b.overflow)
	b.overflow = append(b.overflow, overflowEntry{
		raw:       storedRaw,
		listIdx:   listIdx,
		rk:        rk,
		allow:     allow,
		tf:        tf,
		denyAllow: storedDA,
		next:      -1,
	})
	return idx
}

func (b *bucket) addWildcard(arena *stringArena, pattern string, listIdx uint16, rk rawKind, raw string, allow bool, tf typeFilter, denyAllow []string) bool {
	for i := range b.wildcards {
		w := &b.wildcards[i]
		if w.pattern == pattern && w.tf.equal(tf) && sameStringSlice(w.denyAllow, denyAllow) {
			return false
		}
	}
	b.count++
	internedPat := arena.intern(pattern)
	var storedRaw string
	if rk == rawCustom {
		storedRaw = arena.intern(raw)
	}
	var storedDA []string
	if len(denyAllow) > 0 {
		storedDA = make([]string, len(denyAllow))
		for i, d := range denyAllow {
			storedDA[i] = arena.intern(d)
		}
	}
	b.wildcards = append(b.wildcards, wildcardRule{
		raw:       storedRaw,
		pattern:   internedPat,
		listIdx:   listIdx,
		rk:        rk,
		allow:     allow,
		tf:        tf,
		wildParts: splitGlob(internedPat),
		denyAllow: storedDA,
	})
	return true
}

func (b *bucket) matchValue(e *Engine, name, pattern string, v uint32, qtype uint16) (Result, bool) {
	if v&overflowBit == 0 {
		listIdx, rk, allow := unpackInline(v)
		return e.makeResult(allow, listIdx, rk, "", pattern), true
	}
	for idx := int32(v &^ overflowBit); idx >= 0; {
		ent := &b.overflow[idx]
		if ent.tf.matches(qtype) && !isDeniedAllow(ent.denyAllow, name) {
			return e.makeResult(ent.allow, ent.listIdx, ent.rk, ent.raw, pattern), true
		}
		idx = ent.next
	}
	return Result{}, false
}

// match finds the winning rule in this priority band. Every priority band is
// homogeneous (all allow or all block by computePriority), so the first match
// in precedence order (exact > longest suffix > wildcard) wins immediately.
func (b *bucket) match(e *Engine, name string, qtype uint16) (Result, bool) {
	if b.count == 0 {
		return Result{}, false
	}
	if len(b.exact) > 0 {
		if v, ok := b.exact[name]; ok {
			if res, hit := b.matchValue(e, name, name, v, qtype); hit {
				return res, true
			}
		}
	}
	if len(b.suffix) > 0 {
		for d := name; ; {
			if v, ok := b.suffix[d]; ok {
				if res, hit := b.matchValue(e, name, d, v, qtype); hit {
					return res, true
				}
			}
			i := strings.IndexByte(d, '.')
			if i < 0 {
				break
			}
			d = d[i+1:]
		}
	}
	for i := range b.wildcards {
		w := &b.wildcards[i]
		if w.tf.matches(qtype) && globMatchParts(w.wildParts, name) && !isDeniedAllow(w.denyAllow, name) {
			return e.makeResult(w.allow, w.listIdx, w.rk, w.raw, w.pattern), true
		}
	}
	return Result{}, false
}

// Engine is a concurrency-safe rule set. It is safe for concurrent Match
// calls and for loads that happen while queries are being matched.
type Engine struct {
	mu             sync.RWMutex
	buckets        [numPriorities]bucket
	badFilters     map[string][]badFilterSpec
	dnsRewrites    [numPriorities][]dnsRewriteRule
	hasDNSRewrites bool
	rewrites       map[string]*rewriteEntry
	uidEngines     map[uint32]*Engine
	listIDs        []string
	listMap        map[string]uint16
	arena          stringArena
	rules          int
	rewriteRules   int
	uidRules       int
	duplicates     int
}

// New returns an empty engine.
func New() *Engine {
	return &Engine{
		listMap: make(map[string]uint16),
	}
}

func (e *Engine) internListLocked(listID string) uint16 {
	if idx, ok := e.listMap[listID]; ok {
		return idx
	}
	if len(e.listIDs) >= maxInlineListIdx {
		// Unreachable in practice; clamp safely rather than overflowing uint16.
		return uint16(len(e.listIDs) - 1)
	}
	idx := uint16(len(e.listIDs))
	cloned := strings.Clone(listID)
	e.listIDs = append(e.listIDs, cloned)
	e.listMap[cloned] = idx
	return idx
}

func (e *Engine) makeResult(allow bool, listIdx uint16, rk rawKind, raw, pattern string) Result {
	v := VerdictBlock
	if allow {
		v = VerdictAllow
	}
	var listID string
	if int(listIdx) < len(e.listIDs) {
		listID = e.listIDs[listIdx]
	}
	return Result{
		Verdict: v,
		Rule:    reconstructRaw(rk, raw, pattern),
		ListID:  listID,
		Matched: pattern,
	}
}

func reconstructRaw(rk rawKind, raw, pattern string) string {
	switch rk {
	case rawPlain:
		return pattern
	case rawAdBlock:
		return "||" + pattern + "^"
	case rawAdBlockAllow:
		return "@@||" + pattern + "^"
	case rawAdBlockImportant:
		return "||" + pattern + "^$important"
	case rawHosts0:
		return "0.0.0.0 " + pattern
	case rawHosts127:
		return "127.0.0.1 " + pattern
	default:
		return raw
	}
}

func classifyRaw(raw, pattern string) rawKind {
	n := len(pattern)
	switch len(raw) {
	case n:
		if raw == pattern {
			return rawPlain
		}
	case n + 3:
		if strings.HasPrefix(raw, "||") && strings.HasSuffix(raw, "^") && raw[2:2+n] == pattern {
			return rawAdBlock
		}
	case n + 5:
		if strings.HasPrefix(raw, "@@||") && strings.HasSuffix(raw, "^") && raw[4:4+n] == pattern {
			return rawAdBlockAllow
		}
	case n + 8:
		if strings.HasPrefix(raw, "0.0.0.0 ") && raw[8:] == pattern {
			return rawHosts0
		}
	case n + 10:
		if strings.HasPrefix(raw, "127.0.0.1 ") && raw[10:] == pattern {
			return rawHosts127
		}
	case n + 13:
		if strings.HasPrefix(raw, "||") && strings.HasSuffix(raw, "^$important") && raw[2:2+n] == pattern {
			return rawAdBlockImportant
		}
	}
	return rawCustom
}

// Len reports the number of parsed rules (filter + rewrite + per-app) in the engine.
func (e *Engine) Len() int {
	if e == nil {
		return 0
	}
	e.mu.RLock()
	defer e.mu.RUnlock()
	return e.rules + e.rewriteRules + e.uidRules
}

// RewriteLen reports the number of active domain -> IP rewrite entries.
func (e *Engine) RewriteLen() int {
	if e == nil {
		return 0
	}
	e.mu.RLock()
	defer e.mu.RUnlock()
	return e.rewriteRules
}

// DuplicateCount reports the number of duplicate rules skipped during loading.
func (e *Engine) DuplicateCount() int {
	if e == nil {
		return 0
	}
	e.mu.RLock()
	defer e.mu.RUnlock()
	return e.duplicates
}

// Clear removes every rule from the engine.
func (e *Engine) Clear() {
	if e == nil {
		return
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	e.buckets = [numPriorities]bucket{}
	e.badFilters = nil
	e.dnsRewrites = [numPriorities][]dnsRewriteRule{}
	e.hasDNSRewrites = false
	e.rewrites = nil
	e.uidEngines = nil
	e.listIDs = nil
	e.listMap = make(map[string]uint16)
	e.arena = stringArena{}
	e.rules = 0
	e.rewriteRules = 0
	e.uidRules = 0
	e.duplicates = 0
}

// LoadUIDLines parses per-app override rule lines scoped strictly to uid
// (uid == 0 is ignored). Matching per-app rules take precedence over global
// personal and subscription rules for that UID only, while leaving all other
// apps untouched.
func (e *Engine) LoadUIDLines(uid uint32, listID string, lines []string) LoadStats {
	if e == nil || uid == 0 || len(lines) == 0 {
		return LoadStats{}
	}
	sub := New()
	stats, _ := sub.LoadList(listID, true, strings.NewReader(strings.Join(lines, "\n")))
	if stats.Added == 0 {
		return stats
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.uidEngines == nil {
		e.uidEngines = make(map[uint32]*Engine)
	}
	if prev := e.uidEngines[uid]; prev != nil {
		e.uidRules -= prev.Len()
	}
	e.uidEngines[uid] = sub
	e.uidRules += sub.Len()
	return stats
}

// LoadList parses all lines from r and adds them under listID. personal
// selects the personal-list priority band instead of the subscription one.
func (e *Engine) LoadList(listID string, personal bool, r io.Reader) (LoadStats, error) {
	stats := LoadStats{}
	if e == nil {
		return stats, fmt.Errorf("rules: nil engine")
	}
	if r == nil {
		return stats, fmt.Errorf("rules: nil reader")
	}

	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 64*1024), 1024*1024)

	e.mu.Lock()
	locked := true
	defer func() {
		if locked {
			e.mu.Unlock()
		}
	}()
	listIdx := e.internListLocked(listID)

	first := true
	for sc.Scan() {
		rawBytes := sc.Bytes()
		stats.Lines++
		// Safe zero-alloc string view valid only for this iteration: every
		// retained pattern/raw/denyAllow is copied into e.arena before return.
		line := unsafe.String(unsafe.SliceData(rawBytes), len(rawBytes))
		if first {
			line = strings.TrimPrefix(line, "\ufeff")
			first = false
		}
		beforeDup := e.duplicates
		if e.addLineLocked(listIdx, personal, line) {
			stats.Added++
		} else {
			stats.Skipped++
		}
		stats.Duplicates += e.duplicates - beforeDup
		// Periodically yield the write lock so concurrent Match calls stay
		// responsive while loading large lists.
		if stats.Lines&1023 == 0 {
			e.mu.Unlock()
			locked = false
			e.mu.Lock()
			locked = true
		}
	}
	if err := sc.Err(); err != nil {
		return stats, fmt.Errorf("rules: scan list %q: %w", listID, err)
	}
	return stats, nil
}

// AddRule parses a single line and adds the resulting rule(s). It returns
// true when at least one rule was added.
func (e *Engine) AddRule(listID string, personal bool, line string) bool {
	if e == nil {
		return false
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	listIdx := e.internListLocked(listID)
	return e.addLineLocked(listIdx, personal, line)
}

// LoadRewriteList parses hosts-style "<IP> <domain> [domain...]" lines from r
// and registers non-block IPv4/IPv6 rewrite mappings under listID.
func (e *Engine) LoadRewriteList(listID string, r io.Reader) (LoadStats, error) {
	stats := LoadStats{}
	if e == nil {
		return stats, fmt.Errorf("rules: nil engine")
	}
	if r == nil {
		return stats, fmt.Errorf("rules: nil reader")
	}

	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 64*1024), 1024*1024)

	e.mu.Lock()
	locked := true
	defer func() {
		if locked {
			e.mu.Unlock()
		}
	}()
	listIdx := e.internListLocked(listID)

	first := true
	for sc.Scan() {
		rawBytes := sc.Bytes()
		stats.Lines++
		line := unsafe.String(unsafe.SliceData(rawBytes), len(rawBytes))
		if first {
			line = strings.TrimPrefix(line, "\ufeff")
			first = false
		}
		beforeDup := e.duplicates
		if added := e.addRewriteLineLocked(listIdx, line); added > 0 {
			stats.Added += added
		} else {
			stats.Skipped++
		}
		stats.Duplicates += e.duplicates - beforeDup
		if stats.Lines&1023 == 0 {
			e.mu.Unlock()
			locked = false
			e.mu.Lock()
			locked = true
		}
	}
	if err := sc.Err(); err != nil {
		return stats, fmt.Errorf("rules: scan rewrite list %q: %w", listID, err)
	}
	return stats, nil
}

// AddRewriteLine parses a single hosts mapping line and registers it.
func (e *Engine) AddRewriteLine(listID, line string) bool {
	if e == nil {
		return false
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	listIdx := e.internListLocked(listID)
	return e.addRewriteLineLocked(listIdx, line) > 0
}

// MatchRewrite looks up an AdGuard $dnsrewrite rule or exact domain -> IP hosts
// rewrite mapping across all query types.
func (e *Engine) MatchRewrite(domain string) RewriteResult {
	return e.MatchRewriteForUID(0, domain, 0)
}

func (e *Engine) addRewriteLineLocked(listIdx uint16, line string) int {
	line = strings.TrimSpace(strings.TrimPrefix(line, "\ufeff"))
	if line == "" || strings.HasPrefix(line, "#") || strings.HasPrefix(line, "!") {
		return 0
	}
	if i := strings.IndexByte(line, '#'); i >= 0 {
		line = strings.TrimSpace(line[:i])
		if line == "" {
			return 0
		}
	}
	fields := strings.Fields(line)
	if len(fields) < 2 {
		return 0
	}
	ip := net.ParseIP(fields[0])
	if ip == nil || isBlockIP(ip) || ip.IsMulticast() {
		return 0
	}
	ip4 := ip.To4()
	var canonical net.IP
	if ip4 != nil {
		canonical = make(net.IP, len(ip4))
		copy(canonical, ip4)
	} else {
		ip16 := ip.To16()
		if ip16 == nil {
			return 0
		}
		canonical = make(net.IP, len(ip16))
		copy(canonical, ip16)
	}
	ipStr := canonical.String()

	added := 0
	for _, host := range fields[1:] {
		if host == "" || strings.HasPrefix(host, "#") || net.ParseIP(host) != nil {
			continue
		}
		if skipHostName(host) {
			continue
		}
		domain, ok := parseDenyAllowDomain(normalizeDomain(host))
		if !ok {
			continue
		}
		if e.rewrites == nil {
			e.rewrites = make(map[string]*rewriteEntry)
		}
		ent, exists := e.rewrites[domain]
		if !exists {
			key := e.arena.intern(domain)
			ent = &rewriteEntry{
				listIdx: listIdx,
				rule:    e.arena.intern(ipStr + " " + domain),
			}
			e.rewrites[key] = ent
		}
		if ip4 != nil {
			if containsIP(ent.ipv4, canonical) {
				e.duplicates++
				continue
			}
			ent.ipv4 = append(ent.ipv4, canonical)
		} else {
			if containsIP(ent.ipv6, canonical) {
				e.duplicates++
				continue
			}
			ent.ipv6 = append(ent.ipv6, canonical)
		}
		e.rewriteRules++
		added++
	}
	return added
}

func containsIP(list []net.IP, target net.IP) bool {
	for _, ip := range list {
		if ip.Equal(target) {
			return true
		}
	}
	return false
}

// Match looks up domain (case insensitive, trailing dot tolerated) for the
// given query type. qtype 0 matches independent of the DNS type.
func (e *Engine) Match(domain string, qtype uint16) Result {
	return e.MatchForUID(0, domain, qtype)
}

// MatchForUID evaluates per-app rules scoped to uid first (when uid > 0 and
// per-app overrides exist for that uid) before falling back to global rules.
func (e *Engine) MatchForUID(uid uint32, domain string, qtype uint16) Result {
	if e == nil {
		return Result{}
	}
	name := normalizeQueryName(domain)
	if name == "" {
		return Result{}
	}

	e.mu.RLock()
	var sub *Engine
	if uid > 0 && len(e.uidEngines) > 0 {
		sub = e.uidEngines[uid]
	}
	if sub != nil {
		if res := sub.matchNormalized(name, qtype); res.Verdict != VerdictNone {
			res.prio += 10
			e.mu.RUnlock()
			return res
		}
	}
	res := e.matchNormalizedLocked(name, qtype)
	e.mu.RUnlock()
	return res
}

func (e *Engine) matchNormalized(name string, qtype uint16) Result {
	e.mu.RLock()
	res := e.matchNormalizedLocked(name, qtype)
	e.mu.RUnlock()
	return res
}

func (e *Engine) matchNormalizedLocked(name string, qtype uint16) Result {
	for p := numPriorities - 1; p >= 0; p-- {
		if res, hit := e.buckets[p].match(e, name, qtype); hit {
			res.prio = p + 1
			return res
		}
	}
	return Result{}
}

func isDeniedAllow(denyAllow []string, name string) bool {
	for _, d := range denyAllow {
		if name == d || (len(name) > len(d) && name[len(name)-len(d)-1] == '.' && strings.HasSuffix(name, d)) {
			return true
		}
	}
	return false
}

func computePriority(personal, allow, important bool) priority {
	switch {
	case personal && allow:
		return prioPersonalAllow
	case personal && important:
		return prioPersonalImportant
	case personal:
		return prioPersonalBlock
	case allow:
		return prioSubAllow
	case important:
		return prioSubImportant
	default:
		return prioSubBlock
	}
}

func (e *Engine) insertRuleLocked(listIdx uint16, personal bool, raw, pattern string, kind matchKind, allow, important bool, tf typeFilter, denyAllow []string) bool {
	if e.isBadFilteredLocked(personal, pattern, kind, allow, important, tf, denyAllow, false, dnsRewriteSpec{}) {
		return false
	}
	prio := computePriority(personal, allow, important)
	b := &e.buckets[prio-1]
	rk := classifyRaw(raw, pattern)
	var added bool
	switch kind {
	case matchExact:
		added = b.addDomain(&e.arena, &b.exact, pattern, listIdx, rk, raw, allow, tf, denyAllow)
	case matchSuffix:
		added = b.addDomain(&e.arena, &b.suffix, pattern, listIdx, rk, raw, allow, tf, denyAllow)
	default:
		added = b.addWildcard(&e.arena, pattern, listIdx, rk, raw, allow, tf, denyAllow)
	}
	if !added {
		e.duplicates++
		return false
	}
	e.rules++
	return true
}

// addLineLocked parses one input line and inserts zero or more rules directly
// into e under e.mu.Lock().
func (e *Engine) addLineLocked(listIdx uint16, personal bool, line string) bool {
	line = strings.TrimSpace(line)
	if line == "" {
		return false
	}
	line = strings.TrimPrefix(line, "\ufeff")
	if strings.HasPrefix(line, "!") || strings.HasPrefix(line, "#") {
		return false
	}
	// Cosmetic / element-hiding rules are not applicable to DNS filtering.
	if strings.Contains(line, "##") || strings.Contains(line, "#@#") || strings.Contains(line, "#?#") {
		return false
	}
	// Regex rules are not supported.
	if len(line) > 2 && strings.HasPrefix(line, "/") && strings.HasSuffix(line, "/") {
		return false
	}
	// Strip inline comments used by hosts files.
	if i := strings.Index(line, " #"); i >= 0 {
		line = strings.TrimSpace(line[:i])
		if line == "" {
			return false
		}
	}

	// raw keeps the cleaned rule text (without inline hosts comments) for
	// reporting in Result.Rule.
	raw := line

	// AdBlock modifiers ($important, $dnstype=..., $denyallow=...).
	// hasModifiers tracks whether a "$" was present at all: "||example.com^$"
	// has modifiers (an empty list) and must be rejected, while "||example.com^"
	// has none and is a plain rule.
	var mods string
	hasModifiers := false
	if i := strings.IndexByte(line, '$'); i >= 0 {
		hasModifiers = true
		mods = line[i+1:]
		line = strings.TrimSpace(line[:i])
		if line == "" {
			return false
		}
	}

	// Hosts lines contain whitespace separating "<ip> <domain> [<domain> ...]".
	// Fast-path skip strings.Fields for the 90%+ of lines with no whitespace.
	if strings.IndexAny(line, " \t\r\n") >= 0 {
		return e.addHostsLineLocked(listIdx, personal, raw, line, mods, hasModifiers)
	}

	allow := false
	if strings.HasPrefix(line, "@@") {
		allow = true
		line = line[2:]
	}
	if line == "" {
		return false
	}

	pattern, kind := parsePattern(line)
	if pattern == "" {
		return false
	}
	var pm parsedModifiers
	if hasModifiers {
		var ok bool
		pm, ok = parseModifiers(mods, allow)
		if !ok {
			return false
		}
	}
	if pm.badFilter {
		return e.addBadFilterLocked(badFilterSpec{
			pattern:    pattern,
			kind:       kind,
			allow:      allow,
			important:  pm.important,
			personal:   personal,
			tf:         pm.tf,
			denyAllow:  pm.denyAllow,
			hasRewrite: pm.hasRewrite,
			rewrite:    pm.rewrite,
		})
	}
	if pm.hasRewrite {
		return e.insertDNSRewriteLocked(listIdx, personal, raw, pattern, kind, allow, pm.important, pm.tf, pm.denyAllow, pm.rewrite)
	}
	return e.insertRuleLocked(listIdx, personal, raw, pattern, kind, allow, pm.important, pm.tf, pm.denyAllow)
}

func (e *Engine) addHostsLineLocked(listIdx uint16, personal bool, raw, line, mods string, hasModifiers bool) bool {
	fields := strings.Fields(line)
	if len(fields) < 2 {
		return false
	}
	ip := net.ParseIP(fields[0])
	if ip == nil || !isBlockIP(ip) {
		return false
	}
	var pm parsedModifiers
	if hasModifiers {
		var ok bool
		pm, ok = parseModifiers(mods, false)
		if !ok || pm.hasRewrite {
			return false
		}
	}
	added := false
	for _, host := range fields[1:] {
		if host == "" || strings.HasPrefix(host, "#") || net.ParseIP(host) != nil {
			continue
		}
		if skipHostName(host) {
			continue
		}
		pattern := normalizeDomain(host)
		if pattern == "" || strings.ContainsAny(pattern, " \t/\\") {
			continue
		}
		kind := matchExact
		if strings.Contains(pattern, "*") {
			kind = matchWildcard
		}
		if pm.badFilter {
			if e.addBadFilterLocked(badFilterSpec{
				pattern:   pattern,
				kind:      kind,
				allow:     false,
				important: pm.important,
				personal:  personal,
				tf:        pm.tf,
				denyAllow: pm.denyAllow,
			}) {
				added = true
			}
			continue
		}
		if e.insertRuleLocked(listIdx, personal, raw, pattern, kind, false, pm.important, pm.tf, pm.denyAllow) {
			added = true
		}
	}
	return added
}

// parsePattern normalizes an AdBlock/hosts domain token into a pattern and
// its match kind. An empty pattern means the token is unsupported.
func parsePattern(token string) (string, matchKind) {
	token = strings.TrimSpace(token)
	if token == "" {
		return "", matchExact
	}
	exactOnly := false
	if strings.HasPrefix(token, "||") {
		token = strings.TrimPrefix(token, "||")
		token = strings.TrimSuffix(token, "^")
		if token == "" || strings.ContainsAny(token, "/\\") {
			return "", matchExact
		}
	} else if strings.HasPrefix(token, "|") {
		// Single-pipe domain anchor ("|exact.domain^") matches the exact domain
		// only; URL-anchored rules ("|https://...") remain unsupported.
		token = strings.TrimPrefix(token, "|")
		token = strings.TrimSuffix(token, "^")
		if token == "" || strings.ContainsAny(token, "/\\:") {
			return "", matchExact
		}
		exactOnly = true
	} else if strings.Contains(token, "://") {
		return "", matchExact
	} else {
		token = strings.TrimSuffix(token, "^")
		if strings.ContainsAny(token, "/\\") {
			return "", matchExact
		}
	}

	pattern := normalizeDomain(token)
	if pattern == "" || strings.ContainsAny(pattern, " \t") {
		return "", matchExact
	}
	if strings.Contains(pattern, "*") {
		return pattern, matchWildcard
	}
	if exactOnly {
		return pattern, matchExact
	}
	// "||domain^" and plain domains match the domain and its subdomains.
	return pattern, matchSuffix
}

// parseModifiers parses the part after "$". It reports ok = false for an
// empty modifier list, for modifiers abp-dns does not implement, and for any
// invalid $dnsrewrite=, $dnstype= or $denyallow= value. Per AdGuard DNS syntax
// an unsupported modifier skips the entire rule rather than widening its scope,
// so a page-scoped exception like "@@.doubleclick.net^$domain=mcstatic.com"
// must never become a global allow.
func parseModifiers(mods string, allow bool) (parsedModifiers, bool) {
	if mods == "" {
		return parsedModifiers{}, false
	}
	var pm parsedModifiers
	var incMask, excMask uint16
	var incExtra, excExtra []uint16
	var hasInc, hasExc bool

	rest := mods
	for {
		var mod string
		var more bool
		mod, rest, more = strings.Cut(rest, ",")
		mod = strings.TrimSpace(mod)
		if mod == "" {
			return parsedModifiers{}, false
		}
		lower := strings.ToLower(mod)
		switch {
		case lower == "important":
			pm.important = true
		case lower == "badfilter":
			pm.badFilter = true
		case lower == "dnsrewrite":
			if !allow || pm.hasRewrite {
				return parsedModifiers{}, false
			}
			pm.hasRewrite = true
			pm.rewrite = dnsRewriteSpec{disableOnly: true}
		case strings.HasPrefix(lower, "dnsrewrite="):
			if allow || pm.hasRewrite {
				return parsedModifiers{}, false
			}
			spec, ok := parseDNSRewriteValue(mod[len("dnsrewrite="):])
			if !ok {
				return parsedModifiers{}, false
			}
			pm.hasRewrite = true
			pm.rewrite = spec
		case strings.HasPrefix(lower, "dnstype="):
			spec := mod[len("dnstype="):]
			if spec == "" {
				return parsedModifiers{}, false
			}
			for {
				var part string
				var moreSpec bool
				part, spec, moreSpec = strings.Cut(spec, "|")
				part = strings.TrimSpace(part)
				if part == "" {
					return parsedModifiers{}, false
				}
				neg := strings.HasPrefix(part, "~")
				if neg {
					part = strings.TrimSpace(part[1:])
				}
				rrtype, ok := dns.StringToType[strings.ToUpper(part)]
				if !ok {
					// An unknown DNS type would otherwise leave the type
					// filter empty and match every query type.
					return parsedModifiers{}, false
				}
				bit := qtypeBit(rrtype)
				if neg {
					hasExc = true
					if bit != 0 {
						excMask |= bit
					} else {
						excExtra = appendUniqueUint16(excExtra, rrtype)
					}
				} else {
					hasInc = true
					if bit != 0 {
						incMask |= bit
					} else {
						incExtra = appendUniqueUint16(incExtra, rrtype)
					}
				}
				if !moreSpec {
					break
				}
			}
		case strings.HasPrefix(lower, "denyallow="):
			// Reject duplicate $denyallow= modifiers fail-closed so parsing
			// never diverges from AdGuard DNS strict modifier handling.
			if len(pm.denyAllow) > 0 {
				return parsedModifiers{}, false
			}
			spec := mod[len("denyallow="):]
			if spec == "" {
				return parsedModifiers{}, false
			}
			for {
				var part string
				var moreSpec bool
				part, spec, moreSpec = strings.Cut(spec, "|")
				d, ok := parseDenyAllowDomain(part)
				if !ok {
					return parsedModifiers{}, false
				}
				pm.denyAllow = append(pm.denyAllow, d)
				if !moreSpec {
					break
				}
			}
		default:
			return parsedModifiers{}, false
		}
		if !more {
			break
		}
	}
	if hasInc && hasExc {
		return parsedModifiers{}, false
	}
	if hasExc {
		pm.tf = typeFilter{neg: true, mask: excMask, extra: excExtra}
	} else if hasInc {
		pm.tf = typeFilter{neg: false, mask: incMask, extra: incExtra}
	}
	return pm, true
}

func appendUniqueUint16(s []uint16, v uint16) []uint16 {
	for _, x := range s {
		if x == v {
			return s
		}
	}
	return append(s, v)
}

// parseDenyAllowDomain validates and normalizes a single $denyallow= entry.
// Policy: only standard LDH hostname labels ([a-z0-9-]) with a non-numeric
// final label are accepted; wildcards, negation, paths, leading/trailing dots,
// empty labels, underscores (e.g. _acme-challenge), numeric-only final labels
// (e.g. internal.123) and IP literals are rejected fail-closed.
func parseDenyAllowDomain(raw string) (string, bool) {
	d := strings.TrimSpace(strings.ToLower(raw))
	if d == "" || len(d) > 253 || net.ParseIP(d) != nil {
		return "", false
	}
	rest := d
	var last string
	for {
		var label string
		var more bool
		label, rest, more = strings.Cut(rest, ".")
		if len(label) == 0 || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return "", false
		}
		for i := 0; i < len(label); i++ {
			c := label[i]
			if !((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-') {
				return "", false
			}
		}
		last = label
		if !more {
			break
		}
	}
	allDigits := true
	for i := 0; i < len(last); i++ {
		if last[i] < '0' || last[i] > '9' {
			allDigits = false
			break
		}
	}
	if allDigits {
		return "", false
	}
	return d, true
}

func normalizeDomain(s string) string {
	s = strings.TrimSpace(strings.ToLower(s))
	s = strings.TrimSuffix(s, ".")
	s = strings.TrimPrefix(s, ".")
	return s
}

func normalizeQueryName(s string) string {
	return normalizeDomain(s)
}

func isBlockIP(ip net.IP) bool {
	return ip.IsUnspecified() || ip.IsLoopback()
}

func skipHostName(host string) bool {
	h := strings.TrimSuffix(strings.ToLower(strings.TrimSpace(host)), ".")
	switch h {
	case "", "localhost", "localhost.localdomain", "local", "broadcasthost",
		"ip6-localhost", "ip6-loopback", "ip6-localnet", "ip6-mcastprefix",
		"ip6-allnodes", "ip6-allrouters", "0.0.0.0", "::", "::1":
		return true
	}
	return false
}

// globMatch matches s against a pattern where '*' matches any sequence of
// characters (including dots). Both inputs are expected to be lowercase.
func globMatch(pattern, s string) bool {
	return globMatchParts(splitGlob(pattern), s)
}

func splitGlob(pattern string) []string {
	return strings.Split(pattern, "*")
}

// globMatchParts is the allocation-free form of globMatch for rules that
// pre-split their pattern when loaded.
func globMatchParts(parts []string, s string) bool {
	if len(parts) == 0 {
		return s == ""
	}
	if len(parts) == 1 {
		return parts[0] == s
	}
	if !strings.HasPrefix(s, parts[0]) {
		return false
	}
	s = s[len(parts[0]):]
	for i := 1; i < len(parts); i++ {
		part := parts[i]
		if part == "" {
			continue
		}
		if i == len(parts)-1 {
			return strings.HasSuffix(s, part)
		}
		idx := strings.Index(s, part)
		if idx < 0 {
			return false
		}
		s = s[idx+len(part):]
	}
	return true
}
