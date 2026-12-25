package querylog

import (
	"encoding/json"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"testing"
	"time"
)

func newTestLog(t *testing.T, capacity int) *Log {
	t.Helper()
	l := New(capacity)
	l.Configure(Settings{Enabled: true})
	return l
}

func TestDefaultCapacity(t *testing.T) {
	l := New(0)
	if got, want := l.Cap(), DefaultCapacity; got != want {
		t.Fatalf("Cap() = %d, want %d", got, want)
	}
	if l.Len() != 0 {
		t.Fatalf("Len() = %d, want 0", l.Len())
	}
}

func TestClientUIDPersistedAndSerialized(t *testing.T) {
	l := newTestLog(t, 4)
	if !l.Add(Entry{QName: "ads.example", ClientUID: 10123}) {
		t.Fatal("Add with client UID failed")
	}
	if !l.Add(Entry{QName: "ok.example"}) {
		t.Fatal("Add without client UID failed")
	}
	got := l.Entries(Query{})
	if len(got) != 2 {
		t.Fatalf("len = %d, want 2", len(got))
	}
	// Newest first: ok.example (no UID) then ads.example (UID 10123).
	if got[0].ClientUID != 0 {
		t.Errorf("unknown UID = %d, want 0", got[0].ClientUID)
	}
	if got[1].ClientUID != 10123 {
		t.Errorf("stored UID = %d, want 10123", got[1].ClientUID)
	}
	withUID, err := json.Marshal(got[1])
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(withUID), `"client_uid":10123`) {
		t.Errorf("marshalled entry lacks client_uid: %s", withUID)
	}
	withoutUID, err := json.Marshal(got[0])
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(withoutUID), "client_uid") {
		t.Errorf("zero client UID was not omitted: %s", withoutUID)
	}
	// Clearing the ring must not leak a stale UID into a recycled slot.
	l.Clear()
	l.Add(Entry{QName: "fresh.example"})
	if got := l.Entries(Query{}); len(got) != 1 || got[0].ClientUID != 0 {
		t.Fatalf("entry after Clear = %+v", got)
	}
}

func TestSourceSerialized(t *testing.T) {
	l := newTestLog(t, 4)
	if !l.Add(Entry{QName: "example.com", QType: 65, Source: "sni", ClientUID: 10123}) {
		t.Fatal("Add with source failed")
	}
	if !l.Add(Entry{QName: "dns.example"}) {
		t.Fatal("Add without source failed")
	}
	got := l.Entries(Query{})
	sniRaw, err := json.Marshal(got[1])
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(sniRaw), `"source":"sni"`) {
		t.Errorf("SNI entry lacks source: %s", sniRaw)
	}
	dnsRaw, err := json.Marshal(got[0])
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(dnsRaw), "source") {
		t.Errorf("empty source was not omitted: %s", dnsRaw)
	}
}

func TestAddAndNewestFirst(t *testing.T) {
	l := newTestLog(t, 5)
	base := time.Now().Add(-time.Hour)
	for i := 0; i < 3; i++ {
		if !l.Add(Entry{Time: base.Add(time.Duration(i) * time.Second), QName: fmt.Sprintf("d%d.example", i)}) {
			t.Fatalf("Add(%d) = false", i)
		}
	}
	got := l.Entries(Query{})
	if len(got) != 3 {
		t.Fatalf("len = %d, want 3", len(got))
	}
	for i, want := range []string{"d2.example", "d1.example", "d0.example"} {
		if got[i].QName != want {
			t.Errorf("entry %d = %q, want %q", i, got[i].QName, want)
		}
	}
}

func TestRingOverwritesOldest(t *testing.T) {
	l := newTestLog(t, 3)
	for i := 0; i < 10; i++ {
		l.Add(Entry{QName: fmt.Sprintf("d%d.example", i)})
	}
	if l.Len() != 3 {
		t.Fatalf("Len() = %d, want 3", l.Len())
	}
	got := l.Entries(Query{})
	want := []string{"d9.example", "d8.example", "d7.example"}
	for i := range want {
		if got[i].QName != want[i] {
			t.Fatalf("entry %d = %q, want %q", i, got[i].QName, want[i])
		}
	}
	stats := l.Stats()
	if stats.Total != 10 {
		t.Errorf("Total = %d, want 10", stats.Total)
	}
}

func TestDisabledDropsEntries(t *testing.T) {
	l := New(4)
	if l.Add(Entry{QName: "ads.example"}) {
		t.Fatal("Add succeeded while disabled")
	}
	if l.Len() != 0 {
		t.Fatalf("Len() = %d, want 0", l.Len())
	}
	if l.Stats().Dropped != 1 {
		t.Fatalf("Dropped = %d, want 1", l.Stats().Dropped)
	}

	l.Configure(Settings{Enabled: true})
	if !l.Add(Entry{QName: "ads.example"}) {
		t.Fatal("Add failed after enabling")
	}
}

func TestIgnoredDomains(t *testing.T) {
	l := New(8)
	l.Configure(Settings{Enabled: true, Ignored: []string{"Private.Example", "local."}})
	if l.Add(Entry{QName: "host.private.example."}) {
		t.Fatal("ignored subdomain was recorded")
	}
	if l.Add(Entry{QName: "local"}) {
		t.Fatal("ignored exact domain was recorded")
	}
	if !l.Add(Entry{QName: "public.example"}) {
		t.Fatal("unrelated domain was dropped")
	}
	if l.Len() != 1 {
		t.Fatalf("Len() = %d, want 1", l.Len())
	}
}

func TestAnonymizeClientIP(t *testing.T) {
	l := New(4)
	l.Configure(Settings{Enabled: true, AnonymizeClientIP: true})
	if !l.Add(Entry{QName: "a.example", ClientIP: "192.168.10.42"}) {
		t.Fatal("Add failed")
	}
	if !l.Add(Entry{QName: "b.example", ClientIP: "2001:db8:1:2:3:4:5:6"}) {
		t.Fatal("Add failed")
	}
	got := l.Entries(Query{})
	if got[1].ClientIP != "192.168.10.0" {
		t.Errorf("IPv4 = %q, want 192.168.10.0", got[1].ClientIP)
	}
	if got[0].ClientIP != "2001:db8:1:2::" {
		t.Errorf("IPv6 = %q, want 2001:db8:1:2::", got[0].ClientIP)
	}
	if AnonymizeIP("not-an-ip") != "" {
		t.Error("AnonymizeIP accepted a non-IP value")
	}
	if ip := AnonymizeIP("127.0.0.1"); net.ParseIP(ip) == nil {
		t.Errorf("AnonymizeIP returned unparsable %q", ip)
	}
}

