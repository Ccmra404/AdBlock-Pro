package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
)

func TestHasDefaultOrHalfSpaceRoute(t *testing.T) {
	cases := []struct {
		name string
		out  string
		want bool
	}{
		{"empty", "", false},
		{"link_only", "10.0.0.0/24 dev Meta proto kernel scope link src 10.0.0.2\n", false},
		{"default_v4", "default dev Meta scope link\n", true},
		{"unicast_default", "unicast default via 10.0.0.1 dev Meta table 1024\n", true},
		{"half_space_v4", "128.0.0.0/1 dev sing-tun scope link\n", true},
		{"half_space_v6", "8000::/1 dev sing-tun proto static\n", true},
		{"unreachable_ignored", "unreachable default dev Meta\nprohibit 0.0.0.0/0 dev Meta\nblackhole ::/0 dev Meta\n", false},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if got := hasDefaultOrHalfSpaceRoute(tc.out); got != tc.want {
				t.Fatalf("hasDefaultOrHalfSpaceRoute() = %v, want %v", got, tc.want)
			}
		})
	}
}

func makeFakeSysClassNet(t *testing.T, devs map[string]map[string]string) string {
	t.Helper()
	root := t.TempDir()
	for name, files := range devs {
		dir := filepath.Join(root, name)
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
		for fname, content := range files {
			if err := os.WriteFile(filepath.Join(dir, fname), []byte(content), 0o644); err != nil {
				t.Fatal(err)
			}
		}
	}
	return root
}

