package main

import (
	"context"
	"errors"
	"strings"
	"sync"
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

func TestOuterSyncBatchesAllThreeChainsPerFamilyInSingleRestore(t *testing.T) {
	spec, err := parseReconcileArgs([]string{
		"--mode", "outer-sync",
		"--dot", "on",
		"--httpdns", "on",
		"--doh", "on",
		"--exclude-uid", "10201",
		"--ipv6-filter",
	})
	if err != nil {
		t.Fatalf("parseReconcileArgs: %v", err)
	}
	plan, err := buildReconcilePlan(spec)
	if err != nil {
		t.Fatalf("buildReconcilePlan: %v", err)
	}

	type batchCall struct {
		bin    string
		script string
	}
	var batches []batchCall
	var seqCalls [][]string
	runSeq := func(_ context.Context, args []string) error {
		seqCalls = append(seqCalls, append([]string(nil), args...))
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
	// All 3 IPv4 chains fuse into 1 iptables-restore, and all 3 IPv6 chains fuse into 1 ip6tables-restore.
	if len(batches) != 2 {
		t.Fatalf("got %d restore batches, want 2 (1 IPv4 + 1 IPv6)", len(batches))
	}
	if batches[0].bin != "iptables-restore" || batches[1].bin != "ip6tables-restore" {
		t.Fatalf("batch bins = [%s, %s], want [iptables-restore, ip6tables-restore]", batches[0].bin, batches[1].bin)
	}
	for _, wantChain := range []string{":ADGUARD_BLOCK_DOT - [0:0]", ":ADGUARD_BLOCK_HTTPDNS - [0:0]", ":ADGUARD_BLOCK_DOH - [0:0]"} {
		if !strings.Contains(batches[0].script, wantChain) {
			t.Errorf("IPv4 batch missing %s", wantChain)
		}
		if !strings.Contains(batches[1].script, wantChain) {
			t.Errorf("IPv6 batch missing %s", wantChain)
		}
	}
	// Cleanup commands: 3 chains * 2 families * 3 commands (-D/-F/-X) = 18 sequential calls.
	if len(seqCalls) != 18 {
		t.Fatalf("got %d sequential cleanup calls, want 18", len(seqCalls))
	}
}

func TestTryAtomicOuterSyncUsesSingleSaveAndRestoreAndSkipsCleanNoop(t *testing.T) {
	spec, err := parseReconcileArgs([]string{
		"--mode", "outer-sync",
		"--dot", "on",
		"--httpdns", "on",
		"--doh", "off",
		"--ipv6-filter",
	})
	if err != nil {
		t.Fatal(err)
	}

	fakeSave := func(_ context.Context, saveBin, table string) (string, error) {
		if table != "filter" {
			t.Fatalf("unexpected table %q", table)
		}
		return "*filter\n:ADGUARD_BLOCK_DOT - [0:0]\n:ADGUARD_BLOCK_DOH - [0:0]\n-A OUTPUT -j ADGUARD_BLOCK_DOT\n-A OUTPUT -j ADGUARD_BLOCK_DOH\nCOMMIT\n", nil
	}
	var mu sync.Mutex
	batches := map[string]string{}
	fakeRestore := func(_ context.Context, restoreBin, script string) error {
		mu.Lock()
		batches[restoreBin] = script
		mu.Unlock()
		return nil
	}

	if ok := tryAtomicOuterSync(context.Background(), spec, fakeSave, fakeRestore); !ok {
		t.Fatal("tryAtomicOuterSync returned false, want true")
	}
	if len(batches) != 2 {
		t.Fatalf("got %d restore batches, want 2", len(batches))
	}
	for _, bin := range []string{"iptables-restore", "ip6tables-restore"} {
		script := batches[bin]
		for _, want := range []string{
			"-D OUTPUT -j ADGUARD_BLOCK_DOT\n-F ADGUARD_BLOCK_DOT\n-X ADGUARD_BLOCK_DOT",
			"-D OUTPUT -j ADGUARD_BLOCK_DOH\n-F ADGUARD_BLOCK_DOH\n-X ADGUARD_BLOCK_DOH",
			":ADGUARD_BLOCK_DOT - [0:0]",
			":ADGUARD_BLOCK_HTTPDNS - [0:0]",
		} {
			if !strings.Contains(script, want) {
				t.Errorf("%s missing %q:\n%s", bin, want, script)
			}
		}
		if strings.Contains(script, ":ADGUARD_BLOCK_DOH - [0:0]") {
			t.Errorf("%s should not recreate disabled ADGUARD_BLOCK_DOH:\n%s", bin, script)
		}
	}

	// All-off when no chains exist skips iptables-restore completely (0 calls).
	specOff, err := parseReconcileArgs([]string{"--mode", "outer-sync", "--dot", "off", "--httpdns", "off", "--doh", "off", "--ipv6-filter"})
	if err != nil {
		t.Fatal(err)
	}
	restoreCalls := 0
	ok := tryAtomicOuterSync(
		context.Background(),
		specOff,
		func(_ context.Context, _, _ string) (string, error) { return "*filter\nCOMMIT\n", nil },
		func(_ context.Context, _, _ string) error { restoreCalls++; return nil },
	)
	if !ok || restoreCalls != 0 {
		t.Fatalf("clean all-off got ok=%v restoreCalls=%d, want ok=true restoreCalls=0", ok, restoreCalls)
	}
}

func TestTryAtomicReconcileRedirectOffAndIPv6(t *testing.T) {
	// 1. redirect replaces existing ADGUARD_REDIRECT_DNS atomically in 1 nat restore and skips clean mangle.
	spec, err := parseReconcileArgs([]string{"--mode", "redirect", "--redir-port", "5591", "--exclude-uid", "10201"})
	if err != nil {
		t.Fatal(err)
	}
	var mu sync.Mutex
	restores := map[string]string{}
	fakeSave := func(_ context.Context, saveBin, table string) (string, error) {
		if saveBin == "iptables-save" && table == "nat" {
			return "*nat\n:ADGUARD_REDIRECT_DNS - [0:0]\n-A OUTPUT -j ADGUARD_REDIRECT_DNS\nCOMMIT\n", nil
		}
		return "*" + table + "\nCOMMIT\n", nil
	}
	fakeRestore := func(_ context.Context, restoreBin, script string) error {
		mu.Lock()
		restores[restoreBin+":"+strings.SplitN(script, "\n", 2)[0]] = script
		mu.Unlock()
		return nil
	}
	fakeRun := func(_ context.Context, _ []string) error { return nil }

	if ok := tryAtomicReconcile(context.Background(), spec, fakeSave, fakeRestore, fakeRun); !ok {
		t.Fatal("tryAtomicReconcile redirect returned false")
	}
	if len(restores) != 1 {
		t.Fatalf("expected exactly 1 restore (nat only, clean mangle skipped), got %d: %+v", len(restores), restores)
	}
	natScript := restores["iptables-restore:*nat"]
	for _, want := range []string{
		"-D OUTPUT -j ADGUARD_REDIRECT_DNS\n-F ADGUARD_REDIRECT_DNS\n-X ADGUARD_REDIRECT_DNS",
		":ADGUARD_REDIRECT_DNS - [0:0]",
		"-A ADGUARD_REDIRECT_DNS -m owner --uid-owner 10201 -j RETURN",
		"-I OUTPUT -j ADGUARD_REDIRECT_DNS",
	} {
		if !strings.Contains(natScript, want) {
			t.Errorf("nat script missing %q:\n%s", want, natScript)
		}
	}

	// 2. ipv6-block replaces ADGUARD_BLOCK_DNS atomically in 1 ip6tables-restore.
	specV6, err := parseReconcileArgs([]string{"--mode", "ipv6-block"})
	if err != nil {
		t.Fatal(err)
	}
	v6Restores := 0
	if ok := tryAtomicReconcile(
		context.Background(),
		specV6,
		func(_ context.Context, _, _ string) (string, error) {
			return "*filter\n:ADGUARD_BLOCK_DNS - [0:0]\n-A OUTPUT -j ADGUARD_BLOCK_DNS\nCOMMIT\n", nil
		},
		func(_ context.Context, bin, script string) error {
			v6Restores++
			if bin != "ip6tables-restore" || !strings.Contains(script, "-X ADGUARD_BLOCK_DNS\n:ADGUARD_BLOCK_DNS - [0:0]") {
				t.Errorf("unexpected v6 restore (%s):\n%s", bin, script)
			}
			return nil
		},
		fakeRun,
	); !ok || v6Restores != 1 {
		t.Fatalf("ipv6-block ok=%v restores=%d", ok, v6Restores)
	}

	// 3. off on clean device skips both nat and mangle restores (0 calls).
	specOff, _ := parseReconcileArgs([]string{"--mode", "off"})
	offRestores := 0
	if ok := tryAtomicReconcile(
		context.Background(),
		specOff,
		func(_ context.Context, _, table string) (string, error) { return "*" + table + "\nCOMMIT\n", nil },
		func(_ context.Context, _, _ string) error { offRestores++; return nil },
		fakeRun,
	); !ok || offRestores != 0 {
		t.Fatalf("clean off ok=%v restores=%d, want true/0", ok, offRestores)
	}
}

func TestTryAtomicReconcileTProxy(t *testing.T) {
	spec := reconcileSpec{
		Mode:       "tproxy",
		TProxyPort: 5592,
		AdgUser:    "root",
		AdgGroup:   "net_raw",
	}

	var restoreBins []string
	var restoreScripts []string
	var routeCmds [][]string
	ok := tryAtomicReconcile(
		context.Background(),
		spec,
		func(_ context.Context, _ string, table string) (string, error) {
			if table == "mangle" {
				return "*mangle\n:PREROUTING ACCEPT [0:0]\n:ADGUARD_TPROXY_DNS - [0:0]\n-A PREROUTING -j ADGUARD_TPROXY_DNS\nCOMMIT\n", nil
			}
			return "*nat\n:OUTPUT ACCEPT [0:0]\nCOMMIT\n", nil
		},
		func(_ context.Context, bin string, script string) error {
			restoreBins = append(restoreBins, bin)
			restoreScripts = append(restoreScripts, script)
			return nil
		},
		func(_ context.Context, args []string) error {
			routeCmds = append(routeCmds, append([]string(nil), args...))
			return nil
		},
	)
	if !ok {
		t.Fatal("tryAtomicReconcile(tproxy) returned false, want true")
	}
	if len(restoreBins) != 1 || restoreBins[0] != "iptables-restore" {
		t.Fatalf("restoreBins = %v, want single iptables-restore for mangle (clean nat skipped)", restoreBins)
	}
	sc := restoreScripts[0]
	for _, want := range []string{
		"*mangle\n",
		"-D PREROUTING -j ADGUARD_TPROXY_DNS\n",
		":ADGUARD_TPROXY_DNS - [0:0]\n",
		"--on-port 5592 --tproxy-mark 0x10000000/0x10000000",
		"-I PREROUTING -j ADGUARD_TPROXY_DNS\n",
		"COMMIT\n",
	} {
		if !strings.Contains(sc, want) {
			t.Fatalf("mangle restore script missing %q:\n%s", want, sc)
		}
	}
	if len(routeCmds) != 1 || strings.Join(routeCmds[0], " ") != "ip route replace local 0.0.0.0/0 dev lo src 127.0.0.1 table 236" {
		t.Fatalf("routeCmds = %v, want single atomic ip route replace", routeCmds)
	}

	// Route replace error must trigger fallback to plan + rollback.
	if ok := tryAtomicReconcile(
		context.Background(),
		spec,
		func(_ context.Context, _ string, table string) (string, error) {
			return "*" + table + "\nCOMMIT\n", nil
		},
		func(_ context.Context, _ string, _ string) error { return nil },
		func(_ context.Context, _ []string) error { return errors.New("rtnetlink error") },
	); ok {
		t.Fatal("expected false when ip route replace fails")
	}
}