func TestSearchPaginationAndVerdict(t *testing.T) {
	l := New(16)
	l.Configure(Settings{Enabled: true})
	base := time.Now().Add(-time.Hour)
	for i := 0; i < 10; i++ {
		verdict := VerdictAllowed
		name := fmt.Sprintf("ok%d.example", i)
		if i%2 == 1 {
			verdict = VerdictBlocked
			name = fmt.Sprintf("ads%d.example", i)
		}
		l.Add(Entry{Time: base.Add(time.Duration(i) * time.Second), QName: name, Verdict: verdict, ListID: "42"})
	}

	page := l.Entries(Query{Search: "ADS", Limit: 2, Offset: 1})
	if len(page) != 2 {
		t.Fatalf("len = %d, want 2", len(page))
	}
	if page[0].QName != "ads7.example" || page[1].QName != "ads5.example" {
		t.Fatalf("page = %q,%q", page[0].QName, page[1].QName)
	}

	blocked := l.Entries(Query{Verdict: VerdictBlocked, Limit: 100})
	if len(blocked) != 5 {
		t.Fatalf("blocked len = %d, want 5", len(blocked))
	}

	byList := l.Entries(Query{Search: "42"})
	if len(byList) != 10 {
		t.Fatalf("search by ListID matched %d, want 10", len(byList))
	}
}

func TestOlderThanCursor(t *testing.T) {
	l := New(16)
	l.Configure(Settings{Enabled: true})
	base := time.Now().Add(-time.Minute)
	for i := 0; i < 5; i++ {
		l.Add(Entry{Time: base.Add(time.Duration(i) * time.Second), QName: fmt.Sprintf("d%d.example", i)})
	}
	cursor := base.Add(3 * time.Second)
	got := l.Entries(Query{OlderThan: cursor})
	if len(got) != 3 {
		t.Fatalf("len = %d, want 3", len(got))
	}
	for _, e := range got {
		if !e.Time.Before(cursor) {
			t.Errorf("entry %s is not older than cursor", e.QName)
		}
	}
}

func TestClearKeepsStats(t *testing.T) {
	l := New(4)
	l.Configure(Settings{Enabled: true})
	l.Add(Entry{QName: "a.example", Verdict: VerdictBlocked})
	l.Add(Entry{QName: "b.example"})
	l.Clear()
	if l.Len() != 0 {
		t.Fatalf("Len() = %d, want 0", l.Len())
	}
	stats := l.Stats()
	if stats.Total != 2 || stats.Blocked != 1 || stats.Allowed != 1 {
		t.Fatalf("stats = %+v", stats)
	}
}

func TestStatsAverageDuration(t *testing.T) {
	l := New(4)
	l.Configure(Settings{Enabled: true})
	l.Add(Entry{QName: "a.example", DurationMS: 10})
	l.Add(Entry{QName: "b.example", DurationMS: 30})
	if got := l.Stats().AvgDurationMS; got < 19.9 || got > 20.1 {
		t.Fatalf("AvgDurationMS = %f, want 20", got)
	}
}

func TestResetStats(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "ads.example", Verdict: VerdictBlocked, DurationMS: 10})
	l.Add(Entry{QName: "ok.example", DurationMS: 20})
	l.Add(Entry{QName: "ignored.example", Verdict: VerdictBlocked, DurationMS: 30})
	if got := l.Stats(); got.Total != 3 || got.Blocked != 2 || got.Allowed != 1 || got.AvgDurationMS != 20 {
		t.Fatalf("stats before reset = %+v", got)
	}

	path := filepath.Join(t.TempDir(), "stats.json")
	if err := l.ResetStats(path); err != nil {
		t.Fatalf("ResetStats: %v", err)
	}
	if got := l.Stats(); got.Total != 0 || got.Blocked != 0 || got.Allowed != 0 || got.Dropped != 0 || got.AvgDurationMS != 0 {
		t.Fatalf("stats after reset = %+v, want all zero", got)
	}
	if got := l.TopQueried(0); len(got) != 0 {
		t.Fatalf("TopQueried after reset = %+v, want empty", got)
	}
	if got := l.TopBlocked(0); len(got) != 0 {
		t.Fatalf("TopBlocked after reset = %+v, want empty", got)
	}
	// The query log itself is not part of the statistics and survives the reset.
	if l.Len() != 3 {
		t.Fatalf("Len() after reset = %d, want 3", l.Len())
	}

	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read stats file: %v", err)
	}
	var persisted persistedStats
	if err := json.Unmarshal(raw, &persisted); err != nil {
		t.Fatalf("decode stats file %q: %v", raw, err)
	}
	if persisted.Week != isoWeekNow() || persisted.Total != 0 || persisted.Blocked != 0 || persisted.Allowed != 0 || len(persisted.FilterHits) != 0 || len(persisted.UIDBlocked) != 0 {
		t.Fatalf("persisted stats = %+v, want zero for current week", persisted)
	}
	if _, err := os.Stat(path + ".tmp"); !os.IsNotExist(err) {
		t.Fatalf("temporary stats file was left behind: %v", err)
	}

	// New queries start counting from zero again, and the next save keeps the
	// reset file instead of restoring an older snapshot.
	l.Add(Entry{QName: "fresh.example"})
	if got := l.Stats().Total; got != 1 {
		t.Fatalf("Total after reset + Add = %d, want 1", got)
	}
	if err := l.SaveStats(path); err != nil {
		t.Fatalf("SaveStats after reset: %v", err)
	}
	raw, err = os.ReadFile(path)
	if err != nil {
		t.Fatalf("read stats file after save: %v", err)
	}
	if err := json.Unmarshal(raw, &persisted); err != nil {
		t.Fatalf("decode stats file after save: %v", err)
	}
	if persisted.Total != 1 || persisted.Blocked != 0 || persisted.Allowed != 1 {
		t.Fatalf("persisted stats after save = %+v", persisted)
	}
}

