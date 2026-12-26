package main

import (
	"context"
	"errors"
	"strings"
	"testing"
)

func TestResolveRestoreBin(t *testing.T) {
	cases := map[string]string{
		"iptables":                       "iptables-restore",
		"ip6tables":                      "ip6tables-restore",
		"/system/bin/iptables":           "/system/bin/iptables-restore",
		"/system/bin/ip6tables-nft":      "/system/bin/ip6tables-nft-restore",
		"/system/bin/iptables-legacy":    "/system/bin/iptables-legacy-restore",
		"/system/bin/ip":                 "",
		"custom-wrapper":                 "",
		"":                               "",
	}
	for in, want := range cases {
		if got := resolveRestoreBin(in); got != want {
			t.Errorf("resolveRestoreBin(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestApplyReconcilePlanWithBatchCoalescesOuterChains(t *testing.T) {
	spec := defaultReconcileSpec()
	spec.Mode = "doh-on"
	spec.IPv6Filter = true
	spec.ExcludeUIDs = []string{"10201"}

	plan, err := buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("buildReconcilePlan: %v", err)
	}

	var seqCalls [][]string
	type batchCall struct {
		bin    string
		script string
	}
	var batches []batchCall

	runSeq := func(_ context.Context, args []string) error {
		seqCalls = append(seqCalls, append([]string(nil), args...))
		// Stop RepeatWhileOK (-D OUTPUT) after first probe.
		for _, a := range args {
			if a == "-D" {
				return errors.New("no matching rule")
			}
		}
		return nil
	}
	runBatch := func(_ context.Context, bin, script string) error {
		batches = append(batches, batchCall{bin: bin, script: script})
		return nil
	}

	if err := applyReconcilePlanWithBatch(context.Background(), plan, runSeq, runBatch); err != nil {
		t.Fatalf("applyReconcilePlanWithBatch: %v", err)
	}

	// doh-on with IPv6Filter should coalesce IPv4 filter and IPv6 filter into 2 atomic restore calls!
	if len(batches) != 2 {
		t.Fatalf("got %d batch calls, want 2: %+v", len(batches), batches)
	}
	if batches[0].bin != "iptables-restore" || batches[1].bin != "ip6tables-restore" {
		t.Fatalf("unexpected batch binaries: %q, %q", batches[0].bin, batches[1].bin)
	}
	for idx, b := range batches {
		if !strings.HasPrefix(b.script, "*filter\n:ADGUARD_BLOCK_DOH - [0:0]\n") {
			t.Errorf("batch[%d] unexpected header:\n%s", idx, b.script)
		}
		if !strings.Contains(b.script, "--uid-owner 10201 -j RETURN") {
			t.Errorf("batch[%d] missing excluded uid:\n%s", idx, b.script)
		}
		if !strings.HasSuffix(b.script, "-I OUTPUT -j ADGUARD_BLOCK_DOH\nCOMMIT\n") {
			t.Errorf("batch[%d] unexpected footer:\n%s", idx, b.script)
		}
	}
	// Only the 6 cleanup commands (3 IPv4 + 3 IPv6) should have run sequentially.
	if len(seqCalls) != 6 {
		t.Fatalf("got %d sequential calls, want 6 cleanup calls only", len(seqCalls))
	}
}

func TestApplyReconcilePlanWithBatchFallsBackSequentiallyOnRestoreFailure(t *testing.T) {
	spec := defaultReconcileSpec()
	spec.Mode = "redirect"
	spec.ExcludeUIDs = []string{"10201"}
	plan, err := buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("buildReconcilePlan: %v", err)
	}

	batchAttempts := 0
	seqApply := 0
	runSeq := func(_ context.Context, args []string) error {
		for _, a := range args {
			if a == "-D" {
				return errors.New("no matching rule")
			}
			if a == "-N" || a == "-A" || a == "-I" {
				seqApply++
				break
			}
		}
		return nil
	}
	runBatch := func(_ context.Context, _, _ string) error {
		batchAttempts++
		return errors.New("iptables-restore unsupported")
	}

	if err := applyReconcilePlanWithBatch(context.Background(), plan, runSeq, runBatch); err != nil {
		t.Fatalf("fallback failed: %v", err)
	}
	if batchAttempts != 1 {
		t.Fatalf("batchAttempts = %d, want 1", batchAttempts)
	}
	if seqApply < 5 {
		t.Fatalf("expected sequential fallback to execute all create/append/insert rules, got %d", seqApply)
	}
}
