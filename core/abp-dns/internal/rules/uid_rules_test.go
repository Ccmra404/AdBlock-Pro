package rules

import (
	"strings"
	"testing"

	"github.com/miekg/dns"
)

func TestEnginePerAppUIDRulesPrecedenceAndIsolation(t *testing.T) {
	e := New()
	if _, err := e.LoadList("10007", false, strings.NewReader("||shared.cdn.example^\n||global-ad.example^\n")); err != nil {
		t.Fatal(err)
	}
	// UID 10201 gets a scoped allow for shared.cdn.example without unblocking it globally.
	s1 := e.LoadUIDLines(10201, "app:10201", []string{"@@||shared.cdn.example^"})
	if s1.Added != 1 {
		t.Fatalf("s1.Added = %d, want 1", s1.Added)
	}
	// UID 10202 gets a scoped block for feed.example without affecting other apps.
	s2 := e.LoadUIDLines(10202, "app:10202", []string{"||feed.example^"})
	if s2.Added != 1 {
		t.Fatalf("s2.Added = %d, want 1", s2.Added)
	}
	if got := e.Len(); got != 4 {
		t.Fatalf("Len() = %d, want 4", got)
	}

	// UID 10201: shared.cdn.example allowed, global-ad.example still blocked, feed.example untouched.
	if res := e.MatchForUID(10201, "img.shared.cdn.example", dns.TypeA); res.Verdict != VerdictAllow || res.ListID != "app:10201" {
		t.Fatalf("uid 10201 shared.cdn = %+v, want allow app:10201", res)
	}
	if res := e.MatchForUID(10201, "global-ad.example", dns.TypeA); res.Verdict != VerdictBlock {
		t.Fatalf("uid 10201 global-ad = %+v, want block", res)
	}
	if res := e.MatchForUID(10201, "feed.example", dns.TypeA); res.Verdict != VerdictNone {
		t.Fatalf("uid 10201 feed = %+v, want none", res)
	}

	// UID 10202 and global (UID 0): shared.cdn.example stays blocked; feed.example blocked ONLY for 10202.
	if res := e.MatchForUID(10202, "img.shared.cdn.example", dns.TypeA); res.Verdict != VerdictBlock {
		t.Fatalf("uid 10202 shared.cdn = %+v, want block", res)
	}
	if res := e.MatchForUID(0, "img.shared.cdn.example", dns.TypeA); res.Verdict != VerdictBlock {
		t.Fatalf("uid 0 shared.cdn = %+v, want block", res)
	}
	if res := e.MatchForUID(10202, "api.feed.example", dns.TypeA); res.Verdict != VerdictBlock || res.ListID != "app:10202" {
		t.Fatalf("uid 10202 feed = %+v, want block app:10202", res)
	}
	if res := e.MatchForUID(0, "api.feed.example", dns.TypeA); res.Verdict != VerdictNone {
		t.Fatalf("uid 0 feed = %+v, want none", res)
	}
}
