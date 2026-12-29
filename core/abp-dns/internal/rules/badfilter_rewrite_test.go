package rules

import (
	"strings"
	"testing"

	"github.com/miekg/dns"
)

func TestBadFilterOrderIndependenceAndScopeIsolation(t *testing.T) {
	// Case 1: $badfilter loaded AFTER the target rule evicts it cleanly without
	// whitelisting sibling ad subdomains.
	e1 := New()
	_, _ = e1.LoadList("subA", false, strings.NewReader("||wxs.qq.com^\n||ad.wxs.qq.com^\n"))
	_, _ = e1.LoadList("patch", false, strings.NewReader("||wxs.qq.com^$badfilter\n"))

	if got := e1.Match("wximg.wxs.qq.com", dns.TypeA); got.Verdict != VerdictNone {
		t.Fatalf("evicted parent rule still matched wximg.wxs.qq.com: %+v", got)
	}
	if got := e1.Match("ad.wxs.qq.com", dns.TypeA); got.Verdict != VerdictBlock {
		t.Fatalf("sibling ad rule should stay active, got %+v", got)
	}
	if e1.Len() != 1 {
		t.Fatalf("active rule count = %d, want 1", e1.Len())
	}

	// Case 2: $badfilter loaded BEFORE the target rule suppresses insertion.
	e2 := New()
	_, _ = e2.LoadList("patch", false, strings.NewReader("||wxs.qq.com^$badfilter\n"))
	_, _ = e2.LoadList("subA", false, strings.NewReader("||wxs.qq.com^\n||ad.wxs.qq.com^\n"))

	if got := e2.Match("wximg.wxs.qq.com", dns.TypeA); got.Verdict != VerdictNone {
		t.Fatalf("pre-registered badfilter did not suppress target rule: %+v", got)
	}
	if got := e2.Match("ad.wxs.qq.com", dns.TypeA); got.Verdict != VerdictBlock {
		t.Fatalf("sibling ad rule should stay active, got %+v", got)
	}

	// Case 3: Subscription $badfilter NEVER neutralizes a user's personal block rule,
	// whereas a personal $badfilter neutralizes both subscription and personal rules.
	_, _ = e2.LoadList("personal", true, strings.NewReader("||wxs.qq.com^\n"))
	if got := e2.Match("wximg.wxs.qq.com", dns.TypeA); got.Verdict != VerdictBlock {
		t.Fatalf("subscription $badfilter must not override user's personal rule, got %+v", got)
	}
	_, _ = e2.LoadList("personal", true, strings.NewReader("||wxs.qq.com^$badfilter\n"))
	if got := e2.Match("wximg.wxs.qq.com", dns.TypeA); got.Verdict != VerdictNone {
		t.Fatalf("personal $badfilter should evict personal rule, got %+v", got)
	}
}

func TestBadFilterModifiersWildcardAllowAndOverflow(t *testing.T) {
	e := New()
	_, _ = e.LoadList("sub", false, strings.NewReader(strings.Join([]string{
		"||multi.example^$dnstype=AAAA",
		"||multi.example^$dnstype=HTTPS",
		"||ads*.wild.example^",
		"@@||allow.example^",
		"0.0.0.0 hosts.example",
	}, "\n")))

	// Neutralize only the AAAA rule on multi.example, the wildcard, the allow, and hosts rule.
	_, _ = e.LoadList("fix", false, strings.NewReader(strings.Join([]string{
		"||multi.example^$dnstype=AAAA,badfilter",
		"||ads*.wild.example^$badfilter",
		"@@||allow.example^$badfilter",
		"0.0.0.0 hosts.example$badfilter",
	}, "\n")))

	if got := e.Match("multi.example", dns.TypeAAAA); got.Verdict != VerdictNone {
		t.Fatalf("AAAA overflow rule should be evicted, got %+v", got)
	}
	if got := e.Match("multi.example", dns.TypeHTTPS); got.Verdict != VerdictBlock {
		t.Fatalf("HTTPS overflow rule on same key should survive, got %+v", got)
	}
	if got := e.Match("ads1.wild.example", dns.TypeA); got.Verdict != VerdictNone {
		t.Fatalf("wildcard rule should be evicted, got %+v", got)
	}
	if got := e.Match("allow.example", dns.TypeA); got.Verdict != VerdictNone {
		t.Fatalf("allow rule should be evicted, got %+v", got)
	}
	if got := e.Match("hosts.example", dns.TypeA); got.Verdict != VerdictNone {
		t.Fatalf("hosts rule should be evicted, got %+v", got)
	}
}

