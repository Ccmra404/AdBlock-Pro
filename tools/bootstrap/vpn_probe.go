package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

const (
	defaultSysClassNet = "/sys/class/net"
	defaultNetProxyCtl = "/data/adb/modules/netproxy/netproxyctl"
)

var errVPNProbeUsage = errors.New("usage: adblock-bootstrap vpn-probe [--sys-class-net DIR] [--netproxy-ctl PATH] [--report-takeover] [--json]")

type vpnProbeSpec struct {
	SysClassNet    string
	NetProxyCtl    string
	ReportTakeover bool
	JSON           bool
}

type vpnProbeResult struct {
	Status      string `json:"status"` // "active" | "absent" | "unknown"
	Reason      string `json:"reason,omitempty"`
	Tunnel      string `json:"tunnel,omitempty"`
	Conflict    string `json:"conflict,omitempty"`
	NetProxy    string `json:"netproxy,omitempty"`
	OwnTakeover string `json:"own_takeover,omitempty"`
}

type vpnProbeDeps struct {
	readDir         func(string) ([]os.DirEntry, error)
	readFile        func(string) ([]byte, error)
	stat            func(string) (os.FileInfo, error)
	routeShow       func(ctx context.Context, family int, dev string) (string, error)
	tproxyRouteOK   func(ctx context.Context) bool
	tproxyRoute6OK  func(ctx context.Context) bool
	proxyConflict   func() proxyConflictResult
	netproxy        func(controller string) (string, error)
}

func defaultVPNProbeDeps() vpnProbeDeps {
	return vpnProbeDeps{
		readDir:        os.ReadDir,
		readFile:       os.ReadFile,
		stat:           os.Stat,
		routeShow:      runIPRouteShowDev,
		tproxyRouteOK:  checkTProxyTable236LocalRoute,
		tproxyRoute6OK: checkTProxyTable236LocalRoute6,
		proxyConflict:  probeProxyConflict,
		netproxy:       probeNetProxyStatus,
	}
}

func parseVPNProbeArgs(args []string) (vpnProbeSpec, error) {
	spec := vpnProbeSpec{
		SysClassNet: defaultSysClassNet,
		NetProxyCtl: defaultNetProxyCtl,
	}
	for i := 0; i < len(args); i++ {
		arg := args[i]
		needVal := func() (string, error) {
			if i+1 >= len(args) {
				return "", fmt.Errorf("%w: missing value for %s", errVPNProbeUsage, arg)
			}
			i++
			return args[i], nil
		}
		switch arg {
		case "--sys-class-net":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			if v == "" {
				return spec, fmt.Errorf("%w: empty --sys-class-net", errVPNProbeUsage)
			}
			spec.SysClassNet = v
		case "--netproxy-ctl":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			spec.NetProxyCtl = v
		case "--report-takeover":
			spec.ReportTakeover = true
		case "--json":
			spec.JSON = true
		default:
			return spec, fmt.Errorf("%w: unexpected arg %q", errVPNProbeUsage, arg)
		}
	}
	return spec, nil
}

func runVPNProbe(args []string, out io.Writer) error {
	spec, err := parseVPNProbeArgs(args)
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	res := probeVPN(ctx, spec, defaultVPNProbeDeps())
	if spec.JSON {
		enc, err := json.Marshal(res)
		if err != nil {
			return err
		}
		_, err = fmt.Fprintln(out, string(enc))
		return err
	}
	_, err = fmt.Fprintln(out, formatVPNProbeLineWithSpec(res, spec))
	return err
}

func formatVPNProbeLineWithSpec(res vpnProbeResult, spec vpnProbeSpec) string {
	line := formatVPNProbeLine(res)
	if spec.ReportTakeover && line == "absent" && res.OwnTakeover == "absent" {
		return "absent|takeover_absent"
	}
	return line
}

func formatVPNProbeLine(res vpnProbeResult) string {
	switch res.Status {
	case "active":
		if res.Tunnel != "" {
			return "active|" + res.Reason + "|" + res.Tunnel
		}
		return "active|" + res.Reason
	case "unknown":
		return "unknown"
	default:
		return "absent"
	}
}