func TestProbeVPNScenarios(t *testing.T) {
	t.Run("active standard tun short-circuits conflict and netproxy", func(t *testing.T) {
		sys := makeFakeSysClassNet(t, map[string]map[string]string{
			"tun0": {"tun_flags": "0x1090\n", "flags": "0x1090\n"}, // DOWN
			"tun1": {"tun_flags": "0x1001\n", "flags": "0x1091\n"}, // UP + IFF_TUN
		})
		conflictCalled := false
		npCalled := false
		res := probeVPN(context.Background(), vpnProbeSpec{SysClassNet: sys, NetProxyCtl: "/fake/netproxyctl"}, vpnProbeDeps{
			readDir:  os.ReadDir,
			readFile: os.ReadFile,
			stat:     os.Stat,
			proxyConflict: func() proxyConflictResult {
				conflictCalled = true
				return proxyConflictResult{Kind: conflictNone}
			},
			netproxy: func(string) (string, error) {
				npCalled = true
				return "stopped", nil
			},
		})
		if res.Status != "active" || res.Reason != "vpn" || res.Tunnel != "tun1" {
			t.Fatalf("got %+v, want active vpn tun1", res)
		}
		if conflictCalled || npCalled {
			t.Fatalf("expected short-circuit when tunnel active: conflict=%v netproxy=%v", conflictCalled, npCalled)
		}
		if got := formatVPNProbeLine(res); got != "active|vpn|tun1" {
			t.Fatalf("formatVPNProbeLine = %q, want active|vpn|tun1", got)
		}
	})

	t.Run("ignores system v4-*/clat*/dummy* and L2 TAP and DOWN tun0", func(t *testing.T) {
		sys := makeFakeSysClassNet(t, map[string]map[string]string{
			"lo":         {"flags": "0x9\n"},
			"v4-rmnet0":  {"tun_flags": "0x1001\n", "flags": "0x1091\n"},
			"clat4":      {"tun_flags": "0x1001\n", "flags": "0x1091\n"},
			"dummy0":     {"tun_flags": "0x1001\n", "flags": "0x1091\n"},
			"tap0":       {"tun_flags": "0x1002\n", "flags": "0x1091\n"}, // IFF_TAP
			"tun0":       {"tun_flags": "0x1001\n", "flags": "0x1090\n"}, // abp-dns fail-open empty TUN (DOWN)
			"oem_accel0": {"tun_flags": "0x1001\n", "flags": "0x1091\n"}, // custom L3 TUN without default route
		})
		res := probeVPN(context.Background(), vpnProbeSpec{SysClassNet: sys}, vpnProbeDeps{
			readDir:  os.ReadDir,
			readFile: os.ReadFile,
			routeShow: func(_ context.Context, family int, dev string) (string, error) {
				if dev != "oem_accel0" {
					t.Fatalf("unexpected routeShow for %s", dev)
				}
				if family == 6 {
					return "", errors.New("ipv6 disabled")
				}
				return "192.0.2.0/24 dev oem_accel0 scope link\n", nil
			},
			proxyConflict: func() proxyConflictResult { return proxyConflictResult{Kind: conflictNone} },
		})
		if res.Status != "absent" {
			t.Fatalf("got %+v, want absent", res)
		}
	})

	t.Run("detects custom L3 TUN with default route", func(t *testing.T) {
		sys := makeFakeSysClassNet(t, map[string]map[string]string{
			"Meta": {"tun_flags": "0x1001\n", "flags": "0x1091\n"},
		})
		res := probeVPN(context.Background(), vpnProbeSpec{SysClassNet: sys}, vpnProbeDeps{
			readDir:  os.ReadDir,
			readFile: os.ReadFile,
			routeShow: func(_ context.Context, family int, dev string) (string, error) {
				if family == 4 {
					return "default dev Meta scope link\n", nil
				}
				return "", nil
			},
			proxyConflict: func() proxyConflictResult { return proxyConflictResult{Kind: conflictNone} },
		})
		if res.Status != "active" || res.Reason != "vpn" || res.Tunnel != "Meta" {
			t.Fatalf("got %+v, want active vpn Meta", res)
		}
	})

	t.Run("detects proxy conflict when no tunnel active", func(t *testing.T) {
		sys := makeFakeSysClassNet(t, map[string]map[string]string{})
		res := probeVPN(context.Background(), vpnProbeSpec{SysClassNet: sys}, vpnProbeDeps{
			readDir:       os.ReadDir,
			readFile:      os.ReadFile,
			proxyConflict: func() proxyConflictResult { return proxyConflictResult{Kind: conflictTProxy} },
		})
		if res.Status != "active" || res.Reason != "vpn" || res.Conflict != conflictTProxy {
			t.Fatalf("got %+v, want active vpn tproxy", res)
		}
		if got := formatVPNProbeLine(res); got != "active|vpn" {
			t.Fatalf("formatVPNProbeLine = %q, want active|vpn", got)
		}
	})

	t.Run("netproxy ebpf_direct falls through to absent, ebpf pauses", func(t *testing.T) {
		sys := makeFakeSysClassNet(t, map[string]map[string]string{})
		fakeCtl := filepath.Join(t.TempDir(), "netproxyctl")
		if err := os.WriteFile(fakeCtl, []byte("#!/bin/sh\n"), 0o755); err != nil {
			t.Fatal(err)
		}
		// Fake executable FileInfo on Windows where Mode()&0111 may be 0: supply custom stat.
		execStat := func(string) (os.FileInfo, error) { return fakeExecFileInfo{}, nil }

		directRes := probeVPN(context.Background(), vpnProbeSpec{SysClassNet: sys, NetProxyCtl: fakeCtl}, vpnProbeDeps{
			readDir:       os.ReadDir,
			readFile:      os.ReadFile,
			stat:          execStat,
			proxyConflict: func() proxyConflictResult { return proxyConflictResult{Kind: conflictNone} },
			netproxy:      func(string) (string, error) { return "ebpf_direct", nil },
		})
		if directRes.Status != "absent" || directRes.NetProxy != "ebpf_direct" {
			t.Fatalf("got %+v, want absent ebpf_direct", directRes)
		}

		ebpfRes := probeVPN(context.Background(), vpnProbeSpec{SysClassNet: sys, NetProxyCtl: fakeCtl}, vpnProbeDeps{
			readDir:       os.ReadDir,
			readFile:      os.ReadFile,
			stat:          execStat,
			proxyConflict: func() proxyConflictResult { return proxyConflictResult{Kind: conflictNone} },
			netproxy:      func(string) (string, error) { return "ebpf", nil },
		})
		if ebpfRes.Status != "active" || ebpfRes.Reason != "netproxy_ebpf" {
			t.Fatalf("got %+v, want active netproxy_ebpf", ebpfRes)
		}
		if got := formatVPNProbeLine(ebpfRes); got != "active|netproxy_ebpf" {
			t.Fatalf("formatVPNProbeLine = %q, want active|netproxy_ebpf", got)
		}
	})

	t.Run("missing sysfs dir yields unknown", func(t *testing.T) {
		res := probeVPN(context.Background(), vpnProbeSpec{SysClassNet: filepath.Join(t.TempDir(), "missing")}, vpnProbeDeps{
			readDir:       os.ReadDir,
			readFile:      os.ReadFile,
			proxyConflict: func() proxyConflictResult { return proxyConflictResult{Kind: conflictNone} },
		})
		if res.Status != "unknown" {
			t.Fatalf("got %+v, want unknown", res)
		}
	})
}

