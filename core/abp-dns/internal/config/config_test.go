package config

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/fetcher"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
)

func testConfig(t *testing.T) (string, Config) {
	t.Helper()
	dir := t.TempDir()
	cfg := Default()
	cfg.CacheDir = filepath.Join(dir, "cache")
	cfg.DNS.Upstream = []string{"223.5.5.5:53"}
	cfg.Filters = []FilterList{{ID: 1001, Name: "ads", URL: "https://example.test/ads.txt", Enabled: true}}
	cfg.WhitelistFilters = []FilterList{{ID: 1002, Name: "allow", URL: "https://example.test/allow.txt", Enabled: true}}
	cfg.UserRules = []string{"||personal.example^", "@@||trusted.example^"}
	return filepath.Join(dir, "abp-dns.json"), cfg
}

func writeFile(t *testing.T, path, content string) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatalf("mkdir: %v", err)
	}
	if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
		t.Fatalf("write: %v", err)
	}
}

func TestDefaultIsNormalized(t *testing.T) {
	cfg := Default()
	Normalize(&cfg)
	if cfg.Version != Version {
		t.Fatalf("Version = %d", cfg.Version)
	}
	if cfg.DNS.Upstream == nil || cfg.DNS.Bootstrap == nil || cfg.DNS.Fallback == nil {
		t.Fatal("DNS slices must not be nil")
	}
	if cfg.Filters == nil || cfg.WhitelistFilters == nil {
		t.Fatal("filter slices must not be nil")
	}
	if cfg.UserRules == nil || cfg.QueryLog.Ignored == nil {
		t.Fatal("rule/ignored slices must not be nil")
	}
	if cfg.QueryLog.Size != 2000 {
		t.Fatalf("QueryLog.Size = %d", cfg.QueryLog.Size)
	}
	if err := ValidateDNS(cfg.DNS); err != nil {
		t.Fatalf("default DNS invalid: %v", err)
	}
}

func TestClonePreservesEmptySlices(t *testing.T) {
	cfg := Default()
	clone := cfg.Clone()
	if clone.DNS.Bootstrap == nil || clone.DNS.Fallback == nil {
		t.Fatal("empty DNS groups became nil")
	}
	if clone.Filters == nil || clone.WhitelistFilters == nil {
		t.Fatal("empty filter lists became nil")
	}
	if clone.UserRules == nil || clone.QueryLog.Ignored == nil {
		t.Fatal("empty rule/ignored lists became nil")
	}
}

func TestLoadMissingReturnsDefault(t *testing.T) {
	dir := t.TempDir()
	cfg, existed, err := Load(filepath.Join(dir, "missing.json"))
	if err != nil {
		t.Fatal(err)
	}
	if existed {
		t.Fatal("existed = true for missing file")
	}
	if len(cfg.DNS.Upstream) == 0 {
		t.Fatal("default config has no upstream")
	}
}

func TestSaveLoadRoundtrip(t *testing.T) {
	path, cfg := testConfig(t)
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	loaded, existed, err := Load(path)
	if err != nil {
		t.Fatal(err)
	}
	if !existed {
		t.Fatal("existed = false after save")
	}
	if loaded.DNS.ListenUDP != cfg.DNS.ListenUDP || len(loaded.Filters) != 1 || loaded.Filters[0].URL != cfg.Filters[0].URL {
		t.Fatalf("roundtrip mismatch: %+v", loaded)
	}
	if loaded.QueryLog.Size != cfg.QueryLog.Size || loaded.UserRules[0] != cfg.UserRules[0] {
		t.Fatalf("roundtrip mismatch: %+v", loaded.QueryLog)
	}

	// The file must be valid JSON and the temporary file removed.
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var generic map[string]any
	if err := json.Unmarshal(raw, &generic); err != nil {
		t.Fatalf("saved file is not JSON: %v", err)
	}
	entries, err := os.ReadDir(filepath.Dir(path))
	if err != nil {
		t.Fatal(err)
	}
	for _, entry := range entries {
		if strings.HasPrefix(entry.Name(), ".abp-dns-config-") {
			t.Fatalf("temporary file left behind: %s", entry.Name())
		}
	}
}

func TestSaveRejectsInvalidJSONFile(t *testing.T) {
	path, _ := testConfig(t)
	writeFile(t, path, "{not json")
	if _, _, err := Load(path); err == nil {
		t.Fatal("Load accepted invalid JSON")
	}
}

func TestStoreBuildsEngineFromCache(t *testing.T) {
	path, cfg := testConfig(t)
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1001.txt"), "! comment\n||ads.example^\n")
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1002.txt"), "good.example\n")
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	var swapped *rules.Engine
	store, err := Open(path, func(e *rules.Engine) { swapped = e })
	if err != nil {
		t.Fatal(err)
	}
	engine := store.Engine()
	if engine == nil {
		t.Fatal("engine is nil")
	}
	if got := engine.Match("sub.ads.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Errorf("ads verdict = %v, want block", got)
	}
	if got := engine.Match("good.example", dns.TypeA).Verdict; got != rules.VerdictAllow {
		t.Errorf("allow verdict = %v, want allow", got)
	}
	if got := engine.Match("personal.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Errorf("personal verdict = %v, want block", got)
	}
	if got := engine.Match("trusted.example", dns.TypeA).Verdict; got != rules.VerdictAllow {
		t.Errorf("trusted verdict = %v, want allow", got)
	}
	if got := store.RuleCount(); got != 4 {
		t.Errorf("RuleCount = %d, want 4", got)
	}
	snap := store.Snapshot()
	if snap.Filters[0].RulesCount != 1 {
		t.Errorf("RulesCount = %d, want 1", snap.Filters[0].RulesCount)
	}
	if swapped != nil {
		t.Fatal("Open must not call the engine sink")
	}
}