func probeVPN(ctx context.Context, spec vpnProbeSpec, deps vpnProbeDeps) vpnProbeResult {
	tunnelStatus, tunnelName := detectTunnelSysfs(ctx, spec.SysClassNet, deps)
	if tunnelStatus == "active" {
		return vpnProbeResult{
			Status: "active",
			Reason: "vpn",
			Tunnel: tunnelName,
		}
	}

	var conflictKind string
	var ownTakeover string
	if deps.proxyConflict != nil {
		conflict := deps.proxyConflict()
		conflictKind = conflict.Kind
		ownTakeover = conflict.OwnTakeover
		if conflict.Kind == conflictTProxy || conflict.Kind == conflictNatDNS {
			return vpnProbeResult{
				Status:   "active",
				Reason:   "vpn",
				Conflict: conflict.Kind,
			}
		}
		if ownTakeover == "present" && ((conflict.V4TProxyPresent && deps.tproxyRouteOK != nil && !deps.tproxyRouteOK(ctx)) ||
			(conflict.V6TProxyPresent && deps.tproxyRoute6OK != nil && !deps.tproxyRoute6OK(ctx))) {
			ownTakeover = "absent"
		}
	}

	npStatus := "not_installed"
	if spec.NetProxyCtl != "" && deps.stat != nil && deps.netproxy != nil {
		if fi, err := deps.stat(spec.NetProxyCtl); err == nil && !fi.IsDir() && fi.Mode()&0111 != 0 {
			st, err := deps.netproxy(spec.NetProxyCtl)
			if err != nil {
				npStatus = "unknown"
			} else {
				switch st {
				case "tun", "ebpf", "ebpf_direct", "stopped":
					npStatus = st
				default:
					npStatus = "unknown"
				}
			}
		}
	}

	switch npStatus {
	case "tun", "ebpf":
		return vpnProbeResult{
			Status:   "active",
			Reason:   "netproxy_" + npStatus,
			Conflict: conflictKind,
			NetProxy: npStatus,
		}
	case "unknown":
		return vpnProbeResult{
			Status:   "unknown",
			Conflict: conflictKind,
			NetProxy: npStatus,
		}
	default:
		return vpnProbeResult{
			Status:      tunnelStatus,
			Conflict:    conflictKind,
			NetProxy:    npStatus,
			OwnTakeover: ownTakeover,
		}
	}
}

func isIgnoredNetDev(name string) bool {
	if name == "lo" {
		return true
	}
	for _, prefix := range []string{"dummy", "tunl", "sit", "ip6tnl", "gre", "v4-", "clat"} {
		if strings.HasPrefix(name, prefix) {
			return true
		}
	}
	return false
}

func isStandardTunnelName(name string) bool {
	for _, prefix := range []string{"tun", "utun", "wg", "tailscale"} {
		if strings.HasPrefix(name, prefix) {
			return true
		}
	}
	return false
}

func parseSysfsHexUint(raw []byte) (uint64, bool) {
	s := strings.TrimSpace(string(raw))
	if len(s) < 3 || (s[0] != '0' || (s[1] != 'x' && s[1] != 'X')) {
		return 0, false
	}
	v, err := strconv.ParseUint(s[2:], 16, 64)
	if err != nil {
		return 0, false
	}
	return v, true
}

// detectTunnelSysfs mirrors scripts/vpn-compat.sh's detect_tunnel() directly
// over /sys/class/net without shell forks. Returns ("active", name), ("absent", ""),
// or ("unknown", "").
func detectTunnelSysfs(ctx context.Context, sysClassNet string, deps vpnProbeDeps) (string, string) {
	if deps.readDir == nil || deps.readFile == nil {
		return "unknown", ""
	}
	entries, err := deps.readDir(sysClassNet)
	if err != nil {
		return "unknown", ""
	}
	unknown := false
	for _, entry := range entries {
		name := entry.Name()
		if isIgnoredNetDev(name) {
			continue
		}
		standardName := isStandardTunnelName(name)
		isTunnel := false

		tunFlagsPath := filepath.Join(sysClassNet, name, "tun_flags")
		tunFlagsRaw, err := deps.readFile(tunFlagsPath)
		if err == nil {
			tf, ok := parseSysfsHexUint(tunFlagsRaw)
			if !ok {
				unknown = true
				continue
			}
			// IFF_TUN (0x0001) marks L3 TUN; IFF_TAP (0x0002) marks L2 TAP.
			if (tf&1) != 0 && (tf&2) == 0 {
				isTunnel = true
			}
		} else if errors.Is(err, os.ErrNotExist) {
			if standardName {
				isTunnel = true
			}
		} else {
			unknown = true
			continue
		}

		if !isTunnel {
			continue
		}

		flagsRaw, err := deps.readFile(filepath.Join(sysClassNet, name, "flags"))
		if err != nil {
			unknown = true
			continue
		}
		flags, ok := parseSysfsHexUint(flagsRaw)
		if !ok {
			unknown = true
			continue
		}
		// IFF_UP (0x0001)
		if (flags & 1) == 0 {
			continue
		}

		if !standardName {
			routeState := tunnelRouteActive(ctx, name, deps.routeShow)
			if routeState == 1 {
				continue
			}
		}
		return "active", name
	}
	if unknown {
		return "unknown", ""
	}
	return "absent", ""
}

