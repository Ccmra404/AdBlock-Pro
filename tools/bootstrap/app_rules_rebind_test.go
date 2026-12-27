package main

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

func TestAppRulesRebindFastPathWhenUnbound(t *testing.T) {
	dir := t.TempDir()
	cfgPath := filepath.Join(dir, "abp-dns.json")
	orig := `{"version":1,"app_rules":{"10201":["@@||legacy.example^"]}}` + "\n"
	if err := os.WriteFile(cfgPath, []byte(orig), 0o600); err != nil {
		t.Fatal(err)
	}

	// Missing packages.list must not even be read when no bindings exist.
	res, err := rebindAppRulesFile(cfgPath, filepath.Join(dir, "missing.list"))
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if res.Status != "unchanged" || res.Rebound != 0 || res.Removed != 0 {
		t.Fatalf("got %+v, want unchanged", res)
	}
}

func TestAppRulesRebindFailSafeWhenPackagesUnavailable(t *testing.T) {
	dir := t.TempDir()
	cfgPath := filepath.Join(dir, "abp-dns.json")
	orig := `{"version":1,"app_rules":{"10201":["@@||keep.example^"]},"app_rule_packages":{"10201":"0:com.example.keep"}}` + "\n"
	if err := os.WriteFile(cfgPath, []byte(orig), 0o600); err != nil {
		t.Fatal(err)
	}

	res, err := rebindAppRulesFile(cfgPath, filepath.Join(dir, "nonexistent.list"))
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if res.Status != "skipped_packages_unavailable" {
		t.Fatalf("status = %q, want skipped_packages_unavailable", res.Status)
	}
	after, _ := os.ReadFile(cfgPath)
	if string(after) != orig {
		t.Fatalf("config must remain untouched when packages.list is unavailable")
	}
}

func TestAppRulesRebindMigratesDriftedUIDsMultiUserAndPrunesUninstalled(t *testing.T) {
	dir := t.TempDir()
	cfgPath := filepath.Join(dir, "abp-dns.json")
	pkgsPath := filepath.Join(dir, "packages.list")

	cfgJSON := `{
  "version": 1,
  "filtering_enabled": true,
  "app_rules": {
    "10201": ["@@||reinstalled.example^"],
    "1010202": ["||workprofile.example^"],
    "10203": ["@@||uninstalled.example^"],
    "10204": ["@@||legacy-unbound.example^"],
    "10205": ["@@||unchanged.example^"]
  },
  "app_rule_packages": {
    "10201": "0:com.example.reinstalled",
    "1010202": "10:com.example.work",
    "10203": "0:com.example.removed",
    "10205": "0:com.example.unchanged"
  }
}`
	if err := os.WriteFile(cfgPath, []byte(cfgJSON), 0o600); err != nil {
		t.Fatal(err)
	}
	// com.example.reinstalled moved 10201 -> 10399; com.example.work moved 10202 -> 10410 (user 10 => 1010410);
	// com.example.removed was uninstalled (even though stranger now owns 10203!).
	pkgsContent := "com.example.reinstalled 10399 0 /data/user/0/com.example.reinstalled default 3003\n" +
		"com.example.work 10410 0 /data/user/0/com.example.work default 3003\n" +
		"com.stranger.reused 10203 0 /data/user/0/com.stranger.reused default 3003\n" +
		"com.example.unchanged 10205 0 /data/user/0/com.example.unchanged default 3003\n"
	if err := os.WriteFile(pkgsPath, []byte(pkgsContent), 0o600); err != nil {
		t.Fatal(err)
	}

	var out bytes.Buffer
	if err := runAppRulesRebind([]string{"--config", cfgPath, "--packages-list", pkgsPath, "--json"}, &out); err != nil {
		t.Fatalf("runAppRulesRebind failed: %v", err)
	}
	var res appRulesRebindResult
	if err := json.Unmarshal(out.Bytes(), &res); err != nil {
		t.Fatalf("decode output %q: %v", out.String(), err)
	}
	if res.Status != "updated" || res.Rebound != 2 || res.Removed != 1 {
		t.Fatalf("got %+v, want updated rebound=2 removed=1", res)
	}

	raw, err := os.ReadFile(cfgPath)
	if err != nil {
		t.Fatal(err)
	}
	var saved struct {
		FilteringEnabled bool                `json:"filtering_enabled"`
		AppRules         map[string][]string `json:"app_rules"`
		AppRulePackages  map[string]string   `json:"app_rule_packages"`
	}
	if err := json.Unmarshal(raw, &saved); err != nil {
		t.Fatal(err)
	}
	if !saved.FilteringEnabled {
		t.Fatal("unrelated top-level field filtering_enabled was lost")
	}
	if got := saved.AppRules["10399"]; len(got) != 1 || got[0] != "@@||reinstalled.example^" {
		t.Fatalf("reinstalled app rules not migrated to 10399: %+v", saved.AppRules)
	}
	if got := saved.AppRulePackages["10399"]; got != "0:com.example.reinstalled" {
		t.Fatalf("reinstalled package binding = %q", got)
	}
	if got := saved.AppRules["1010410"]; len(got) != 1 || got[0] != "||workprofile.example^" {
		t.Fatalf("work profile app rules not migrated to 1010410: %+v", saved.AppRules)
	}
	if _, leaked := saved.AppRules["10203"]; leaked {
		t.Fatalf("uninstalled app rules leaked onto reused UID 10203: %+v", saved.AppRules)
	}
	if got := saved.AppRules["10204"]; len(got) != 1 || got[0] != "@@||legacy-unbound.example^" {
		t.Fatalf("legacy unbound rule was not preserved: %+v", saved.AppRules)
	}
	if got := saved.AppRules["10205"]; len(got) != 1 || got[0] != "@@||unchanged.example^" {
		t.Fatalf("unchanged rule was altered: %+v", saved.AppRules)
	}
}

func TestAppRulesRebindDoesNotClobberNewerRulesOnCollision(t *testing.T) {
	dir := t.TempDir()
	cfgPath := filepath.Join(dir, "abp-dns.json")
	pkgsPath := filepath.Join(dir, "packages.list")

	cfgJSON := `{
  "version": 1,
  "app_rules": {
    "10201": ["@@||old.example^"],
    "10399": ["@@||newer.example^"]
  },
  "app_rule_packages": {
    "10201": "0:com.example.app",
    "10399": "0:com.example.app"
  }
}`
	if err := os.WriteFile(cfgPath, []byte(cfgJSON), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(pkgsPath, []byte("com.example.app 10399 0 /data/user/0/com.example.app default 3003\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	res, err := rebindAppRulesFile(cfgPath, pkgsPath)
	if err != nil {
		t.Fatal(err)
	}
	if res.Status != "updated" || res.Rebound != 0 || res.Removed != 1 {
		t.Fatalf("got %+v, want rebound=0 removed=1", res)
	}
	raw, _ := os.ReadFile(cfgPath)
	var saved struct {
		AppRules map[string][]string `json:"app_rules"`
	}
	_ = json.Unmarshal(raw, &saved)
	if got := saved.AppRules["10399"]; len(got) != 1 || got[0] != "@@||newer.example^" {
		t.Fatalf("newer rule at 10399 was clobbered: %+v", saved.AppRules)
	}
}
