package rules

import (
	"strconv"
	"strings"
	"sync"
	"testing"

	"github.com/miekg/dns"
)

func loadLines(t *testing.T, e *Engine, id string, personal bool, lines ...string) LoadStats {
	t.Helper()
	stats, err := e.LoadList(id, personal, strings.NewReader(strings.Join(lines, "\n")))
	if err != nil {
		t.Fatalf("LoadList(%s): %v", id, err)
	}
	return stats
}

func assertVerdict(t *testing.T, e *Engine, name string, qtype uint16, want Verdict, wantList string) Result {
	t.Helper()
	got := e.Match(name, qtype)
	if got.Verdict != want {
		t.Fatalf("Match(%q, %d) verdict = %v, want %v (result %+v)", name, qtype, got.Verdict, want, got)
	}
	if wantList != "" && got.ListID != wantList {
		t.Fatalf("Match(%q, %d) list = %q, want %q", name, qtype, got.ListID, wantList)
	}
	return got
}

func TestHostsRules(t *testing.T) {
	e := New()
	stats := loadLines(t, e, "hosts", true,
		"0.0.0.0 ads.example",
		"127.0.0.1 tracker.example telemetry.example # inline comment",
		"127.0.0.1 localhost",
		"::1 ip6-localhost",
		"192.168.1.10 router.example", // not a block IP -> unsupported
	)
	if stats.Added != 2 {
		t.Fatalf("lines with rules = %d, want 2 (stats %+v)", stats.Added, stats)
	}
	if e.Len() != 3 {
		t.Fatalf("rules = %d, want 3", e.Len())
	}
	res := assertVerdict(t, e, "ads.example", dns.TypeA, VerdictBlock, "hosts")
	if !strings.Contains(res.Rule, "0.0.0.0 ads.example") {
		t.Fatalf("rule text = %q", res.Rule)
	}
	assertVerdict(t, e, "TRACKER.example.", dns.TypeAAAA, VerdictBlock, "hosts")
	assertVerdict(t, e, "telemetry.example", dns.TypeA, VerdictBlock, "hosts")
	// Hosts entries match exactly, not subdomains.
	assertVerdict(t, e, "sub.ads.example", dns.TypeA, VerdictNone, "")
	assertVerdict(t, e, "localhost", dns.TypeA, VerdictNone, "")
	assertVerdict(t, e, "router.example", dns.TypeA, VerdictNone, "")
}

func TestSuffixPlainDomainAndAnchors(t *testing.T) {
	e := New()
	loadLines(t, e, "sub", false,
		"||blocked.example^",
		"plain.example",
		"||deep.plain.example^",
	)
	assertVerdict(t, e, "blocked.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "a.b.blocked.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "notblocked.example", dns.TypeA, VerdictNone, "")
	assertVerdict(t, e, "plain.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "www.plain.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "x.deepplain.example", dns.TypeA, VerdictNone, "")
}

func TestAllowAndImportant(t *testing.T) {
	e := New()
	loadLines(t, e, "sub", false,
		"||ads.example^",
		"@@||ok.ads.example^",
	)
	assertVerdict(t, e, "ads.example", dns.TypeA, VerdictBlock, "sub")
	res := assertVerdict(t, e, "ok.ads.example", dns.TypeA, VerdictAllow, "sub")
	if !strings.Contains(res.Rule, "@@") {
		t.Fatalf("allow rule text = %q", res.Rule)
	}

	// $important beats a plain allow in the same list.
	loadLines(t, e, "sub-important", false,
		"||important.example^$important",
		"@@||important.example^",
	)
	assertVerdict(t, e, "important.example", dns.TypeA, VerdictBlock, "sub-important")
	res = assertVerdict(t, e, "important.example", dns.TypeA, VerdictBlock, "sub-important")
	if !strings.Contains(res.Rule, "$important") {
		t.Fatalf("important rule text = %q", res.Rule)
	}
}

