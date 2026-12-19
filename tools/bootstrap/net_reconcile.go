package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os/exec"
	"strconv"
	"strings"
	"time"
)

const (
	reconcileRedirectChain = "ADGUARD_REDIRECT_DNS"
	reconcileTProxyChain   = "ADGUARD_TPROXY_DNS"
	reconcileTProxyTable   = "236"
	// High bit outside Android netd's low 20 fwmark bits (0x000FFFFF, where
	// 0x20000 is protectedFromVpn) and distinct from abp-dns DefaultBypassMark (0x20000000).
	reconcileTProxyMark = "0x10000000/0x10000000"
	reconcileCmdTimeout = 4 * time.Second
	reconcileTotalLimit = 20 * time.Second
)

type reconcileSpec struct {
	Mode        string
	RedirPort   int
	TProxyPort  int
	AdgUser     string
	AdgGroup    string
	ExcludeUIDs []string
	IgnoreDest  []string
	IgnoreSrc   []string
	PlanOnly    bool
	JSON        bool
}

type reconcileCmd struct {
	Args        []string `json:"args"`
	IgnoreError bool     `json:"ignore_error,omitempty"`
}

type reconcilePlan struct {
	Mode     string         `json:"mode"`
	Apply    []reconcileCmd `json:"apply"`
	Rollback []reconcileCmd `json:"rollback"`
}

type reconcileRunner func(ctx context.Context, args []string) error

var errReconcileUsage = errors.New("usage: adblock-bootstrap net-reconcile --mode off|redirect|tproxy [--redir-port P] [--tproxy-port P] [--adg-user U] [--adg-group G] [--exclude-uid UID]... [--ignore-dest CIDR]... [--ignore-src CIDR]... [--plan] [--json]")

