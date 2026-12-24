package main

import (
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/server"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/tproxy"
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

func TestParseUIDList(t *testing.T) {
	uids, err := parseUIDList("10123, 0 ,99900000")
	if err != nil {
		t.Fatalf("parseUIDList: %v", err)
	}
	if want := []uint32{10123, 0, 99900000}; !reflect.DeepEqual(uids, want) {
		t.Fatalf("uids = %v, want %v", uids, want)
	}
	if uids, err := parseUIDList(""); err != nil || len(uids) != 0 {
		t.Fatalf("empty list = %v, %v", uids, err)
	}
	for _, raw := range []string{"abc", "-1", "4294967296", "4294967295"} {
		if _, err := parseUIDList(raw); err == nil {
			t.Fatalf("parseUIDList(%q) accepted an invalid UID", raw)
		}
	}
}

func TestTproxyExemptRanges(t *testing.T) {
	got := tproxyExemptRanges([]uint32{10123, 10123}, 0)
	want := []tproxy.UIDRange{{Start: 0, End: 0}, {Start: 10123, End: 10123}, {Start: 10123, End: 10123}}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("exempt = %v, want %v", got, want)
	}
	if got := tproxyExemptRanges(nil, -1); len(got) != 0 {
		t.Fatalf("exempt without a POSIX UID = %v, want none", got)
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

func TestAAAAPolicyFrom(t *testing.T) {
	cases := []struct {
		raw  string
		want server.AAAAPolicy
	}{
		{"", server.AAAAPolicyOff},
		{"off", server.AAAAPolicyOff},
		{"ipv4_preferred", server.AAAAPolicyIPv4Preferred},
		{"nodata_all", server.AAAAPolicyNoDataAll},
	}
	for _, tc := range cases {
		got, err := aaaaPolicyFrom(tc.raw)
		if err != nil || got != tc.want {
			t.Fatalf("aaaaPolicyFrom(%q) = (%q, %v), want (%q, nil)", tc.raw, got, err, tc.want)
		}
	}
	if _, err := aaaaPolicyFrom("bogus"); err == nil {
		t.Fatal("aaaaPolicyFrom(bogus) should return error")
	}
}
