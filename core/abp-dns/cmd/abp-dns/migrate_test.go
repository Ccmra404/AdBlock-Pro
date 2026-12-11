package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
)

const legacyYAML = `schema_version: 35
http:
  address: 127.0.0.1:3000
dns:
  bind_hosts:
    - 127.0.0.1
  port: 5591
filtering:
  protection_enabled: true
  filtering_enabled: true
filters:
  - enabled: true
    url: https://example.org/ads.txt
    name: Example Ads
    id: 42
  - enabled: false
    url: /data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt
    name: AdBlock Pro Personal Rules
    id: 7
whitelist_filters:
  - enabled: true
    url: https://example.org/allow.txt
    name: "Example Allow"
    id: 9
user_rules:
  - '||native.example^'
  - "@@||allowed.example^"
querylog:
  enabled: false
`

func TestParseLegacyYAML(t *testing.T) {
	got, err := parseLegacyYAML(strings.NewReader(legacyYAML))
	if err != nil {
		t.Fatal(err)
	}
	if len(got.block) != 2 {
		t.Fatalf("block filters = %d", len(got.block))
	}
	if got.block[0].URL != "https://example.org/ads.txt" || got.block[0].ID != 42 || !got.block[0].Enabled {
		t.Fatalf("first filter = %+v", got.block[0])
	}
	if got.block[1].Enabled || got.block[1].URL != "/data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt" {
		t.Fatalf("second filter = %+v", got.block[1])
	}
	if len(got.allow) != 1 || got.allow[0].ID != 9 || got.allow[0].Name != "Example Allow" {
		t.Fatalf("allow filters = %+v", got.allow)
	}
	if len(got.userRules) != 2 || got.userRules[0] != "||native.example^" || got.userRules[1] != "@@||allowed.example^" {
		t.Fatalf("user rules = %+v", got.userRules)
	}
	if got.filteringEnabled == nil || !*got.filteringEnabled {
		t.Fatalf("filtering enabled = %v", got.filteringEnabled)
	}
	paused, err := parseLegacyYAML(strings.NewReader(strings.Replace(legacyYAML, "filtering_enabled: true", "filtering_enabled: false", 1)))
	if err != nil {
		t.Fatal(err)
	}
	if paused.filteringEnabled == nil || *paused.filteringEnabled {
		t.Fatalf("paused filtering = %v", paused.filteringEnabled)
	}
}