func TestDetectProxyConflictParallel(t *testing.T) {
	backends := []netfilterBackend{
		{name: "iptables", path: "/bin/iptables", family: "v4"},
		{name: "ip6tables", path: "/bin/ip6tables", family: "v6"},
	}
	var calls atomic.Int32
	res := detectProxyConflictParallel(context.Background(), backends, func(_ context.Context, bin string, args ...string) ([]byte, error) {
		calls.Add(1)
		if bin == "/bin/iptables" && len(args) >= 4 && args[3] == "mangle" {
			return []byte("-P PREROUTING ACCEPT\n-A PREROUTING -j BOX_EXTERNAL\n-A BOX_EXTERNAL -p udp -j TPROXY --on-port 7893\n"), nil
		}
		if bin == "/bin/ip6tables" && len(args) >= 4 && args[3] == "nat" {
			return []byte("-P OUTPUT ACCEPT\n-A OUTPUT -p udp --dport 53 -j REDIRECT --to-ports 1053\n"), nil
		}
		return []byte("-P OUTPUT ACCEPT\n-P PREROUTING ACCEPT\n"), nil
	}, func(string) (string, error) { return "", errors.New("no nft") })

	// TPROXY takes priority over NAT DNS deterministically.
	if res.Kind != conflictTProxy || res.Backend != "iptables" || res.Chain != "BOX_EXTERNAL" {
		t.Fatalf("got %+v, want tproxy on iptables BOX_EXTERNAL", res)
	}
	if calls.Load() != 4 {
		t.Fatalf("expected 4 parallel backend calls, got %d", calls.Load())
	}
}

func TestRunVPNProbeJSONAndUsage(t *testing.T) {
	sys := makeFakeSysClassNet(t, map[string]map[string]string{
		"tun1": {"tun_flags": "0x1001\n", "flags": "0x1091\n"},
	})
	var buf bytes.Buffer
	if err := runVPNProbe([]string{"--sys-class-net", sys, "--netproxy-ctl", "", "--json"}, &buf); err != nil {
		t.Fatalf("runVPNProbe failed: %v", err)
	}
	var got vpnProbeResult
	if err := json.Unmarshal(buf.Bytes(), &got); err != nil {
		t.Fatalf("invalid json %q: %v", buf.String(), err)
	}
	if got.Status != "active" || got.Reason != "vpn" || got.Tunnel != "tun1" {
		t.Fatalf("got %+v, want active vpn tun1", got)
	}
	if err := runVPNProbe([]string{"--bogus"}, &buf); !errors.Is(err, errVPNProbeUsage) {
		t.Fatalf("expected usage error, got %v", err)
	}
}