func defaultReconcileSpec() reconcileSpec {
	return reconcileSpec{
		RedirPort:  5591,
		TProxyPort: 5592,
		AdgUser:    "root",
		AdgGroup:   "net_raw",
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
			if !validCIDROrIP(v) {
				return spec, fmt.Errorf("invalid --ignore-dest %q", v)
			}
			spec.IgnoreDest = append(spec.IgnoreDest, v)
		case "--ignore-src":
			v, err := needVal()
			if err != nil {
				return spec, err
			}
			if !validCIDROrIP(v) {
				return spec, fmt.Errorf("invalid --ignore-src %q", v)
			}
			spec.IgnoreSrc = append(spec.IgnoreSrc, v)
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
	case "off", "redirect", "tproxy":
	default:
		return fmt.Errorf("%w: mode must be off, redirect, or tproxy", errReconcileUsage)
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
	for _, uid := range spec.ExcludeUIDs {
		if !validUID(uid) {
			return fmt.Errorf("invalid exclude uid %q", uid)
		}
	}
	for _, cidr := range spec.IgnoreDest {
		if !validCIDROrIP(cidr) {
			return fmt.Errorf("invalid ignore-dest %q", cidr)
		}
	}
	for _, cidr := range spec.IgnoreSrc {
		if !validCIDROrIP(cidr) {
			return fmt.Errorf("invalid ignore-src %q", cidr)
		}
	}
	return nil
}

func validOwnerToken(s string) bool {
	if s == "" || len(s) > 64 {
		return false
	}
	for i := 0; i < len(s); i++ {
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
	return err == nil && strconv.FormatUint(n, 10) == s
}

func validCIDROrIP(s string) bool {
	if strings.Contains(s, "/") {
		ip, _, err := net.ParseCIDR(s)
		return err == nil && ip.To4() != nil
	}
	ip := net.ParseIP(s)
	return ip != nil && ip.To4() != nil
}

func redirectCleanupCmds() []reconcileCmd {
	return []reconcileCmd{
		{Args: []string{"iptables", "-w", "64", "-t", "nat", "-D", "OUTPUT", "-j", reconcileRedirectChain}, IgnoreError: true},
		{Args: []string{"iptables", "-w", "64", "-t", "nat", "-F", reconcileRedirectChain}, IgnoreError: true},
		{Args: []string{"iptables", "-w", "64", "-t", "nat", "-X", reconcileRedirectChain}, IgnoreError: true},
	}
}

func tproxyCleanupCmds() []reconcileCmd {
	return []reconcileCmd{
		{Args: []string{"ip", "route", "del", "local", "0.0.0.0/0", "dev", "lo", "src", "127.0.0.1", "table", reconcileTProxyTable}, IgnoreError: true},
		{Args: []string{"iptables", "-w", "64", "-t", "mangle", "-D", "PREROUTING", "-j", reconcileTProxyChain}, IgnoreError: true},
		{Args: []string{"iptables", "-w", "64", "-t", "mangle", "-F", reconcileTProxyChain}, IgnoreError: true},
		{Args: []string{"iptables", "-w", "64", "-t", "mangle", "-X", reconcileTProxyChain}, IgnoreError: true},
	}
}

// buildReconcilePlan builds the deterministic IPv4-only command plan for the
// first-stage Go network reconciler. Optional chains (DoT, HTTPDNS, IPv6)
// remain owned by scripts/iptables.sh until ROM compatibility is verified.
func buildReconcilePlan(spec reconcileSpec) (reconcilePlan, error) {
	if err := validateReconcileSpec(spec); err != nil {
		return reconcilePlan{}, err
	}
	plan := reconcilePlan{Mode: spec.Mode}
	switch spec.Mode {
	case "off":
		plan.Apply = append(plan.Apply, tproxyCleanupCmds()...)
		plan.Apply = append(plan.Apply, redirectCleanupCmds()...)
	case "redirect":
		plan.Apply = append(plan.Apply, tproxyCleanupCmds()...)
		plan.Apply = append(plan.Apply, redirectCleanupCmds()...)
		plan.Apply = append(plan.Apply,
			reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "nat", "-N", reconcileRedirectChain}},
			reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "nat", "-A", reconcileRedirectChain, "-m", "owner", "--uid-owner", spec.AdgUser, "--gid-owner", spec.AdgGroup, "-j", "RETURN"}},
		)
		for _, uid := range spec.ExcludeUIDs {
			plan.Apply = append(plan.Apply, reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "nat", "-A", reconcileRedirectChain, "-m", "owner", "--uid-owner", uid, "-j", "RETURN"}})
		}
		for _, dst := range spec.IgnoreDest {
			plan.Apply = append(plan.Apply, reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "nat", "-A", reconcileRedirectChain, "-d", dst, "-j", "RETURN"}})
		}
		for _, src := range spec.IgnoreSrc {
			plan.Apply = append(plan.Apply, reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "nat", "-A", reconcileRedirectChain, "-s", src, "-j", "RETURN"}})
		}
		port := strconv.Itoa(spec.RedirPort)
		plan.Apply = append(plan.Apply,
			reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "nat", "-A", reconcileRedirectChain, "-p", "udp", "--dport", "53", "-j", "REDIRECT", "--to-ports", port}},
			reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "nat", "-A", reconcileRedirectChain, "-p", "tcp", "--dport", "53", "-j", "REDIRECT", "--to-ports", port}},
			reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "nat", "-I", "OUTPUT", "-j", reconcileRedirectChain}},
		)
		plan.Rollback = redirectCleanupCmds()
	case "tproxy":
		plan.Apply = append(plan.Apply, tproxyCleanupCmds()...)
		plan.Apply = append(plan.Apply, redirectCleanupCmds()...)
		port := strconv.Itoa(spec.TProxyPort)
		plan.Apply = append(plan.Apply,
			reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "mangle", "-N", reconcileTProxyChain}},
			reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "mangle", "-A", reconcileTProxyChain, "-i", "lo", "-p", "udp", "--dport", "53", "-j", "TPROXY", "--on-ip", "127.0.0.1", "--on-port", port, "--tproxy-mark", reconcileTProxyMark}},
			reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "mangle", "-A", reconcileTProxyChain, "-i", "lo", "-p", "tcp", "--dport", "53", "-j", "TPROXY", "--on-ip", "127.0.0.1", "--on-port", port, "--tproxy-mark", reconcileTProxyMark}},
			reconcileCmd{Args: []string{"iptables", "-w", "64", "-t", "mangle", "-I", "PREROUTING", "-j", reconcileTProxyChain}},
			reconcileCmd{Args: []string{"ip", "route", "replace", "local", "0.0.0.0/0", "dev", "lo", "src", "127.0.0.1", "table", reconcileTProxyTable}},
		)
		plan.Rollback = tproxyCleanupCmds()
	}
	return plan, nil
}

func applyReconcilePlan(ctx context.Context, plan reconcilePlan, run reconcileRunner) error {
	for _, cmd := range plan.Apply {
		err := run(ctx, cmd.Args)
		if err == nil || cmd.IgnoreError {
			continue
		}
		// Never leave half-applied firewall/routing rules behind.
		rbCtx, cancel := context.WithTimeout(context.Background(), reconcileTotalLimit)
		for _, rb := range plan.Rollback {
			_ = run(rbCtx, rb.Args)
		}
		cancel()
		return fmt.Errorf("net-reconcile %s failed at %q (rolled back): %w", plan.Mode, strings.Join(cmd.Args, " "), err)
	}
	return nil
}

func execReconcileCmd(ctx context.Context, args []string) error {
	if len(args) == 0 {
		return errors.New("empty command")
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
		msg := strings.TrimSpace(string(out))
		if len(msg) > 200 {
			msg = msg[:200]
		}
		if msg != "" {
			return fmt.Errorf("%w: %s", err, msg)
		}
		return err
	}
	return nil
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
	if err := applyReconcilePlan(ctx, plan, execReconcileCmd); err != nil {
		return err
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
