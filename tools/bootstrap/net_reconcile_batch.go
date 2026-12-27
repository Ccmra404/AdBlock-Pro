package main

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"os/exec"
	"path"
	"strconv"
	"strings"
	"sync"
	"time"
)

const reconcileRestoreMinBatch = 3

type restoreBatchRunner func(ctx context.Context, restoreBin string, script string) error

// resolveRestoreBin maps an iptables/ip6tables executable name or path to its
// companion *-restore binary. Returns "" for unrecognized binaries.
func resolveRestoreBin(iptBin string) string {
	if iptBin == "" {
		return ""
	}
	base := path.Base(iptBin)
	var mapped string
	switch base {
	case "iptables":
		mapped = "iptables-restore"
	case "ip6tables":
		mapped = "ip6tables-restore"
	case "iptables-nft":
		mapped = "iptables-nft-restore"
	case "ip6tables-nft":
		mapped = "ip6tables-nft-restore"
	case "iptables-legacy":
		mapped = "iptables-legacy-restore"
	case "ip6tables-legacy":
		mapped = "ip6tables-legacy-restore"
	default:
		return ""
	}
	dir := path.Dir(iptBin)
	if dir == "." && !strings.ContainsRune(iptBin, '/') {
		return mapped
	}
	return path.Join(dir, mapped)
}

func resolveSaveBin(iptBin string) string {
	if iptBin == "" {
		return ""
	}
	base := path.Base(iptBin)
	var mapped string
	switch base {
	case "iptables":
		mapped = "iptables-save"
	case "ip6tables":
		mapped = "ip6tables-save"
	case "iptables-nft":
		mapped = "iptables-nft-save"
	case "ip6tables-nft":
		mapped = "ip6tables-nft-save"
	case "iptables-legacy":
		mapped = "iptables-legacy-save"
	case "ip6tables-legacy":
		mapped = "ip6tables-legacy-save"
	default:
		return ""
	}
	dir := path.Dir(iptBin)
	if dir == "." && !strings.ContainsRune(iptBin, '/') {
		return mapped
	}
	return path.Join(dir, mapped)
}

type tableSaveRunner func(ctx context.Context, saveBin, table string) (string, error)

func execTableSave(ctx context.Context, saveBin, table string) (string, error) {
	if _, err := exec.LookPath(saveBin); err != nil {
		return "", fmt.Errorf("%w: %s", exec.ErrNotFound, saveBin)
	}
	cctx, cancel := context.WithTimeout(ctx, reconcileCmdTimeout)
	defer cancel()
	cmd := exec.CommandContext(cctx, saveBin, "-t", table)
	cmd.WaitDelay = 250 * time.Millisecond
	out, err := cmd.CombinedOutput()
	if err != nil {
		if cctx.Err() != nil {
			return "", cctx.Err()
		}
		return "", err
	}
	return string(out), nil
}

// inspectTableChains parses `ip*tables-save -t <table>` output to find which
// target chains currently exist and how many unconditional jumps from builtin
// (e.g. OUTPUT or PREROUTING) point to each chain.
func inspectTableChains(saveOutput, builtin string, chains []string) (exists map[string]bool, jumps map[string]int) {
	want := make(map[string]bool, len(chains))
	for _, c := range chains {
		want[c] = true
	}
	exists = make(map[string]bool, len(chains))
	jumps = make(map[string]int, len(chains))
	jumpPrefix := "-A " + builtin + " -j "
	scanner := bufio.NewScanner(strings.NewReader(saveOutput))
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if strings.HasPrefix(line, ":") {
			fields := strings.Fields(line[1:])
			if len(fields) > 0 && want[fields[0]] {
				exists[fields[0]] = true
			}
			continue
		}
		if strings.HasPrefix(line, jumpPrefix) {
			target := strings.TrimSpace(strings.TrimPrefix(line, jumpPrefix))
			if want[target] {
				jumps[target]++
			}
		}
	}
	return exists, jumps
}

// atomicReconcileTable inspects (iptBin, table) via `*-save -t <table>`, emits
// exact -D/-F/-X cleanups only for managedChains that currently exist, appends
// enableCmds, and commits everything in ONE atomic `*-restore --noflush -w 4`
// transaction (or 0 restore calls on a clean no-op).
func atomicReconcileTable(
	ctx context.Context,
	iptBin, table, builtin string,
	managedChains []string,
	enableCmds []reconcileCmd,
	saveTable tableSaveRunner,
	runBatch restoreBatchRunner,
) bool {
	if saveTable == nil || runBatch == nil {
		return false
	}
	saveBin := resolveSaveBin(iptBin)
	restoreBin := resolveRestoreBin(iptBin)
	if saveBin == "" || restoreBin == "" {
		return false
	}
	saved, err := saveTable(ctx, saveBin, table)
	if err != nil {
		return false
	}
	exists, jumps := inspectTableChains(saved, builtin, managedChains)
	var lines []string
	for _, chain := range managedChains {
		for k := 0; k < jumps[chain]; k++ {
			lines = append(lines, "-D "+builtin+" -j "+chain)
		}
		if exists[chain] {
			lines = append(lines, "-F "+chain, "-X "+chain)
		}
	}
	for _, cmd := range enableCmds {
		_, _, ln, ok := parseRestoreLine(cmd)
		if !ok {
			return false
		}
		lines = append(lines, ln)
	}
	if len(lines) == 0 {
		return true
	}
	return runBatch(ctx, restoreBin, buildRestoreScript(table, lines)) == nil
}

