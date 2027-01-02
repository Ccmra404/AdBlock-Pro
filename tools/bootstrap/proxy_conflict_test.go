package main

import (
	"context"
	"encoding/json"
	"errors"
	"reflect"
	"strings"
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
						"-A PREROUTING -j ADGUARD_TPROXY_DNS6\n" +
						"-A ADGUARD_TPROXY_DNS -p udp --dport 53 -j TPROXY --on-port 5591\n" +
						"-A ADGUARD_TPROXY_DNS6 -p udp --dport 53 -j TPROXY --on-ip ::1 --on-port 5592\n" +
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

func TestParseNFTRulesetTPROXY(t *testing.T) {
	cases := []struct {
		name    string
		ruleset string
		want    proxyConflictResult
	}{
		{
			name: "sing-box inet prerouting jump to custom tproxy chain",
			ruleset: `table inet sing-box {
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		jump sing_box_tproxy
	}
	chain sing_box_tproxy {
		fib daddr type local meta l4proto { tcp, udp } tproxy to :7893 comment "sing-box"
	}
}`,
			want: proxyConflictResult{Kind: conflictTProxy, Backend: "nft", Family: "inet", Chain: "sing-box/sing_box_tproxy"},
		},
		{
			name: "mihomo ip output route hook with tproxy ip",
			ruleset: `table ip mihomo {
	chain output {
		type route hook output priority mangle; policy accept;
		meta l4proto { tcp, udp } tproxy ip to 127.0.0.1:7893
	}
}`,
			want: proxyConflictResult{Kind: conflictTProxy, Backend: "nft", Family: "v4", Chain: "mihomo/output"},
		},
		{
			name: "box ip6 prerouting tproxy ip6",
			ruleset: `table ip6 box {
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		meta l4proto { tcp, udp } tproxy ip6 to [::1]:7893
	}
}`,
			want: proxyConflictResult{Kind: conflictTProxy, Backend: "nft", Family: "v6", Chain: "box/prerouting"},
		},
		{
			name: "goto custom chain is reachable",
			ruleset: `table ip box {
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		goto box_redirect
	}
	chain box_redirect {
		meta l4proto { tcp, udp } tproxy to :1536
	}
}`,
			want: proxyConflictResult{Kind: conflictTProxy, Backend: "nft", Family: "v4", Chain: "box/box_redirect"},
		},
		{
			name: "table set block before chain does not confuse brace tracking",
			ruleset: `table inet sing-box {
	set local_ips {
		type ipv4_addr
		flags interval
		elements = { 10.0.0.0/8, 192.168.0.0/16 }
	}
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		jump sing_box
	}
	chain sing_box {
		ip daddr @local_ips meta l4proto { tcp, udp } tproxy to :7893
	}
}`,
			want: proxyConflictResult{Kind: conflictTProxy, Backend: "nft", Family: "inet", Chain: "sing-box/sing_box"},
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if got := parseNFTRuleset(tc.ruleset); !reflect.DeepEqual(got, tc.want) {
				t.Fatalf("parseNFTRuleset() = %+v, want %+v", got, tc.want)
			}
		})
	}
}

