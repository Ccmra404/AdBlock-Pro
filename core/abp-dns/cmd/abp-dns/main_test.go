package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
)

func TestListen6OverrideIsRuntimeOnly(t *testing.T) {
	path := filepath.Join(t.TempDir(), "abp-dns.json")
	cfg := config.Default()
	cfg.DNS.Listen6 = "[::1]:5353"
	if err := config.Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := config.Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}

	got, err := applyOverrides(store, overrideFlags{listen6: "[::1]:5591", cacheSize: -1})
	if err != nil {
		t.Fatal(err)
	}
	if got != "[::1]:5591" {
		t.Fatalf("runtime listen6 = %q, want the command-line value", got)
	}

	saved, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(saved), `"listen6": "[::1]:5353"`) {
		t.Fatalf("abp-dns.json lost its stored listen6 value:\n%s", saved)
	}
	if strings.Contains(string(saved), "[::1]:5591") {
		t.Fatalf("-listen6 was persisted into abp-dns.json:\n%s", saved)
	}
}

func TestPersistedListen6IsUsedWithoutAFlag(t *testing.T) {
	path := filepath.Join(t.TempDir(), "abp-dns.json")
	cfg := config.Default()
	cfg.DNS.Listen6 = "[::1]:5353"
	if err := config.Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := config.Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}
	got, err := applyOverrides(store, overrideFlags{cacheSize: -1})
	if err != nil {
		t.Fatal(err)
	}
	if got != "[::1]:5353" {
		t.Fatalf("listen6 = %q, want the stored value", got)
	}
}
