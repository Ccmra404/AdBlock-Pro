package main

import (
	"context"
	"errors"
	"strings"
	"testing"
)

func joinPlan(cmds []reconcileCmd) string {
	lines := make([]string, 0, len(cmds))
	for _, c := range cmds {
		lines = append(lines, strings.Join(c.Args, " "))
	}
	return strings.Join(lines, "\n")
}

func TestNetReconcileDoHExemptsResolverAndSkipsPort80And53(t *testing.T) {
	spec, err := parseReconcileArgs([]string{
		"--mode", "doh-on",
		"--adg-user", "root",
		"--adg-group", "net_raw",
		"--exclude-uid", "10123",
		"--ipv6-filter",
		"--target-ipv4", "223.5.5.5",
		"--target-ipv6", "2400:3200::1",
	})
	if err != nil {
		t.Fatalf("parseReconcileArgs: %v", err)
	}
	plan, err := buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("buildReconcilePlan: %v", err)
	}
	all := joinPlan(plan.Apply)
	for _, want := range []string{
		"iptables -w 4 -t filter -N ADGUARD_BLOCK_DOH",
		"iptables -w 4 -t filter -A ADGUARD_BLOCK_DOH -m owner --uid-owner root --gid-owner net_raw -j RETURN",
		"iptables -w 4 -t filter -A ADGUARD_BLOCK_DOH -m owner --uid-owner 10123 -j RETURN",
		"iptables -w 4 -t filter -A ADGUARD_BLOCK_DOH -d 223.5.5.5 -p tcp --dport 443 -j REJECT --reject-with tcp-reset",
		"iptables -w 4 -t filter -A ADGUARD_BLOCK_DOH -d 223.5.5.5 -p udp --dport 443 -j REJECT --reject-with icmp-port-unreachable",
		"ip6tables -w 4 -t filter -A ADGUARD_BLOCK_DOH -d 2400:3200::1 -p udp --dport 443 -j REJECT --reject-with icmp6-port-unreachable",
	} {
		if !strings.Contains(all, want) {
			t.Fatalf("missing %q in doh-on plan:\n%s", want, all)
		}
	}
	if strings.Contains(all, "--dport 80") || strings.Contains(all, "--dport 53") {
		t.Fatalf("doh-on must never touch port 80 or 53:\n%s", all)
	}
	ownerIdx := strings.Index(all, "--uid-owner root --gid-owner net_raw -j RETURN")
	rejectIdx := strings.Index(all, "-j REJECT")
	if ownerIdx < 0 || rejectIdx < 0 || ownerIdx > rejectIdx {
		t.Fatalf("resolver owner RETURN must precede REJECT rules:\n%s", all)
	}

	// Simulate an IPv6 rule failure and confirm both IPv6 and IPv4 chains roll back.
	var calls []string
	err = applyReconcilePlan(context.Background(), plan, func(_ context.Context, args []string) error {
		line := strings.Join(args, " ")
		calls = append(calls, line)
		if strings.HasPrefix(line, "ip6tables ") && strings.Contains(line, "-I OUTPUT") {
			return errors.New("ip6tables failed")
		}
		return nil
	})
	if err == nil || !strings.Contains(err.Error(), "rolled back") {
		t.Fatalf("expected rollback error, got %v", err)
	}
	log := strings.Join(calls, "\n")
	if !strings.Contains(log, "ip6tables -w 4 -t filter -X ADGUARD_BLOCK_DOH") ||
		!strings.Contains(log, "iptables -w 4 -t filter -X ADGUARD_BLOCK_DOH") {
		t.Fatalf("rollback must remove both ip6tables and iptables chains:\n%s", log)
	}
}