func TestStoreHotRebuildAndSwap(t *testing.T) {
	path, cfg := testConfig(t)
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1001.txt"), "||ads.example^\n")
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	var mu sync.Mutex
	var swaps []*rules.Engine
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	store.SetFetcher(&fakeFetcher{files: map[string]string{
		"https://example.test/ads.txt":     "||ads.example^\n",
		"https://example.test/tracker.txt": "||tracker.example^\n",
	}})
	store.SetEngineSink(func(e *rules.Engine) {
		mu.Lock()
		swaps = append(swaps, e)
		mu.Unlock()
	})

	if _, err := store.AddFilter("tracker", "https://example.test/tracker.txt", false); err != nil {
		t.Fatal(err)
	}
	mu.Lock()
	if len(swaps) != 1 || swaps[0] == nil {
		t.Fatalf("swaps = %d", len(swaps))
	}
	mu.Unlock()
	if got := store.Engine().Match("ads.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Errorf("ads verdict after add = %v", got)
	}

	// Rules become active once the download cache is refreshed.
	report, err := store.RefreshRemote(context.Background(), false, 4)
	if err != nil {
		t.Fatal(err)
	}
	if report.Updated != 2 || len(report.Failures) != 0 {
		t.Fatalf("report = %+v", report)
	}
	if got := store.Engine().Match("tracker.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Errorf("tracker verdict = %v, want block", got)
	}

	// Removing the list removes its rules from the newly built engine.
	if err := store.RemoveFilter("https://example.test/ads.txt", false); err != nil {
		t.Fatal(err)
	}
	if got := store.Engine().Match("ads.example", dns.TypeA).Verdict; got == rules.VerdictBlock {
		t.Error("ads still blocked after removing its list")
	}
	mu.Lock()
	if len(swaps) != 3 {
		t.Errorf("swaps = %d, want 3", len(swaps))
	}
	mu.Unlock()
}

func TestReloadRebuildsEngineFromDisk(t *testing.T) {
	path, cfg := testConfig(t)
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1001.txt"), "||ads.example^\n")
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	var mu sync.Mutex
	swaps := 0
	store, err := Open(path, func(*rules.Engine) {
		mu.Lock()
		swaps++
		mu.Unlock()
	})
	if err != nil {
		t.Fatal(err)
	}
	if got := store.Engine().Match("new.example", dns.TypeA).Verdict; got != rules.VerdictNone {
		t.Fatalf("new.example verdict before reload = %v, want none", got)
	}

	// A rule added to the on-disk configuration becomes active on reload.
	next := store.Snapshot()
	next.UserRules = append(next.UserRules, "||new.example^")
	if err := Save(path, &next); err != nil {
		t.Fatal(err)
	}
	count, err := store.Reload()
	if err != nil {
		t.Fatalf("Reload: %v", err)
	}
	if count != store.RuleCount() || count < 1 {
		t.Fatalf("Reload count = %d, RuleCount = %d", count, store.RuleCount())
	}
	if got := store.Engine().Match("new.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Errorf("new.example verdict after reload = %v, want block", got)
	}
	if got := store.Engine().Match("ads.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Errorf("ads.example verdict after reload = %v, want block", got)
	}
	mu.Lock()
	defer mu.Unlock()
	if swaps != 1 {
		t.Fatalf("engine sink called %d times, want 1", swaps)
	}
}

func TestReloadKeepsPreviousEngineOnBrokenConfig(t *testing.T) {
	path, cfg := testConfig(t)
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1001.txt"), "||ads.example^\n")
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	if got := store.Engine().Match("ads.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Fatalf("initial verdict = %v, want block", got)
	}

	// A truncated file must fail reload without dropping the live rules.
	writeFile(t, path, `{"version": 1, "dns":`)
	if _, err := store.Reload(); err == nil {
		t.Fatal("Reload accepted a broken configuration")
	}
	if got := store.Engine().Match("ads.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Fatalf("engine lost its rules on a failed reload: %v", got)
	}
}

func TestReloadConcurrentWithMatch(t *testing.T) {
	path, cfg := testConfig(t)
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1001.txt"), "||ads.example^\n")
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}

	stop := make(chan struct{})
	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for {
				select {
				case <-stop:
					return
				default:
				}
				if e := store.Engine(); e != nil {
					_ = e.Match("ads.example", dns.TypeA)
				}
			}
		}()
	}
	for i := 0; i < 20; i++ {
		if _, err := store.Reload(); err != nil {
			t.Fatalf("reload %d: %v", i, err)
		}
	}
	close(stop)
	wg.Wait()
}

func TestStoreFilteringDisabled(t *testing.T) {
	path, cfg := testConfig(t)
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1001.txt"), "||ads.example^\n")
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	if err := store.SetFilteringEnabled(false); err != nil {
		t.Fatal(err)
	}
	if store.Engine() != nil {
		t.Fatal("engine must be nil when filtering is disabled")
	}
	if store.RuleCount() != 0 {
		t.Fatalf("RuleCount = %d, want 0", store.RuleCount())
	}
	if err := store.SetFilteringEnabled(true); err != nil {
		t.Fatal(err)
	}
	if got := store.Engine().Match("ads.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Errorf("verdict after re-enable = %v", got)
	}
}

func TestStoreUpdateFailureKeepsState(t *testing.T) {
	path, cfg := testConfig(t)
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	before := store.Snapshot()
	boom := errors.New("boom")
	if err := store.Update(func(c *Config) error {
		c.FilteringEnabled = false
		return boom
	}); !errors.Is(err, boom) {
		t.Fatalf("err = %v, want boom", err)
	}
	after := store.Snapshot()
	if after.FilteringEnabled != before.FilteringEnabled {
		t.Fatal("failed update mutated the configuration")
	}
	loaded, _, err := Load(path)
	if err != nil {
		t.Fatal(err)
	}
	if loaded.FilteringEnabled != before.FilteringEnabled {
		t.Fatal("failed update mutated the file")
	}
}

