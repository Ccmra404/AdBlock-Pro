package main

import (
	"fmt"
	"net/netip"
	"strconv"
	"strings"
)

const (
	reconcileBlockDoTChain     = "ADGUARD_BLOCK_DOT"
	reconcileBlockHTTPDNSChain = "ADGUARD_BLOCK_HTTPDNS"
	reconcileBlockDoHChain     = "ADGUARD_BLOCK_DOH"
	reconcileBlockIPv6DNSChain = "ADGUARD_BLOCK_DNS"
	reconcileRedirIPv6DNSChain = "ADGUARD_REDIRECT_DNS6"
)

var (
	defaultHTTPDNSIPv4 = []string{
		"203.107.1.1", "203.107.1.33", "203.107.1.34", "203.107.1.97",
		"119.29.29.29", "119.29.29.98", "119.29.29.99",
		"43.132.43.43", "43.132.55.55",
		"180.76.76.200", "180.184.1.1", "180.184.2.2",
	}
	defaultHTTPDNSIPv6 = []string{
		"2400:3200::1", "2400:3200:baba::1", "2402:4e00::", "2402:4e00:1::", "2400:da00::6666",
	}
	defaultDoHIPv4 = []string{
		"223.5.5.5", "223.6.6.6", "1.12.12.12", "120.53.53.53",
		"1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9", "149.112.112.112",
	}
	defaultDoHIPv6 = []string{
		"2400:3200::1", "2400:3200:baba::1",
		"2402:4e00::", "2402:4e00:1::",
		"2606:4700:4700::1111", "2606:4700:4700::1001",
		"2001:4860:4860::8888", "2001:4860:4860::8844",
		"2620:fe::fe", "2620:fe::9",
	}
)

func validIPv6CIDROrAddr(s string) bool {
	if strings.Contains(s, "/") {
		p, err := netip.ParsePrefix(s)
		return err == nil && p.Addr().Is6() && !p.Addr().Is4In6()
	}
	a, err := netip.ParseAddr(s)
	return err == nil && a.Is6() && !a.Is4In6()
}

func chainCleanupCmds(bin, table, chain string) []reconcileCmd {
	return []reconcileCmd{
		{Args: []string{bin, "-w", reconcileWaitSec, "-t", table, "-D", "OUTPUT", "-j", chain}, IgnoreError: true, RepeatWhileOK: true},
		{Args: []string{bin, "-w", reconcileWaitSec, "-t", table, "-F", chain}, IgnoreError: true},
		{Args: []string{bin, "-w", reconcileWaitSec, "-t", table, "-X", chain}, IgnoreError: true},
	}
}

