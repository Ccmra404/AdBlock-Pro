package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"os/exec"
	"strings"
	"testing"
)

func TestNetReconcileRedirectPlanAndApply(t *testing.T) {
	spec, err := parseReconcileArgs([]string{
		"--mode", "redirect",
		"--redir-port", "5591",
		"--adg-user", "root",
		"--adg-group", "net_raw",
		"--exclude-uid", "10123",
		"--ignore-dest", "10.0.0.0/8",
		"--ignore-src", "192.168.1.2",
	})
	if err != nil {
		t.Fatalf("parseReconcileArgs: %v", err)
	}
	plan, err := buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("buildReconcilePlan: %v", err)
	}
	if plan.Mode != "redirect" || len(plan.Rollback) == 0 {
		t.Fatalf("unexpected plan: %+v", plan)
	}
	var joined []string
	for _, c := range plan.Apply {
		joined = append(joined, strings.Join(c.Args, " "))
	}
	all := strings.Join(joined, "\n")
	for _, want := range []string{
		"iptables -w 4 -t nat -N ADGUARD_REDIRECT_DNS",
		"-m owner --uid-owner root --gid-owner net_raw -j RETURN",
		"-m owner --uid-owner 10123 -j RETURN",
		"-d 10.0.0.0/8 -j RETURN",
		"-s 192.168.1.2 -j RETURN",
		"-p udp --dport 53 -j REDIRECT --to-ports 5591",
		"-p tcp --dport 53 -j REDIRECT --to-ports 5591",
		"-I OUTPUT -j ADGUARD_REDIRECT_DNS",
	} {
		if !strings.Contains(all, want) {
			t.Fatalf("missing %q in plan:\n%s", want, all)
		}
	}
}

func TestNetReconcileTProxyUsesHighBitMarkAndRollsBackOnFailure(t *testing.T) {
	spec, err := parseReconcileArgs([]string{"tproxy", "--tproxy-port", "5592"})
	if err != nil {
		t.Fatalf("parseReconcileArgs: %v", err)
	}
	plan, err := buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("buildReconcilePlan: %v", err)
	}
	var calls []string
	var sawHighMark bool
	err = applyReconcilePlan(context.Background(), plan, func(_ context.Context, args []string) error {
		line := strings.Join(args, " ")
		calls = append(calls, line)
		if strings.Contains(line, "--tproxy-mark 0x10000000/0x10000000") {
			sawHighMark = true
		}
		if strings.HasPrefix(line, "ip route replace ") {
			return errors.New("route failed")
		}
		return nil
	})
	if err == nil || !strings.Contains(err.Error(), "rolled back") {
		t.Fatalf("expected rollback error, got %v", err)
	}
	if !sawHighMark {
		t.Fatalf("expected high-bit tproxy mark in commands: %v", calls)
	}
	if !strings.Contains(strings.Join(calls, "\n"), "ip route del local 0.0.0.0/0 dev lo src 127.0.0.1 table 236") {
		t.Fatalf("expected tproxy route rollback in calls: %v", calls)
	}
}

func TestNetReconcileRemovesDuplicateJumpsAndFailsOnMissingBinary(t *testing.T) {
	spec, err := parseReconcileArgs([]string{"off"})
	if err != nil {
		t.Fatalf("parseReconcileArgs: %v", err)
	}
	plan, err := buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("buildReconcilePlan: %v", err)
	}
	jumps := 3
	err = applyReconcilePlan(context.Background(), plan, func(_ context.Context, args []string) error {
		line := strings.Join(args, " ")
		if strings.Contains(line, "-t nat -D OUTPUT -j ADGUARD_REDIRECT_DNS") {
			if jumps > 0 {
				jumps--
				return nil
			}
			return errors.New("not found")
		}
		return nil
	})
	if err != nil || jumps != 0 {
		t.Fatalf("expected all duplicate jumps removed, err=%v remaining=%d", err, jumps)
	}

	err = applyReconcilePlan(context.Background(), plan, func(_ context.Context, _ []string) error {
		return exec.ErrNotFound
	})
	if err == nil {
		t.Fatal("expected error when binary is missing in off mode")
	}
}

func TestNetReconcileRejectsBadArgsAndSupportsPlanJSON(t *testing.T) {
	for _, bad := range [][]string{
		{},
		{"--mode", "magic"},
		{"redirect", "--redir-port", "70000"},
		{"redirect", "--exclude-uid", "abc"},
		{"redirect", "--exclude-uid", "4294967295"},
		{"redirect", "--ignore-dest", "2001:db8::/32"},
		{"redirect", "--ignore-dest", "::ffff:192.0.2.1"},
		{"redirect", "--adg-user", "root;id"},
		{"redirect", "--adg-user", "-j"},
		{"tproxy", "--exclude-uid", "10123"},
		{"redirect", "--unknown"},
	} {
		if _, err := parseReconcileArgs(bad); err == nil {
			t.Errorf("expected error for args %v", bad)
		}
	}
	var buf bytes.Buffer
	if err := runNetReconcile([]string{"off", "--plan"}, &buf); err != nil {
		t.Fatalf("runNetReconcile --plan: %v", err)
	}
	var decoded reconcilePlan
	if err := json.Unmarshal(buf.Bytes(), &decoded); err != nil {
		t.Fatalf("invalid plan JSON %q: %v", buf.String(), err)
	}
	if decoded.Mode != "off" || len(decoded.Apply) == 0 {
		t.Fatalf("unexpected off plan: %+v", decoded)
	}
}