func TestValidateDNS(t *testing.T) {
	valid := DNS{
		Upstream:     []string{"223.5.5.5:53", "https://dns.example/dns-query", "[/corp.lan/dev.internal/]192.168.1.1", "[//]192.168.1.1:5353"},
		Bootstrap:    []string{"223.5.5.5"},
		Fallback:     []string{"tls://dns.example:853"},
		UpstreamMode: ModeParallel,
		BlockMode:    BlockModeRefused,
		AAAAPolicy:   AAAAPolicyNoDataAll,
	}
	if err := ValidateDNS(valid); err != nil {
		t.Fatalf("valid DNS rejected: %v", err)
	}
	for name, d := range map[string]DNS{
		"no upstream":            {Upstream: []string{}},
		"only scoped upstream":   {Upstream: []string{"[/corp.lan/]192.168.1.1"}},
		"scoped in bootstrap":    {Upstream: []string{"223.5.5.5"}, Bootstrap: []string{"[/corp.lan/]192.168.1.1"}},
		"scoped in fallback":     {Upstream: []string{"223.5.5.5"}, Fallback: []string{"[/corp.lan/]192.168.1.1"}},
		"invalid scoped spec":    {Upstream: []string{"223.5.5.5", "[/]192.168.1.1"}},
		"scoped loopback target": {Upstream: []string{"223.5.5.5", "[/corp.lan/]127.0.0.1:53"}},
		"bad mode":               {Upstream: []string{"223.5.5.5:53"}, UpstreamMode: "round_robin"},
		"bad block":              {Upstream: []string{"223.5.5.5:53"}, BlockMode: "drop"},
		"bad aaaa policy":        {Upstream: []string{"223.5.5.5:53"}, AAAAPolicy: "suppress_blocked"},
		"loopback":               {Upstream: []string{"127.0.0.1:53"}},
		"self port":              {Upstream: []string{"0.0.0.0:53"}},
		"bad port":               {Upstream: []string{"223.5.5.5:99999"}},
		"bad scheme":             {Upstream: []string{"http://dns.example/dns-query"}},
		"bootstrap https":        {Upstream: []string{"223.5.5.5"}, Bootstrap: []string{"https://dns.example/dns-query"}},
	} {
		if err := ValidateDNS(d); err == nil {
			t.Errorf("%s accepted", name)
		}
	}
}

func TestOptimisticCacheSetting(t *testing.T) {
	cfg := Default()
	if !cfg.DNS.OptimisticCacheEnabled() {
		t.Fatal("optimistic cache must default to enabled")
	}
	off := false
	cfg.DNS.OptimisticCache = &off
	if cfg.DNS.OptimisticCacheEnabled() {
		t.Fatal("optimistic cache stayed enabled after being disabled")
	}
	clone := cfg.Clone()
	*clone.DNS.OptimisticCache = true
	if *cfg.DNS.OptimisticCache {
		t.Fatal("Clone shares the optimistic cache pointer")
	}

	path, onDisk := testConfig(t)
	onDisk.DNS.OptimisticCache = &off
	if err := Save(path, &onDisk); err != nil {
		t.Fatal(err)
	}
	loaded, _, err := Load(path)
	if err != nil {
		t.Fatal(err)
	}
	if loaded.DNS.OptimisticCacheEnabled() {
		t.Fatal("optimistic_cache=false was not persisted")
	}
}

func TestStoreSetDNS(t *testing.T) {
	path, cfg := testConfig(t)
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	d := DNS{
		ListenUDP:    "127.0.0.1:53",
		Upstream:     []string{"9.9.9.9:53"},
		Bootstrap:    []string{},
		Fallback:     []string{},
		UpstreamMode: ModeFastestAddr,
	}
	if err := store.SetDNS(d); err != nil {
		t.Fatal(err)
	}
	snap := store.Snapshot()
	if snap.DNS.Upstream[0] != "9.9.9.9:53" || snap.DNS.UpstreamMode != ModeFastestAddr {
		t.Fatalf("DNS not stored: %+v", snap.DNS)
	}
	loaded, _, err := Load(path)
	if err != nil {
		t.Fatal(err)
	}
	if loaded.DNS.Upstream[0] != "9.9.9.9:53" {
		t.Fatal("DNS not persisted")
	}
	if err := store.SetDNS(DNS{Upstream: []string{"127.0.0.1:53"}}); err == nil {
		t.Fatal("loopback upstream accepted")
	}
	if got := store.Snapshot().DNS.Upstream[0]; got != "9.9.9.9:53" {
		t.Fatalf("failed SetDNS changed upstream to %q", got)
	}
}

func TestStoreFilterMutations(t *testing.T) {
	path, cfg := testConfig(t)
	cfg.Filters = nil
	cfg.WhitelistFilters = nil
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	added, err := store.AddFilter("ads", "https://example.test/ads.txt", false)
	if err != nil {
		t.Fatal(err)
	}
	if added.ID == 0 || !added.Enabled {
		t.Fatalf("added = %+v", added)
	}
	if _, err := store.AddFilter("dup", "https://example.test/ads.txt", false); !errors.Is(err, ErrFilterExists) {
		t.Fatalf("duplicate err = %v", err)
	}
	enabled := false
	if err := store.UpdateFilter("https://example.test/ads.txt", false, FilterUpdate{Name: "renamed", Enabled: &enabled}); err != nil {
		t.Fatal(err)
	}
	snap := store.Snapshot()
	if snap.Filters[0].Name != "renamed" || snap.Filters[0].Enabled {
		t.Fatalf("update not applied: %+v", snap.Filters[0])
	}
	if err := store.RemoveFilter("https://example.test/ads.txt", false); err != nil {
		t.Fatal(err)
	}
	if len(store.Snapshot().Filters) != 0 {
		t.Fatal("filter not removed")
	}
	if err := store.RemoveFilter("https://example.test/missing.txt", false); !errors.Is(err, ErrFilterNotFound) {
		t.Fatalf("missing err = %v", err)
	}
	if err := store.SetUserRules([]string{"||x.example^"}); err != nil {
		t.Fatal(err)
	}
	if got := store.Snapshot().UserRules[0]; got != "||x.example^" {
		t.Fatalf("user rule = %q", got)
	}
	if got := store.Engine().Match("x.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Fatalf("user rule verdict = %v", got)
	}
}