func TestParseNFTRulesetNatDNS(t *testing.T) {
	cases := []struct {
		name    string
		ruleset string
		want    proxyConflictResult
	}{
		{
			name: "inet output meta th dport 53 redirect",
			ruleset: `table inet box {
	chain output {
		type nat hook output priority dstnat; policy accept;
		meta l4proto { tcp, udp } th dport 53 redirect to :1053
	}
}`,
			want: proxyConflictResult{Kind: conflictNatDNS, Backend: "nft", Family: "inet", Chain: "box/output"},
		},
		{
			name: "ip prerouting udp dport set dnat",
			ruleset: `table ip mihomo {
	chain prerouting {
		type filter hook prerouting priority dstnat; policy accept;
		udp dport { 53, 853 } dnat to 127.0.0.1:1053
	}
}`,
			want: proxyConflictResult{Kind: conflictNatDNS, Backend: "nft", Family: "v4", Chain: "mihomo/prerouting"},
		},
		{
			name: "ip6 output tcp dport 53 redirect",
			ruleset: `table ip6 sing-box {
	chain output {
		type nat hook output priority dstnat; policy accept;
		tcp dport 53 redirect to :1053
	}
}`,
			want: proxyConflictResult{Kind: conflictNatDNS, Backend: "nft", Family: "v6", Chain: "sing-box/output"},
		},
		{
			name: "tproxy wins over earlier nat_dns across tables",
			ruleset: `table ip first {
	chain output {
		type nat hook output priority dstnat; policy accept;
		udp dport 53 redirect to :1053
	}
}
table ip6 second {
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		jump second_tproxy
	}
	chain second_tproxy {
		meta l4proto { tcp, udp } tproxy ip6 to [::1]:7893
	}
}`,
			want: proxyConflictResult{Kind: conflictTProxy, Backend: "nft", Family: "v6", Chain: "second/second_tproxy"},
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if got := parseNFTRuleset(tc.ruleset); !reflect.DeepEqual(got, tc.want) {
				t.Fatalf("parseNFTRuleset() = %+v, want %+v", got, tc.want)
			}
		})
	}

	portRules := []string{
		"udp dport 53 redirect to :1053",
		"tcp dport 53 dnat to 127.0.0.1:1053",
		"th dport 53 redirect to :1053",
		"dport 53 dnat to 127.0.0.1:1053",
		"udp dport { 53, 853 } dnat to 127.0.0.1:1053",
		"udp dport {53} redirect to :1053",
		"udp dport 53-53 redirect to :1053",
		"meta l4proto { tcp, udp } th dport 53 redirect to :1053",
		"udp dport 50-60 redirect to :1053",
	}
	for _, rule := range portRules {
		t.Run("port form "+rule, func(t *testing.T) {
			ruleset := "table inet test {\n\tchain output {\n\t\ttype nat hook output priority dstnat; policy accept;\n\t\t" + rule + "\n\t}\n}\n"
			want := proxyConflictResult{Kind: conflictNatDNS, Backend: "nft", Family: "inet", Chain: "test/output"}
			if got := parseNFTRuleset(ruleset); !reflect.DeepEqual(got, want) {
				t.Fatalf("rule %q => %+v, want %+v", rule, got, want)
			}
		})
	}
}