func TestResetStatsWithoutPathAndNilLog(t *testing.T) {
	l := newTestLog(t, 4)
	l.Add(Entry{QName: "ads.example", Verdict: VerdictBlocked})
	if err := l.ResetStats(""); err != nil {
		t.Fatalf("ResetStats(\"\"): %v", err)
	}
	if got := l.Stats(); got.Total != 0 || got.Blocked != 0 {
		t.Fatalf("stats = %+v after pathless reset", got)
	}

	var nilLog *Log
	if err := nilLog.ResetStats("stats.json"); err != nil {
		t.Fatalf("nil ResetStats: %v", err)
	}
}

func TestConcurrentResetAndSaveStats(t *testing.T) {
	l := newTestLog(t, 16)
	path := filepath.Join(t.TempDir(), "stats.json")
	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(3)
		go func() {
			defer wg.Done()
			for j := 0; j < 200; j++ {
				l.Add(Entry{QName: "ads.example", Verdict: VerdictBlocked})
				l.Stats()
			}
		}()
		go func() {
			defer wg.Done()
			for j := 0; j < 200; j++ {
				_ = l.ResetStats(path)
			}
		}()
		go func() {
			defer wg.Done()
			for j := 0; j < 200; j++ {
				_ = l.SaveStats(path)
			}
		}()
	}
	wg.Wait()
	if got := l.Stats(); got.Total != got.Blocked+got.Allowed {
		t.Fatalf("inconsistent counters after concurrent reset: %+v", got)
	}
}

func TestZeroTimeIsFilled(t *testing.T) {
	l := New(2)
	l.Configure(Settings{Enabled: true})
	before := time.Now()
	l.Add(Entry{QName: "a.example"})
	entry := l.Entries(Query{})[0]
	if entry.Time.Before(before) || entry.Time.After(time.Now().Add(time.Second)) {
		t.Fatalf("time = %v, want now", entry.Time)
	}
	if entry.Verdict != VerdictAllowed {
		t.Fatalf("verdict = %q, want allowed", entry.Verdict)
	}
}

func TestEntriesFilterByUID(t *testing.T) {
	l := New(8)
	l.Configure(Settings{Enabled: true})
	l.Add(Entry{QName: "app1.example", ClientUID: 10100, Verdict: VerdictAllowed})
	l.Add(Entry{QName: "app2.example", ClientUID: 10200, Verdict: VerdictBlocked})
	l.Add(Entry{QName: "unknown.example", ClientUID: 0, Verdict: VerdictAllowed})
	l.Add(Entry{QName: "app1-ad.example", ClientUID: 10100, Verdict: VerdictBlocked})

	got := l.Entries(Query{UID: 10100})
	if len(got) != 2 || got[0].QName != "app1-ad.example" || got[1].QName != "app1.example" {
		t.Fatalf("Entries(UID=10100) = %+v, want [app1-ad.example, app1.example]", got)
	}
	if all := l.Entries(Query{}); len(all) != 4 {
		t.Fatalf("Entries(UID=0) = %d, want 4", len(all))
	}
}

func TestParseVerdictFilter(t *testing.T) {
	valid := []struct {
		raw  string
		want Verdict
	}{
		{"", ""},
		{"   ", ""},
		{"all", ""},
		{" ALL ", ""},
		{"blocked", VerdictBlocked},
		{"  BLOCKED  ", VerdictBlocked},
		{"allowed", VerdictAllowed},
		{"Allowed", VerdictAllowed},
		{"whitelisted", VerdictWhitelisted},
		{" WhiteListed ", VerdictWhitelisted},
		{"rewritten", VerdictRewritten},
		{"REWRITTEN", VerdictRewritten},
	}
	for _, tc := range valid {
		got, ok := ParseVerdictFilter(tc.raw)
		if !ok || got != tc.want {
			t.Errorf("ParseVerdictFilter(%q) = (%q, %v), want (%q, true)", tc.raw, got, ok, tc.want)
		}
	}
	for _, bad := range []string{"bogus", "block", "allow", "rewrite", "whitelist", "sni"} {
		if got, ok := ParseVerdictFilter(bad); ok || got != "" {
			t.Errorf("ParseVerdictFilter(%q) = (%q, %v), want (\"\", false)", bad, got, ok)
		}
	}
}

func TestEntriesFilterByVerdict(t *testing.T) {
	l := newTestLog(t, 16)
	base := time.Now().Add(-time.Minute)
	l.Add(Entry{Time: base, QName: "plain.example", Verdict: VerdictAllowed, Upstream: "load_balance 223.5.5.5:53"})
	l.Add(Entry{Time: base.Add(time.Second), QName: "blocked.example", Verdict: VerdictBlocked, Rule: "||blocked.example^", ListID: "1"})
	l.Add(Entry{Time: base.Add(2 * time.Second), QName: "white.example", Verdict: VerdictAllowed, Rule: "@@||white.example^", ListID: "2", Upstream: "load_balance 223.5.5.5:53"})
	l.Add(Entry{Time: base.Add(3 * time.Second), QName: "rewrite.example", Verdict: VerdictAllowed, Rule: "140.82.114.4 rewrite.example", ListID: "3", Upstream: "rewrite"})
	l.Add(Entry{Time: base.Add(4 * time.Second), QName: "sni.example", Verdict: VerdictAllowed, Source: "sni"})

	names := func(entries []Entry) []string {
		out := make([]string, len(entries))
		for i, e := range entries {
			out[i] = e.QName
		}
		return out
	}
	assertNames := func(verdict Verdict, want ...string) {
		t.Helper()
		got := names(l.Entries(Query{Verdict: verdict}))
		if len(got) != len(want) {
			t.Fatalf("Entries(Verdict=%q) = %v, want %v", verdict, got, want)
		}
		for i := range want {
			if got[i] != want[i] {
				t.Fatalf("Entries(Verdict=%q)[%d] = %q, want %q (all %v)", verdict, i, got[i], want[i], got)
			}
		}
	}

	assertNames("", "sni.example", "rewrite.example", "white.example", "blocked.example", "plain.example")
	assertNames(VerdictAll, "sni.example", "rewrite.example", "white.example", "blocked.example", "plain.example")
	assertNames(Verdict(" ALL "), "sni.example", "rewrite.example", "white.example", "blocked.example", "plain.example")
	assertNames(VerdictBlocked, "blocked.example")
	assertNames(VerdictAllowed, "sni.example", "rewrite.example", "white.example", "plain.example")
	assertNames(VerdictWhitelisted, "white.example")
	assertNames(VerdictRewritten, "rewrite.example")
	assertNames(Verdict("bogus"))
}