func TestStoreQueryLogUpdate(t *testing.T) {
	path, cfg := testConfig(t)
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	enabled := true
	anonymize := true
	interval := uint64(1000)
	ignored := []string{"private.example"}
	if err := store.SetQueryLog(QueryLogUpdate{
		Enabled:           &enabled,
		AnonymizeClientIP: &anonymize,
		Interval:          &interval,
		Ignored:           &ignored,
	}); err != nil {
		t.Fatal(err)
	}
	q := store.Snapshot().QueryLog
	if !q.Enabled || !q.AnonymizeClientIP || q.Interval != 1000 || q.Ignored[0] != "private.example" {
		t.Fatalf("query log = %+v", q)
	}
}

func TestConcurrentStoreAccess(t *testing.T) {
	path, cfg := testConfig(t)
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			for j := 0; j < 50; j++ {
				_ = store.Snapshot()
				_ = store.Engine()
				_ = store.RuleCount()
				enabled := j%2 == 0
				_ = store.SetFilteringEnabled(enabled)
				_ = store.SetUserRules([]string{"||host.example^"})
			}
		}(i)
	}
	wg.Wait()
}

// fakeFetcher serves subscription bodies from memory so the store tests never
// touch the network.
type fakeFetcher struct {
	mu     sync.Mutex
	files  map[string]string
	errs   map[string]error
	delay  time.Duration
	active int
	peak   int
}

func (f *fakeFetcher) Download(ctx context.Context, rawURL, dest string) (int64, error) {
	f.mu.Lock()
	f.active++
	if f.active > f.peak {
		f.peak = f.active
	}
	body, hasBody := f.files[rawURL]
	err := f.errs[rawURL]
	delay := f.delay
	f.mu.Unlock()
	defer func() {
		f.mu.Lock()
		f.active--
		f.mu.Unlock()
	}()

	if delay > 0 {
		select {
		case <-time.After(delay):
		case <-ctx.Done():
			return 0, ctx.Err()
		}
	}
	if err != nil {
		return 0, err
	}
	if !hasBody {
		return 0, fmt.Errorf("fake fetcher: no body for %s", rawURL)
	}
	if err := os.MkdirAll(filepath.Dir(dest), 0o700); err != nil {
		return 0, err
	}
	if err := os.WriteFile(dest, []byte(body), 0o600); err != nil {
		return 0, err
	}
	return int64(len(body)), nil
}

func (f *fakeFetcher) peakConcurrency() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.peak
}

func TestStoreAddRemoteFilter(t *testing.T) {
	path, cfg := testConfig(t)
	cfg.Filters = nil
	cfg.WhitelistFilters = nil
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	files := &fakeFetcher{files: map[string]string{
		"https://lists.test/ads.txt": "! comment\n||remoteads.example^\n# host comment\n",
	}}
	store.SetFetcher(files)

	added, err := store.AddRemoteFilter(context.Background(), "ads", "https://lists.test/ads.txt", false)
	if err != nil {
		t.Fatalf("AddRemoteFilter: %v", err)
	}
	if added.ID == 0 || !added.Enabled {
		t.Fatalf("added = %+v", added)
	}
	if added.RulesCount != 1 {
		t.Fatalf("RulesCount = %d, want 1", added.RulesCount)
	}
	if added.LastUpdated.IsZero() {
		t.Fatal("LastUpdated is zero")
	}
	cache := filepath.Join(cfg.CacheDir, fmt.Sprintf("filter-%d.txt", added.ID))
	raw, err := os.ReadFile(cache)
	if err != nil {
		t.Fatalf("cache file: %v", err)
	}
	if !strings.Contains(string(raw), "||remoteads.example^") {
		t.Fatalf("cache content = %q", raw)
	}
	if got := store.Engine().Match("sub.remoteads.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Fatalf("verdict = %v, want block", got)
	}
	snap := store.Snapshot()
	if len(snap.Filters) != 1 || snap.Filters[0].RulesCount != 1 || !snap.Filters[0].LastUpdated.Equal(added.LastUpdated) {
		t.Fatalf("stored filter = %+v", snap.Filters)
	}

	// A duplicate URL is rejected before any download happens.
	if _, err := store.AddRemoteFilter(context.Background(), "dup", "https://lists.test/ads.txt", false); !errors.Is(err, ErrFilterExists) {
		t.Fatalf("duplicate err = %v, want ErrFilterExists", err)
	}

	// A failed download must not register the subscription nor leave a file.
	files.errs = map[string]error{"https://lists.test/broken.txt": errors.New("dial failure")}
	if _, err := store.AddRemoteFilter(context.Background(), "broken", "https://lists.test/broken.txt", false); err == nil {
		t.Fatal("failed download was registered")
	}
	if got := len(store.Snapshot().Filters); got != 1 {
		t.Fatalf("filters after failed add = %d, want 1", got)
	}
	entries, err := os.ReadDir(cfg.CacheDir)
	if err != nil {
		t.Fatal(err)
	}
	for _, entry := range entries {
		if entry.Name() != fmt.Sprintf("filter-%d.txt", added.ID) {
			t.Fatalf("unexpected cache file %s", entry.Name())
		}
	}
}

func TestStoreAddRemoteFilterWithoutFetcher(t *testing.T) {
	path, cfg := testConfig(t)
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	store.SetFetcher(nil)
	if _, err := store.AddRemoteFilter(context.Background(), "ads", "https://lists.test/x.txt", false); !errors.Is(err, ErrNoFetcher) {
		t.Fatalf("err = %v, want ErrNoFetcher", err)
	}
	report, err := store.RefreshRemote(context.Background(), false, 4)
	if err != nil {
		t.Fatal(err)
	}
	if report.Updated != 0 || len(report.Failures) != 1 {
		t.Fatalf("report = %+v", report)
	}
}

