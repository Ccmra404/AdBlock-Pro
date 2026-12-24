package main

import (
	"bytes"
	"encoding/json"
	"strings"
	"testing"
)

func TestReadDNSPolicyDefaultsAndMinifiedJSON(t *testing.T) {
	var out bytes.Buffer
	in := `{"version":1,"dns":{"listen_udp":"127.0.0.1:5591"},"other":{"block_mode":"refused","optimistic_cache":false}}`
	if err := readDNSPolicy(strings.NewReader(in), &out); err != nil {
		t.Fatalf("readDNSPolicy defaults: %v", err)
	}
	want := "block_mode=ip\noptimistic_cache=on\nblock_doh_canary=off\naaaa_policy=off\n"
	if out.String() != want {
		t.Fatalf("got %q, want %q", out.String(), want)
	}

	out.Reset()
	in = `{"dns":{"block_mode":"nxdomain","optimistic_cache":false,"block_doh_canary":true,"aaaa_policy":"nodata_all"}}`
	if err := readDNSPolicy(strings.NewReader(in), &out); err != nil {
		t.Fatalf("readDNSPolicy explicit: %v", err)
	}
	want = "block_mode=nxdomain\noptimistic_cache=off\nblock_doh_canary=on\naaaa_policy=nodata_all\n"
	if out.String() != want {
		t.Fatalf("got %q, want %q", out.String(), want)
	}
}

func TestPatchDNSPolicyPreservesMinifiedAndUnknownFields(t *testing.T) {
	in := `{"version":1,"filters":[{"id":1791638912,"url":"https://example.com/list?a=1&b=2"}],"dns":{"listen_udp":"127.0.0.1:5591","cache_size":4096,"upstream_dns":["223.5.5.5:53"]},"querylog":{"enabled":true}}`
	var out bytes.Buffer
	if err := patchDNSPolicy([]string{"refused", "false", "true", "nodata_all"}, strings.NewReader(in), &out); err != nil {
		t.Fatalf("patchDNSPolicy: %v", err)
	}
	if strings.Contains(out.String(), `\u0026`) {
		t.Fatalf("HTML-escaped ampersand in output: %s", out.String())
	}

	var parsed struct {
		Version int `json:"version"`
		Filters []struct {
			ID  int64  `json:"id"`
			URL string `json:"url"`
		} `json:"filters"`
		DNS struct {
			ListenUDP       string   `json:"listen_udp"`
			CacheSize       int      `json:"cache_size"`
			UpstreamDNS     []string `json:"upstream_dns"`
			BlockMode       string   `json:"block_mode"`
			OptimisticCache bool     `json:"optimistic_cache"`
			BlockDoHCanary  bool     `json:"block_doh_canary"`
			AAAAPolicy      string   `json:"aaaa_policy"`
		} `json:"dns"`
		QueryLog struct {
			Enabled bool `json:"enabled"`
		} `json:"querylog"`
	}
	if err := json.Unmarshal(out.Bytes(), &parsed); err != nil {
		t.Fatalf("unmarshal patched JSON: %v\n%s", err, out.String())
	}
	if parsed.Version != 1 || len(parsed.Filters) != 1 || parsed.Filters[0].ID != 1791638912 || parsed.Filters[0].URL != "https://example.com/list?a=1&b=2" {
		t.Fatalf("unrelated fields mutated: %+v", parsed)
	}
	if parsed.DNS.ListenUDP != "127.0.0.1:5591" || parsed.DNS.CacheSize != 4096 || len(parsed.DNS.UpstreamDNS) != 1 {
		t.Fatalf("sibling dns fields mutated: %+v", parsed.DNS)
	}
	if parsed.DNS.BlockMode != "refused" || parsed.DNS.OptimisticCache || !parsed.DNS.BlockDoHCanary || parsed.DNS.AAAAPolicy != "nodata_all" {
		t.Fatalf("policy fields not updated: %+v", parsed.DNS)
	}
	if !parsed.QueryLog.Enabled {
		t.Fatalf("querylog.enabled mutated")
	}
}

func TestPatchDNSPolicyRejectsInvalidInput(t *testing.T) {
	validJSON := `{"dns":{"listen_udp":"127.0.0.1:5591"}}`
	for _, args := range [][]string{
		{"bogus", "true", "false", "off"},
		{"ip", "yes", "false", "off"},
		{"ip", "true", "no", "off"},
		{"ip", "true", "false", "ipv4_only"},
		{"ip", "true", "false"},
	} {
		var out bytes.Buffer
		if err := patchDNSPolicy(args, strings.NewReader(validJSON), &out); err == nil {
			t.Fatalf("expected error for args %v", args)
		}
	}
	var out bytes.Buffer
	if err := patchDNSPolicy([]string{"ip", "true", "false", "off"}, strings.NewReader(`{"version":1}`), &out); err == nil {
		t.Fatalf("expected error when dns object is missing")
	}
}

func TestPatchQueryLogConfigPreservesSiblingFields(t *testing.T) {
	in := `{"dns":{"block_mode":"ip"},"querylog":{"enabled":true,"anonymize_client_ip":false,"interval":24,"ignored":["a.example"]}}`
	var out bytes.Buffer
	if err := patchQueryLogConfig([]string{"false", "true"}, strings.NewReader(in), &out); err != nil {
		t.Fatalf("patchQueryLogConfig: %v", err)
	}
	var parsed struct {
		DNS struct {
			BlockMode string `json:"block_mode"`
		} `json:"dns"`
		QueryLog struct {
			Enabled           bool     `json:"enabled"`
			AnonymizeClientIP bool     `json:"anonymize_client_ip"`
			Interval          int      `json:"interval"`
			Ignored           []string `json:"ignored"`
		} `json:"querylog"`
	}
	if err := json.Unmarshal(out.Bytes(), &parsed); err != nil {
		t.Fatalf("unmarshal: %v", err)
	}
	if parsed.DNS.BlockMode != "ip" {
		t.Fatalf("dns mutated: %+v", parsed.DNS)
	}
	if parsed.QueryLog.Enabled || !parsed.QueryLog.AnonymizeClientIP || parsed.QueryLog.Interval != 24 || len(parsed.QueryLog.Ignored) != 1 {
		t.Fatalf("querylog fields wrong: %+v", parsed.QueryLog)
	}

	out.Reset()
	if err := patchQueryLogConfig([]string{"maybe", "true"}, strings.NewReader(in), &out); err == nil {
		t.Fatalf("expected error for invalid enabled value")
	}
}
