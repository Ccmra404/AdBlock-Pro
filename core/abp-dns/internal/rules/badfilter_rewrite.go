package rules

import (
	"net"
	"strings"

	"github.com/miekg/dns"
)

type dnsRewriteSpec struct {
	disableOnly bool
	rcode       int
	nodata      bool
	rrtype      uint16
	ip          net.IP
}

func (s dnsRewriteSpec) equal(o dnsRewriteSpec) bool {
	return s.disableOnly == o.disableOnly &&
		s.rcode == o.rcode &&
		s.nodata == o.nodata &&
		s.rrtype == o.rrtype &&
		s.ip.Equal(o.ip)
}

type dnsRewriteRule struct {
	raw       string
	pattern   string
	wildParts []string
	listIdx   uint16
	kind      matchKind
	tf        typeFilter
	denyAllow []string
	spec      dnsRewriteSpec
}

type badFilterSpec struct {
	pattern    string
	kind       matchKind
	allow      bool
	important  bool
	personal   bool
	tf         typeFilter
	denyAllow  []string
	hasRewrite bool
	rewrite    dnsRewriteSpec
}

func (bf badFilterSpec) sameSpec(o badFilterSpec) bool {
	return bf.pattern == o.pattern &&
		bf.kind == o.kind &&
		bf.allow == o.allow &&
		bf.important == o.important &&
		bf.personal == o.personal &&
		bf.tf.equal(o.tf) &&
		sameStringSlice(bf.denyAllow, o.denyAllow) &&
		bf.hasRewrite == o.hasRewrite &&
		bf.rewrite.equal(o.rewrite)
}

type parsedModifiers struct {
	important  bool
	badFilter  bool
	tf         typeFilter
	denyAllow  []string
	hasRewrite bool
	rewrite    dnsRewriteSpec
}

// OverridesBlock reports whether rw takes precedence over match when match is
// VerdictBlock. Hosts-file LoadRewriteList mappings (prio == 0) never override
// block rules; explicit AdGuard $dnsrewrite rules override block rules of
// equal or lower priority band while yielding to higher-priority blocks (e.g.
// personal block or $important block over an ordinary subscription $dnsrewrite).
func (rw RewriteResult) OverridesBlock(match Result) bool {
	if !rw.Matched || rw.prio == 0 {
		return false
	}
	if match.Verdict != VerdictBlock {
		return true
	}
	return rw.prio >= match.prio
}

func parseDNSRewriteValue(raw string) (dnsRewriteSpec, bool) {
	val := strings.TrimSpace(raw)
	if val == "" {
		return dnsRewriteSpec{}, false
	}
	switch strings.ToUpper(val) {
	case "NXDOMAIN":
		return dnsRewriteSpec{rcode: dns.RcodeNameError}, true
	case "REFUSED":
		return dnsRewriteSpec{rcode: dns.RcodeRefused}, true
	case "NOERROR":
		return dnsRewriteSpec{rcode: dns.RcodeSuccess, nodata: true}, true
	}

	if !strings.ContainsRune(val, ';') {
		return parseDNSRewriteIP("", val)
	}

	parts := strings.Split(val, ";")
	if len(parts) != 3 {
		return dnsRewriteSpec{}, false
	}
	rcodeStr := strings.ToUpper(strings.TrimSpace(parts[0]))
	rrtypeStr := strings.ToUpper(strings.TrimSpace(parts[1]))
	targetStr := strings.TrimSpace(parts[2])

	var rcode int
	switch rcodeStr {
	case "", "NOERROR":
		rcode = dns.RcodeSuccess
	case "NXDOMAIN":
		rcode = dns.RcodeNameError
	case "REFUSED":
		rcode = dns.RcodeRefused
	default:
		return dnsRewriteSpec{}, false
	}

	if rrtypeStr == "" && targetStr == "" {
		return dnsRewriteSpec{rcode: rcode, nodata: rcode == dns.RcodeSuccess}, true
	}
	if rcode != dns.RcodeSuccess || targetStr == "" {
		return dnsRewriteSpec{}, false
	}
	switch rrtypeStr {
	case "A", "AAAA":
		return parseDNSRewriteIP(rrtypeStr, targetStr)
	default:
		// External CNAME/HTTPS/TXT rewrites are rejected fail-closed so a remote
		// subscription cannot redirect queries to arbitrary third-party domains.
		return dnsRewriteSpec{}, false
	}
}