func TestStoreRefreshRemote(t *testing.T) {
	path, cfg := testConfig(t)
	cfg.Filters = append(cfg.Filters, FilterList{ID: 1003, Name: "broken", URL: "https://lists.test/broken.txt", Enabled: true})
	oldAllow := "good.example\n"
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1001.txt"), "||ads.example^\n")
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1002.txt"), oldAllow)
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1003.txt"), "||oldbroken.example^\n")
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	files := &fakeFetcher{
		files: map[string]string{
			"https://example.test/ads.txt":   "||ads.example^\n||newads.example^\n",
			"https://example.test/allow.txt": "safe.example\n",
		},
		errs: map[string]error{"https://lists.test/broken.txt": errors.New("500 Internal Server Error")},
	}
	store.SetFetcher(files)

	before := store.Snapshot()
	report, err := store.RefreshRemote(context.Background(), false, 2)
	if err != nil {
		t.Fatal(err)
	}
	if report.Updated != 1 {
		t.Fatalf("Updated = %d, want 1", report.Updated)
	}
	if len(report.Failures) != 1 || !strings.Contains(report.Failures["https://lists.test/broken.txt"], "500") {
		t.Fatalf("Failures = %+v", report.Failures)
	}

	// The failed list keeps its previous cache and its old rules.
	brokenCache, err := os.ReadFile(filepath.Join(cfg.CacheDir, "filter-1003.txt"))
	if err != nil {
		t.Fatal(err)
	}
	if string(brokenCache) != "||oldbroken.example^\n" {
		t.Fatalf("broken cache = %q", brokenCache)
	}
	if got := store.Engine().Match("oldbroken.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Fatalf("old broken rules lost: %v", got)
	}

	// The refreshed list contributes its new rules immediately.
	if got := store.Engine().Match("newads.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Fatalf("new rule not active: %v", got)
	}
	if got := store.Engine().Match("ads.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Fatalf("kept rule not active: %v", got)
	}
	snap := store.Snapshot()
	if snap.Filters[0].RulesCount != 2 {
		t.Fatalf("ads RulesCount = %d, want 2", snap.Filters[0].RulesCount)
	}
	if !snap.Filters[0].LastUpdated.After(before.Filters[0].LastUpdated) {
		t.Fatalf("ads LastUpdated not refreshed: %v", snap.Filters[0].LastUpdated)
	}
	if !snap.Filters[1].LastUpdated.Equal(before.Filters[1].LastUpdated) {
		t.Fatalf("failed list LastUpdated changed: %v", snap.Filters[1].LastUpdated)
	}
	if !snap.WhitelistFilters[0].LastUpdated.Equal(before.WhitelistFilters[0].LastUpdated) {
		t.Fatalf("untouched whitelist LastUpdated changed: %v", snap.WhitelistFilters[0].LastUpdated)
	}

	// Whitelist subscription refresh is separate.
	report, err = store.RefreshRemote(context.Background(), true, 2)
	if err != nil {
		t.Fatal(err)
	}
	if report.Updated != 1 || len(report.Failures) != 0 {
		t.Fatalf("whitelist report = %+v", report)
	}
	if got := store.Engine().Match("safe.example", dns.TypeA).Verdict; got != rules.VerdictAllow {
		t.Fatalf("whitelist verdict = %v", got)
	}
}

func TestStoreRefreshRemoteConcurrencyBound(t *testing.T) {
	path, cfg := testConfig(t)
	cfg.Filters = nil
	for i := 0; i < 6; i++ {
		id := int64(2000 + i)
		url := fmt.Sprintf("https://lists.test/%d.txt", i)
		cfg.Filters = append(cfg.Filters, FilterList{ID: id, Name: fmt.Sprintf("list-%d", i), URL: url, Enabled: true})
		writeFile(t, filepath.Join(cfg.CacheDir, fmt.Sprintf("filter-%d.txt", id)), "||old.example^\n")
	}
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	files := &fakeFetcher{files: map[string]string{}, delay: 20 * time.Millisecond}
	for i := 0; i < 6; i++ {
		files.files[fmt.Sprintf("https://lists.test/%d.txt", i)] = fmt.Sprintf("||list%d.example^\n", i)
	}
	store.SetFetcher(files)

	report, err := store.RefreshRemote(context.Background(), false, 2)
	if err != nil {
		t.Fatal(err)
	}
	if report.Updated != 6 {
		t.Fatalf("Updated = %d, want 6", report.Updated)
	}
	if peak := files.peakConcurrency(); peak > 2 {
		t.Fatalf("peak concurrency = %d, want <= 2", peak)
	}
}