func TestPriorityBands(t *testing.T) {
	e := New()
	loadLines(t, e, "sub", false,
		"||sub-block.example^",
		"@@||sub-allow.example^",
		"||sub-important.example^$important",
	)
	loadLines(t, e, "personal", true,
		"||sub-allow.example^",
		"@@||sub-important.example^",
		"@@||personal-allow.example^",
		"||personal-allow.example^$important",
	)

	// personal block (4) > subscription allow (2)
	assertVerdict(t, e, "sub-allow.example", dns.TypeA, VerdictBlock, "personal")
	// personal allow (5) > subscription $important (3)
	assertVerdict(t, e, "sub-important.example", dns.TypeA, VerdictAllow, "personal")
	// personal $important block (6) > personal allow (5)
	assertVerdict(t, e, "personal-allow.example", dns.TypeA, VerdictBlock, "personal")
	// subscription block still applies without a personal match
	assertVerdict(t, e, "sub-block.example", dns.TypeA, VerdictBlock, "sub")
}

func TestDNSTypeFilter(t *testing.T) {
	e := New()
	loadLines(t, e, "sub", false,
		"||only-a.example^$dnstype=A",
		"||not-aaaa.example^$dnstype=~AAAA",
		"||both.example^$dnstype=A|AAAA",
		"||https-only.example^$dnstype=HTTPS",
	)
	assertVerdict(t, e, "only-a.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "only-a.example", dns.TypeAAAA, VerdictNone, "")
	assertVerdict(t, e, "not-aaaa.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "not-aaaa.example", dns.TypeAAAA, VerdictNone, "")
	assertVerdict(t, e, "both.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "both.example", dns.TypeAAAA, VerdictBlock, "sub")
	assertVerdict(t, e, "both.example", dns.TypeTXT, VerdictNone, "")
	assertVerdict(t, e, "https-only.example", dns.TypeHTTPS, VerdictBlock, "sub")
	assertVerdict(t, e, "https-only.example", dns.TypeA, VerdictNone, "")
	// qtype 0 means "any type".
	assertVerdict(t, e, "only-a.example", 0, VerdictBlock, "sub")
}

func TestWildcards(t *testing.T) {
	e := New()
	loadLines(t, e, "sub", false,
		"||ads*.example^",
		"*.tracker.example",
	)
	assertVerdict(t, e, "ads1.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "ads-more.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "example", dns.TypeA, VerdictNone, "")
	assertVerdict(t, e, "x.tracker.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "tracker.example", dns.TypeA, VerdictNone, "")
}

func TestIgnoreUnsupported(t *testing.T) {
	e := New()
	stats := loadLines(t, e, "misc", false,
		"\ufeff||bom.example^",
		"! comment",
		"# another comment",
		"example.com##.ad-banner",
		"example.com#@#.ad-banner",
		"/^ads?[0-9]+\\.example\\.com$/",
		"|https://example.com^",
		"||path.example/path",
		"",
	)
	if e.Len() != 1 {
		t.Fatalf("Len = %d, want 1 (stats %+v)", e.Len(), stats)
	}
	assertVerdict(t, e, "bom.example", dns.TypeA, VerdictBlock, "misc")
}

func TestClearAndLen(t *testing.T) {
	e := New()
	loadLines(t, e, "sub", false, "||a.example^", "||b.example^")
	if e.Len() != 2 {
		t.Fatalf("Len = %d", e.Len())
	}
	e.Clear()
	if e.Len() != 0 || e.Match("a.example", dns.TypeA).Verdict != VerdictNone {
		t.Fatalf("Clear did not reset engine")
	}
}

func TestNilEngine(t *testing.T) {
	var e *Engine
	if e.Len() != 0 || e.DuplicateCount() != 0 || e.Match("x", dns.TypeA).Verdict != VerdictNone {
		t.Fatalf("nil engine should be inert")
	}
	if e.AddRule("x", false, "||x^") {
		t.Fatalf("nil engine AddRule should return false")
	}
}

func TestConcurrentMatchAndLoad(t *testing.T) {
	e := New()
	loadLines(t, e, "base", false, "||base.example^")
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 500; j++ {
				e.Match("a.base.example", dns.TypeA)
				e.Match("missing.example", dns.TypeAAAA)
			}
		}()
	}
	for i := 0; i < 100; i++ {
		e.AddRule("hot", false, "||hot-"+strconv.Itoa(i)+".example^")
	}
	wg.Wait()
	if e.Len() != 101 {
		t.Fatalf("Len = %d, want 101", e.Len())
	}
	if e.DuplicateCount() != 0 {
		t.Fatalf("DuplicateCount = %d, want 0", e.DuplicateCount())
	}
}

func TestGlobMatch(t *testing.T) {
	tests := []struct {
		pattern, s string
		want       bool
	}{
		{"ads*.example", "ads1.example", true},
		{"ads*.example", "ads.example", true},
		{"ads*.example", "badads.example", false},
		{"*ads.example", "badads.example", true},
		{"*", "anything", true},
		{"a*b*c", "aXXbYYc", true},
		{"a*b*c", "acb", false},
		{"plain", "plain", true},
		{"plain", "plainx", false},
	}
	for _, tc := range tests {
		if got := globMatch(tc.pattern, tc.s); got != tc.want {
			t.Errorf("globMatch(%q, %q) = %v, want %v", tc.pattern, tc.s, got, tc.want)
		}
	}
}

// assertNoMatch asserts that a rule was not loaded and cannot match any type.
func assertNoMatch(t *testing.T, e *Engine, name string) {
	t.Helper()
	for _, qtype := range []uint16{0, dns.TypeA, dns.TypeAAAA} {
		if got := e.Match(name, qtype); got.Verdict != VerdictNone {
			t.Fatalf("Match(%q, %d) = %+v, want no match (rule should have been skipped)", name, qtype, got)
		}
	}
}

func TestRejectUnsupportedModifiers(t *testing.T) {
	lines := []string{
		// Browser-only modifiers that have no DNS meaning.
		"||example.com^$domain=foo.com",
		"@@.doubleclick.net^$domain=mcstatic.com",
		"||example.com^$third-party",
		"||example.com^$script",
		"||example.com^$image",
		"||example.com^$popup",
		// AdGuard DNS modifiers abp-dns does not implement yet.
		"||example.com^$client=1.2.3.4",
		// Unknown modifier plus supported ones.
		"||example.com^$important,domain=foo.com",
		"||example.com^$unknown",
		// Empty modifier lists and empty segments.
		"||example.com^$",
		"||example.com^$important,",
		"||example.com^$,important",
	}
	for _, line := range lines {
		e := New()
		if e.AddRule("sub", false, line) {
			t.Errorf("AddRule(%q) = true, want false", line)
			continue
		}
		if e.Len() != 0 {
			t.Errorf("AddRule(%q) added %d rules, want 0", line, e.Len())
		}
		assertNoMatch(t, e, "example.com")
		assertNoMatch(t, e, "sub.example.com")
		assertNoMatch(t, e, "doubleclick.net")
	}
}

// TestRejectedAllowDoesNotWidenScope is the regression test for
// "@@.doubleclick.net^$domain=mcstatic.com" turning into a global allow rule.
func TestRejectedAllowDoesNotWidenScope(t *testing.T) {
	e := New()
	stats := loadLines(t, e, "sub", false,
		"@@.doubleclick.net^$domain=mcstatic.com",
		"||doubleclick.net^",
	)
	if stats.Added != 1 || stats.Skipped != 1 {
		t.Fatalf("stats = %+v, want 1 added and 1 skipped", stats)
	}
	if e.Len() != 1 {
		t.Fatalf("Len = %d, want 1", e.Len())
	}
	// The blanket block rule must still apply: the scoped allow was dropped.
	assertVerdict(t, e, "doubleclick.net", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "ad.doubleclick.net", dns.TypeAAAA, VerdictBlock, "sub")
	// And the domain named only in the dropped $domain= was never a pattern.
	assertNoMatch(t, e, "mcstatic.com")
}

func TestRejectInvalidDNSType(t *testing.T) {
	lines := []string{
		"||example.com^$dnstype=INVALID",
		"||example.com^$dnstype=",
		"||example.com^$dnstype=A|INVALID",
		"||example.com^$dnstype=A|",
		"||example.com^$dnstype=~",
		"@@||example.com^$dnstype=INVALID",
		"||example.com^$dnstype=A|AAAA|~HTTPS",
		"||example.com^$dnstype=A,dnstype=~AAAA",
		"@@||example.com^$dnstype=A|~AAAA",
	}
	for _, line := range lines {
		e := New()
		if e.AddRule("sub", false, line) {
			t.Errorf("AddRule(%q) = true, want false", line)
			continue
		}
		if e.Len() != 0 {
			t.Errorf("AddRule(%q) added %d rules, want 0", line, e.Len())
		}
		// Crucially, the rule must not degrade into "all DNS types".
		assertNoMatch(t, e, "example.com")
		assertNoMatch(t, e, "www.example.com")
	}
}

func TestSupportedModifiersStillApply(t *testing.T) {
	e := New()
	stats := loadLines(t, e, "sub", false,
		"||important.example^$important",
		"||only-a.example^$dnstype=A",
		"||lower-case.example^$DNSTYPE=a",
		"||not-aaaa.example^$dnstype=~AAAA",
		"||not-a-or-aaaa.example^$dnstype=~A|~AAAA",
		"||both.example^$dnstype=A|AAAA",
		"0.0.0.0 ads.example",
		"@@||ok.example^",
	)
	if stats.Added != 8 || stats.Skipped != 0 {
		t.Fatalf("stats = %+v, want 8 added and 0 skipped", stats)
	}
	if e.Len() != 8 {
		t.Fatalf("Len = %d, want 8", e.Len())
	}

	assertVerdict(t, e, "important.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "only-a.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "only-a.example", dns.TypeAAAA, VerdictNone, "")
	assertVerdict(t, e, "lower-case.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "lower-case.example", dns.TypeAAAA, VerdictNone, "")
	assertVerdict(t, e, "not-aaaa.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "not-aaaa.example", dns.TypeAAAA, VerdictNone, "")
	assertVerdict(t, e, "not-a-or-aaaa.example", dns.TypeA, VerdictNone, "")
	assertVerdict(t, e, "not-a-or-aaaa.example", dns.TypeAAAA, VerdictNone, "")
	assertVerdict(t, e, "not-a-or-aaaa.example", dns.TypeTXT, VerdictBlock, "sub")
	assertVerdict(t, e, "both.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "both.example", dns.TypeAAAA, VerdictBlock, "sub")
	assertVerdict(t, e, "both.example", dns.TypeTXT, VerdictNone, "")
	assertVerdict(t, e, "ads.example", dns.TypeA, VerdictBlock, "sub")
	assertVerdict(t, e, "ok.example", dns.TypeA, VerdictAllow, "sub")
}

func TestLoadStatsCountRejectedModifiersAsSkipped(t *testing.T) {
	e := New()
	stats := loadLines(t, e, "mixed", false,
		"||keep.example^",
		"||example.com^$third-party",
		"@@.doubleclick.net^$domain=mcstatic.com",
		"||invalid.example^$dnstype=INVALID",
		"||mixed-dnstype.example^$dnstype=A|AAAA|~HTTPS",
		"||split-dnstype.example^$dnstype=A,dnstype=~AAAA",
		"0.0.0.0 ads.example",
	)
	if stats.Lines != 7 {
		t.Fatalf("stats.Lines = %d, want 7", stats.Lines)
	}
	if stats.Added != 2 {
		t.Fatalf("stats.Added = %d, want 2 (stats %+v)", stats.Added, stats)
	}
	if stats.Skipped != 5 {
		t.Fatalf("stats.Skipped = %d, want 5 (stats %+v)", stats.Skipped, stats)
	}
	if e.Len() != 2 {
		t.Fatalf("Len = %d, want 2", e.Len())
	}
	assertVerdict(t, e, "keep.example", dns.TypeA, VerdictBlock, "mixed")
	assertVerdict(t, e, "ads.example", dns.TypeA, VerdictBlock, "mixed")
	assertNoMatch(t, e, "example.com")
	assertNoMatch(t, e, "doubleclick.net")
	assertNoMatch(t, e, "invalid.example")
	assertNoMatch(t, e, "mixed-dnstype.example")
	assertNoMatch(t, e, "split-dnstype.example")
}

func TestDenyAllowModifier(t *testing.T) {
	t.Run("block single and multi-domain with subdomains and boundary isolation", func(t *testing.T) {
		e := New()
		stats := loadLines(t, e, "sub", false,
			"||example.com^$denyallow=good.example.com|OK.Example.Com",
			"||single.example^$DENYALLOW=safe.single.example",
		)
		if stats.Added != 2 || stats.Skipped != 0 {
			t.Fatalf("stats = %+v, want 2 added, 0 skipped", stats)
		}
		assertVerdict(t, e, "example.com", dns.TypeA, VerdictBlock, "sub")
		assertVerdict(t, e, "ads.example.com", dns.TypeA, VerdictBlock, "sub")
		// Boundary isolation: label prefix must not be treated as a subdomain.
		assertVerdict(t, e, "notgood.example.com", dns.TypeA, VerdictBlock, "sub")
		// Excluded domains and their subdomains skip the rule (VerdictNone, not VerdictAllow).
		assertVerdict(t, e, "good.example.com", dns.TypeA, VerdictNone, "")
		assertVerdict(t, e, "a.b.good.example.com", dns.TypeAAAA, VerdictNone, "")
		assertVerdict(t, e, "ok.example.com", dns.TypeA, VerdictNone, "")
		assertVerdict(t, e, "sub.ok.example.com", dns.TypeA, VerdictNone, "")
		assertVerdict(t, e, "safe.single.example", dns.TypeA, VerdictNone, "")
		assertVerdict(t, e, "x.safe.single.example", dns.TypeA, VerdictNone, "")
		assertVerdict(t, e, "other.single.example", dns.TypeA, VerdictBlock, "sub")
	})

	t.Run("excluded rule falls through instead of forcing allow", func(t *testing.T) {
		e := New()
		loadLines(t, e, "personal", true,
			"||example.com^$denyallow=ok.example.com",
		)
		loadLines(t, e, "sub", false,
			"||ok.example.com^",
		)
		// Personal rule skips ok.example.com, so lower-priority subscription block still applies.
		assertVerdict(t, e, "ok.example.com", dns.TypeA, VerdictBlock, "sub")
		assertVerdict(t, e, "ads.example.com", dns.TypeA, VerdictBlock, "personal")
	})

	t.Run("exception rule with denyallow preserves block on excluded subdomain", func(t *testing.T) {
		e := New()
		loadLines(t, e, "sub", false,
			"||example.com^",
			"@@||example.com^$denyallow=ads.example.com",
		)
		assertVerdict(t, e, "example.com", dns.TypeA, VerdictAllow, "sub")
		assertVerdict(t, e, "www.example.com", dns.TypeA, VerdictAllow, "sub")
		assertVerdict(t, e, "notads.example.com", dns.TypeA, VerdictAllow, "sub")
		assertVerdict(t, e, "ads.example.com", dns.TypeA, VerdictBlock, "sub")
		assertVerdict(t, e, "cdn.ads.example.com", dns.TypeAAAA, VerdictBlock, "sub")
	})

	t.Run("combines with important, dnstype, wildcards and exact hosts", func(t *testing.T) {
		e := New()
		loadLines(t, e, "sub", false,
			"@@||combo.example^",
			"||combo.example^$denyallow=ok.combo.example,dnstype=A,important",
			"||ads*.wild.example^$denyallow=ads1.wild.example",
			"0.0.0.0 exact.example$denyallow=exact.example",
		)
		// $important beats @@ for A queries except ok.combo.example.
		assertVerdict(t, e, "combo.example", dns.TypeA, VerdictBlock, "sub")
		assertVerdict(t, e, "combo.example", dns.TypeAAAA, VerdictAllow, "sub")
		assertVerdict(t, e, "ok.combo.example", dns.TypeA, VerdictAllow, "sub")
		assertVerdict(t, e, "sub.ok.combo.example", dns.TypeA, VerdictAllow, "sub")
		// Wildcard bucket honors $denyallow.
		assertVerdict(t, e, "ads2.wild.example", dns.TypeA, VerdictBlock, "sub")
		assertVerdict(t, e, "ads1.wild.example", dns.TypeA, VerdictNone, "")
		// Exact bucket honors $denyallow.
		assertVerdict(t, e, "exact.example", dns.TypeA, VerdictNone, "")
	})

	t.Run("single-label TLDs and multi-label domains", func(t *testing.T) {
		e := New()
		stats := loadLines(t, e, "sub", false,
			"*$denyallow=com|net",
		)
		if stats.Added != 1 || stats.Skipped != 0 {
			t.Fatalf("stats = %+v, want 1 added, 0 skipped", stats)
		}
		assertVerdict(t, e, "com", dns.TypeA, VerdictNone, "")
		assertVerdict(t, e, "example.com", dns.TypeA, VerdictNone, "")
		assertVerdict(t, e, "sub.example.net", dns.TypeA, VerdictNone, "")
		assertVerdict(t, e, "example.org", dns.TypeA, VerdictBlock, "sub")
		assertVerdict(t, e, "example.mycom", dns.TypeA, VerdictBlock, "sub")

		e2 := New()
		loadLines(t, e2, "sub", false,
			"*$denyallow=co.uk|com",
		)
		assertVerdict(t, e2, "site.co.uk", dns.TypeA, VerdictNone, "")
		assertVerdict(t, e2, "example.com", dns.TypeA, VerdictNone, "")
		assertVerdict(t, e2, "site.uk", dns.TypeA, VerdictBlock, "sub")
		assertVerdict(t, e2, "site.org.uk", dns.TypeA, VerdictBlock, "sub")
	})

	t.Run("invalid denyallow skips whole rule fail-closed", func(t *testing.T) {
		invalid := []string{
			"||example.com^$denyallow",
			"||example.com^$denyallow=",
			"||example.com^$denyallow=ok.example.com|",
			"||example.com^$denyallow=|ok.example.com",
			"||example.com^$denyallow=a.example.com||b.example.com",
			"||example.com^$denyallow=~ok.example.com",
			"||example.com^$denyallow=*.ok.example.com",
			"||example.com^$denyallow=1.2.3.4",
			"||example.com^$denyallow=::1",
			"||example.com^$denyallow=1.2.3",
			"||example.com^$denyallow=internal.123",
			"||example.com^$denyallow=_acme-challenge.example.com",
			"||example.com^$denyallow=foo_bar.example.com",
			"||example.com^$denyallow=ok.example.com/path",
			"||example.com^$denyallow=.ok.example.com",
			"||example.com^$denyallow=ok.example.com.",
			"||example.com^$denyallow=ok..example.com",
			"||example.com^$denyallow=-ok.example.com",
			"||example.com^$denyallow=ok-.example.com",
			"||example.com^$denyallow=ok.example.com,denyallow=other.example.com",
			"||example.com^$denyallow=ok.example.com,domain=foo.com",
			"@@||example.com^$denyallow=*.ok.example.com",
			"@@||example.com^$denyallow=",
		}
		e := New()
		stats := loadLines(t, e, "sub", false, invalid...)
		if stats.Added != 0 || stats.Skipped != len(invalid) {
			t.Fatalf("stats = %+v, want 0 added and %d skipped", stats, len(invalid))
		}
		if e.Len() != 0 {
			t.Fatalf("Len = %d, want 0", e.Len())
		}
		assertNoMatch(t, e, "example.com")
		assertNoMatch(t, e, "ads.example.com")
		assertNoMatch(t, e, "ok.example.com")
	})
}

func TestCompactRawFidelityAndOverflowChaining(t *testing.T) {
	e := New()
	loadLines(t, e, "listA", false,
		"plain.example",
		"||adblock.example^",
		"@@||allow.example^",
		"||imp.example^$important",
		"0.0.0.0 zero.example",
		"127.0.0.1 loop.example",
		"||MiXeD.Example^",
		"||typed.example^$dnstype=A",
		"||exotic.example^$dnstype=CAA",
	)
	loadLines(t, e, "listB", false,
		"||typed.example^$dnstype=AAAA",
		"||adblock.example^", // second list on same domain -> overflow chain, listA still wins
	)

	cases := []struct {
		domain   string
		qtype    uint16
		wantV    Verdict
		wantRule string
		wantList string
	}{
		{"plain.example", dns.TypeA, VerdictBlock, "plain.example", "listA"},
		{"sub.adblock.example", dns.TypeA, VerdictBlock, "||adblock.example^", "listA"},
		{"allow.example", dns.TypeA, VerdictAllow, "@@||allow.example^", "listA"},
		{"imp.example", dns.TypeA, VerdictBlock, "||imp.example^$important", "listA"},
		{"zero.example", dns.TypeA, VerdictBlock, "0.0.0.0 zero.example", "listA"},
		{"loop.example", dns.TypeA, VerdictBlock, "127.0.0.1 loop.example", "listA"},
		{"mixed.example", dns.TypeA, VerdictBlock, "||MiXeD.Example^", "listA"},
		{"typed.example", dns.TypeA, VerdictBlock, "||typed.example^$dnstype=A", "listA"},
		{"typed.example", dns.TypeAAAA, VerdictBlock, "||typed.example^$dnstype=AAAA", "listB"},
		{"typed.example", dns.TypeTXT, VerdictNone, "", ""},
		{"exotic.example", dns.TypeCAA, VerdictBlock, "||exotic.example^$dnstype=CAA", "listA"},
		{"exotic.example", dns.TypeA, VerdictNone, "", ""},
	}
	for _, tc := range cases {
		got := e.Match(tc.domain, tc.qtype)
		if got.Verdict != tc.wantV || got.Rule != tc.wantRule || got.ListID != tc.wantList {
			t.Fatalf("Match(%q, %d) = %+v, want verdict=%v rule=%q list=%q", tc.domain, tc.qtype, got, tc.wantV, tc.wantRule, tc.wantList)
		}
	}
}

func TestLoadRewriteListAndMatchRewrite(t *testing.T) {
	e := New()
	input := strings.Join([]string{
		"# github-hosts sample",
		"140.82.114.4 github.com www.github.com # inline comment",
		"140.82.114.3 github.com",
		"140.82.114.4 github.com", // duplicate IP should not double-count
		"2606:4700::6810:84e5 dual.example",
		"104.16.132.229 dual.example",
		"0.0.0.0 blocked.example",      // block IP skipped in rewrite list
		"127.0.0.1 localhost",          // loopback + localhost skipped
		"::1 ip6-localhost",            // IPv6 loopback skipped
		"224.0.0.1 multicast.example",  // multicast skipped
		"not-an-ip invalid.example",    // invalid IP skipped
		"140.82.114.4 *.wild.example",  // wildcard skipped
		"140.82.114.4",                 // missing host skipped
		"192.168.1.50 nas.home.arpa",   // LAN IPv4 allowed
	}, "\n")

	stats, err := e.LoadRewriteList("1009", strings.NewReader(input))
	if err != nil {
		t.Fatal(err)
	}
	// Unique valid mappings:
	// github.com (2 IPv4), www.github.com (1 IPv4), dual.example (1 IPv6 + 1 IPv4), nas.home.arpa (1 IPv4) = 6
	if stats.Added != 6 {
		t.Fatalf("stats.Added = %d, want 6 (%+v)", stats.Added, stats)
	}
	if e.RewriteLen() != 6 || e.Len() != 6 {
		t.Fatalf("RewriteLen=%d Len=%d, want 6/6", e.RewriteLen(), e.Len())
	}
	if e.DuplicateCount() != 1 {
		t.Fatalf("DuplicateCount = %d, want 1", e.DuplicateCount())
	}

	gh := e.MatchRewrite("GitHub.com.")
	if !gh.Matched || gh.ListID != "1009" || len(gh.IPv4) != 2 || len(gh.IPv6) != 0 {
		t.Fatalf("MatchRewrite(github.com) = %+v", gh)
	}
	if gh.IPv4[0].String() != "140.82.114.4" || gh.IPv4[1].String() != "140.82.114.3" {
		t.Fatalf("github.com IPv4 = %v", gh.IPv4)
	}
	if sub := e.MatchRewrite("api.github.com"); sub.Matched {
		t.Fatalf("subdomain must not inherit exact hosts rewrite: %+v", sub)
	}

	dual := e.MatchRewrite("dual.example")
	if !dual.Matched || len(dual.IPv4) != 1 || len(dual.IPv6) != 1 {
		t.Fatalf("MatchRewrite(dual.example) = %+v", dual)
	}
	if e.MatchRewrite("blocked.example").Matched || e.MatchRewrite("localhost").Matched {
		t.Fatalf("block/loopback hosts entries must be skipped in rewrite lists")
	}

	e.Clear()
	if e.RewriteLen() != 0 || e.DuplicateCount() != 0 || e.MatchRewrite("github.com").Matched {
		t.Fatalf("Clear did not reset rewrites")
	}
}

func TestDuplicateCountCrossSubscription(t *testing.T) {
	e := New()
	subAStats, err := e.LoadList("subA", false, strings.NewReader(strings.Join([]string{
		"||ads.example^",
		"0.0.0.0 tracker.example",
		"@@||safe.example^",
		"||ad*.cdn.example^",
		"||typed.example^$dnstype=A",
		"||shared.example^",
	}, "\n")))
	if err != nil {
		t.Fatal(err)
	}
	if subAStats.Added != 6 || subAStats.Duplicates != 0 {
		t.Fatalf("subA stats = %+v, want Added=6 Duplicates=0", subAStats)
	}
	subBStats, err := e.LoadList("subB", false, strings.NewReader(strings.Join([]string{
		"||ads.example^",            // dup #1: same adblock domain across lists
		"ADS.Example.",              // dup #2: normalized plain domain in same suffix bucket
		"127.0.0.1 TRACKER.example", // dup #3: hosts exact duplicate across lists
		"@@||safe.example^",         // dup #4: duplicate allow rule
		"||ad*.cdn.example^",        // dup #5: duplicate wildcard rule
		"||typed.example^$dnstype=A",
		// dup #6 above; below are NOT duplicates:
		"||typed.example^$dnstype=AAAA", // different $dnstype modifier
		"@@||shared.example^",           // allow bucket != block bucket
		"||shared.example^$important",   // important bucket != block bucket
		"||tracker.example^",            // suffix != exact hosts
	}, "\n")))
	if err != nil {
		t.Fatal(err)
	}
	if subBStats.Added != 4 || subBStats.Duplicates != 6 {
		t.Fatalf("subB stats = %+v, want Added=4 Duplicates=6", subBStats)
	}
	// Personal block sits in a higher priority band than subscription block.
	loadLines(t, e, "personal", true,
		"||ads.example^",
	)
	// Cross-list rewrite duplicates count only when both domain and IP repeat.
	if _, err := e.LoadRewriteList("rwA", strings.NewReader("140.82.114.4 github.com\n")); err != nil {
		t.Fatal(err)
	}
	rwBStats, err := e.LoadRewriteList("rwB", strings.NewReader("140.82.114.4 github.com\n140.82.114.3 github.com\n"))
	if err != nil {
		t.Fatal(err)
	}
	if rwBStats.Added != 1 || rwBStats.Duplicates != 1 {
		t.Fatalf("rwB stats = %+v, want Added=1 Duplicates=1", rwBStats)
	}

	// Effective rules: 6 (subA) + 4 unique (subB) + 1 (personal) + 2 (rewrites) = 13.
	if got := e.Len(); got != 13 {
		t.Fatalf("Len = %d, want 13", got)
	}
	// Duplicates: 6 filter duplicates + 1 rewrite duplicate = 7.
	if got := e.DuplicateCount(); got != 7 {
		t.Fatalf("DuplicateCount = %d, want 7", got)
	}
	// Winning list for subscription match stays subA (personal overrides ads.example).
	assertVerdict(t, e, "tracker.example", dns.TypeA, VerdictBlock, "subA")
	assertVerdict(t, e, "typed.example", dns.TypeA, VerdictBlock, "subA")
	assertVerdict(t, e, "typed.example", dns.TypeAAAA, VerdictBlock, "subB")
	assertVerdict(t, e, "shared.example", dns.TypeA, VerdictBlock, "subB")

	e.Clear()
	if e.DuplicateCount() != 0 || e.Len() != 0 {
		t.Fatalf("Clear did not reset counts: len=%d dup=%d", e.Len(), e.DuplicateCount())
	}
}