func parseDNSRewriteIP(wantType, rawIP string) (dnsRewriteSpec, bool) {
	ip := net.ParseIP(strings.TrimSpace(rawIP))
	if ip == nil || ip.IsMulticast() {
		return dnsRewriteSpec{}, false
	}
	if ip4 := ip.To4(); ip4 != nil {
		if wantType == "AAAA" {
			return dnsRewriteSpec{}, false
		}
		c := make(net.IP, net.IPv4len)
		copy(c, ip4)
		return dnsRewriteSpec{rcode: dns.RcodeSuccess, rrtype: dns.TypeA, ip: c}, true
	}
	ip16 := ip.To16()
	if ip16 == nil || wantType == "A" {
		return dnsRewriteSpec{}, false
	}
	c := make(net.IP, net.IPv6len)
	copy(c, ip16)
	return dnsRewriteSpec{rcode: dns.RcodeSuccess, rrtype: dns.TypeAAAA, ip: c}, true
}

func computeRewritePriority(personal, allow, important bool) priority {
	switch {
	case personal && important:
		return prioPersonalImportant
	case personal && allow:
		return prioPersonalAllow
	case personal:
		return prioPersonalBlock
	case important:
		return prioSubImportant
	case allow:
		return prioSubAllow
	default:
		return prioSubBlock
	}
}

func (e *Engine) isBadFilteredLocked(personal bool, pattern string, kind matchKind, allow, important bool, tf typeFilter, denyAllow []string, hasRewrite bool, rw dnsRewriteSpec) bool {
	if len(e.badFilters) == 0 {
		return false
	}
	specs := e.badFilters[pattern]
	for i := range specs {
		bf := &specs[i]
		if !bf.personal && personal {
			// A subscription $badfilter must never override the user's personal rules.
			continue
		}
		if bf.kind == kind &&
			bf.allow == allow &&
			bf.important == important &&
			bf.hasRewrite == hasRewrite &&
			bf.rewrite.equal(rw) &&
			bf.tf.equal(tf) &&
			sameStringSlice(bf.denyAllow, denyAllow) {
			return true
		}
	}
	return false
}

func (e *Engine) addBadFilterLocked(spec badFilterSpec) bool {
	if e.badFilters == nil {
		e.badFilters = make(map[string][]badFilterSpec)
	}
	existing := e.badFilters[spec.pattern]
	for i := range existing {
		if existing[i].sameSpec(spec) {
			e.duplicates++
			return false
		}
	}
	internedPat := e.arena.intern(spec.pattern)
	spec.pattern = internedPat
	if len(spec.denyAllow) > 0 {
		da := make([]string, len(spec.denyAllow))
		for i, d := range spec.denyAllow {
			da[i] = e.arena.intern(d)
		}
		spec.denyAllow = da
	}
	e.badFilters[internedPat] = append(existing, spec)
	e.evictBadFilteredLocked(spec)
	return true
}

func (e *Engine) evictBadFilteredLocked(spec badFilterSpec) {
	scopes := []bool{false}
	if spec.personal {
		scopes = []bool{false, true}
	}
	if spec.hasRewrite {
		for _, pScope := range scopes {
			prio := computeRewritePriority(pScope, spec.allow, spec.important)
			list := e.dnsRewrites[prio-1]
			if len(list) == 0 {
				continue
			}
			kept := list[:0]
			for i := range list {
				r := &list[i]
				if r.pattern == spec.pattern &&
					r.kind == spec.kind &&
					r.spec.equal(spec.rewrite) &&
					r.tf.equal(spec.tf) &&
					sameStringSlice(r.denyAllow, spec.denyAllow) {
					e.rewriteRules--
					continue
				}
				kept = append(kept, *r)
			}
			e.dnsRewrites[prio-1] = kept
		}
		return
	}

	for _, pScope := range scopes {
		prio := computePriority(pScope, spec.allow, spec.important)
		removed := e.buckets[prio-1].removeMatching(spec.pattern, spec.kind, spec.tf, spec.denyAllow)
		e.rules -= removed
	}
}