func TestOwnTakeoverDetectionAndReportFlag(t *testing.T) {
	v4 := []netfilterBackend{{name: "iptables", path: "/bin/iptables", family: "v4"}}
	noNFT := func(string) (string, error) { return "", errors.New("no nft") }

	t.Run("v4 redirect jump marks own_takeover present", func(t *testing.T) {
		res := detectProxyConflictParallel(context.Background(), v4, func(_ context.Context, _ string, args ...string) ([]byte, error) {
			if len(args) >= 4 && args[3] == "nat" {
				return []byte("-P OUTPUT ACCEPT\n-A OUTPUT -j ADGUARD_REDIRECT_DNS\n"), nil
			}
			return []byte("-P PREROUTING ACCEPT\n"), nil
		}, noNFT)
		if res.Kind != conflictNone || res.OwnTakeover != "present" {
			t.Fatalf("got %+v, want kind=none own_takeover=present", res)
		}
	})

	t.Run("v4 tproxy jump marks own_takeover present", func(t *testing.T) {
		res := detectProxyConflictParallel(context.Background(), v4, func(_ context.Context, _ string, args ...string) ([]byte, error) {
			if len(args) >= 4 && args[3] == "mangle" {
				return []byte("-P PREROUTING ACCEPT\n-A PREROUTING -j ADGUARD_TPROXY_DNS\n"), nil
			}
			return []byte("-P OUTPUT ACCEPT\n"), nil
		}, noNFT)
		if res.Kind != conflictNone || res.OwnTakeover != "present" {
			t.Fatalf("got %+v, want kind=none own_takeover=present", res)
		}
	})

	t.Run("both v4 tables readable without own jump marks own_takeover absent", func(t *testing.T) {
		res := detectProxyConflictParallel(context.Background(), v4, func(_ context.Context, _ string, _ ...string) ([]byte, error) {
			return []byte("-P OUTPUT ACCEPT\n-P PREROUTING ACCEPT\n"), nil
		}, noNFT)
		if res.Kind != conflictNone || res.OwnTakeover != "absent" {
			t.Fatalf("got %+v, want kind=none own_takeover=absent", res)
		}
		lineDefault := formatVPNProbeLineWithSpec(vpnProbeResult{Status: "absent", OwnTakeover: res.OwnTakeover}, vpnProbeSpec{})
		if lineDefault != "absent" {
			t.Fatalf("default line = %q, want absent", lineDefault)
		}
		lineReport := formatVPNProbeLineWithSpec(vpnProbeResult{Status: "absent", OwnTakeover: res.OwnTakeover}, vpnProbeSpec{ReportTakeover: true})
		if lineReport != "absent|takeover_absent" {
			t.Fatalf("report line = %q, want absent|takeover_absent", lineReport)
		}
	})

	t.Run("unreadable v4 table leaves own_takeover empty", func(t *testing.T) {
		res := detectProxyConflictParallel(context.Background(), v4, func(_ context.Context, _ string, args ...string) ([]byte, error) {
			if len(args) >= 4 && args[3] == "mangle" {
				return nil, errors.New("mangle unavailable")
			}
			return []byte("-P OUTPUT ACCEPT\n"), nil
		}, noNFT)
		if res.Kind != conflictNone || res.OwnTakeover != "" {
			t.Fatalf("got %+v, want kind=none own_takeover empty", res)
		}
	})

	t.Run("dual v4 backends do not falsely report absent when one backend errors", func(t *testing.T) {
		dualV4 := []netfilterBackend{
			{name: "iptables", path: "/bin/iptables-nft", family: "v4"},
			{name: "iptables-legacy", path: "/bin/iptables-legacy", family: "v4"},
		}
		res := detectProxyConflictParallel(context.Background(), dualV4, func(_ context.Context, bin string, args ...string) ([]byte, error) {
			if bin == "/bin/iptables-nft" && len(args) >= 4 && args[3] == "nat" {
				return nil, errors.New("xtables lock timeout")
			}
			return []byte("-P OUTPUT ACCEPT\n-P PREROUTING ACCEPT\n"), nil
		}, noNFT)
		if res.Kind != conflictNone || res.OwnTakeover != "" {
			t.Fatalf("got %+v, want kind=none own_takeover empty on partial v4 error", res)
		}
	})

	t.Run("v4 tproxy jump with missing table 236 route downgrades own_takeover to absent", func(t *testing.T) {
		sys := t.TempDir()
		if err := os.MkdirAll(filepath.Join(sys, "wlan0"), 0o755); err != nil {
			t.Fatal(err)
		}
		res := probeVPN(context.Background(), vpnProbeSpec{SysClassNet: sys, ReportTakeover: true}, vpnProbeDeps{
			readDir:       os.ReadDir,
			readFile:      os.ReadFile,
			proxyConflict: func() proxyConflictResult { return proxyConflictResult{Kind: conflictNone, OwnTakeover: "present", V4TProxyPresent: true} },
			tproxyRouteOK: func(context.Context) bool { return false },
		})
		if res.Status != "absent" || res.OwnTakeover != "absent" {
			t.Fatalf("got %+v, want absent with own_takeover=absent", res)
		}
	})

	t.Run("v6 tproxy jump with missing table 236 route downgrades own_takeover to absent", func(t *testing.T) {
		sys := t.TempDir()
		if err := os.MkdirAll(filepath.Join(sys, "wlan0"), 0o755); err != nil {
			t.Fatal(err)
		}
		res := probeVPN(context.Background(), vpnProbeSpec{SysClassNet: sys, ReportTakeover: true}, vpnProbeDeps{
			readDir:        os.ReadDir,
			readFile:       os.ReadFile,
			proxyConflict:  func() proxyConflictResult { return proxyConflictResult{Kind: conflictNone, OwnTakeover: "present", V6TProxyPresent: true} },
			tproxyRoute6OK: func(context.Context) bool { return false },
		})
		if res.Status != "absent" || res.OwnTakeover != "absent" {
			t.Fatalf("got %+v, want absent with own_takeover=absent on missing IPv6 table 236 route", res)
		}
	})

	t.Run("parseTProxyTable236LocalRoute accepts iproute2 default, 0.0.0.0/0, and ::/0 formats", func(t *testing.T) {
		if !parseTProxyTable236LocalRoute("local default dev lo scope host src 127.0.0.1 \n") {
			t.Fatal("expected Android iproute2 'local default' format to match")
		}
		if !parseTProxyTable236LocalRoute("local 0.0.0.0/0 dev lo src 127.0.0.1\n") {
			t.Fatal("expected 'local 0.0.0.0/0' format to match")
		}
		if !parseTProxyTable236LocalRoute("local ::/0 dev lo proto kernel metric 1024\n") {
			t.Fatal("expected IPv6 'local ::/0' format to match")
		}
		if parseTProxyTable236LocalRoute("") || parseTProxyTable236LocalRoute("unicast default dev rmnet_data0\n") {
			t.Fatal("unexpected match for missing/non-local route")
		}
	})
}

type fakeExecFileInfo struct{ os.FileInfo }

func (fakeExecFileInfo) IsDir() bool      { return false }
func (fakeExecFileInfo) Mode() os.FileMode { return 0o755 }