func TestParseNFTRulesetIgnoresNonConflicts(t *testing.T) {
	cases := []struct {
		name    string
		ruleset string
	}{
		{
			name: "orphan chains",
			ruleset: `table inet box {
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		meta l4proto { tcp, udp } accept
	}
	chain orphan {
		meta l4proto { tcp, udp } tproxy to :7893
		udp dport 53 redirect to :1053
	}
}`,
		},
		{
			name: "postrouting input and forward hooks",
			ruleset: `table ip box {
	chain postrouting {
		type nat hook postrouting priority srcnat; policy accept;
		udp dport 53 redirect to :1053
	}
	chain input {
		type filter hook input priority filter; policy accept;
		meta l4proto { tcp, udp } tproxy to :7893
	}
	chain forward {
		type filter hook forward priority filter; policy accept;
		tcp dport 53 dnat to 1.2.3.4:53
	}
}`,
		},
		{
			name: "reserved ADGUARD chains and jump targets",
			ruleset: `table inet adblockpro {
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		jump ADGUARD_TPROXY_DNS
	}
	chain ADGUARD_TPROXY_DNS {
		meta l4proto { tcp, udp } tproxy to :5591
	}
	chain output {
		type nat hook output priority dstnat; policy accept;
		jump ADGUARD_REDIRECT_DNS
	}
	chain ADGUARD_REDIRECT_DNS {
		meta l4proto { tcp, udp } th dport 53 redirect to :5591
	}
	chain ADGUARD_REDIRECT_DNS6 {
		meta l4proto { tcp, udp } th dport 53 dnat to [::1]:5591
	}
	chain ADGUARD_HOTSPOT_DNS {
		udp dport 53 redirect to :5591
	}
}`,
		},
		{
			name: "reserved chain name even when hooked",
			ruleset: `table ip box {
	chain ADGUARD_REDIRECT_DNS {
		type nat hook output priority dstnat; policy accept;
		udp dport 53 redirect to :1053
	}
	chain ADGUARD_TPROXY_DNS {
		type filter hook prerouting priority mangle; policy accept;
		meta l4proto { tcp, udp } tproxy to :7893
	}
}`,
		},
		{
			name: "negated ports wrong ports and source port",
			ruleset: `table inet box {
	chain output {
		type nat hook output priority dstnat; policy accept;
		meta l4proto { tcp, udp } th dport != 53 redirect to :1053
		meta l4proto { tcp, udp } th dport != { 53, 853 } redirect to :1053
		udp dport 5353 redirect to :1053
		tcp dport 1053 dnat to 127.0.0.1:1053
		udp dport 5300 redirect to :1053
		udp sport 53 redirect to :1053
		udp dport 853 dnat to 127.0.0.1:1053
	}
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		udp dport != 53 redirect to :1053
	}
}`,
		},
		{
			name: "comments and quoted strings",
			ruleset: `table inet box {
	chain output {
		type nat hook output priority dstnat; policy accept;
		# udp dport 53 redirect to :1053
		meta l4proto { tcp, udp } th dport 853 accept comment "tproxy to :7893 redirect to :1053 dport 53"
		udp dport 853 counter accept comment "53 tproxy \"redirect\""
	}
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		# meta l4proto { tcp, udp } tproxy to :7893
		fib daddr type local accept comment "tproxy to :7893 # udp dport 53 redirect"
	}
}`,
		},
		{
			name: "unsupported arp bridge netdev families",
			ruleset: `table arp arp_filter {
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		udp dport 53 redirect to :1053
	}
}
table bridge bridge_filter {
	chain output {
		type nat hook output priority dstnat; policy accept;
		meta l4proto { tcp, udp } tproxy to :7893
	}
}
table netdev ingress {
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		meta l4proto { tcp, udp } tproxy to :7893
	}
}`,
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			res := parseNFTRuleset(tc.ruleset)
			if res.Kind != conflictNone {
				t.Fatalf("parseNFTRuleset() = %+v, want none", res)
			}
		})
	}
}

func TestParseNFTRulesetJumpCycles(t *testing.T) {
	t.Run("reaches conflict through jump/goto cycle", func(t *testing.T) {
		ruleset := `table inet loop {
	chain prerouting {
		type filter hook prerouting priority mangle; policy accept;
		jump loop_a
	}
	chain loop_a {
		goto loop_b
	}
	chain loop_b {
		jump loop_a
		udp dport 53 redirect to :1053
	}
}`
		want := proxyConflictResult{Kind: conflictNatDNS, Backend: "nft", Family: "inet", Chain: "loop/loop_b"}
		if got := parseNFTRuleset(ruleset); !reflect.DeepEqual(got, want) {
			t.Fatalf("parseNFTRuleset() = %+v, want %+v", got, want)
		}
	})

	t.Run("cycle without conflict returns none", func(t *testing.T) {
		ruleset := `table ip loop {
	chain output {
		type nat hook output priority dstnat; policy accept;
		goto loop_a
	}
	chain loop_a {
		jump loop_b
	}
	chain loop_b {
		goto loop_a
	}
}`
		if got := parseNFTRuleset(ruleset); got.Kind != conflictNone {
			t.Fatalf("parseNFTRuleset() = %+v, want none", got)
		}
	})
}

