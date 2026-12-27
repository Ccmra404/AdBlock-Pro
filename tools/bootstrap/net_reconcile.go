package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/netip"
	"os/exec"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

const (
	reconcileRedirectChain = "ADGUARD_REDIRECT_DNS"
	reconcileTProxyChain   = "ADGUARD_TPROXY_DNS"
	reconcileTProxyTable   = "236"
	// High bit outside Android netd's low 20 fwmark bits (0x000FFFFF, where
	// 0x20000 is protectedFromVpn) and distinct from abp-dns DefaultBypassMark (0x20000000).
	reconcileTProxyMark   = "0x10000000/0x10000000"
	reconcileWaitSec      = "4"
	reconcileCmdTimeout   = 6 * time.Second
	reconcileTotalLimit   = 30 * time.Second
	reconcileMaxJumpDrops = 16
	reconcileMaxUID       = 4294967294
)

type reconcileSpec struct {
	Mode         string
	RedirPort    int
	TProxyPort   int
	AdgUser      string
	AdgGroup     string
	ExcludeUIDs  []string
	IgnoreDest   []string
	IgnoreSrc    []string
	TargetIPv4   []string
	TargetIPv6   []string
	IPv6Filter   bool
	OuterDoT     string
	OuterHTTPDNS string
	OuterDoH     string
	IptablesBin  string
	IP6tablesBin string
	IPBin        string
	PlanOnly     bool
	JSON         bool
}

type reconcileCmd struct {
	Args        []string `json:"args"`
	IgnoreError bool     `json:"ignore_error,omitempty"`
	// RepeatWhileOK deletes duplicate unconditional jumps until the command fails.
	RepeatWhileOK bool `json:"repeat_while_ok,omitempty"`
}

type reconcilePlan struct {
	Mode     string         `json:"mode"`
	Apply    []reconcileCmd `json:"apply"`
	Rollback []reconcileCmd `json:"rollback"`
}

type reconcileRunner func(ctx context.Context, args []string) error

var errReconcileUsage = errors.New("usage: adblock-bootstrap net-reconcile --mode off|redirect|tproxy|outer-sync|dot-on|dot-off|httpdns-on|httpdns-off|doh-on|doh-off|ipv6-block|ipv6-block-off|ipv6-redirect|ipv6-redirect-off [--dot on|off] [--httpdns on|off] [--doh on|off] [--redir-port P] [--tproxy-port P] [--adg-user U] [--adg-group G] [--exclude-uid UID]... [--ignore-dest CIDR]... [--ignore-src CIDR]... [--target-ipv4 IP]... [--target-ipv6 IP]... [--ipv6-filter] [--iptables-bin PATH] [--ip6tables-bin PATH] [--ip-bin PATH] [--plan] [--json]")

func defaultReconcileSpec() reconcileSpec {
	return reconcileSpec{
		RedirPort:    5591,
		TProxyPort:   5592,
		AdgUser:      "root",
		AdgGroup:     "net_raw",
		IptablesBin:  "iptables",
		IP6tablesBin: "ip6tables",
		IPBin:        "ip",
	}
}

