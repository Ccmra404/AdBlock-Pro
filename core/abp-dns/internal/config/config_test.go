package config

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"testing"

	"github.com/miekg/dns"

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

	// Rules become active once the download cache exists.
	added := store.Snapshot().Filters[1]
	writeFile(t, filepath.Join(cfg.CacheDir, "filter-"+itoa(added.ID)+".txt"), "||tracker.example^\n")
	if _, err := store.RefreshFilters(false); err != nil {
		t.Fatal(err)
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
		Upstream:     []string{"223.5.5.5:53", "https://dns.example/dns-query"},
		Bootstrap:    []string{"223.5.5.5"},
		Fallback:     []string{"tls://dns.example:853"},
		UpstreamMode: ModeParallel,
	}
	if err := ValidateDNS(valid); err != nil {
		t.Fatalf("valid DNS rejected: %v", err)
	}
	for name, d := range map[string]DNS{
		"no upstream":     {Upstream: []string{}},
		"bad mode":        {Upstream: []string{"223.5.5.5:53"}, UpstreamMode: "round_robin"},
		"loopback":        {Upstream: []string{"127.0.0.1:53"}},
		"self port":       {Upstream: []string{"0.0.0.0:53"}},
		"bad port":        {Upstream: []string{"223.5.5.5:99999"}},
		"bad scheme":      {Upstream: []string{"http://dns.example/dns-query"}},
		"bootstrap https": {Upstream: []string{"223.5.5.5"}, Bootstrap: []string{"https://dns.example/dns-query"}},
	} {
		if err := ValidateDNS(d); err == nil {
			t.Errorf("%s accepted", name)
		}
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

func itoa(v int64) string {
	return strconv.FormatInt(v, 10)
}