func TestDNSRewriteDualStackRcodesExceptionsAndPrecedence(t *testing.T) {
	e := New()
	stats, err := e.LoadList("sub", false, strings.NewReader(strings.Join([]string{
		"||lan.example^$dnsrewrite=192.168.1.10",
		"||lan.example^$dnsrewrite=NOERROR;AAAA;fd00::10",
		"|exact.example^$dnsrewrite=10.0.0.2",
		"||dead.example^$dnsrewrite=NXDOMAIN",
		"||deny.example^$dnsrewrite=REFUSED",
		"||empty.example^$dnsrewrite=NOERROR",
		"@@||bypass.lan.example^$dnsrewrite",
		// Unsupported / unsafe $dnsrewrite targets must be skipped fail-closed:
		"||bad-cname.example^$dnsrewrite=NOERROR;CNAME;evil.example",
		"||bad-mcast.example^$dnsrewrite=224.0.0.1",
		"||bad-bare.example^$dnsrewrite",
		"@@||bad-allow-val.example^$dnsrewrite=1.2.3.4",
	}, "\n")))
	if err != nil {
		t.Fatalf("LoadList: %v", err)
	}
	if stats.Added != 7 || stats.Skipped != 4 {
		t.Fatalf("LoadStats = %+v, want Added=7 Skipped=4", stats)
	}

	// Subdomain dual-stack rewrite aggregation:
	rw := e.MatchRewriteForUID(0, "nas.lan.example.", dns.TypeA)
	if !rw.Matched || len(rw.IPv4) != 1 || rw.IPv4[0].String() != "192.168.1.10" || len(rw.IPv6) != 1 || rw.IPv6[0].String() != "fd00::10" {
		t.Fatalf("dual-stack $dnsrewrite = %+v", rw)
	}
	// @@||bypass.lan.example^$dnsrewrite disables lower-priority rewrite:
	if bp := e.MatchRewriteForUID(0, "bypass.lan.example", dns.TypeA); bp.Matched {
		t.Fatalf("@@$dnsrewrite exception did not disable rewrite: %+v", bp)
	}
	// Single-pipe |exact.example^ matches exact domain only, not subdomains:
	if !e.MatchRewrite("exact.example").Matched || e.MatchRewrite("sub.exact.example").Matched {
		t.Fatal("|exact.example^ anchor did not enforce exact-only matching")
	}
	// RCODE & NODATA rewrites:
	if nx := e.MatchRewrite("a.dead.example"); !nx.Matched || nx.Rcode != dns.RcodeNameError {
		t.Fatalf("NXDOMAIN rewrite = %+v", nx)
	}
	if rf := e.MatchRewrite("a.deny.example"); !rf.Matched || rf.Rcode != dns.RcodeRefused {
		t.Fatalf("REFUSED rewrite = %+v", rf)
	}
	if nd := e.MatchRewrite("a.empty.example"); !nd.Matched || !nd.NoData || nd.Rcode != dns.RcodeSuccess {
		t.Fatalf("NOERROR nodata rewrite = %+v", nd)
	}

	// Precedence check vs block rules and hosts LoadRewriteList:
	_, _ = e.LoadRewriteList("hosts", strings.NewReader("140.82.114.4 gh.example\n"))
	_, _ = e.LoadList("subBlock", false, strings.NewReader("||gh.example^\n||lan.example^\n"))
	// 1. Hosts LoadRewriteList still yields to block rules ("拦截规则优先于映射"):
	ghMatch := e.Match("gh.example", dns.TypeA)
	ghRW := e.MatchRewrite("gh.example")
	if ghRW.OverridesBlock(ghMatch) {
		t.Fatal("hosts LoadRewriteList must not override block rules")
	}
	// 2. Subscription $dnsrewrite overrides ordinary subscription block rule:
	lanMatch := e.Match("nas.lan.example", dns.TypeA)
	lanRW := e.MatchRewrite("nas.lan.example")
	if !lanRW.OverridesBlock(lanMatch) {
		t.Fatal("subscription $dnsrewrite should override basic subscription block")
	}
	// 3. Personal block rule overrides subscription $dnsrewrite:
	_, _ = e.LoadList("personal", true, strings.NewReader("||lan.example^\n"))
	pMatch := e.Match("nas.lan.example", dns.TypeA)
	if lanRW.OverridesBlock(pMatch) {
		t.Fatal("subscription $dnsrewrite must not override personal block rule")
	}
	// 4. $badfilter can neutralize a $dnsrewrite rule:
	_, _ = e.LoadList("fix", false, strings.NewReader("||dead.example^$dnsrewrite=NXDOMAIN,badfilter\n"))
	if e.MatchRewrite("a.dead.example").Matched {
		t.Fatal("$badfilter did not evict $dnsrewrite rule")
	}
}