// staleCountsFixture persists four lists that all carry a stale rules_count so
// the reload has to overwrite or discard it instead of reporting it.
func staleCountsFixture(t *testing.T) (string, Config) {
	t.Helper()
	path, cfg := testConfig(t)
	cfg.UserRules = []string{}
	cfg.WhitelistFilters = []FilterList{}
	cfg.Filters = []FilterList{
		{ID: 2001, Name: "fresh", URL: "https://lists.test/fresh.txt", Enabled: true, RulesCount: 999},
		{ID: 2002, Name: "pending", URL: "https://lists.test/pending.txt", Enabled: true, RulesCount: 999},
		{ID: 2003, Name: "broken", URL: "https://lists.test/broken.txt", Enabled: true, RulesCount: 999},
		{ID: 2004, Name: "off", URL: "https://lists.test/off.txt", Enabled: false, RulesCount: 999},
	}
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-2001.txt"), "||fresh-a.example^\n||fresh-b.example^\n")
	// The second list has no cache file at all: the download never happened.
	// The third one is a directory, so opening succeeds and parsing fails.
	if err := os.MkdirAll(filepath.Join(cfg.CacheDir, "filter-2003.txt"), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	return path, cfg
}

func TestLoadListReportsStatus(t *testing.T) {
	path, _ := staleCountsFixture(t)
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	if got := store.RuleCount(); got != 2 {
		t.Fatalf("RuleCount = %d, want 2 (only the readable list)", got)
	}
	snap := store.Snapshot()
	filters := snap.Filters
	if len(filters) != 4 {
		t.Fatalf("filters = %d", len(filters))
	}
	if filters[0].Status != FilterStatusOK || filters[0].RulesCount != 2 {
		t.Errorf("fresh = %+v, want ok/2", filters[0])
	}
	if filters[1].Status != FilterStatusCacheMissing || filters[1].RulesCount != 0 {
		t.Errorf("pending = %+v, want cache_missing/0", filters[1])
	}
	if filters[2].Status != FilterStatusParseError || filters[2].RulesCount != 0 {
		t.Errorf("broken = %+v, want parse_error/0", filters[2])
	}
	if filters[3].Status != "" {
		t.Errorf("disabled status = %q, want empty", filters[3].Status)
	}
	// Status is runtime state: it must never reach abp-dns.json.
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(raw), `"status"`) {
		t.Fatalf("status leaked into the persisted configuration: %s", raw)
	}
}

func TestLoadListClearsStatusWhenFilteringDisabled(t *testing.T) {
	path, _ := staleCountsFixture(t)
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	if err := store.SetFilteringEnabled(false); err != nil {
		t.Fatal(err)
	}
	if got := store.RuleCount(); got != 0 {
		t.Fatalf("RuleCount = %d, want 0 while filtering is disabled", got)
	}
	snap := store.Snapshot()
	for _, list := range append(append([]FilterList{}, snap.Filters...), snap.WhitelistFilters...) {
		if list.Status != "" {
			t.Errorf("filter %d keeps status %q while filtering is off", list.ID, list.Status)
		}
	}
}

func TestStoreRefreshRemoteAllKindsSingleRebuild(t *testing.T) {
	path, cfg := testConfig(t)
	oldTime := time.Now().UTC().Add(-2 * time.Hour).Truncate(time.Second)
	localRewrite := filepath.Join(filepath.Dir(path), "local-rewrite.txt")
	writeFile(t, localRewrite, "140.82.114.4 local.example\n")

	cfg.Filters = []FilterList{
		{ID: 1001, Name: "ads", URL: "https://example.test/ads.txt", Enabled: true, LastUpdated: oldTime},
	}
	cfg.WhitelistFilters = []FilterList{
		{ID: 1002, Name: "allow", URL: "https://example.test/allow.txt", Enabled: true, LastUpdated: oldTime},
	}
	cfg.RewriteFilters = []FilterList{
		{ID: 1003, Name: "remote-rw", URL: "https://example.test/rewrite.txt", Enabled: true, LastUpdated: oldTime},
		{ID: 1004, Name: "local-rw", URL: localRewrite, Enabled: true, LastUpdated: oldTime},
		{ID: 1005, Name: "disabled-rw", URL: "https://example.test/disabled-rw.txt", Enabled: false, LastUpdated: oldTime},
		{ID: 1006, Name: "broken-rw", URL: "https://example.test/broken-rw.txt", Enabled: true, LastUpdated: oldTime},
	}
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1001.txt"), "||oldads.example^\n")
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1002.txt"), "oldallow.example\n")
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1003.txt"), "1.1.1.1 oldrw.example\n")
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1006.txt"), "2.2.2.2 keptbroken.example\n")
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}

	var mu sync.Mutex
	swaps := 0
	store, err := Open(path, func(*rules.Engine) {
		mu.Lock()
		swaps++
		mu.Unlock()
	})
	if err != nil {
		t.Fatal(err)
	}
	files := &fakeFetcher{
		files: map[string]string{
			"https://example.test/ads.txt":     "||newads.example^\n",
			"https://example.test/allow.txt":   "newallow.example\n",
			"https://example.test/rewrite.txt": "140.82.114.5 newrw.example\n",
		},
		errs: map[string]error{
			"https://example.test/broken-rw.txt": errors.New("502 Bad Gateway"),
		},
		delay: 15 * time.Millisecond,
	}
	store.SetFetcher(files)

	// Simulate an updated local rewrite file before full refresh.
	writeFile(t, localRewrite, "140.82.114.9 localnew.example\n")

	report, err := store.RefreshRemoteKind(context.Background(), ListAll, 2)
	if err != nil {
		t.Fatalf("RefreshRemoteKind(all): %v", err)
	}
	// Remote block + remote allow + remote rewrite + local rewrite = 4 updated.
	if report.Updated != 4 {
		t.Fatalf("Updated = %d, want 4 (failures=%+v)", report.Updated, report.Failures)
	}
	if len(report.Failures) != 1 || !strings.Contains(report.Failures["https://example.test/broken-rw.txt"], "502") {
		t.Fatalf("Failures = %+v", report.Failures)
	}
	if peak := files.peakConcurrency(); peak > 2 {
		t.Fatalf("peak concurrency = %d, want <= 2", peak)
	}
	mu.Lock()
	gotSwaps := swaps
	mu.Unlock()
	if gotSwaps != 1 {
		t.Fatalf("engine swaps = %d, want 1 (single rebuild)", gotSwaps)
	}

	engine := store.Engine()
	if got := engine.Match("newads.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Fatalf("newads verdict = %v, want block", got)
	}
	if got := engine.Match("newallow.example", dns.TypeA).Verdict; got != rules.VerdictAllow {
		t.Fatalf("newallow verdict = %v, want allow", got)
	}
	if rw := engine.MatchRewrite("newrw.example"); !rw.Matched {
		t.Fatalf("remote rewrite rule not active after kind=all refresh")
	}
	if rw := engine.MatchRewrite("localnew.example"); !rw.Matched {
		t.Fatalf("local rewrite rule not active after kind=all refresh")
	}
	if rw := engine.MatchRewrite("keptbroken.example"); !rw.Matched {
		t.Fatalf("previous cache of failed rewrite list was lost")
	}

	snap := store.Snapshot()
	if !snap.Filters[0].LastUpdated.After(oldTime) {
		t.Fatalf("block LastUpdated not refreshed: %v", snap.Filters[0].LastUpdated)
	}
	if !snap.WhitelistFilters[0].LastUpdated.After(oldTime) {
		t.Fatalf("allow LastUpdated not refreshed: %v", snap.WhitelistFilters[0].LastUpdated)
	}
	if !snap.RewriteFilters[0].LastUpdated.After(oldTime) {
		t.Fatalf("remote rewrite LastUpdated not refreshed: %v", snap.RewriteFilters[0].LastUpdated)
	}
	if !snap.RewriteFilters[1].LastUpdated.After(oldTime) {
		t.Fatalf("local rewrite LastUpdated not refreshed: %v", snap.RewriteFilters[1].LastUpdated)
	}
	if !snap.RewriteFilters[2].LastUpdated.Equal(oldTime) {
		t.Fatalf("disabled rewrite LastUpdated changed: %v", snap.RewriteFilters[2].LastUpdated)
	}
	if !snap.RewriteFilters[3].LastUpdated.Equal(oldTime) {
		t.Fatalf("failed rewrite LastUpdated changed: %v", snap.RewriteFilters[3].LastUpdated)
	}
}

