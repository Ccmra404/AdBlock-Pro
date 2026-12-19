package main

import (
	"context"
	"encoding/json"
	"errors"
	"reflect"
	"testing"
)

func TestDiscoverNetfilterBackendsDedupesPerFamily(t *testing.T) {
	paths := map[string]string{
		"iptables":         "/system/bin/iptables",
		"iptables-legacy":  "/system/bin/iptables-legacy",
		"ip6tables":        "/system/bin/ip6tables",
		"ip6tables-legacy": "/system/bin/ip6tables-legacy",
	}
	resolved := map[string]string{
		"/system/bin/iptables":         "/system/bin/xtables-multi",
		"/system/bin/iptables-legacy":  "/system/bin/xtables-multi",
		"/system/bin/ip6tables":        "/system/bin/xtables-multi",
		"/system/bin/ip6tables-legacy": "/system/bin/xtables-multi",
	}
	got := discoverNetfilterBackends(
		func(name string) (string, error) {
			if p, ok := paths[name]; ok {
				return p, nil
			}
			return "", errors.New("not found")
		},
		func(p string) (string, error) { return resolved[p], nil },
	)
	want := []netfilterBackend{
		{name: "iptables", path: "/system/bin/iptables", family: "v4"},
		{name: "ip6tables", path: "/system/bin/ip6tables", family: "v6"},
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("backends = %+v, want %+v", got, want)
	}
}

