package rules

import (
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
	if e.Len() != 0 || e.Match("x", dns.TypeA).Verdict != VerdictNone {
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
		e.AddRule("hot", false, "||hot.example^")
	}
	wg.Wait()
	if e.Len() != 101 {
		t.Fatalf("Len = %d, want 101", e.Len())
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
		"||example.com^$denyallow=sub.example.com",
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