func parseReconcileArgs(args []string) (reconcileSpec, error) {
	spec := defaultReconcileSpec()
	for i := 0; i < len(args); i++ {
		arg := args[i]
		needVal := func() (string, error) {
			if i+1 >= len(args) {
				return "", fmt.Errorf("%w: missing value for %s", errReconcileUsage, arg)
			}
			i++
			return args[i], nil
		}
		switch arg {
		case "--mode":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			spec.Mode = v
		case "--redir-port":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			p, err := strconv.Atoi(v)
			if err != nil || p < 1 || p > 65535 {
				return spec, fmt.Errorf("invalid --redir-port %q", v)
			}
			spec.RedirPort = p
		case "--tproxy-port":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			p, err := strconv.Atoi(v)
			if err != nil || p < 1 || p > 65535 {
				return spec, fmt.Errorf("invalid --tproxy-port %q", v)
			}
			spec.TProxyPort = p
		case "--adg-user":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			if !validOwnerToken(v) {
				return spec, fmt.Errorf("invalid --adg-user %q", v)
			}
			spec.AdgUser = v
		case "--adg-group":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			if !validOwnerToken(v) {
				return spec, fmt.Errorf("invalid --adg-group %q", v)
			}
			spec.AdgGroup = v
		case "--exclude-uid":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			if !validUID(v) {
				return spec, fmt.Errorf("invalid --exclude-uid %q", v)
			}
			spec.ExcludeUIDs = append(spec.ExcludeUIDs, v)
		case "--ignore-dest":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			spec.IgnoreDest = append(spec.IgnoreDest, v)
		case "--ignore-src":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			spec.IgnoreSrc = append(spec.IgnoreSrc, v)
		case "--target-ipv4":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			if !validIPv4CIDROrAddr(v) {
				return spec, fmt.Errorf("invalid --target-ipv4 %q", v)
			}
			spec.TargetIPv4 = append(spec.TargetIPv4, v)
		case "--target-ipv6":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			if !validIPv6CIDROrAddr(v) {
				return spec, fmt.Errorf("invalid --target-ipv6 %q", v)
			}
			spec.TargetIPv6 = append(spec.TargetIPv6, v)
		case "--ipv6-filter":
			spec.IPv6Filter = true
		case "--dot":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			spec.OuterDoT = v
		case "--httpdns":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			spec.OuterHTTPDNS = v
		case "--doh":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			spec.OuterDoH = v
		case "--iptables-bin":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			if v == "" || strings.HasPrefix(v, "-") {
				return spec, fmt.Errorf("invalid --iptables-bin %q", v)
			}
			spec.IptablesBin = v
		case "--ip6tables-bin":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			if v == "" || strings.HasPrefix(v, "-") {
				return spec, fmt.Errorf("invalid --ip6tables-bin %q", v)
			}
			spec.IP6tablesBin = v
		case "--ip-bin":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			if v == "" || strings.HasPrefix(v, "-") {
				return spec, fmt.Errorf("invalid --ip-bin %q", v)
			}
			spec.IPBin = v
		case "--plan":
			spec.PlanOnly = true
		case "--json":
			spec.JSON = true
		default:
			if !strings.HasPrefix(arg, "-") && spec.Mode == "" {
				spec.Mode = arg
				continue
			}
			return spec, fmt.Errorf("%w: unexpected arg %q", errReconcileUsage, arg)
		}
	}
	if err := validateReconcileSpec(spec); err != nil {
		return spec, err
	}
	return spec, nil
}