func TestEntriesFilterByUIDVerdictSearchAndPagination(t *testing.T) {
	l := newTestLog(t, 512)
	base := time.Now().Add(-10 * time.Minute)
	// Seed 8 older blocked entries for target UID 10123, plus blocked noise from another UID.
	for i := 0; i < 8; i++ {
		l.Add(Entry{
			Time:      base.Add(time.Duration(i) * time.Second),
			QName:     fmt.Sprintf("ad-%d.target.example", i),
			ClientUID: 10123,
			Verdict:   VerdictBlocked,
			Rule:      "||target.example^",
		})
		l.Add(Entry{
			Time:      base.Add(time.Duration(i)*time.Second + 500*time.Millisecond),
			QName:     fmt.Sprintf("ad-%d.other.example", i),
			ClientUID: 10999,
			Verdict:   VerdictBlocked,
			Rule:      "||other.example^",
		})
	}
	// Flood with 250 newer allowed queries from UID 10123 so an unfiltered limit=200 misses old blocks.
	for i := 0; i < 250; i++ {
		l.Add(Entry{
			Time:      base.Add(time.Minute + time.Duration(i)*time.Second),
			QName:     fmt.Sprintf("ok-%d.target.example", i),
			ClientUID: 10123,
			Verdict:   VerdictAllowed,
			Upstream:  "load_balance 223.5.5.5:53",
		})
	}

	page1 := l.Entries(Query{UID: 10123, Verdict: VerdictBlocked, Limit: 5})
	if len(page1) != 5 {
		t.Fatalf("page1 len = %d, want 5", len(page1))
	}
	for i, want := range []string{"ad-7.target.example", "ad-6.target.example", "ad-5.target.example", "ad-4.target.example", "ad-3.target.example"} {
		if page1[i].QName != want || page1[i].ClientUID != 10123 || page1[i].Verdict != VerdictBlocked {
			t.Fatalf("page1[%d] = %+v, want %s", i, page1[i], want)
		}
	}

	page2 := l.Entries(Query{UID: 10123, Verdict: VerdictBlocked, Limit: 5, Offset: 5})
	if len(page2) != 3 {
		t.Fatalf("page2 len = %d, want 3", len(page2))
	}
	for i, want := range []string{"ad-2.target.example", "ad-1.target.example", "ad-0.target.example"} {
		if page2[i].QName != want {
			t.Fatalf("page2[%d] = %q, want %q", i, page2[i].QName, want)
		}
	}

	// Combine uid + verdict + search + pagination.
	searched := l.Entries(Query{UID: 10123, Verdict: VerdictBlocked, Search: "AD-4", Limit: 5})
	if len(searched) != 1 || searched[0].QName != "ad-4.target.example" {
		t.Fatalf("searched = %+v, want [ad-4.target.example]", searched)
	}
}

func TestTopDomainsWhenQueryLogDisabled(t *testing.T) {
	l := New(8)
	l.Configure(Settings{Enabled: false})
	l.Add(Entry{QName: "ads.example", Verdict: VerdictBlocked})
	l.Add(Entry{QName: "ads.example", Verdict: VerdictBlocked})
	l.Add(Entry{QName: "tracker.example", Verdict: VerdictBlocked})
	l.Add(Entry{QName: "ok.example"})
	l.Add(Entry{QName: "ok.example"})
	l.Add(Entry{QName: "ok.example"})
	l.Add(Entry{QName: "other.example"})

	stats := l.Stats()
	if stats.Total != 7 || stats.Blocked != 3 {
		t.Fatalf("stats = %+v, want total=7 blocked=3", stats)
	}
	if l.Len() != 0 {
		t.Fatalf("entries were recorded while disabled: %d", l.Len())
	}

	queried := l.TopQueried(20)
	wantQueried := []DomainCount{
		{Domain: "ok.example", Count: 3},
		{Domain: "ads.example", Count: 2},
		{Domain: "other.example", Count: 1},
		{Domain: "tracker.example", Count: 1},
	}
	if len(queried) != len(wantQueried) {
		t.Fatalf("TopQueried = %+v", queried)
	}
	for i, want := range wantQueried {
		if queried[i] != want {
			t.Fatalf("TopQueried[%d] = %+v, want %+v (all %+v)", i, queried[i], want, queried)
		}
	}

	blocked := l.TopBlocked(20)
	wantBlocked := []DomainCount{
		{Domain: "ads.example", Count: 2},
		{Domain: "tracker.example", Count: 1},
	}
	if len(blocked) != len(wantBlocked) || blocked[0] != wantBlocked[0] || blocked[1] != wantBlocked[1] {
		t.Fatalf("TopBlocked = %+v, want %+v", blocked, wantBlocked)
	}
	if got := l.TopBlocked(1); len(got) != 1 || got[0].Domain != "ads.example" {
		t.Fatalf("TopBlocked(1) = %+v", got)
	}

	// Clearing the ring buffer keeps the cumulative rankings.
	l.Clear()
	if got := l.TopQueried(20); len(got) != len(wantQueried) {
		t.Fatalf("TopQueried after Clear = %+v", got)
	}
}

func TestDomainCountersAreBounded(t *testing.T) {
	l := New(8)
	l.Configure(Settings{Enabled: false})
	for i := 0; i < MaxTrackedDomains+512; i++ {
		l.Add(Entry{QName: fmt.Sprintf("d%d.example", i)})
	}
	top := l.TopQueried(0)
	if len(top) > MaxTrackedDomains {
		t.Fatalf("tracked domains = %d, want <= %d", len(top), MaxTrackedDomains)
	}
	// The oldest (count 1) entries are evicted; the most recent stay.
	found := false
	for _, item := range top {
		if item.Domain == fmt.Sprintf("d%d.example", MaxTrackedDomains+511) {
			found = true
			break
		}
	}
	if !found {
		t.Fatal("recently queried domain was evicted")
	}
}

func TestConcurrentAccess(t *testing.T) {
	l := New(64)
	l.Configure(Settings{Enabled: true, AnonymizeClientIP: true})
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			for j := 0; j < 500; j++ {
				l.Add(Entry{
					QName:    fmt.Sprintf("host%d.example", j%17),
					ClientIP: "10.0.0.1",
					Verdict:  VerdictAllowed,
				})
				_ = l.Entries(Query{Search: "example", Limit: 10})
				if j%97 == 0 {
					l.Len()
					l.Stats()
					l.Configure(Settings{Enabled: true, AnonymizeClientIP: j%2 == 0})
					if j%291 == 0 {
						l.Clear()
					}
				}
			}
		}(i)
	}
	wg.Wait()
	if l.Len() > l.Cap() {
		t.Fatalf("Len() = %d exceeds Cap() = %d", l.Len(), l.Cap())
	}
}