func TestDetectProxyConflictNFTFallback(t *testing.T) {
	backends := []netfilterBackend{
		{name: "iptables", path: "/bin/iptables", family: "v4"},
	}
	iptablesClean := func(_ context.Context, bin string, args ...string) ([]byte, error) {
		if bin == "/bin/iptables" {
			return []byte{}, nil
		}
		return nil, errors.New("unexpected command")
	}
	iptablesFail := func(_ context.Context, _ string, _ ...string) ([]byte, error) {
		return nil, errors.New("lock timeout")
	}
	cleanNFT := []byte("table inet box {\n\tchain output {\n\t\ttype nat hook output priority dstnat; policy accept;\n\t\tudp dport 853 accept\n\t}\n}\n")
	conflictNFT := []byte("table inet box {\n\tchain output {\n\t\ttype nat hook output priority dstnat; policy accept;\n\t\tudp dport 53 redirect to :1053\n\t}\n}\n")

	t.Run("nft lookup missing preserves none and unknown", func(t *testing.T) {
		got := detectProxyConflict(context.Background(), backends, iptablesClean, func(string) (string, error) {
			return "", errors.New("not found")
		})
		if got.Kind != conflictNone {
			t.Fatalf("clean iptables + missing nft = %+v, want none", got)
		}

		got = detectProxyConflict(context.Background(), backends, iptablesFail, func(string) (string, error) {
			return "", errors.New("not found")
		})
		if got.Kind != conflictUnknown {
			t.Fatalf("failed iptables + missing nft = %+v, want unknown", got)
		}
	})

	t.Run("nft execution failure preserves none and unknown", func(t *testing.T) {
		runErr := func(_ context.Context, bin string, _ ...string) ([]byte, error) {
			if bin == "/bin/nft" {
				return nil, errors.New("permission denied")
			}
			return []byte{}, nil
		}
		lookFound := func(name string) (string, error) {
			if name != "nft" {
				t.Fatalf("lookPath(%q), want nft", name)
			}
			return "/bin/nft", nil
		}
		got := detectProxyConflict(context.Background(), backends, runErr, lookFound)
		if got.Kind != conflictNone {
			t.Fatalf("clean iptables + failed nft = %+v, want none", got)
		}

		runFail := func(_ context.Context, bin string, _ ...string) ([]byte, error) {
			if bin == "/bin/nft" {
				return nil, errors.New("permission denied")
			}
			return nil, errors.New("lock timeout")
		}
		got = detectProxyConflict(context.Background(), backends, runFail, lookFound)
		if got.Kind != conflictUnknown {
			t.Fatalf("failed iptables + failed nft = %+v, want unknown", got)
		}

		got = detectProxyConflict(context.Background(), nil, func(_ context.Context, _ string, _ ...string) ([]byte, error) {
			return nil, errors.New("permission denied")
		}, lookFound)
		if got.Kind != conflictNone {
			t.Fatalf("no iptables + failed nft = %+v, want none", got)
		}
	})

	t.Run("nft only device clean ruleset returns none", func(t *testing.T) {
		lookedUp := false
		got := detectProxyConflict(context.Background(), nil, func(_ context.Context, bin string, args ...string) ([]byte, error) {
			if bin != "/bin/nft" || !reflect.DeepEqual(args, []string{"list", "ruleset"}) {
				t.Fatalf("unexpected nft invocation: %s %v", bin, args)
			}
			return cleanNFT, nil
		}, func(name string) (string, error) {
			if name == "nft" {
				lookedUp = true
			}
			return "/bin/nft", nil
		})
		if !lookedUp {
			t.Fatal("nft lookPath was not called")
		}
		if got.Kind != conflictNone {
			t.Fatalf("nft only clean = %+v, want none", got)
		}
	})

	t.Run("nft detects conflict after clean or failed iptables", func(t *testing.T) {
		lookFound := func(string) (string, error) { return "/bin/nft", nil }
		runCleanIptables := func(_ context.Context, bin string, _ ...string) ([]byte, error) {
			if bin == "/bin/nft" {
				return conflictNFT, nil
			}
			return []byte{}, nil
		}
		want := proxyConflictResult{Kind: conflictNatDNS, Backend: "nft", Family: "inet", Chain: "box/output"}
		if got := detectProxyConflict(context.Background(), backends, runCleanIptables, lookFound); !reflect.DeepEqual(got, want) {
			t.Fatalf("clean iptables + nft conflict = %+v, want %+v", got, want)
		}

		runFailIptables := func(_ context.Context, bin string, _ ...string) ([]byte, error) {
			if bin == "/bin/nft" {
				return conflictNFT, nil
			}
			return nil, errors.New("lock timeout")
		}
		if got := detectProxyConflict(context.Background(), backends, runFailIptables, lookFound); !reflect.DeepEqual(got, want) {
			t.Fatalf("failed iptables + nft conflict = %+v, want %+v", got, want)
		}
	})

	t.Run("clean nft keeps unknown when iptables binaries all failed", func(t *testing.T) {
		run := func(_ context.Context, bin string, _ ...string) ([]byte, error) {
			if bin == "/bin/nft" {
				return cleanNFT, nil
			}
			return nil, errors.New("lock timeout")
		}
		got := detectProxyConflict(context.Background(), backends, run, func(string) (string, error) {
			return "/bin/nft", nil
		})
		if got.Kind != conflictUnknown {
			t.Fatalf("failed iptables + clean nft = %+v, want unknown", got)
		}
	})

	t.Run("iptables conflict short-circuits before nft", func(t *testing.T) {
		lookupCalled := false
		run := func(_ context.Context, bin string, args ...string) ([]byte, error) {
			if len(args) >= 4 && args[3] == "mangle" {
				return []byte("-A PREROUTING -p udp -j TPROXY --on-port 1536\n"), nil
			}
			return []byte{}, nil
		}
		got := detectProxyConflict(context.Background(), backends, run, func(string) (string, error) {
			lookupCalled = true
			return "/bin/nft", nil
		})
		if got.Kind != conflictTProxy || got.Backend != "iptables" {
			t.Fatalf("got %+v, want iptables tproxy", got)
		}
		if lookupCalled {
			t.Fatal("nft lookup must not run after iptables conflict")
		}
	})
}