// tryAtomicOuterSync executes outer-sync in a single save + atomic restore per
// IP family (running IPv4 and IPv6 in parallel), eliminating 18-24 sequential
// iptables cleanup forks. Returns handled=false on any save/restore error so
// callers transparently fall back to applyReconcilePlanWithBatch.
func tryAtomicOuterSync(
	ctx context.Context,
	spec reconcileSpec,
	saveTable tableSaveRunner,
	runBatch restoreBatchRunner,
) bool {
	if spec.Mode != "outer-sync" || saveTable == nil || runBatch == nil {
		return false
	}
	type familyJob struct {
		bin       string
		udpReject string
		httpIPs   []string
		dohIPs    []string
	}
	ipt := spec.IptablesBin
	if ipt == "" {
		ipt = "iptables"
	}
	jobs := []familyJob{{
		bin:       ipt,
		udpReject: "icmp-port-unreachable",
		httpIPs:   defaultHTTPDNSIPv4,
		dohIPs:    defaultDoHIPv4,
	}}
	if spec.IPv6Filter {
		ip6t := spec.IP6tablesBin
		if ip6t == "" {
			ip6t = "ip6tables"
		}
		jobs = append(jobs, familyJob{
			bin:       ip6t,
			udpReject: "icmp6-port-unreachable",
			httpIPs:   defaultHTTPDNSIPv6,
			dohIPs:    defaultDoHIPv6,
		})
	}

	var managedChains []string
	if spec.OuterDoT != "" {
		managedChains = append(managedChains, reconcileBlockDoTChain)
	}
	if spec.OuterHTTPDNS != "" {
		managedChains = append(managedChains, reconcileBlockHTTPDNSChain)
	}
	if spec.OuterDoH != "" {
		managedChains = append(managedChains, reconcileBlockDoHChain)
	}
	if len(managedChains) == 0 {
		return true
	}

	results := make([]bool, len(jobs))
	var wg sync.WaitGroup
	for idx, job := range jobs {
		wg.Add(1)
		go func(i int, j familyJob) {
			defer wg.Done()
			var enableCmds []reconcileCmd
			if spec.OuterDoT == "on" {
				enableCmds = append(enableCmds, dotRulesOnlyCmds(j.bin, j.udpReject, spec)...)
			}
			if spec.OuterHTTPDNS == "on" {
				enableCmds = append(enableCmds, ipBlockRulesOnlyCmds(j.bin, reconcileBlockHTTPDNSChain, j.udpReject, j.httpIPs, true, spec)...)
			}
			if spec.OuterDoH == "on" {
				enableCmds = append(enableCmds, ipBlockRulesOnlyCmds(j.bin, reconcileBlockDoHChain, j.udpReject, j.dohIPs, false, spec)...)
			}
			results[i] = atomicReconcileTable(ctx, j.bin, "filter", "OUTPUT", managedChains, enableCmds, saveTable, runBatch)
		}(idx, job)
	}
	wg.Wait()
	for _, ok := range results {
		if !ok {
			return false
		}
	}
	return true
}