func TestMigrateLegacyCreatesConfigAndCaches(t *testing.T) {
	dir := t.TempDir()
	yamlPath := filepath.Join(dir, "AdGuardHome.yaml")
	if err := os.WriteFile(yamlPath, []byte(legacyYAML), 0o600); err != nil {
		t.Fatal(err)
	}
	legacyCache := filepath.Join(dir, "legacy")
	if err := os.MkdirAll(legacyCache, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(legacyCache, "42.txt"), []byte("||ads.example^\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	configPath := filepath.Join(dir, "abp-dns.json")
	cacheDir := filepath.Join(dir, "cache")
	err := migrateLegacy(migrateOptions{
		configPath:   configPath,
		cacheDir:     cacheDir,
		listenUDP:    "127.0.0.1:5591",
		controlAddr:  "127.0.0.1:3000",
		legacyYAML:   yamlPath,
		legacyCache:  legacyCache,
		seedDefaults: true,
	})
	if err != nil {
		t.Fatal(err)
	}
	cfg, existed, err := config.Load(configPath)
	if err != nil || !existed {
		t.Fatalf("load: %v existed=%v", err, existed)
	}
	if cfg.DNS.ListenUDP != "127.0.0.1:5591" {
		t.Fatalf("listen = %q", cfg.DNS.ListenUDP)
	}
	if len(cfg.Filters) != 5 {
		t.Fatalf("filters = %d, want 5 (2 legacy + 3 seeded)", len(cfg.Filters))
	}
	if len(cfg.WhitelistFilters) != 1 || len(cfg.UserRules) != 2 {
		t.Fatalf("whitelist=%d rules=%d", len(cfg.WhitelistFilters), len(cfg.UserRules))
	}
	if raw, err := os.ReadFile(filepath.Join(cacheDir, "filter-42.txt")); err != nil || string(raw) != "||ads.example^\n" {
		t.Fatalf("cache copy: %q %v", raw, err)
	}
}

func TestMigrateLegacyNeverOverwrites(t *testing.T) {
	dir := t.TempDir()
	configPath := filepath.Join(dir, "abp-dns.json")
	if err := os.WriteFile(configPath, []byte(`{"version":1}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := migrateLegacy(migrateOptions{configPath: configPath}); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(configPath)
	if err != nil || string(raw) != `{"version":1}` {
		t.Fatalf("existing config changed: %q %v", raw, err)
	}
}

const legacyDNSYAML = `dns:
  bind_hosts:
    - 127.0.0.1
  port: 5591
  upstream_dns:
    - 1.1.1.1
    - https://dns.alidns.com/dns-query
  bootstrap_dns:
    - 223.5.5.5
  fallback_dns:
    - 8.8.8.8
  upstream_mode: parallel
filters: []
`

func TestMigrateLegacyImportsUpstreamDNS(t *testing.T) {
	dir := t.TempDir()
	yamlPath := filepath.Join(dir, "AdGuardHome.yaml")
	if err := os.WriteFile(yamlPath, []byte(legacyDNSYAML), 0o600); err != nil {
		t.Fatal(err)
	}
	configPath := filepath.Join(dir, "abp-dns.json")
	if err := migrateLegacy(migrateOptions{configPath: configPath, cacheDir: filepath.Join(dir, "cache"), legacyYAML: yamlPath}); err != nil {
		t.Fatal(err)
	}
	cfg, existed, err := config.Load(configPath)
	if err != nil || !existed {
		t.Fatalf("load: %v existed=%v", err, existed)
	}
	if got, want := strings.Join(cfg.DNS.Upstream, ","), "1.1.1.1,https://dns.alidns.com/dns-query"; got != want {
		t.Fatalf("upstream = %q, want %q", got, want)
	}
	if got, want := strings.Join(cfg.DNS.Bootstrap, ","), "223.5.5.5"; got != want {
		t.Fatalf("bootstrap = %q, want %q", got, want)
	}
	if got, want := strings.Join(cfg.DNS.Fallback, ","), "8.8.8.8"; got != want {
		t.Fatalf("fallback = %q, want %q", got, want)
	}
	if cfg.DNS.UpstreamMode != config.ModeParallel {
		t.Fatalf("mode = %q", cfg.DNS.UpstreamMode)
	}
}

func TestMigrateLegacyInvalidUpstreamFallsBackToDefaults(t *testing.T) {
	dir := t.TempDir()
	yamlPath := filepath.Join(dir, "AdGuardHome.yaml")
	yaml := `dns:
  upstream_dns:
    - not a dns server
    - 127.0.0.1:53
    - ftp://dns.example
  bootstrap_dns:
    - https://dns.alidns.com/dns-query
  fallback_dns:
    - "bad server"
  upstream_mode: random
`
	if err := os.WriteFile(yamlPath, []byte(yaml), 0o600); err != nil {
		t.Fatal(err)
	}
	configPath := filepath.Join(dir, "abp-dns.json")
	if err := migrateLegacy(migrateOptions{configPath: configPath, cacheDir: filepath.Join(dir, "cache"), legacyYAML: yamlPath}); err != nil {
		t.Fatal(err)
	}
	cfg, _, err := config.Load(configPath)
	if err != nil {
		t.Fatal(err)
	}
	defaults := config.Default().DNS
	if got, want := strings.Join(cfg.DNS.Upstream, ","), strings.Join(defaults.Upstream, ","); got != want {
		t.Fatalf("upstream = %q, want default %q", got, want)
	}
	if len(cfg.DNS.Bootstrap) != 0 || len(cfg.DNS.Fallback) != 0 {
		t.Fatalf("bootstrap=%v fallback=%v, want empty", cfg.DNS.Bootstrap, cfg.DNS.Fallback)
	}
	if cfg.DNS.UpstreamMode != config.ModeLoadBalance {
		t.Fatalf("mode = %q, want %q", cfg.DNS.UpstreamMode, config.ModeLoadBalance)
	}
}

func TestMigrateLegacyEmptyDNSFallsBackToDefaults(t *testing.T) {
	dir := t.TempDir()
	yamlPath := filepath.Join(dir, "AdGuardHome.yaml")
	if err := os.WriteFile(yamlPath, []byte("dns:\n  bind_hosts:\n    - 127.0.0.1\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	configPath := filepath.Join(dir, "abp-dns.json")
	if err := migrateLegacy(migrateOptions{configPath: configPath, cacheDir: filepath.Join(dir, "cache"), legacyYAML: yamlPath}); err != nil {
		t.Fatal(err)
	}
	cfg, _, err := config.Load(configPath)
	if err != nil {
		t.Fatal(err)
	}
	defaults := config.Default().DNS
	if got, want := strings.Join(cfg.DNS.Upstream, ","), strings.Join(defaults.Upstream, ","); got != want {
		t.Fatalf("upstream = %q, want default %q", got, want)
	}
	if cfg.DNS.UpstreamMode != config.ModeLoadBalance {
		t.Fatalf("mode = %q", cfg.DNS.UpstreamMode)
	}
}

const legacyAdvancedYAML = `dns:
  bind_hosts:
    - 127.0.0.1
  port: 5591
  upstream_dns:
    - 1.1.1.1
    - '[/internal.example/]10.0.0.53'
    - 8.8.8.8#redacted
  blocking_mode: custom_ip
  dns_rewrites:
    - example.com
filters: []
`

// TestMigrateLegacyWarnsAboutUnmappableFields keeps the migration non-blocking
// while telling the user which AdGuard Home features were not carried over.
func TestMigrateLegacyWarnsAboutUnmappableFields(t *testing.T) {
	parsed, err := parseLegacyYAML(strings.NewReader(legacyAdvancedYAML))
	if err != nil {
		t.Fatal(err)
	}
	if got, want := strings.Join(parsed.upstream, ","), "1.1.1.1"; got != want {
		t.Fatalf("upstream = %q, want %q", got, want)
	}
	joined := strings.Join(parsed.warnings, "\n")
	for _, want := range []string{"[/internal.example/]10.0.0.53", "blocking_mode", "dns_rewrites"} {
		if !strings.Contains(joined, want) {
			t.Fatalf("missing diagnostic %q in:\n%s", want, joined)
		}
	}

	dir := t.TempDir()
	yamlPath := filepath.Join(dir, "AdGuardHome.yaml")
	if err := os.WriteFile(yamlPath, []byte(legacyAdvancedYAML), 0o600); err != nil {
		t.Fatal(err)
	}
	configPath := filepath.Join(dir, "abp-dns.json")
	if err := migrateLegacy(migrateOptions{configPath: configPath, cacheDir: filepath.Join(dir, "cache"), legacyYAML: yamlPath}); err != nil {
		t.Fatalf("migration must not fail on unmappable fields: %v", err)
	}
	cfg, existed, err := config.Load(configPath)
	if err != nil || !existed {
		t.Fatalf("load: %v existed=%v", err, existed)
	}
	if got, want := strings.Join(cfg.DNS.Upstream, ","), "1.1.1.1"; got != want {
		t.Fatalf("upstream = %q, want %q", got, want)
	}
	// The legacy file is diagnostics material and must never be deleted.
	if _, err := os.Stat(yamlPath); err != nil {
		t.Fatalf("legacy AdGuardHome.yaml was removed: %v", err)
	}
}

func TestParseLegacyYAMLDNS(t *testing.T) {
	got, err := parseLegacyYAML(strings.NewReader(legacyDNSYAML))
	if err != nil {
		t.Fatal(err)
	}
	if len(got.upstream) != 2 || got.upstream[0] != "1.1.1.1" || got.upstream[1] != "https://dns.alidns.com/dns-query" {
		t.Fatalf("upstream = %v", got.upstream)
	}
	if len(got.bootstrap) != 1 || len(got.fallback) != 1 || got.upstreamMode != "parallel" {
		t.Fatalf("bootstrap=%v fallback=%v mode=%q", got.bootstrap, got.fallback, got.upstreamMode)
	}
	inline, err := parseLegacyYAML(strings.NewReader("dns:\n  upstream_dns: [1.1.1.1, 8.8.8.8]\n"))
	if err != nil {
		t.Fatal(err)
	}
	if strings.Join(inline.upstream, ",") != "1.1.1.1,8.8.8.8" {
		t.Fatalf("inline upstream = %v", inline.upstream)
	}
}

// TestMigrateLegacyWritesMigrationStatus keeps a lightweight audit record next
// to the generated configuration: what was migrated, when, and what could not
// be carried over.
func TestMigrateLegacyWritesMigrationStatus(t *testing.T) {
	read := func(t *testing.T, dir string) migrationStatus {
		t.Helper()
		raw, err := os.ReadFile(filepath.Join(dir, "migration-status.json"))
		if err != nil {
			t.Fatalf("read migration status: %v", err)
		}
		var status migrationStatus
		if err := json.Unmarshal(raw, &status); err != nil {
			t.Fatalf("parse migration status: %v", err)
		}
		return status
	}

	t.Run("clean migration", func(t *testing.T) {
		dir := t.TempDir()
		yamlPath := filepath.Join(dir, "AdGuardHome.yaml")
		if err := os.WriteFile(yamlPath, []byte(legacyYAML), 0o600); err != nil {
			t.Fatal(err)
		}
		configPath := filepath.Join(dir, "abp-dns.json")
		if err := migrateLegacy(migrateOptions{
			configPath:   configPath,
			cacheDir:     filepath.Join(dir, "cache"),
			legacyYAML:   yamlPath,
			seedDefaults: true,
		}); err != nil {
			t.Fatal(err)
		}
		status := read(t, dir)
		if _, err := time.Parse(time.RFC3339, status.MigratedAt); err != nil {
			t.Fatalf("migrated_at = %q: %v", status.MigratedAt, err)
		}
		if status.LegacyYAML != yamlPath {
			t.Fatalf("legacy_yaml = %q, want %q", status.LegacyYAML, yamlPath)
		}
		if status.BlockLists != 5 || status.AllowLists != 1 {
			t.Fatalf("lists = %d block / %d allow, want 5 / 1", status.BlockLists, status.AllowLists)
		}
		if len(status.Warnings) != 0 {
			t.Fatalf("warnings = %v, want none", status.Warnings)
		}
	})

	t.Run("warnings recorded", func(t *testing.T) {
		dir := t.TempDir()
		yamlPath := filepath.Join(dir, "AdGuardHome.yaml")
		if err := os.WriteFile(yamlPath, []byte(legacyAdvancedYAML), 0o600); err != nil {
			t.Fatal(err)
		}
		if err := migrateLegacy(migrateOptions{
			configPath: filepath.Join(dir, "abp-dns.json"),
			cacheDir:   filepath.Join(dir, "cache"),
			legacyYAML: yamlPath,
		}); err != nil {
			t.Fatal(err)
		}
		status := read(t, dir)
		joined := strings.Join(status.Warnings, "\n")
		for _, want := range []string{"[/internal.example/]10.0.0.53", "blocking_mode", "dns_rewrites"} {
			if !strings.Contains(joined, want) {
				t.Fatalf("missing diagnostic %q in %v", want, status.Warnings)
			}
		}
	})
}

// A migration that never ran must not leave a record behind.
func TestMigrateLegacyNoStatusWhenConfigExists(t *testing.T) {
	dir := t.TempDir()
	configPath := filepath.Join(dir, "abp-dns.json")
	if err := os.WriteFile(configPath, []byte(`{"version":1}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := migrateLegacy(migrateOptions{configPath: configPath}); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(dir, "migration-status.json")); !os.IsNotExist(err) {
		t.Fatalf("migration status written for an existing configuration: %v", err)
	}
}