func TestNetReconcileHTTPDNSAndDoTAndIPv6Modes(t *testing.T) {
	// HTTPDNS blocks TCP 80, TCP 443, UDP 443.
	spec, err := parseReconcileArgs([]string{"--mode", "httpdns-on", "--target-ipv4", "119.29.29.29"})
	if err != nil {
		t.Fatalf("httpdns-on parse: %v", err)
	}
	plan, err := buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("httpdns-on plan: %v", err)
	}
	all := joinPlan(plan.Apply)
	for _, want := range []string{
		"-d 119.29.29.29 -p tcp --dport 80 -j REJECT --reject-with tcp-reset",
		"-d 119.29.29.29 -p tcp --dport 443 -j REJECT --reject-with tcp-reset",
		"-d 119.29.29.29 -p udp --dport 443 -j REJECT --reject-with icmp-port-unreachable",
	} {
		if !strings.Contains(all, want) {
			t.Fatalf("missing %q in httpdns-on:\n%s", want, all)
		}
	}
	if strings.Contains(all, "ip6tables") {
		t.Fatalf("httpdns-on without --ipv6-filter must not invoke ip6tables:\n%s", all)
	}

	// DoT blocks port 853 TCP/UDP and exempts resolver and excluded app UIDs.
	spec, err = parseReconcileArgs([]string{"--mode", "dot-on", "--exclude-uid", "10123", "--ipv6-filter"})
	if err != nil {
		t.Fatalf("dot-on parse: %v", err)
	}
	plan, err = buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("dot-on plan: %v", err)
	}
	all = joinPlan(plan.Apply)
	for _, want := range []string{
		"iptables -w 4 -t filter -A ADGUARD_BLOCK_DOT -m owner --uid-owner 10123 -j RETURN",
		"iptables -w 4 -t filter -A ADGUARD_BLOCK_DOT -p tcp --dport 853 -j REJECT --reject-with tcp-reset",
		"ip6tables -w 4 -t filter -A ADGUARD_BLOCK_DOT -m owner --uid-owner 10123 -j RETURN",
		"ip6tables -w 4 -t filter -A ADGUARD_BLOCK_DOT -p udp --dport 853 -j REJECT --reject-with icmp6-port-unreachable",
	} {
		if !strings.Contains(all, want) {
			t.Fatalf("missing %q in dot-on plan:\n%s", want, all)
		}
	}
	if strings.Index(all, "iptables -w 4 -t filter -A ADGUARD_BLOCK_DOT -m owner --uid-owner 10123 -j RETURN") >
		strings.Index(all, "iptables -w 4 -t filter -A ADGUARD_BLOCK_DOT -p tcp --dport 853 -j REJECT") {
		t.Fatalf("excluded UID RETURN must precede DoT REJECT:\n%s", all)
	}

	// IPv6 redirect uses DNAT to [::1]:redirPort (not REDIRECT).
	spec, err = parseReconcileArgs([]string{
		"--mode", "ipv6-redirect",
		"--redir-port", "5591",
		"--exclude-uid", "10200",
		"--ignore-dest", "fe80::/10",
	})
	if err != nil {
		t.Fatalf("ipv6-redirect parse: %v", err)
	}
	plan, err = buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("ipv6-redirect plan: %v", err)
	}
	all = joinPlan(plan.Apply)
	for _, want := range []string{
		"ip6tables -w 4 -t nat -N ADGUARD_REDIRECT_DNS6",
		"-m owner --uid-owner 10200 -j RETURN",
		"-d fe80::/10 -j RETURN",
		"-p udp --dport 53 -j DNAT --to-destination [::1]:5591",
		"-p tcp --dport 53 -j DNAT --to-destination [::1]:5591",
	} {
		if !strings.Contains(all, want) {
			t.Fatalf("missing %q in ipv6-redirect:\n%s", want, all)
		}
	}

	// IPv6 block rejects UDP/TCP 53 on filter table.
	spec, err = parseReconcileArgs([]string{"--mode", "ipv6-block", "--exclude-uid", "10200"})
	if err != nil {
		t.Fatalf("ipv6-block parse: %v", err)
	}
	plan, err = buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("ipv6-block plan: %v", err)
	}
	all = joinPlan(plan.Apply)
	if !strings.Contains(all, "ip6tables -w 4 -t filter -A ADGUARD_BLOCK_DNS -p udp --dport 53 -j REJECT --reject-with icmp6-port-unreachable") ||
		!strings.Contains(all, "ip6tables -w 4 -t filter -A ADGUARD_BLOCK_DNS -p tcp --dport 53 -j REJECT --reject-with tcp-reset") {
		t.Fatalf("unexpected ipv6-block plan:\n%s", all)
	}
}

func TestNetReconcileOuterValidatesIPFamilies(t *testing.T) {
	if _, err := parseReconcileArgs([]string{"--mode", "doh-on", "--target-ipv4", "2400:3200::1"}); err == nil {
		t.Fatalf("expected error for IPv6 passed to --target-ipv4")
	}
	if _, err := parseReconcileArgs([]string{"--mode", "doh-on", "--target-ipv6", "223.5.5.5"}); err == nil {
		t.Fatalf("expected error for IPv4 passed to --target-ipv6")
	}
	if _, err := parseReconcileArgs([]string{"--mode", "ipv6-redirect", "--ignore-dest", "10.0.0.0/8"}); err == nil {
		t.Fatalf("expected error for IPv4 passed to ipv6-redirect --ignore-dest")
	}
}