func TestConcurrentClearAndAdd(t *testing.T) {
	l := New(8)
	l.Configure(Settings{Enabled: true})
	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(2)
		go func() {
			defer wg.Done()
			for j := 0; j < 1000; j++ {
				l.Add(Entry{QName: "ads.example"})
			}
		}()
		go func() {
			defer wg.Done()
			for j := 0; j < 1000; j++ {
				l.Clear()
			}
		}()
	}
	wg.Wait()
	if l.Stats().Total != 4000 {
		t.Fatalf("Total = %d, want 4000", l.Stats().Total)
	}
}

func TestWeekRolloverClearsDomainCounters(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "ads.example", Verdict: VerdictBlocked})
	l.Add(Entry{QName: "ok.example"})

	// Simulate the log having been written in a previous ISO week.
	l.mu.Lock()
	l.week = "2000-W01"
	l.savedWeek = l.week
	l.savedTotal = l.total
	l.mu.Unlock()

	// A stale week is hidden from readers even before the next write.
	if got := l.Stats(); got != (Stats{}) {
		t.Fatalf("stats for stale week = %+v, want zero", got)
	}
	if got := l.TopQueried(0); len(got) != 0 {
		t.Fatalf("TopQueried for stale week = %+v, want empty", got)
	}
	if got := l.TopBlocked(0); len(got) != 0 {
		t.Fatalf("TopBlocked for stale week = %+v, want empty", got)
	}

	// The next query rolls the week over and must rebuild both maps.
	if !l.Add(Entry{QName: "fresh.example"}) {
		t.Fatal("Add after rollover failed")
	}
	if got := l.Stats(); got.Total != 1 || got.Blocked != 0 || got.Allowed != 1 || got.Dropped != 0 {
		t.Fatalf("stats after rollover = %+v", got)
	}
	l.mu.RLock()
	queried, blocked := len(l.queried), len(l.blockedDomains)
	l.mu.RUnlock()
	if queried != 1 || blocked != 0 {
		t.Fatalf("domain maps after rollover: queried=%d blocked=%d, want 1/0", queried, blocked)
	}
	if got := l.TopQueried(0); len(got) != 1 || got[0] != (DomainCount{Domain: "fresh.example", Count: 1}) {
		t.Fatalf("TopQueried after rollover = %+v", got)
	}
	if got := l.TopBlocked(0); len(got) != 0 {
		t.Fatalf("TopBlocked after rollover = %+v, want empty", got)
	}
}

func TestWeekRolloverOnSaveRebuildsRankings(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "ads.example", Verdict: VerdictBlocked})
	l.Add(Entry{QName: "ok.example"})

	l.mu.Lock()
	l.week = "2000-W01"
	l.savedWeek = l.week
	l.savedTotal = l.total
	l.mu.Unlock()

	path := filepath.Join(t.TempDir(), "stats.json")
	if err := l.SaveStats(path); err != nil {
		t.Fatalf("SaveStats across week rollover: %v", err)
	}

	l.mu.RLock()
	queried, blocked := len(l.queried), len(l.blockedDomains)
	l.mu.RUnlock()
	if queried != 0 || blocked != 0 {
		t.Fatalf("domain maps after save rollover: queried=%d blocked=%d, want 0/0", queried, blocked)
	}
	if got := l.Stats(); got != (Stats{}) {
		t.Fatalf("stats after save rollover = %+v, want zero", got)
	}
	var persisted persistedStats
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read stats file: %v", err)
	}
	if err := json.Unmarshal(raw, &persisted); err != nil {
		t.Fatalf("decode stats file: %v", err)
	}
	if persisted.Week != isoWeekNow() || persisted.Total != 0 || persisted.Blocked != 0 || persisted.Allowed != 0 || len(persisted.FilterHits) != 0 || len(persisted.UIDBlocked) != 0 {
		t.Fatalf("persisted stats after rollover = %+v, want zero for current week", persisted)
	}
}

func TestSaveStatsWriteFailureKeepsStateDirty(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "ads.example", Verdict: VerdictBlocked})

	root := t.TempDir()
	path := filepath.Join(root, "missing", "stats.json")
	if err := l.SaveStats(path); err == nil {
		t.Fatal("SaveStats succeeded with a missing parent directory")
	}
	l.mu.RLock()
	savedTotal, savedWeek := l.savedTotal, l.savedWeek
	l.mu.RUnlock()
	if savedTotal != 0 || savedWeek != "" {
		t.Fatalf("failed save was recorded as persisted: total=%d week=%q", savedTotal, savedWeek)
	}

	// Once the directory exists the same state must be retried and persisted.
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatalf("create stats directory: %v", err)
	}
	if err := l.SaveStats(path); err != nil {
		t.Fatalf("SaveStats after creating directory: %v", err)
	}
	var persisted persistedStats
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read stats file: %v", err)
	}
	if err := json.Unmarshal(raw, &persisted); err != nil {
		t.Fatalf("decode stats file: %v", err)
	}
	if persisted.Total != 1 || persisted.Blocked != 1 || persisted.Allowed != 0 {
		t.Fatalf("persisted stats after retry = %+v", persisted)
	}
}

func TestSaveStatsRenameFailureCleansTemporaryFile(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "ok.example"})

	dir := t.TempDir()
	target := filepath.Join(dir, "stats.json")
	// A directory at the target path makes the final rename fail while the
	// temporary file can still be written.
	if err := os.Mkdir(target, 0o700); err != nil {
		t.Fatalf("create blocking directory: %v", err)
	}
	if err := l.SaveStats(target); err == nil {
		t.Fatal("SaveStats succeeded while the target is a directory")
	}
	if _, err := os.Stat(target + ".tmp"); !os.IsNotExist(err) {
		t.Fatalf("temporary stats file was left behind: %v", err)
	}
	if err := os.Remove(target); err != nil {
		t.Fatalf("remove blocking directory: %v", err)
	}
	if err := l.SaveStats(target); err != nil {
		t.Fatalf("SaveStats after removing blocking directory: %v", err)
	}
}