func dotRulesOnlyCmds(bin, udpReject string, spec reconcileSpec) []reconcileCmd {
	cmds := []reconcileCmd{
		{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-N", reconcileBlockDoTChain}},
		{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-A", reconcileBlockDoTChain, "-m", "owner", "--uid-owner", spec.AdgUser, "--gid-owner", spec.AdgGroup, "-j", "RETURN"}},
	}
	for _, uid := range spec.ExcludeUIDs {
		cmds = append(cmds, reconcileCmd{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-A", reconcileBlockDoTChain, "-m", "owner", "--uid-owner", uid, "-j", "RETURN"}})
	}
	cmds = append(cmds,
		reconcileCmd{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-A", reconcileBlockDoTChain, "-p", "tcp", "--dport", "853", "-j", "REJECT", "--reject-with", "tcp-reset"}},
		reconcileCmd{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-A", reconcileBlockDoTChain, "-p", "udp", "--dport", "853", "-j", "REJECT", "--reject-with", udpReject}},
		reconcileCmd{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-I", "OUTPUT", "-j", reconcileBlockDoTChain}},
	)
	return cmds
}

func dotEnableCmds(bin, udpReject string, spec reconcileSpec) []reconcileCmd {
	cmds := append([]reconcileCmd{}, chainCleanupCmds(bin, "filter", reconcileBlockDoTChain)...)
	return append(cmds, dotRulesOnlyCmds(bin, udpReject, spec)...)
}

func ipBlockRulesOnlyCmds(bin, chain, udpReject string, ips []string, blockTCP80 bool, spec reconcileSpec) []reconcileCmd {
	cmds := []reconcileCmd{
		{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-N", chain}},
		{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-A", chain, "-m", "owner", "--uid-owner", spec.AdgUser, "--gid-owner", spec.AdgGroup, "-j", "RETURN"}},
	}
	for _, uid := range spec.ExcludeUIDs {
		cmds = append(cmds, reconcileCmd{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-A", chain, "-m", "owner", "--uid-owner", uid, "-j", "RETURN"}})
	}
	for _, ip := range ips {
		if blockTCP80 {
			cmds = append(cmds, reconcileCmd{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-A", chain, "-d", ip, "-p", "tcp", "--dport", "80", "-j", "REJECT", "--reject-with", "tcp-reset"}})
		}
		cmds = append(cmds,
			reconcileCmd{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-A", chain, "-d", ip, "-p", "tcp", "--dport", "443", "-j", "REJECT", "--reject-with", "tcp-reset"}},
			reconcileCmd{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-A", chain, "-d", ip, "-p", "udp", "--dport", "443", "-j", "REJECT", "--reject-with", udpReject}},
		)
	}
	cmds = append(cmds, reconcileCmd{Args: []string{bin, "-w", reconcileWaitSec, "-t", "filter", "-I", "OUTPUT", "-j", chain}})
	return cmds
}

func ipBlockEnableCmds(bin, chain, udpReject string, ips []string, blockTCP80 bool, spec reconcileSpec) []reconcileCmd {
	cmds := append([]reconcileCmd{}, chainCleanupCmds(bin, "filter", chain)...)
	return append(cmds, ipBlockRulesOnlyCmds(bin, chain, udpReject, ips, blockTCP80, spec)...)
}

// buildOuterSyncPlan reconciles any combination of DoT/HTTPDNS/DoH chains in
// one invocation. All cleanups are emitted first, followed by contiguous IPv4
// filter rules and contiguous IPv6 filter rules so runReconcileBatch commits
// each IP family in a single *-restore --noflush transaction.
func buildOuterSyncPlan(ipt, ip6t string, spec reconcileSpec) reconcilePlan {
	plan := reconcilePlan{Mode: spec.Mode}
	type item struct {
		state string
		chain string
	}
	items := []item{
		{state: spec.OuterDoT, chain: reconcileBlockDoTChain},
		{state: spec.OuterHTTPDNS, chain: reconcileBlockHTTPDNSChain},
		{state: spec.OuterDoH, chain: reconcileBlockDoHChain},
	}

	// Phase 1: clean up every managed chain (both on and off) before rebuilding.
	for _, it := range items {
		if it.state == "" {
			continue
		}
		plan.Apply = append(plan.Apply, chainCleanupCmds(ipt, "filter", it.chain)...)
		if spec.IPv6Filter {
			plan.Apply = append(plan.Apply, chainCleanupCmds(ip6t, "filter", it.chain)...)
		}
	}

	// Phase 2: contiguous IPv4 filter enable rules -> single iptables-restore batch.
	if spec.OuterDoT == "on" {
		plan.Apply = append(plan.Apply, dotRulesOnlyCmds(ipt, "icmp-port-unreachable", spec)...)
	}
	if spec.OuterHTTPDNS == "on" {
		plan.Apply = append(plan.Apply, ipBlockRulesOnlyCmds(ipt, reconcileBlockHTTPDNSChain, "icmp-port-unreachable", defaultHTTPDNSIPv4, true, spec)...)
	}
	if spec.OuterDoH == "on" {
		plan.Apply = append(plan.Apply, ipBlockRulesOnlyCmds(ipt, reconcileBlockDoHChain, "icmp-port-unreachable", defaultDoHIPv4, false, spec)...)
	}

	// Phase 3: contiguous IPv6 filter enable rules -> single ip6tables-restore batch.
	if spec.IPv6Filter {
		if spec.OuterDoT == "on" {
			plan.Apply = append(plan.Apply, dotRulesOnlyCmds(ip6t, "icmp6-port-unreachable", spec)...)
		}
		if spec.OuterHTTPDNS == "on" {
			plan.Apply = append(plan.Apply, ipBlockRulesOnlyCmds(ip6t, reconcileBlockHTTPDNSChain, "icmp6-port-unreachable", defaultHTTPDNSIPv6, true, spec)...)
		}
		if spec.OuterDoH == "on" {
			plan.Apply = append(plan.Apply, ipBlockRulesOnlyCmds(ip6t, reconcileBlockDoHChain, "icmp6-port-unreachable", defaultDoHIPv6, false, spec)...)
		}
	}

	// Rollback cleans every enabled chain cleanly.
	for _, it := range items {
		if it.state != "on" {
			continue
		}
		if spec.IPv6Filter {
			plan.Rollback = append(plan.Rollback, chainCleanupCmds(ip6t, "filter", it.chain)...)
		}
		plan.Rollback = append(plan.Rollback, chainCleanupCmds(ipt, "filter", it.chain)...)
	}
	return plan
}

func ipv6BlockRulesOnlyCmds(ip6t string, spec reconcileSpec) []reconcileCmd {
	cmds := []reconcileCmd{
		{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "filter", "-N", reconcileBlockIPv6DNSChain}},
		{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "filter", "-A", reconcileBlockIPv6DNSChain, "-m", "owner", "--uid-owner", spec.AdgUser, "--gid-owner", spec.AdgGroup, "-j", "RETURN"}},
	}
	for _, uid := range spec.ExcludeUIDs {
		cmds = append(cmds, reconcileCmd{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "filter", "-A", reconcileBlockIPv6DNSChain, "-m", "owner", "--uid-owner", uid, "-j", "RETURN"}})
	}
	cmds = append(cmds,
		reconcileCmd{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "filter", "-A", reconcileBlockIPv6DNSChain, "-p", "udp", "--dport", "53", "-j", "REJECT", "--reject-with", "icmp6-port-unreachable"}},
		reconcileCmd{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "filter", "-A", reconcileBlockIPv6DNSChain, "-p", "tcp", "--dport", "53", "-j", "REJECT", "--reject-with", "tcp-reset"}},
		reconcileCmd{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "filter", "-I", "OUTPUT", "-j", reconcileBlockIPv6DNSChain}},
	)
	return cmds
}

func ipv6RedirectRulesOnlyCmds(ip6t string, spec reconcileSpec) []reconcileCmd {
	cmds := []reconcileCmd{
		{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "nat", "-N", reconcileRedirIPv6DNSChain}},
		{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirIPv6DNSChain, "-m", "owner", "--uid-owner", spec.AdgUser, "--gid-owner", spec.AdgGroup, "-j", "RETURN"}},
	}
	for _, uid := range spec.ExcludeUIDs {
		cmds = append(cmds, reconcileCmd{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirIPv6DNSChain, "-m", "owner", "--uid-owner", uid, "-j", "RETURN"}})
	}
	for _, dst := range spec.IgnoreDest {
		cmds = append(cmds, reconcileCmd{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirIPv6DNSChain, "-d", dst, "-j", "RETURN"}})
	}
	for _, src := range spec.IgnoreSrc {
		cmds = append(cmds, reconcileCmd{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirIPv6DNSChain, "-s", src, "-j", "RETURN"}})
	}
	dest := "[::1]:" + strconv.Itoa(spec.RedirPort)
	cmds = append(cmds,
		reconcileCmd{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirIPv6DNSChain, "-p", "udp", "--dport", "53", "-j", "DNAT", "--to-destination", dest}},
		reconcileCmd{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "nat", "-A", reconcileRedirIPv6DNSChain, "-p", "tcp", "--dport", "53", "-j", "DNAT", "--to-destination", dest}},
		reconcileCmd{Args: []string{ip6t, "-w", reconcileWaitSec, "-t", "nat", "-I", "OUTPUT", "-j", reconcileRedirIPv6DNSChain}},
	)
	return cmds
}

func buildOuterReconcilePlan(spec reconcileSpec) (reconcilePlan, error) {
	ipt := spec.IptablesBin
	if ipt == "" {
		ipt = "iptables"
	}
	ip6t := spec.IP6tablesBin
	if ip6t == "" {
		ip6t = "ip6tables"
	}
	plan := reconcilePlan{Mode: spec.Mode}

	switch spec.Mode {
	case "outer-sync":
		return buildOuterSyncPlan(ipt, ip6t, spec), nil
	case "dot-off":
		plan.Apply = append(plan.Apply, chainCleanupCmds(ipt, "filter", reconcileBlockDoTChain)...)
		if spec.IPv6Filter {
			plan.Apply = append(plan.Apply, chainCleanupCmds(ip6t, "filter", reconcileBlockDoTChain)...)
		}
	case "dot-on":
		plan.Apply = append(plan.Apply, dotEnableCmds(ipt, "icmp-port-unreachable", spec)...)
		if spec.IPv6Filter {
			plan.Apply = append(plan.Apply, dotEnableCmds(ip6t, "icmp6-port-unreachable", spec)...)
			plan.Rollback = append(plan.Rollback, chainCleanupCmds(ip6t, "filter", reconcileBlockDoTChain)...)
		}
		plan.Rollback = append(plan.Rollback, chainCleanupCmds(ipt, "filter", reconcileBlockDoTChain)...)

	case "httpdns-off":
		plan.Apply = append(plan.Apply, chainCleanupCmds(ipt, "filter", reconcileBlockHTTPDNSChain)...)
		if spec.IPv6Filter {
			plan.Apply = append(plan.Apply, chainCleanupCmds(ip6t, "filter", reconcileBlockHTTPDNSChain)...)
		}
	case "httpdns-on":
		v4 := spec.TargetIPv4
		if len(v4) == 0 {
			v4 = defaultHTTPDNSIPv4
		}
		v6 := spec.TargetIPv6
		if len(v6) == 0 {
			v6 = defaultHTTPDNSIPv6
		}
		plan.Apply = append(plan.Apply, ipBlockEnableCmds(ipt, reconcileBlockHTTPDNSChain, "icmp-port-unreachable", v4, true, spec)...)
		if spec.IPv6Filter {
			plan.Apply = append(plan.Apply, ipBlockEnableCmds(ip6t, reconcileBlockHTTPDNSChain, "icmp6-port-unreachable", v6, true, spec)...)
			plan.Rollback = append(plan.Rollback, chainCleanupCmds(ip6t, "filter", reconcileBlockHTTPDNSChain)...)
		}
		plan.Rollback = append(plan.Rollback, chainCleanupCmds(ipt, "filter", reconcileBlockHTTPDNSChain)...)

	case "doh-off":
		plan.Apply = append(plan.Apply, chainCleanupCmds(ipt, "filter", reconcileBlockDoHChain)...)
		if spec.IPv6Filter {
			plan.Apply = append(plan.Apply, chainCleanupCmds(ip6t, "filter", reconcileBlockDoHChain)...)
		}
	case "doh-on":
		v4 := spec.TargetIPv4
		if len(v4) == 0 {
			v4 = defaultDoHIPv4
		}
		v6 := spec.TargetIPv6
		if len(v6) == 0 {
			v6 = defaultDoHIPv6
		}
		plan.Apply = append(plan.Apply, ipBlockEnableCmds(ipt, reconcileBlockDoHChain, "icmp-port-unreachable", v4, false, spec)...)
		if spec.IPv6Filter {
			plan.Apply = append(plan.Apply, ipBlockEnableCmds(ip6t, reconcileBlockDoHChain, "icmp6-port-unreachable", v6, false, spec)...)
			plan.Rollback = append(plan.Rollback, chainCleanupCmds(ip6t, "filter", reconcileBlockDoHChain)...)
		}
		plan.Rollback = append(plan.Rollback, chainCleanupCmds(ipt, "filter", reconcileBlockDoHChain)...)

	case "ipv6-block-off":
		plan.Apply = append(plan.Apply, chainCleanupCmds(ip6t, "filter", reconcileBlockIPv6DNSChain)...)
	case "ipv6-block":
		plan.Apply = append(plan.Apply, chainCleanupCmds(ip6t, "filter", reconcileBlockIPv6DNSChain)...)
		plan.Apply = append(plan.Apply, ipv6BlockRulesOnlyCmds(ip6t, spec)...)
		plan.Rollback = chainCleanupCmds(ip6t, "filter", reconcileBlockIPv6DNSChain)

	case "ipv6-redirect-off":
		plan.Apply = append(plan.Apply, chainCleanupCmds(ip6t, "nat", reconcileRedirIPv6DNSChain)...)
	case "ipv6-redirect":
		plan.Apply = append(plan.Apply, chainCleanupCmds(ip6t, "nat", reconcileRedirIPv6DNSChain)...)
		plan.Apply = append(plan.Apply, ipv6RedirectRulesOnlyCmds(ip6t, spec)...)
		plan.Rollback = chainCleanupCmds(ip6t, "nat", reconcileRedirIPv6DNSChain)

	default:
		return reconcilePlan{}, fmt.Errorf("%w: unsupported mode %q", errReconcileUsage, spec.Mode)
	}
	return plan, nil
}