func validateReconcileSpec(spec reconcileSpec) error {
	switch spec.Mode {
	case "off", "redirect", "tproxy",
		"outer-sync",
		"dot-on", "dot-off",
		"httpdns-on", "httpdns-off",
		"doh-on", "doh-off",
		"ipv6-block", "ipv6-block-off",
		"ipv6-redirect", "ipv6-redirect-off":
	default:
		return fmt.Errorf("%w: unsupported mode %q", errReconcileUsage, spec.Mode)
	}
	if spec.Mode == "outer-sync" {
		hasAny := false
		for name, val := range map[string]string{
			"--dot":     spec.OuterDoT,
			"--httpdns": spec.OuterHTTPDNS,
			"--doh":     spec.OuterDoH,
		} {
			switch val {
			case "":
			case "on", "off":
				hasAny = true
			default:
				return fmt.Errorf("%w: invalid %s value %q", errReconcileUsage, name, val)
			}
		}
		if !hasAny {
			return fmt.Errorf("%w: outer-sync requires at least one of --dot, --httpdns, or --doh", errReconcileUsage)
		}
	}
	if spec.RedirPort < 1 || spec.RedirPort > 65535 {
		return fmt.Errorf("invalid redir port %d", spec.RedirPort)
	}
	if spec.TProxyPort < 1 || spec.TProxyPort > 65535 {
		return fmt.Errorf("invalid tproxy port %d", spec.TProxyPort)
	}
	if !validOwnerToken(spec.AdgUser) || !validOwnerToken(spec.AdgGroup) {
		return errors.New("invalid owner user or group")
	}
	if spec.Mode == "tproxy" && (len(spec.ExcludeUIDs) > 0 || len(spec.IgnoreDest) > 0 || len(spec.IgnoreSrc) > 0) {
		return errors.New("tproxy mode enforces exclusions via abp-dns netlink rules, not --exclude-uid/--ignore-* flags")
	}
	for _, uid := range spec.ExcludeUIDs {
		if !validUID(uid) {
			return fmt.Errorf("invalid exclude uid %q", uid)
		}
	}
	cidrCheck := validIPv4CIDROrAddr
	if spec.Mode == "ipv6-redirect" {
		cidrCheck = validIPv6CIDROrAddr
	}
	for _, cidr := range spec.IgnoreDest {
		if !cidrCheck(cidr) {
			return fmt.Errorf("invalid ignore-dest %q", cidr)
		}
	}
	for _, cidr := range spec.IgnoreSrc {
		if !cidrCheck(cidr) {
			return fmt.Errorf("invalid ignore-src %q", cidr)
		}
	}
	for _, ip := range spec.TargetIPv4 {
		if !validIPv4CIDROrAddr(ip) {
			return fmt.Errorf("invalid target-ipv4 %q", ip)
		}
	}
	for _, ip := range spec.TargetIPv6 {
		if !validIPv6CIDROrAddr(ip) {
			return fmt.Errorf("invalid target-ipv6 %q", ip)
		}
	}
	return nil
}

func validOwnerToken(s string) bool {
	if s == "" || len(s) > 64 {
		return false
	}
	// Reject leading '-' or '.' so tokens cannot be parsed as flags.
	c0 := s[0]
	if !((c0 >= 'a' && c0 <= 'z') || (c0 >= 'A' && c0 <= 'Z') || (c0 >= '0' && c0 <= '9') || c0 == '_') {
		return false
	}
	for i := 1; i < len(s); i++ {
		c := s[i]
		if !((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.') {
			return false
		}
	}
	return true
}

func validUID(s string) bool {
	if s == "" || len(s) > 10 {
		return false
	}
	n, err := strconv.ParseUint(s, 10, 32)
	return err == nil && n <= reconcileMaxUID && strconv.FormatUint(n, 10) == s
}

// validIPv4CIDROrAddr rejects IPv4-mapped IPv6 addresses (e.g. ::ffff:192.0.2.1).
func validIPv4CIDROrAddr(s string) bool {
	if strings.Contains(s, "/") {
		p, err := netip.ParsePrefix(s)
		return err == nil && p.Addr().Is4()
	}
	a, err := netip.ParseAddr(s)
	return err == nil && a.Is4()
}

func redirectCleanupCmds(ipt string) []reconcileCmd {
	return []reconcileCmd{
		{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-D", "OUTPUT", "-j", reconcileRedirectChain}, IgnoreError: true, RepeatWhileOK: true},
		{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-F", reconcileRedirectChain}, IgnoreError: true},
		{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-X", reconcileRedirectChain}, IgnoreError: true},
	}
}

func redirectRulesOnlyCmds(ipt string, spec reconcileSpec) []reconcileCmd {
	cmds := []reconcileCmd{
		{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-N", reconcileRedirectChain}},
		{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirectChain, "-m", "owner", "--uid-owner", spec.AdgUser, "--gid-owner", spec.AdgGroup, "-j", "RETURN"}},
	}
	for _, uid := range spec.ExcludeUIDs {
		cmds = append(cmds, reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirectChain, "-m", "owner", "--uid-owner", uid, "-j", "RETURN"}})
	}
	for _, dst := range spec.IgnoreDest {
		cmds = append(cmds, reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirectChain, "-d", dst, "-j", "RETURN"}})
	}
	for _, src := range spec.IgnoreSrc {
		cmds = append(cmds, reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirectChain, "-s", src, "-j", "RETURN"}})
	}
	port := strconv.Itoa(spec.RedirPort)
	cmds = append(cmds,
		reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirectChain, "-p", "udp", "--dport", "53", "-j", "REDIRECT", "--to-ports", port}},
		reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirectChain, "-p", "tcp", "--dport", "53", "-j", "REDIRECT", "--to-ports", port}},
		reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "nat", "-I", "OUTPUT", "-j", reconcileRedirectChain}},
	)
	return cmds
}