// tryAtomicReconcile accelerates main and IPv6 net-reconcile modes using atomic
// `*-save` + `*-restore --noflush` transactions (zero packet-drop window on
// rebuilds and 0 restore calls on clean no-ops). Returns false on any error so
// runNetReconcile transparently falls back to applyReconcilePlanWithBatch.
func tryAtomicReconcile(
	ctx context.Context,
	spec reconcileSpec,
	saveTable tableSaveRunner,
	runBatch restoreBatchRunner,
	runCmd reconcileRunner,
) bool {
	if saveTable == nil || runBatch == nil {
		return false
	}
	ipt := spec.IptablesBin
	if ipt == "" {
		ipt = "iptables"
	}
	ip6t := spec.IP6tablesBin
	if ip6t == "" {
		ip6t = "ip6tables"
	}
	ipBin := spec.IPBin
	if ipBin == "" {
		ipBin = "ip"
	}

	switch spec.Mode {
	case "outer-sync":
		return tryAtomicOuterSync(ctx, spec, saveTable, runBatch)
	case "ipv6-block":
		return atomicReconcileTable(ctx, ip6t, "filter", "OUTPUT", []string{reconcileBlockIPv6DNSChain}, ipv6BlockRulesOnlyCmds(ip6t, spec), saveTable, runBatch)
	case "ipv6-block-off":
		return atomicReconcileTable(ctx, ip6t, "filter", "OUTPUT", []string{reconcileBlockIPv6DNSChain}, nil, saveTable, runBatch)
	case "ipv6-redirect":
		return atomicReconcileTable(ctx, ip6t, "nat", "OUTPUT", []string{reconcileRedirIPv6DNSChain}, ipv6RedirectRulesOnlyCmds(ip6t, spec), saveTable, runBatch)
	case "ipv6-redirect-off":
		return atomicReconcileTable(ctx, ip6t, "nat", "OUTPUT", []string{reconcileRedirIPv6DNSChain}, nil, saveTable, runBatch)
	case "redirect", "off":
		if runCmd == nil {
			return false
		}
		var natEnable []reconcileCmd
		if spec.Mode == "redirect" {
			natEnable = redirectRulesOnlyCmds(ipt, spec)
		}
		var natOK, mangleOK, routesOK bool
		var wg sync.WaitGroup
		wg.Add(2)
		go func() {
			defer wg.Done()
			natOK = atomicReconcileTable(ctx, ipt, "nat", "OUTPUT", []string{reconcileRedirectChain}, natEnable, saveTable, runBatch)
		}()
		go func() {
			defer wg.Done()
			routesOK = true
			for _, cmd := range tproxyRouteCleanupCmds(ipBin) {
				if err := runReconcileCmd(ctx, cmd, runCmd); err != nil && errors.Is(err, exec.ErrNotFound) {
					routesOK = false
					return
				}
			}
			mangleOK = atomicReconcileTable(ctx, ipt, "mangle", "PREROUTING", []string{reconcileTProxyChain}, nil, saveTable, runBatch)
		}()
		wg.Wait()
		return natOK && mangleOK && routesOK
	case "tproxy":
		if runCmd == nil {
			return false
		}
		port := strconv.Itoa(spec.TProxyPort)
		mangleEnable := []reconcileCmd{
			{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-N", reconcileTProxyChain}},
			{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-A", reconcileTProxyChain, "-i", "lo", "-p", "udp", "--dport", "53", "-j", "TPROXY", "--on-ip", "127.0.0.1", "--on-port", port, "--tproxy-mark", reconcileTProxyMark}},
			{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-A", reconcileTProxyChain, "-i", "lo", "-p", "tcp", "--dport", "53", "-j", "TPROXY", "--on-ip", "127.0.0.1", "--on-port", port, "--tproxy-mark", reconcileTProxyMark}},
			{Args: []string{ipt, "-w", reconcileWaitSec, "-t", "mangle", "-I", "PREROUTING", "-j", reconcileTProxyChain}},
		}
		var mangleOK, natOK bool
		var wg sync.WaitGroup
		wg.Add(2)
		go func() {
			defer wg.Done()
			mangleOK = atomicReconcileTable(ctx, ipt, "mangle", "PREROUTING", []string{reconcileTProxyChain}, mangleEnable, saveTable, runBatch)
		}()
		go func() {
			defer wg.Done()
			natOK = atomicReconcileTable(ctx, ipt, "nat", "OUTPUT", []string{reconcileRedirectChain}, nil, saveTable, runBatch)
		}()
		wg.Wait()
		if !mangleOK || !natOK {
			return false
		}
		// Install/refresh table 236 only after mangle TPROXY is live so queries
		// never hit a local-lo route without PREROUTING TPROXY rules.
		routeCmd := reconcileCmd{Args: []string{ipBin, "route", "replace", "local", "0.0.0.0/0", "dev", "lo", "src", "127.0.0.1", "table", reconcileTProxyTable}}
		return runReconcileCmd(ctx, routeCmd, runCmd) == nil
	default:
		return false
	}
}

func tokenSafeForRestore(tok string) bool {
	if tok == "" {
		return false
	}
	for i := 0; i < len(tok); i++ {
		c := tok[i]
		if c <= ' ' || c == '"' || c == '\'' || c == '\\' {
			return false
		}
	}
	return true
}

// parseRestoreLine converts one non-ignored iptables/ip6tables reconcileCmd
// into its (restoreBin, table, restoreLine) components. Returns ok=false for
// cleanup/non-iptables commands so they execute sequentially as before.
func parseRestoreLine(cmd reconcileCmd) (restoreBin, table, line string, ok bool) {
	if cmd.IgnoreError || cmd.RepeatWhileOK || len(cmd.Args) < 5 {
		return "", "", "", false
	}
	restoreBin = resolveRestoreBin(cmd.Args[0])
	if restoreBin == "" {
		return "", "", "", false
	}
	i := 1
	// Skip optional -w [sec]
	if i < len(cmd.Args) && cmd.Args[i] == "-w" {
		i++
		if i < len(cmd.Args) && !strings.HasPrefix(cmd.Args[i], "-") {
			i++
		}
	}
	if i+1 >= len(cmd.Args) || cmd.Args[i] != "-t" {
		return "", "", "", false
	}
	table = cmd.Args[i+1]
	switch table {
	case "filter", "nat", "mangle":
	default:
		return "", "", "", false
	}
	rest := cmd.Args[i+2:]
	if len(rest) < 2 {
		return "", "", "", false
	}
	for _, tok := range rest {
		if !tokenSafeForRestore(tok) {
			return "", "", "", false
		}
	}
	switch rest[0] {
	case "-N":
		if len(rest) != 2 {
			return "", "", "", false
		}
		return restoreBin, table, fmt.Sprintf(":%s - [0:0]", rest[1]), true
	case "-A", "-I":
		return restoreBin, table, strings.Join(rest, " "), true
	default:
		return "", "", "", false
	}
}

func buildRestoreScript(table string, lines []string) string {
	var b strings.Builder
	b.WriteByte('*')
	b.WriteString(table)
	b.WriteByte('\n')
	for _, l := range lines {
		b.WriteString(l)
		b.WriteByte('\n')
	}
	b.WriteString("COMMIT\n")
	return b.String()
}

func execRestoreBatch(ctx context.Context, restoreBin string, script string) error {
	if _, err := exec.LookPath(restoreBin); err != nil {
		return fmt.Errorf("%w: %s", exec.ErrNotFound, restoreBin)
	}
	cctx, cancel := context.WithTimeout(ctx, reconcileCmdTimeout)
	defer cancel()
	cmd := exec.CommandContext(cctx, restoreBin, "--noflush", "-w", reconcileWaitSec)
	cmd.Stdin = strings.NewReader(script)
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

// applyReconcilePlanWithBatch executes plan.Apply while coalescing consecutive
// same-(binary, table) iptables/ip6tables creation runs (>= 3 commands) into a
// single atomic `*-restore --noflush` transaction. Because `*-restore` commits
// all-or-nothing in the kernel, any failure transparently falls back to running
// that slice sequentially via run with full rollback guarantees.
func applyReconcilePlanWithBatch(
	ctx context.Context,
	plan reconcilePlan,
	run reconcileRunner,
	runBatch restoreBatchRunner,
) error {
	if runBatch == nil {
		return applyReconcilePlan(ctx, plan, run)
	}
	rollback := func(failedDesc string, cause error) error {
		rbCtx, cancel := context.WithTimeout(context.Background(), reconcileTotalLimit)
		var rbErrs []string
		for _, rb := range plan.Rollback {
			if rbErr := runReconcileCmd(rbCtx, rb, run); rbErr != nil && !rb.IgnoreError {
				rbErrs = append(rbErrs, rbErr.Error())
			}
		}
		cancel()
		if len(rbErrs) > 0 {
			return fmt.Errorf("net-reconcile %s failed at %q (rollback incomplete: %s): %w", plan.Mode, failedDesc, strings.Join(rbErrs, "; "), cause)
		}
		return fmt.Errorf("net-reconcile %s failed at %q (rolled back): %w", plan.Mode, failedDesc, cause)
	}

	disabledRestore := make(map[string]bool)
	i := 0
	for i < len(plan.Apply) {
		restoreBin, table, line, ok := parseRestoreLine(plan.Apply[i])
		if ok && !disabledRestore[restoreBin] {
			lines := []string{line}
			j := i + 1
			for j < len(plan.Apply) {
				rb, tb, ln, ok2 := parseRestoreLine(plan.Apply[j])
				if !ok2 || rb != restoreBin || tb != table {
					break
				}
				lines = append(lines, ln)
				j++
			}
			if len(lines) >= reconcileRestoreMinBatch {
				script := buildRestoreScript(table, lines)
				if err := runBatch(ctx, restoreBin, script); err == nil {
					i = j
					continue
				}
				// Atomic restore failed or unavailable: disable batching for
				// this binary in this run and execute [i, j) sequentially.
				disabledRestore[restoreBin] = true
			}
		}

		cmd := plan.Apply[i]
		err := runReconcileCmd(ctx, cmd, run)
		if err != nil {
			if cmd.IgnoreError && !errors.Is(err, exec.ErrNotFound) {
				i++
				continue
			}
			return rollback(strings.Join(cmd.Args, " "), err)
		}
		i++
	}
	return nil
}