// TestConcurrentSaveStatsKeepsNewestSnapshot holds an older snapshot in the
// write phase while a newer save is requested. The newest snapshot must be the
// one left on disk.
func TestConcurrentSaveStatsKeepsNewestSnapshot(t *testing.T) {
	l := newTestLog(t, 8)
	path := filepath.Join(t.TempDir(), "stats.json")
	if !l.Add(Entry{QName: "first.example"}) {
		t.Fatal("first Add failed")
	}

	firstSnapshot := make(chan struct{})
	releaseFirst := make(chan struct{})
	var once sync.Once
	// The writer stands in for writeStatsFile and holds the first snapshot in
	// the write phase, which is what an unordered writer would expose.
	writer := func(target string, s persistedStats) error {
		if s.Total == 1 {
			once.Do(func() {
				close(firstSnapshot)
				<-releaseFirst
			})
		}
		return writeStatsFile(target, s)
	}

	firstDone := make(chan error, 1)
	go func() { firstDone <- l.saveStats(path, writer) }()
	<-firstSnapshot

	if !l.Add(Entry{QName: "second.example"}) {
		t.Fatal("second Add failed")
	}
	secondDone := make(chan error, 1)
	go func() { secondDone <- l.saveStats(path, writer) }()
	// If snapshots were written without serialization, the newer save would
	// finish before the older one is released. Give it the chance to do so.
	var secondErr error
	secondFinished := false
	for i := 0; i < 200 && !secondFinished; i++ {
		select {
		case secondErr = <-secondDone:
			secondFinished = true
		default:
			runtime.Gosched()
		}
	}
	close(releaseFirst)
	if err := <-firstDone; err != nil {
		t.Fatalf("first SaveStats: %v", err)
	}
	if !secondFinished {
		secondErr = <-secondDone
	}
	if secondErr != nil {
		t.Fatalf("second SaveStats: %v", secondErr)
	}

	var persisted persistedStats
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read stats file: %v", err)
	}
	if err := json.Unmarshal(raw, &persisted); err != nil {
		t.Fatalf("decode stats file: %v", err)
	}
	if persisted.Total != 2 || persisted.Blocked != 0 || persisted.Allowed != 2 {
		t.Fatalf("persisted stats = %+v, want total=2 allowed=2", persisted)
	}
}

func TestConcurrentSaveStatsFinalFileMatchesState(t *testing.T) {
	l := newTestLog(t, 64)
	path := filepath.Join(t.TempDir(), "stats.json")

	stop := make(chan struct{})
	readerErr := make(chan error, 1)
	go func() {
		var last uint64
		for {
			select {
			case <-stop:
				return
			default:
			}
			raw, err := os.ReadFile(path)
			if err != nil {
				if os.IsNotExist(err) {
					runtime.Gosched()
					continue
				}
				readerErr <- fmt.Errorf("read stats file: %w", err)
				return
			}
			var p persistedStats
			if err := json.Unmarshal(raw, &p); err != nil {
				readerErr <- fmt.Errorf("decode stats file %q: %w", raw, err)
				return
			}
			if p.Total != p.Blocked+p.Allowed {
				readerErr <- fmt.Errorf("inconsistent snapshot: %+v", p)
				return
			}
			if p.Total < last {
				readerErr <- fmt.Errorf("stats went backwards: %d < %d", p.Total, last)
				return
			}
			last = p.Total
			runtime.Gosched()
		}
	}()

	var wg sync.WaitGroup
	for i := 0; i < 6; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 200; j++ {
				l.Add(Entry{QName: "ads.example", Verdict: VerdictBlocked})
				if j%25 == 0 {
					if err := l.SaveStats(path); err != nil {
						t.Errorf("SaveStats: %v", err)
						return
					}
				}
			}
		}()
	}
	wg.Wait()
	if err := l.SaveStats(path); err != nil {
		t.Fatalf("final SaveStats: %v", err)
	}
	close(stop)
	select {
	case err := <-readerErr:
		t.Fatal(err)
	default:
	}

	var persisted persistedStats
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read stats file: %v", err)
	}
	if err := json.Unmarshal(raw, &persisted); err != nil {
		t.Fatalf("decode stats file: %v", err)
	}
	stats := l.Stats()
	if persisted.Total != stats.Total || persisted.Blocked != stats.Blocked || persisted.Allowed != stats.Allowed {
		t.Fatalf("persisted %+v does not match stats %+v", persisted, stats)
	}
	if persisted.Total != 6*200 || persisted.Blocked != 6*200 {
		t.Fatalf("persisted total = %d, want %d", persisted.Total, 6*200)
	}
}

func BenchmarkAdd(b *testing.B) {
	l := New(DefaultCapacity)
	l.Configure(Settings{Enabled: true})
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		l.Add(Entry{QName: "ads.example", ClientIP: "10.0.0.1", Verdict: VerdictBlocked, DurationMS: 1})
	}
}

// readPersisted decodes the stats file a save or reset just produced.
func readPersisted(t *testing.T, path string) persistedStats {
	t.Helper()
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read stats file: %v", err)
	}
	var s persistedStats
	if err := json.Unmarshal(raw, &s); err != nil {
		t.Fatalf("decode stats file %q: %v", raw, err)
	}
	return s
}

func TestResetStatsDuringInFlightSaveKeepsZeroFile(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "first.example"})
	path := filepath.Join(t.TempDir(), "stats.json")

	entered := make(chan struct{})
	release := make(chan struct{})
	writer := func(target string, s persistedStats) error {
		close(entered)
		<-release
		return writeStatsFile(target, s)
	}
	saveDone := make(chan error, 1)
	go func() { saveDone <- l.saveStats(path, writer) }()
	<-entered

	resetDone := make(chan error, 1)
	go func() { resetDone <- l.resetStats(path, writeStatsFile) }()
	select {
	case err := <-resetDone:
		t.Fatalf("ResetStats returned while the save still held the write phase: %v", err)
	case <-time.After(50 * time.Millisecond):
	}

	close(release)
	if err := <-saveDone; err != nil {
		t.Fatalf("in-flight SaveStats: %v", err)
	}
	if err := <-resetDone; err != nil {
		t.Fatalf("ResetStats: %v", err)
	}

	if got := readPersisted(t, path); got.Total != 0 || got.Blocked != 0 || got.Allowed != 0 {
		t.Fatalf("stats file after reset = %+v, want the zeroed snapshot", got)
	}
	l.mu.RLock()
	dirty, savedTotal := l.dirty, l.savedTotal
	l.mu.RUnlock()
	if savedTotal != 0 || dirty {
		t.Fatalf("state after reset: savedTotal=%d dirty=%v, want 0/false", savedTotal, dirty)
	}
}