func tproxyRouteCleanupCmds(ipBin string) []reconcileCmd {
	return []reconcileCmd{
		{Args: []string{ipBin, "route", "del", "local", "0.0.0.0/0", "dev", "lo", "src", "127.0.0.1", "table", reconcileTProxyTable}, IgnoreError: true},
		{Args: []string{ipBin, "route", "del", "local", "0.0.0.0/0", "dev", "lo", "table", reconcileTProxyTable}, IgnoreError: true},
	}
}

func tproxyCleanupCmds(ipt, ipBin string) []reconcileCmd {
	cmds := tproxyRouteCleanupCmds(ipBin)
	cmds = append(cmds,
		reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-D", "PREROUTING", "-j", reconcileTProxyChain}, IgnoreError: true, RepeatWhileOK: true},
		reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-F", reconcileTProxyChain}, IgnoreError: true},
		reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-X", reconcileTProxyChain}, IgnoreError: true},
	)
	return cmds
}

// buildReconcilePlan builds the deterministic IPv4-only command plan for the
// first-stage Go network reconciler. Optional chains (DoT, HTTPDNS, IPv6)
// remain owned by scripts/iptables.sh until ROM compatibility is verified.
func buildReconcilePlan(spec reconcileSpec) (reconcilePlan, error) {
	if err := validateReconcileSpec(spec); err != nil {
		return reconcilePlan{}, err
	}
	ipt := spec.IptablesBin
	if ipt == "" {
		ipt = "iptables"
	}
	ipBin := spec.IPBin
	if ipBin == "" {
		ipBin = "ip"
	}
	plan := reconcilePlan{Mode: spec.Mode}
	switch spec.Mode {
	case "off":
		plan.Apply = append(plan.Apply, tproxyCleanupCmds(ipt, ipBin)...)
		plan.Apply = append(plan.Apply, redirectCleanupCmds(ipt)...)
	case "redirect":
		plan.Apply = append(plan.Apply, tproxyCleanupCmds(ipt, ipBin)...)
		plan.Apply = append(plan.Apply, redirectCleanupCmds(ipt)...)
		plan.Apply = append(plan.Apply, redirectRulesOnlyCmds(ipt, spec)...)
		plan.Rollback = redirectCleanupCmds(ipt)
	case "tproxy":
		plan.Apply = append(plan.Apply, tproxyCleanupCmds(ipt, ipBin)...)
		plan.Apply = append(plan.Apply, redirectCleanupCmds(ipt)...)
		port := strconv.Itoa(spec.TProxyPort)
		plan.Apply = append(plan.Apply,
			reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-N", reconcileTProxyChain}},
			reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-A", reconcileTProxyChain, "-i", "lo", "-p", "udp", "--dport", "53", "-j", "TPROXY", "--on-ip", "127.0.0.1", "--on-port", port, "--tproxy-mark", reconcileTProxyMark}},
			reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-A", reconcileTProxyChain, "-i", "lo", "-p", "tcp", "--dport", "53", "-j", "TPROXY", "--on-ip", "127.0.0.1", "--on-port", port, "--tproxy-mark", reconcileTProxyMark}},
			reconcileCmd{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-I", "PREROUTING", "-j", reconcileTProxyChain}},
			reconcileCmd{Args: []string{ipBin, "route", "replace", "local", "0.0.0.0/0", "dev", "lo", "src", "127.0.0.1", "table", reconcileTProxyTable}},
		)
		plan.Rollback = tproxyCleanupCmds(ipt, ipBin)
	default:
		return buildOuterReconcilePlan(spec)
	}
	return plan, nil
}

func runReconcileCmd(ctx context.Context, cmd reconcileCmd, run reconcileRunner) error {
	if cmd.RepeatWhileOK {
		for i := 0; i < reconcileMaxJumpDrops; i++ {
			if err := run(ctx, cmd.Args); err != nil {
				if errors.Is(err, exec.ErrNotFound) {
					return err
				}
				return nil
			}
		}
		return fmt.Errorf("jump cleanup exceeded %d iterations for %q", reconcileMaxJumpDrops, strings.Join(cmd.Args, " "))
	}
	return run(ctx, cmd.Args)
}

func applyReconcilePlan(ctx context.Context, plan reconcilePlan, run reconcileRunner) error {
	for _, cmd := range plan.Apply {
		err := runReconcileCmd(ctx, cmd, run)
		if err == nil {
			continue
		}
		if cmd.IgnoreError && !errors.Is(err, exec.ErrNotFound) {
			continue
		}
		// Never leave half-applied firewall/routing rules behind.
		rbCtx, cancel := context.WithTimeout(context.Background(), reconcileTotalLimit)
		var rbErrs []string
		for _, rb := range plan.Rollback {
			if rbErr := runReconcileCmd(rbCtx, rb, run); rbErr != nil && !rb.IgnoreError {
				rbErrs = append(rbErrs, rbErr.Error())
			}
		}
		cancel()
		if len(rbErrs) > 0 {
			return fmt.Errorf("net-reconcile %s failed at %q (rollback incomplete: %s): %w", plan.Mode, strings.Join(cmd.Args, " "), strings.Join(rbErrs, "; "), err)
		}
		return fmt.Errorf("net-reconcile %s failed at %q (rolled back): %w", plan.Mode, strings.Join(cmd.Args, " "), err)
	}
	return nil
}

func execReconcileCmd(ctx context.Context, args []string) error {
	if len(args) == 0 {
		return errors.New("empty command")
	}
	if _, err := exec.LookPath(args[0]); err != nil {
		return fmt.Errorf("%w: %s", exec.ErrNotFound, args[0])
	}
	cctx, cancel := context.WithTimeout(ctx, reconcileCmdTimeout)
	defer cancel()
	cmd := exec.CommandContext(cctx, args[0], args[1:]...)
	cmd.WaitDelay = 250 * time.Millisecond
	out, err := cmd.CombinedOutput()
	if err != nil {
		if cctx.Err() != nil {
			return cctx.Err()
		}
		msg := truncateUTF8(strings.TrimSpace(string(out)), 200)
		if msg != "" {
			return fmt.Errorf("%w: %s", err, msg)
		}
		return err
	}
	return nil
}

func truncateUTF8(s string, maxBytes int) string {
	if len(s) <= maxBytes {
		return s
	}
	cut := maxBytes
	for cut > 0 && !utf8.RuneStart(s[cut]) {
		cut--
	}
	return s[:cut]
}

func runNetReconcile(args []string, stdout io.Writer) error {
	spec, err := parseReconcileArgs(args)
	if err != nil {
		return err
	}
	plan, err := buildReconcilePlan(spec)
	if err != nil {
		return err
	}
	if spec.PlanOnly {
		enc, err := json.Marshal(plan)
		if err != nil {
			return err
		}
		_, err = fmt.Fprintln(stdout, string(enc))
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), reconcileTotalLimit)
	defer cancel()
	if !tryAtomicReconcile(ctx, spec, execTableSave, execRestoreBatch, execReconcileCmd) {
		if err := applyReconcilePlanWithBatch(ctx, plan, execReconcileCmd, execRestoreBatch); err != nil {
			return err
		}
	}
	if spec.JSON {
		enc, err := json.Marshal(map[string]any{"ok": true, "mode": spec.Mode})
		if err != nil {
			return err
		}
		_, err = fmt.Fprintln(stdout, string(enc))
		return err
	}
	_, err = fmt.Fprintf(stdout, "net-reconcile: %s applied\n", spec.Mode)
	return err
}