func TestStoreAddFilterKindLocalSetsLastUpdatedAndRejectsAll(t *testing.T) {
	path, cfg := testConfig(t)
	cfg.Filters = nil
	cfg.WhitelistFilters = nil
	cfg.RewriteFilters = nil
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}

	localRewrite := filepath.Join(filepath.Dir(path), "hosts.txt")
	writeFile(t, localRewrite, "140.82.114.4 github.com\n")
	added, err := store.AddFilterKind("GitHub Hosts", localRewrite, ListRewrite)
	if err != nil {
		t.Fatalf("AddFilterKind local rewrite: %v", err)
	}
	if added.LastUpdated.IsZero() {
		t.Fatal("AddFilterKind on existing local file left LastUpdated zero")
	}
	if added.RulesCount != 1 {
		t.Fatalf("RulesCount = %d, want 1", added.RulesCount)
	}

	missingPath := filepath.Join(filepath.Dir(path), "missing.txt")
	missing, err := store.AddFilterKind("Missing", missingPath, ListRewrite)
	if err != nil {
		t.Fatalf("AddFilterKind missing local file: %v", err)
	}
	if !missing.LastUpdated.IsZero() {
		t.Fatalf("missing local file got non-zero LastUpdated: %v", missing.LastUpdated)
	}

	if _, err := store.AddFilterKind("Bad", localRewrite, ListAll); err == nil {
		t.Fatal("AddFilterKind accepted ListAll")
	}
	if err := store.RemoveFilterKind(localRewrite, ListAll); err == nil {
		t.Fatal("RemoveFilterKind accepted ListAll")
	}
	if err := store.UpdateFilterKind(localRewrite, ListAll, FilterUpdate{Name: "x"}); err == nil {
		t.Fatal("UpdateFilterKind accepted ListAll")
	}
	if _, err := store.RefreshRemoteKind(context.Background(), "bogus", 2); err == nil {
		t.Fatal("RefreshRemoteKind accepted unknown kind")
	}
}

type fakeConditionalFetcher struct {
	mu           sync.Mutex
	etag         string
	body         string
	lastReceived fetcher.Validators
}

func (f *fakeConditionalFetcher) Download(ctx context.Context, rawURL, dest string) (int64, error) {
	res, err := f.DownloadConditional(ctx, rawURL, dest, fetcher.Validators{})
	return res.Bytes, err
}

func (f *fakeConditionalFetcher) DownloadConditional(_ context.Context, _ string, dest string, validators fetcher.Validators) (fetcher.DownloadResult, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.lastReceived = validators
	if validators.ETag != "" && validators.ETag == f.etag {
		return fetcher.DownloadResult{NotModified: true, ETag: f.etag}, nil
	}
	if err := os.MkdirAll(filepath.Dir(dest), 0o700); err != nil {
		return fetcher.DownloadResult{}, err
	}
	if err := os.WriteFile(dest, []byte(f.body), 0o600); err != nil {
		return fetcher.DownloadResult{}, err
	}
	return fetcher.DownloadResult{Bytes: int64(len(f.body)), NotModified: false, ETag: f.etag}, nil
}