func (b *bucket) removeMatching(pattern string, kind matchKind, tf typeFilter, denyAllow []string) int {
	if b.count == 0 {
		return 0
	}
	switch kind {
	case matchExact:
		return b.removeDomainMap(b.exact, pattern, tf, denyAllow)
	case matchSuffix:
		return b.removeDomainMap(b.suffix, pattern, tf, denyAllow)
	default:
		if len(b.wildcards) == 0 {
			return 0
		}
		removed := 0
		kept := b.wildcards[:0]
		for i := range b.wildcards {
			w := &b.wildcards[i]
			if w.pattern == pattern && w.tf.equal(tf) && sameStringSlice(w.denyAllow, denyAllow) {
				b.count--
				removed++
				continue
			}
			kept = append(kept, *w)
		}
		b.wildcards = kept
		return removed
	}
}

func (b *bucket) removeDomainMap(m map[string]uint32, pattern string, tf typeFilter, denyAllow []string) int {
	if len(m) == 0 {
		return 0
	}
	cur, exists := m[pattern]
	if !exists {
		return 0
	}
	unconditional := tf.empty() && len(denyAllow) == 0
	if cur&overflowBit == 0 {
		if !unconditional {
			return 0
		}
		delete(m, pattern)
		b.count--
		return 1
	}

	removed := 0
	head := int32(cur &^ overflowBit)
	var prev int32 = -1
	for idx := head; idx >= 0; {
		ent := &b.overflow[idx]
		next := ent.next
		if ent.tf.equal(tf) && sameStringSlice(ent.denyAllow, denyAllow) {
			b.count--
			removed++
			if prev < 0 {
				head = next
			} else {
				b.overflow[prev].next = next
			}
		} else {
			prev = idx
		}
		idx = next
	}
	if head < 0 {
		delete(m, pattern)
	} else {
		m[pattern] = overflowBit | uint32(head)
	}
	return removed
}

func (e *Engine) insertDNSRewriteLocked(listIdx uint16, personal bool, raw, pattern string, kind matchKind, allow, important bool, tf typeFilter, denyAllow []string, spec dnsRewriteSpec) bool {
	if e.isBadFilteredLocked(personal, pattern, kind, allow, important, tf, denyAllow, true, spec) {
		return false
	}
	prio := computeRewritePriority(personal, allow, important)
	list := e.dnsRewrites[prio-1]
	for i := range list {
		r := &list[i]
		if r.pattern == pattern &&
			r.kind == kind &&
			r.spec.equal(spec) &&
			r.tf.equal(tf) &&
			sameStringSlice(r.denyAllow, denyAllow) {
			e.duplicates++
			return false
		}
	}

	internedPat := e.arena.intern(pattern)
	var storedDA []string
	if len(denyAllow) > 0 {
		storedDA = make([]string, len(denyAllow))
		for i, d := range denyAllow {
			storedDA[i] = e.arena.intern(d)
		}
	}
	var wildParts []string
	if kind == matchWildcard {
		wildParts = splitGlob(internedPat)
	}
	e.dnsRewrites[prio-1] = append(list, dnsRewriteRule{
		raw:       e.arena.intern(raw),
		pattern:   internedPat,
		wildParts: wildParts,
		listIdx:   listIdx,
		kind:      kind,
		tf:        tf,
		denyAllow: storedDA,
		spec:      spec,
	})
	e.hasDNSRewrites = true
	e.rewriteRules++
	return true
}

// MatchRewriteForUID evaluates per-app and global $dnsrewrite rules (honoring
// @@...$dnsrewrite exceptions, $important, $dnstype, and $denyallow) before
// falling back to exact hosts-file LoadRewriteList mappings.
func (e *Engine) MatchRewriteForUID(uid uint32, domain string, qtype uint16) RewriteResult {
	if e == nil {
		return RewriteResult{}
	}
	name := normalizeQueryName(domain)
	if name == "" {
		return RewriteResult{}
	}

	e.mu.RLock()
	defer e.mu.RUnlock()

	if uid > 0 && len(e.uidEngines) > 0 {
		if sub := e.uidEngines[uid]; sub != nil {
			sub.mu.RLock()
			res, disabled := sub.matchDNSRewriteLocked(name, qtype, 10)
			if !res.Matched && !disabled {
				res = sub.matchHostsRewriteLocked(name)
			}
			sub.mu.RUnlock()
			if disabled {
				return RewriteResult{}
			}
			if res.Matched {
				return res
			}
		}
	}

	res, disabled := e.matchDNSRewriteLocked(name, qtype, 0)
	if disabled {
		return RewriteResult{}
	}
	if res.Matched {
		return res
	}
	return e.matchHostsRewriteLocked(name)
}