func TestTokenizeNFTRuleEdgeCases(t *testing.T) {
	if !nftRuleMatchesDNSDestPort(tokenizeNFTRule("udp dport { 53, 853 }")) {
		t.Fatal("set element 53 must match")
	}
	if nftRuleMatchesDNSDestPort(tokenizeNFTRule("udp dport != { 53, 853 }")) {
		t.Fatal("negated set must not match")
	}
	if nftRuleMatchesDNSDestPort(tokenizeNFTRule("udp dport !=53")) {
		t.Fatal("compact negation must not match")
	}
	if nftRuleMatchesDNSDestPort(tokenizeNFTRule("udp sport 53")) {
		t.Fatal("source port 53 must not match")
	}
	if nftRuleMatchesDNSDestPort(tokenizeNFTRule("udp dport 5353")) {
		t.Fatal("port 5353 must not match")
	}
	if isNFTTProxyRule(tokenizeNFTRule("jump tproxy")) {
		t.Fatal("chain name after jump must not trigger tproxy action")
	}
	if isNFTNatDNSRule(tokenizeNFTRule("jump redirect")) {
		t.Fatal("chain name after jump must not trigger redirect action")
	}
	cleaned := stripNFTCommentsAndStrings(`udp dport 8080 accept comment "a \"tproxy\" # redirect to :1053" # trailing redirect 53`)
	if strings.Contains(cleaned, "tproxy") || strings.Contains(cleaned, "redirect") || strings.Contains(cleaned, "53") || strings.Contains(cleaned, "#") {
		t.Fatalf("comment/string content leaked: %q", cleaned)
	}
}