func TestDetectProxyConflictRules(t *testing.T) {
	backends := []netfilterBackend{
		{name: "iptables", path: "/bin/iptables", family: "v4"},
		{name: "ip6tables", path: "/bin/ip6tables", family: "v6"},
	}

	t.Run("ignores own chains, orphans, postrouting, negated, comments, and port 5353", func(t *testing.T) {
		res := detectProxyConflict(context.Background(), backends, func(_ context.Context, bin string, args ...string) ([]byte, error) {
			if len(args) >= 4 && args[3] == "mangle" {
				return []byte(
					"-A PREROUTING -j ADGUARD_TPROXY_DNS\n" +
						"-A ADGUARD_TPROXY_DNS -p udp --dport 53 -j TPROXY --on-port 5591\n" +
						"-A BOX_ORPHAN -p udp -j TPROXY --on-port 1536\n" +
						"-A OUTPUT -m comment --comment \"-j TPROXY \\\"quoted\\\"\" -j RETURN\n",
				), nil
			}
			return []byte(
				"-A OUTPUT -j ADGUARD_REDIRECT_DNS\n" +
					"-A ADGUARD_REDIRECT_DNS -p udp --dport 53 -j REDIRECT --to-ports 5591\n" +
					"-A ADGUARD_REDIRECT_DNS6 -p udp --dport 53 -j DNAT --to-destination [::1]:5591\n" +
					"-A ADGUARD_HOTSPOT_DNS -p udp --dport 53 -j REDIRECT --to-ports 5591\n" +
					"-A POSTROUTING -p udp --dport 53 -j DNAT --to-destination 1.1.1.1:53\n" +
					"-A INPUT -p udp --dport 53 -j REDIRECT --to-ports 1053\n" +
					"-A OUTPUT -p udp --dport 5353 -j REDIRECT --to-ports 1053\n" +
					"-A OUTPUT -p udp ! --dport 53 -j REDIRECT --to-ports 1053\n" +
					"-A OUTPUT -m comment --comment \"--dport 53 -j REDIRECT\" -j RETURN\n" +
					"-A BOX_ORPHAN -p udp --dport 53 -j REDIRECT --to-ports 1053\n",
			), nil
		})
		if res.Kind != conflictNone {
			t.Fatalf("got %+v, want none", res)
		}
	})

	t.Run("detects reachable TPROXY in custom chain", func(t *testing.T) {
		res := detectProxyConflict(context.Background(), backends, func(_ context.Context, bin string, args ...string) ([]byte, error) {
			if bin == "/bin/iptables" && len(args) >= 4 && args[3] == "mangle" {
				return []byte(
					"-A PREROUTING -j BOX_WRAP\n" +
						"-A BOX_WRAP -j BOX_LOCAL\n" +
						"-A BOX_LOCAL -p udp -j TPROXY --on-port 1536 --tproxy-mark 0x1/0x1\n",
				), nil
			}
			return []byte{}, nil
		})
		if res.Kind != conflictTProxy || res.Backend != "iptables" || res.Family != "v4" || res.Chain != "BOX_LOCAL" {
			t.Fatalf("got %+v, want tproxy on BOX_LOCAL", res)
		}
	})

	t.Run("detects multiport and range port-53 DNAT/REDIRECT on ip6tables", func(t *testing.T) {
		for _, rule := range []string{
			"-A OUTPUT -j CLASH_DNS\n-A CLASH_DNS -p udp -m multiport --dports 853,53 -j REDIRECT --to-ports 1053\n",
			"-A PREROUTING -p tcp -m multiport --dports 50:60 -j DNAT --to-destination [::1]:1053\n",
		} {
			res := detectProxyConflict(context.Background(), backends, func(_ context.Context, bin string, args ...string) ([]byte, error) {
				if bin == "/bin/ip6tables" && len(args) >= 4 && args[3] == "nat" {
					return []byte(rule), nil
				}
				return []byte{}, nil
			})
			if res.Kind != conflictNatDNS || res.Family != "v6" {
				t.Fatalf("rule %q => %+v, want nat_dns v6", rule, res)
			}
		}
	})

	t.Run("returns unknown only when every backend read fails", func(t *testing.T) {
		allFail := detectProxyConflict(context.Background(), backends, func(_ context.Context, _ string, _ ...string) ([]byte, error) {
			return nil, errors.New("lock timeout")
		})
		if allFail.Kind != conflictUnknown {
			t.Fatalf("allFail = %+v, want unknown", allFail)
		}

		oneOK := detectProxyConflict(context.Background(), backends, func(_ context.Context, bin string, args ...string) ([]byte, error) {
			if len(args) >= 4 && args[3] == "mangle" {
				return nil, errors.New("table missing")
			}
			return []byte("-A OUTPUT -j ACCEPT\n"), nil
		})
		if oneOK.Kind != conflictNone {
			t.Fatalf("oneOK = %+v, want none", oneOK)
		}
	})

	t.Run("returns none when no netfilter binary exists", func(t *testing.T) {
		res := detectProxyConflict(context.Background(), nil, nil)
		if res.Kind != conflictNone {
			t.Fatalf("got %+v, want none", res)
		}
	})

	t.Run("returns unknown when context expires after an earlier successful read", func(t *testing.T) {
		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()
		calls := 0
		res := detectProxyConflict(ctx, backends, func(_ context.Context, _ string, _ ...string) ([]byte, error) {
			calls++
			if calls == 1 {
				return []byte("-A OUTPUT -j ACCEPT\n"), nil
			}
			cancel()
			return nil, ctx.Err()
		})
		if res.Kind != conflictUnknown {
			t.Fatalf("got %+v, want unknown on canceled ctx", res)
		}
	})

	t.Run("handles jump cycles, goto, builtin targets, priority, and json omitempty", func(t *testing.T) {
		res := detectProxyConflict(context.Background(), backends, func(_ context.Context, bin string, args ...string) ([]byte, error) {
			if bin == "/bin/iptables" && len(args) >= 4 && args[3] == "mangle" {
				return []byte(
					"-A OUTPUT -j MARK --set-mark 0x1\r\n" +
						"-A PREROUTING -g LOOP_A\r\n" +
						"-A LOOP_A -j LOOP_B\r\n" +
						"-A LOOP_B -j LOOP_A\r\n" +
						"-A LOOP_B -p udp --dport ! 53 -j LOG --log-prefix \"TPROXY\"\r\n" +
						"-A LOOP_B -p udp -j TPROXY --on-port 1536\r\n",
				), nil
			}
			return []byte("-A OUTPUT -p udp --dport 53 -j REDIRECT --to-ports 1053\n"), nil
		})
		if res.Kind != conflictTProxy || res.Chain != "LOOP_B" {
			t.Fatalf("got %+v, want tproxy on LOOP_B", res)
		}
		raw, err := json.Marshal(proxyConflictResult{Kind: conflictNone})
		if err != nil {
			t.Fatal(err)
		}
		if string(raw) != `{"kind":"none"}` {
			t.Fatalf("json = %s, want {\"kind\":\"none\"}", raw)
		}
	})
}

func TestTokenizeIptablesRuleEdgeCases(t *testing.T) {
	got := tokenizeIptablesRule(`-A OUTPUT -m comment --comment "a \"b\"\\" -p udp ! --dport 53 -m log --log-prefix "TPROXY" -j RETURN`)
	if isTProxyRule(got) {
		t.Fatalf("comment/log-prefix must not trigger TPROXY: %+v", got)
	}
	if matchPort53(got) {
		t.Fatalf("negated port 53 must not match: %+v", got)
	}
	oldNeg := tokenizeIptablesRule(`-A OUTPUT -p udp --dport ! 53 -j REDIRECT --to-ports 1053`)
	if isNatDNSHijackRule(oldNeg) {
		t.Fatalf("legacy --dport ! 53 must not match: %+v", oldNeg)
	}
	trailingBackslash := tokenizeIptablesRule(`-A OUTPUT -m comment --comment "end\`)
	if isTProxyRule(trailingBackslash) {
		t.Fatalf("unexpected match on trailing backslash: %+v", trailingBackslash)
	}
}