// tunnelRouteActive returns 0 if the device carries a default or half-space
// route, 1 if routes were readable with no default/half-space route, or 2 if
// neither IPv4 nor IPv6 routes could be read.
func tunnelRouteActive(ctx context.Context, dev string, routeShow func(context.Context, int, string) (string, error)) int {
	if routeShow == nil {
		return 2
	}
	readable := false
	for _, family := range []int{4, 6} {
		out, err := routeShow(ctx, family, dev)
		if err != nil {
			continue
		}
		readable = true
		if hasDefaultOrHalfSpaceRoute(out) {
			return 0
		}
	}
	if readable {
		return 1
	}
	return 2
}

func hasDefaultOrHalfSpaceRoute(output string) bool {
	for _, line := range strings.Split(output, "\n") {
		fields := strings.Fields(line)
		if len(fields) == 0 {
			continue
		}
		first := fields[0]
		switch first {
		case "unreachable", "prohibit", "blackhole", "throw":
			continue
		}
		dst := first
		if first == "unicast" {
			if len(fields) < 2 {
				continue
			}
			dst = fields[1]
		}
		switch dst {
		case "default", "0.0.0.0/0", "0.0.0.0/1", "128.0.0.0/1", "::/0", "::/1", "8000::/1":
			return true
		}
	}
	return false
}

func runIPRouteShowDev(ctx context.Context, family int, dev string) (string, error) {
	ipPath, err := exec.LookPath("ip")
	if err != nil || ipPath == "" {
		return "", errors.New("ip binary not found")
	}
	cmdCtx, cancel := context.WithTimeout(ctx, 1*time.Second)
	defer cancel()
	var args []string
	if family == 6 {
		args = []string{"-6", "route", "show", "table", "all", "dev", dev}
	} else {
		args = []string{"route", "show", "table", "all", "dev", dev}
	}
	cmd := exec.CommandContext(cmdCtx, ipPath, args...)
	cmd.WaitDelay = 200 * time.Millisecond
	out, err := cmd.Output()
	if err != nil {
		return "", err
	}
	return string(out), nil
}

func checkTProxyTable236LocalRoute(ctx context.Context) bool {
	return checkTProxyTable236LocalRouteFamily(ctx, false)
}

func checkTProxyTable236LocalRoute6(ctx context.Context) bool {
	return checkTProxyTable236LocalRouteFamily(ctx, true)
}

// checkTProxyTable236LocalRouteFamily returns false only when `ip -4|-6 route show
// table 236` runs cleanly without the local loopback route; errors fail open
// as true so a missing/timed-out ip call never triggers spurious healing.
func checkTProxyTable236LocalRouteFamily(ctx context.Context, v6 bool) bool {
	ipPath, err := exec.LookPath("ip")
	if err != nil || ipPath == "" {
		return true
	}
	familyFlag := "-4"
	if v6 {
		familyFlag = "-6"
	}
	cmdCtx, cancel := context.WithTimeout(ctx, 1*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cmdCtx, ipPath, familyFlag, "route", "show", "table", reconcileTProxyTable)
	cmd.WaitDelay = 200 * time.Millisecond
	out, err := cmd.Output()
	if err != nil {
		return true
	}
	return parseTProxyTable236LocalRoute(string(out))
}

func parseTProxyTable236LocalRoute(out string) bool {
	for _, line := range strings.Split(out, "\n") {
		fields := strings.Fields(line)
		if len(fields) >= 2 && fields[0] == "local" && (fields[1] == "0.0.0.0/0" || fields[1] == "::/0" || fields[1] == "default") {
			return true
		}
	}
	return false
}