func TestStoreRefreshRemoteSkipsEngineRebuildOn304(t *testing.T) {
	path, cfg := testConfig(t)
	oldTime := time.Now().UTC().Add(-2 * time.Hour).Truncate(time.Second)
	cfg.Filters = []FilterList{
		{ID: 1001, Name: "ads", URL: "https://example.test/ads.txt", Enabled: true, LastUpdated: oldTime, ETag: `"v1"`},
	}
	cfg.WhitelistFilters = nil
	cfg.RewriteFilters = nil
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1001.txt"), "||old.example^\n")
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}

	var mu sync.Mutex
	swaps := 0
	store, err := Open(path, func(*rules.Engine) {
		mu.Lock()
		swaps++
		mu.Unlock()
	})
	if err != nil {
		t.Fatal(err)
	}
	ff := &fakeConditionalFetcher{etag: `"v1"`, body: "||old.example^\n"}
	store.SetFetcher(ff)

	// 1. Upstream returns 304 -> metadata updates, zero engine rebuilds!
	report, err := store.RefreshRemote(context.Background(), false, 2)
	if err != nil {
		t.Fatalf("RefreshRemote 304: %v", err)
	}
	if report.Updated != 1 || report.NotModified != 1 || len(report.Failures) != 0 {
		t.Fatalf("report = %+v, want Updated=1 NotModified=1", report)
	}
	if ff.lastReceived.ETag != `"v1"` {
		t.Fatalf("expected stored ETag to be sent, got %+v", ff.lastReceived)
	}
	mu.Lock()
	gotSwaps := swaps
	mu.Unlock()
	if gotSwaps != 0 {
		t.Fatalf("engine swaps on 304 = %d, want 0", gotSwaps)
	}
	if !store.Snapshot().Filters[0].LastUpdated.After(oldTime) {
		t.Fatal("LastUpdated was not persisted after 304 refresh")
	}

	// 2. Upstream changes ETag -> downloads new content and rebuilds engine once.
	ff.etag = `"v2"`
	ff.body = "||fresh.example^\n"
	report2, err := store.RefreshRemote(context.Background(), false, 2)
	if err != nil {
		t.Fatalf("RefreshRemote 200: %v", err)
	}
	if report2.Updated != 1 || report2.NotModified != 0 {
		t.Fatalf("report2 = %+v, want Updated=1 NotModified=0", report2)
	}
	mu.Lock()
	gotSwaps = swaps
	mu.Unlock()
	if gotSwaps != 1 {
		t.Fatalf("engine swaps after content change = %d, want 1", gotSwaps)
	}
	if got := store.Engine().Match("fresh.example", dns.TypeA).Verdict; got != rules.VerdictBlock {
		t.Fatalf("fresh.example verdict = %v, want block", got)
	}
	if got := store.Snapshot().Filters[0].ETag; got != `"v2"` {
		t.Fatalf("stored ETag = %q, want %q", got, `"v2"`)
	}
}

func TestPersonalFilterFileUsesPersonalPriorityBand(t *testing.T) {
	if !isPersonalFilterURL("/data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt") {
		t.Fatal("expected local adblock-pro-user-rules.txt to be classified as personal")
	}
	if isPersonalFilterURL("https://evil.example/adblock-pro-user-rules.txt") {
		t.Fatal("remote URL must never be classified as personal")
	}
	if isPersonalFilterURL("/data/adb/adblockpro/bin/userfilters/adblock-pro-shared-app-rules.txt") {
		t.Fatal("shared filter must never be classified as personal")
	}

	path, cfg := testConfig(t)
	personalFile := filepath.Join(filepath.Dir(path), "bin", "userfilters", "adblock-pro-user-rules.txt")
	if !strings.HasPrefix(personalFile, "/") {
		t.Skip("local filter URLs use POSIX absolute paths")
	}
	sharedFile := filepath.Join(filepath.Dir(path), "bin", "userfilters", "adblock-pro-shared-app-rules.txt")
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-1001.txt"), "||imp-ad.example^$important\n")
	writeFile(t, sharedFile, "@@||rescued.example^\n||user-blocked.example^$badfilter\n")
	writeFile(t, personalFile, "@@||imp-ad.example^\n||rescued.example^\n||user-blocked.example^\n")

	cfg.Filters = []FilterList{
		{ID: 1001, Name: "ThirdParty", URL: "https://example.test/sub.txt", Enabled: true},
		{ID: 1002, Name: "Shared", URL: sharedFile, Enabled: true},
		{ID: 1003, Name: "Personal", URL: personalFile, Enabled: true},
	}
	cfg.WhitelistFilters = nil
	cfg.RewriteFilters = nil
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	eng := store.Engine()
	// 1. Personal allow overrides subscription $important block.
	if got := eng.Match("imp-ad.example", dns.TypeA); got.Verdict != rules.VerdictAllow {
		t.Fatalf("personal allow lost to subscription $important: %+v", got)
	}
	// 2. Personal block overrides shared/subscription @@ allow.
	if got := eng.Match("rescued.example", dns.TypeA); got.Verdict != rules.VerdictBlock {
		t.Fatalf("personal block lost to shared allow: %+v", got)
	}
	// 3. Shared/subscription $badfilter never neutralizes personal block.
	if got := eng.Match("user-blocked.example", dns.TypeA); got.Verdict != rules.VerdictBlock {
		t.Fatalf("shared $badfilter neutralized personal block: %+v", got)
	}
}

func TestSetDNSAndReloadRefreshDefaultFetcher(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "abp-dns.json")
	cfg := Default()
	cfg.CacheDir = filepath.Join(dir, "cache")
	cfg.DNS.Bootstrap = []string{"223.5.5.5"}
	if err := Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	initialFetcher := store.fetcher

	if err := store.SetDNS(DNS{
		ListenUDP:    ":5591",
		Upstream:     []string{"119.29.29.29"},
		Bootstrap:    []string{"119.29.29.29"},
		UpstreamMode: ModeLoadBalance,
	}); err != nil {
		t.Fatalf("SetDNS: %v", err)
	}
	if store.fetcher == initialFetcher {
		t.Fatal("SetDNS with changed Bootstrap did not rebuild default fetcher")
	}

	afterSetDNS := store.fetcher
	diskCfg := store.Snapshot()
	diskCfg.DNS.Bootstrap = []string{"223.6.6.6"}
	if err := Save(path, &diskCfg); err != nil {
		t.Fatal(err)
	}
	if _, err := store.Reload(); err != nil {
		t.Fatalf("Reload: %v", err)
	}
	if store.fetcher == afterSetDNS {
		t.Fatal("Reload with changed Bootstrap did not rebuild default fetcher")
	}

	ff := &fakeFetcher{}
	store.SetFetcher(ff)
	if err := store.SetDNS(DNS{
		ListenUDP:    ":5591",
		Upstream:     []string{"223.5.5.5"},
		Bootstrap:    []string{"223.5.5.5"},
		UpstreamMode: ModeLoadBalance,
	}); err != nil {
		t.Fatalf("SetDNS with custom fetcher: %v", err)
	}
	if store.fetcher != ff {
		t.Fatal("SetDNS overwrote custom test fetcher")
	}
}