func rewritePatternMatches(r *dnsRewriteRule, name string) (specificity int, ok bool) {
	switch r.kind {
	case matchExact:
		if name == r.pattern {
			return 1000 + len(r.pattern), true
		}
	case matchSuffix:
		if name == r.pattern || (len(name) > len(r.pattern) && name[len(name)-len(r.pattern)-1] == '.' && strings.HasSuffix(name, r.pattern)) {
			return 500 + len(r.pattern), true
		}
	case matchWildcard:
		if globMatchParts(r.wildParts, name) {
			return len(r.pattern), true
		}
	}
	return 0, false
}

func (e *Engine) matchDNSRewriteLocked(name string, qtype uint16, prioOffset int) (res RewriteResult, disabled bool) {
	if !e.hasDNSRewrites {
		return RewriteResult{}, false
	}
	for p := numPriorities - 1; p >= 0; p-- {
		list := e.dnsRewrites[p]
		if len(list) == 0 {
			continue
		}
		bestSpec := -1
		bestIdx := -1
		for i := range list {
			r := &list[i]
			if !r.tf.matches(qtype) || isDeniedAllow(r.denyAllow, name) {
				continue
			}
			specScore, hit := rewritePatternMatches(r, name)
			if !hit {
				continue
			}
			if r.spec.disableOnly {
				return RewriteResult{}, true
			}
			if specScore > bestSpec {
				bestSpec = specScore
				bestIdx = i
			}
		}
		if bestIdx < 0 {
			continue
		}

		win := &list[bestIdx]
		var listID string
		if int(win.listIdx) < len(e.listIDs) {
			listID = e.listIDs[win.listIdx]
		}
		out := RewriteResult{
			Matched: true,
			Rcode:   win.spec.rcode,
			NoData:  win.spec.nodata,
			Rule:    win.raw,
			ListID:  listID,
			Domain:  name,
			prio:    p + 1 + prioOffset,
		}
		if win.spec.rcode == dns.RcodeSuccess && !win.spec.nodata {
			// Aggregate all IPv4/IPv6 $dnsrewrite entries sharing the winning
			// pattern & kind in this priority band for dual-stack rewrites.
			for i := range list {
				r := &list[i]
				if r.kind != win.kind || r.pattern != win.pattern || r.spec.disableOnly || r.spec.rcode != dns.RcodeSuccess || r.spec.nodata {
					continue
				}
				if !r.tf.matches(qtype) || isDeniedAllow(r.denyAllow, name) {
					continue
				}
				switch r.spec.rrtype {
				case dns.TypeA:
					if !containsIP(out.IPv4, r.spec.ip) {
						ipCopy := make(net.IP, len(r.spec.ip))
						copy(ipCopy, r.spec.ip)
						out.IPv4 = append(out.IPv4, ipCopy)
					}
				case dns.TypeAAAA:
					if !containsIP(out.IPv6, r.spec.ip) {
						ipCopy := make(net.IP, len(r.spec.ip))
						copy(ipCopy, r.spec.ip)
						out.IPv6 = append(out.IPv6, ipCopy)
					}
				}
			}
		}
		return out, false
	}
	return RewriteResult{}, false
}

func (e *Engine) matchHostsRewriteLocked(name string) RewriteResult {
	ent, ok := e.rewrites[name]
	if !ok || (len(ent.ipv4) == 0 && len(ent.ipv6) == 0) {
		return RewriteResult{}
	}
	var listID string
	if int(ent.listIdx) < len(e.listIDs) {
		listID = e.listIDs[ent.listIdx]
	}
	v4 := make([]net.IP, len(ent.ipv4))
	copy(v4, ent.ipv4)
	v6 := make([]net.IP, len(ent.ipv6))
	copy(v6, ent.ipv6)
	return RewriteResult{
		Matched: true,
		Rule:    ent.rule,
		ListID:  listID,
		Domain:  name,
		IPv4:    v4,
		IPv6:    v6,
		prio:    0,
	}
}