func TestSaveStatsRolloverDuringWriteKeepsDirty(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "first.example"})
	path := filepath.Join(t.TempDir(), "stats.json")

	entered := make(chan struct{})
	release := make(chan struct{})
	writer := func(target string, s persistedStats) error {
		close(entered)
		<-release
		return writeStatsFile(target, s)
	}
	saveDone := make(chan error, 1)
	go func() { saveDone <- l.saveStats(path, writer) }()
	<-entered

	// A rollover between snapshot and rename must leave the new week unsaved.
	l.mu.Lock()
	l.week = "2000-W01"
	l.mu.Unlock()
	close(release)
	if err := <-saveDone; err != nil {
		t.Fatalf("SaveStats across a rollover: %v", err)
	}

	l.mu.RLock()
	dirty := l.dirty
	l.mu.RUnlock()
	if !dirty {
		t.Fatal("a rollover during the write must keep the state dirty")
	}

	// The next save persists the new week instead of trusting the old snapshot.
	if err := l.SaveStats(path); err != nil {
		t.Fatalf("SaveStats after rollover: %v", err)
	}
	l.mu.RLock()
	dirty = l.dirty
	l.mu.RUnlock()
	if dirty {
		t.Fatal("state stayed dirty after the new week was written")
	}
}

func TestResetStatsWriteFailureIsRetried(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "first.example", Verdict: VerdictBlocked})

	root := t.TempDir()
	path := filepath.Join(root, "missing", "stats.json")
	if err := l.ResetStats(path); err == nil {
		t.Fatal("ResetStats succeeded with a missing parent directory")
	}
	l.mu.RLock()
	dirty := l.dirty
	l.mu.RUnlock()
	if !dirty {
		t.Fatal("a reset whose write failed must stay dirty")
	}

	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatalf("create stats directory: %v", err)
	}
	if err := l.SaveStats(path); err != nil {
		t.Fatalf("SaveStats after the directory appeared: %v", err)
	}
	if got := readPersisted(t, path); got.Total != 0 || got.Blocked != 0 {
		t.Fatalf("retried reset wrote %+v, want zeroed counters", got)
	}
}

func TestResetStatsWithoutPathStillNeedsAWrite(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "first.example", Verdict: VerdictBlocked})

	if err := l.ResetStats(""); err != nil {
		t.Fatalf("ResetStats without a path: %v", err)
	}
	l.mu.RLock()
	dirty := l.dirty
	l.mu.RUnlock()
	if !dirty {
		t.Fatal("a reset without a path has not reached disk and must stay dirty")
	}

	path := filepath.Join(t.TempDir(), "stats.json")
	if err := writeStatsFile(path, persistedStats{Week: isoWeekNow(), Total: 7, Blocked: 7}); err != nil {
		t.Fatalf("seed stale stats file: %v", err)
	}
	if err := l.SaveStats(path); err != nil {
		t.Fatalf("SaveStats after an unwritten reset: %v", err)
	}
	if got := readPersisted(t, path); got.Total != 0 || got.Blocked != 0 {
		t.Fatalf("stale file survived the reset: %+v", got)
	}
}

func TestLoadStatsWaitsForInFlightSave(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "first.example"})
	path := filepath.Join(t.TempDir(), "stats.json")

	entered := make(chan struct{})
	release := make(chan struct{})
	writer := func(target string, s persistedStats) error {
		close(entered)
		<-release
		return writeStatsFile(target, s)
	}
	saveDone := make(chan error, 1)
	go func() { saveDone <- l.saveStats(path, writer) }()
	<-entered

	loadDone := make(chan error, 1)
	go func() { loadDone <- l.LoadStats(path) }()
	select {
	case err := <-loadDone:
		t.Fatalf("LoadStats read the file while a save was in flight: %v", err)
	case <-time.After(50 * time.Millisecond):
	}

	close(release)
	if err := <-saveDone; err != nil {
		t.Fatalf("in-flight SaveStats: %v", err)
	}
	if err := <-loadDone; err != nil {
		t.Fatalf("LoadStats: %v", err)
	}
	if got := l.Stats().Total; got != 1 {
		t.Fatalf("Total after load = %d, want the saved snapshot", got)
	}
	l.mu.RLock()
	dirty := l.dirty
	l.mu.RUnlock()
	if dirty {
		t.Fatal("a load that matches the counters must not leave the state dirty")
	}
}

func TestISOWeekStartUsesLocalMonday(t *testing.T) {
	start, ok := isoWeekStart("2026-W50")
	if !ok {
		t.Fatal("2026-W50 must parse")
	}
	if start.Weekday() != time.Monday {
		t.Fatalf("week start weekday = %v, want Monday", start.Weekday())
	}
	if got := start.Format("2006-01-02 15:04"); got != "2026-12-07 00:00" {
		t.Fatalf("2026-W50 starts at %s, want 2026-12-07 00:00", got)
	}
	if start.Location() != time.Local {
		t.Fatalf("week start location = %v, want the device local zone", start.Location())
	}
	for _, bad := range []string{"", "2026", "2026-W00", "2026-W54", "W50"} {
		if _, ok := isoWeekStart(bad); ok {
			t.Fatalf("isoWeekStart(%q) accepted a malformed week", bad)
		}
	}
}

func TestShouldRollOverOnlyMovesForward(t *testing.T) {
	cases := []struct {
		stored, current string
		want            bool
		why             string
	}{
		{"2026-W50", "2026-W50", false, "same week"},
		{"2026-W50", "2026-W51", true, "next week"},
		{"2026-W51", "2026-W50", false, "timezone moved the clock back a week"},
		{"2026-W52", "2027-W01", true, "iso year rolls over"},
		{"2027-W01", "2026-W52", false, "iso year moved back"},
		{"2000-W01", "2026-W50", true, "stale snapshot"},
		{"garbage", "2026-W50", true, "unknown stored week is replaced"},
		{"2026-W50", "garbage", false, "unknown current week keeps the data"},
	}
	for _, c := range cases {
		if got := shouldRollOver(c.stored, c.current); got != c.want {
			t.Fatalf("shouldRollOver(%q, %q) = %v, want %v (%s)", c.stored, c.current, got, c.want, c.why)
		}
	}
}

func TestTimezoneStepBackKeepsCounters(t *testing.T) {
	l := newTestLog(t, 8)
	l.Add(Entry{QName: "ads.example", Verdict: VerdictBlocked})
	l.Add(Entry{QName: "ok.example"})

	// A device that moves from a later zone to an earlier one reports an
	// earlier week for a moment. The counters on screen still belong to the
	// week being displayed and must not be wiped.
	l.mu.Lock()
	l.week = "2099-W01"
	l.mu.Unlock()

	if !l.Add(Entry{QName: "later.example"}) {
		t.Fatal("Add after the clock stepped back failed")
	}
	if got := l.Stats().Total; got != 3 {
		t.Fatalf("Total after a backwards step = %d, want the counters preserved (3)", got)
	}
	l.mu.RLock()
	week := l.week
	l.mu.RUnlock()
	if week == "2099-W01" {
		t.Fatalf("the week label was not refreshed after the step back: %q", week)
	}
}

func TestTimezoneLocationsResolveWithOffsets(t *testing.T) {
	// The binary embeds the IANA database (time/tzdata), so these lookups must
	// not depend on the host's /usr/share/zoneinfo layout — Android 17 has none.
	cases := []struct {
		zone      string
		january   int
		july      int
		why       string
	}{
		{"Asia/Shanghai", 8 * 3600, 8 * 3600, "no daylight saving"},
		{"Europe/London", 0, 3600, "BST in July"},
		{"America/New_York", -5 * 3600, -4 * 3600, "EDT in July"},
	}
	for _, c := range cases {
		loc, err := time.LoadLocation(c.zone)
		if err != nil {
			t.Fatalf("LoadLocation(%q): %v", c.zone, err)
		}
		jan := time.Date(2026, time.January, 15, 12, 0, 0, 0, loc)
		jul := time.Date(2026, time.July, 15, 12, 0, 0, 0, loc)
		if _, off := jan.Zone(); off != c.january {
			t.Fatalf("%s January offset = %d, want %d (%s)", c.zone, off, c.january, c.why)
		}
		if _, off := jul.Zone(); off != c.july {
			t.Fatalf("%s July offset = %d, want %d (%s)", c.zone, off, c.july, c.why)
		}
	}
}

func TestFilterHitsCountPersistAndReset(t *testing.T) {
	l := newTestLog(t, 16)
	l.Add(Entry{QName: "ad1.example", Verdict: VerdictBlocked, ListID: "10007"})
	l.Add(Entry{QName: "ad2.example", Verdict: VerdictBlocked, ListID: "10007"})
	l.Add(Entry{QName: "white.example", Verdict: VerdictAllowed, ListID: "20001", Rule: "@@||white.example^"})
	l.Add(Entry{QName: "rw.example", Verdict: VerdictAllowed, ListID: "20002", Upstream: "rewrite"})
	l.Add(Entry{QName: "plain.example", Verdict: VerdictAllowed})
	l.Add(Entry{QName: "sni.example", Verdict: VerdictAllowed, Source: "sni", ListID: "99999"})

	hits := l.FilterHits()
	if hits["10007"] != 2 || hits["20001"] != 1 || hits["20002"] != 1 || len(hits) != 3 {
		t.Fatalf("FilterHits() = %v, want {10007:2 20001:1 20002:1}", hits)
	}

	path := filepath.Join(t.TempDir(), "stats.json")
	if err := l.SaveStats(path); err != nil {
		t.Fatalf("SaveStats: %v", err)
	}
	reloaded := newTestLog(t, 16)
	if err := reloaded.LoadStats(path); err != nil {
		t.Fatalf("LoadStats: %v", err)
	}
	got := reloaded.FilterHits()
	if got["10007"] != 2 || got["20001"] != 1 || got["20002"] != 1 || len(got) != 3 {
		t.Fatalf("reloaded FilterHits() = %v, want {10007:2 20001:1 20002:1}", got)
	}

	if err := reloaded.ResetStats(path); err != nil {
		t.Fatalf("ResetStats: %v", err)
	}
	if got := reloaded.FilterHits(); got != nil {
		t.Fatalf("FilterHits() after ResetStats = %v, want nil", got)
	}
}

func TestTopBlockedUIDsTracksPersistsAndResets(t *testing.T) {
	l := newTestLog(t, 16)
	l.Add(Entry{QName: "ads1.example", Verdict: VerdictBlocked, ClientUID: 10201})
	l.Add(Entry{QName: "ads2.example", Verdict: VerdictBlocked, ClientUID: 10201})
	l.Add(Entry{QName: "ads3.example", Verdict: VerdictBlocked, ClientUID: 10202})
	// Ignored: allowed, SNI-only, and UID 0 (unattributed/root).
	l.Add(Entry{QName: "ok.example", Verdict: VerdictAllowed, ClientUID: 10202})
	l.Add(Entry{QName: "sni.example", Verdict: VerdictBlocked, ClientUID: 10203, Source: "sni"})
	l.Add(Entry{QName: "root.example", Verdict: VerdictBlocked, ClientUID: 0})

	got := l.TopBlockedUIDs(10)
	if len(got) != 2 || got[0] != (UIDCount{UID: 10201, Count: 2}) || got[1] != (UIDCount{UID: 10202, Count: 1}) {
		t.Fatalf("TopBlockedUIDs = %+v, want [10201:2 10202:1]", got)
	}

	path := filepath.Join(t.TempDir(), "stats.json")
	if err := l.SaveStats(path); err != nil {
		t.Fatalf("SaveStats: %v", err)
	}
	reloaded := newTestLog(t, 16)
	if err := reloaded.LoadStats(path); err != nil {
		t.Fatalf("LoadStats: %v", err)
	}
	got2 := reloaded.TopBlockedUIDs(10)
	if len(got2) != 2 || got2[0] != (UIDCount{UID: 10201, Count: 2}) || got2[1] != (UIDCount{UID: 10202, Count: 1}) {
		t.Fatalf("reloaded TopBlockedUIDs = %+v, want [10201:2 10202:1]", got2)
	}

	if err := reloaded.ResetStats(path); err != nil {
		t.Fatalf("ResetStats: %v", err)
	}
	if after := reloaded.TopBlockedUIDs(10); len(after) != 0 {
		t.Fatalf("TopBlockedUIDs after ResetStats = %+v, want empty", after)
	}
}
