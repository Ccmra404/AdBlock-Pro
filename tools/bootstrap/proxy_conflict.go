package main

import (
	"context"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

const (
	conflictNone    = "none"
	conflictUnknown = "unknown"
	conflictTProxy  = "tproxy"
	conflictNatDNS  = "nat_dns"
)

var (
	netfilterCandidates = []string{
		"iptables",
		"iptables-legacy",
		"iptables-nft",
		"ip6tables",
		"ip6tables-legacy",
		"ip6tables-nft",
	}
	ownMangleChains = map[string]bool{
		"ADGUARD_TPROXY_DNS": true,
	}
	ownNatChains = map[string]bool{
		"ADGUARD_REDIRECT_DNS":  true,
		"ADGUARD_REDIRECT_DNS6": true,
		"ADGUARD_HOTSPOT_DNS":   true,
	}
	ignoredNatChains = map[string]bool{
		"ADGUARD_REDIRECT_DNS":  true,
		"ADGUARD_REDIRECT_DNS6": true,
		"ADGUARD_HOTSPOT_DNS":   true,
		"POSTROUTING":           true,
		"INPUT":                 true,
	}
	builtinTargets = map[string]bool{
		"ACCEPT":     true,
		"DROP":       true,
		"QUEUE":      true,
		"RETURN":     true,
		"REJECT":     true,
		"TPROXY":     true,
		"REDIRECT":   true,
		"DNAT":       true,
		"SNAT":       true,
		"MASQUERADE": true,
		"MARK":       true,
		"CONNMARK":   true,
		"LOG":        true,
		"NFLOG":      true,
		"NFQUEUE":    true,
	}
)

type netfilterBackend struct {
	name   string
	path   string
	family string // "v4" | "v6"
}

type proxyConflictResult struct {
	Kind    string `json:"kind"`
	Backend string `json:"backend,omitempty"`
	Family  string `json:"family,omitempty"`
	Chain   string `json:"chain,omitempty"`
}

func probeProxyConflict() proxyConflictResult {
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	backends := discoverNetfilterBackends(exec.LookPath, filepath.EvalSymlinks)
	return detectProxyConflict(ctx, backends, runNetfilterCommand)
}

func runNetfilterCommand(ctx context.Context, bin string, args ...string) ([]byte, error) {
	cmdCtx, cancel := context.WithTimeout(ctx, 1*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cmdCtx, bin, args...)
	cmd.WaitDelay = 200 * time.Millisecond
	return cmd.Output()
}

// discoverNetfilterBackends deduplicates multi-call binaries (such as Android
// ip6tables -> iptables or xtables-multi) per address family so IPv4 and IPv6
// are always inspected separately.
func discoverNetfilterBackends(
	lookPath func(string) (string, error),
	evalSymlinks func(string) (string, error),
) []netfilterBackend {
	seen := make(map[string]bool, len(netfilterCandidates))
	out := make([]netfilterBackend, 0, len(netfilterCandidates))
	for _, name := range netfilterCandidates {
		p, err := lookPath(name)
		if err != nil || p == "" {
			continue
		}
		family := "v4"
		if strings.HasPrefix(name, "ip6tables") {
			family = "v6"
		}
		resolved := filepath.Clean(p)
		if evalSymlinks != nil {
			if r, err := evalSymlinks(p); err == nil && r != "" {
				resolved = filepath.Clean(r)
			}
		}
		// Note: separate xtables-legacy-multi / xtables-nft-multi binaries have
		// distinct resolved paths; a single argv[0] wrapper merging legacy and
		// nft behind one inode is deduplicated per family here.
		key := family + ":" + resolved
		if seen[key] {
			continue
		}
		seen[key] = true
		out = append(out, netfilterBackend{name: name, path: p, family: family})
	}
	return out
}

func detectProxyConflict(
	ctx context.Context,
	backends []netfilterBackend,
	run func(context.Context, string, ...string) ([]byte, error),
) proxyConflictResult {
	if len(backends) == 0 {
		return proxyConflictResult{Kind: conflictNone}
	}
	seenOK := false

	for _, b := range backends {
		out, err := run(ctx, b.path, "-w", "1", "-t", "mangle", "-S")
		if err != nil {
			if ctx.Err() != nil {
				return proxyConflictResult{Kind: conflictUnknown}
			}
			continue
		}
		seenOK = true
		if chain, ok := findReachableRule(string(out), ownMangleChains, nil, isTProxyRule); ok {
			return proxyConflictResult{
				Kind:    conflictTProxy,
				Backend: b.name,
				Family:  b.family,
				Chain:   chain,
			}
		}
	}

	for _, b := range backends {
		out, err := run(ctx, b.path, "-w", "1", "-t", "nat", "-S")
		if err != nil {
			if ctx.Err() != nil {
				return proxyConflictResult{Kind: conflictUnknown}
			}
			continue
		}
		seenOK = true
		if chain, ok := findReachableRule(string(out), ownNatChains, ignoredNatChains, isNatDNSHijackRule); ok {
			return proxyConflictResult{
				Kind:    conflictNatDNS,
				Backend: b.name,
				Family:  b.family,
				Chain:   chain,
			}
		}
	}

	if ctx.Err() != nil || !seenOK {
		return proxyConflictResult{Kind: conflictUnknown}
	}
	return proxyConflictResult{Kind: conflictNone}
}

func findReachableRule(
	tableDump string,
	blockedJumpChains map[string]bool,
	skipChains map[string]bool,
	match func([]string) bool,
) (string, bool) {
	type parsedRule struct {
		chain  string
		tokens []string
	}
	var rules []parsedRule
	edges := make(map[string][]string)

	for _, rawLine := range strings.Split(tableDump, "\n") {
		line := strings.TrimSpace(strings.TrimSuffix(rawLine, "\r"))
		if !strings.HasPrefix(line, "-A ") {
			continue
		}
		tokens := tokenizeIptablesRule(line)
		if len(tokens) < 3 || tokens[0] != "-A" {
			continue
		}
		chain := tokens[1]
		if blockedJumpChains[chain] || skipChains[chain] {
			continue
		}
		rules = append(rules, parsedRule{chain: chain, tokens: tokens[2:]})
		if tgt := jumpTarget(tokens[2:]); tgt != "" && !builtinTargets[tgt] && !blockedJumpChains[tgt] && !skipChains[tgt] {
			edges[chain] = append(edges[chain], tgt)
		}
	}

	reachable := map[string]bool{
		"OUTPUT":     true,
		"PREROUTING": true,
	}
	queue := []string{"OUTPUT", "PREROUTING"}
	for len(queue) > 0 {
		cur := queue[0]
		queue = queue[1:]
		for _, next := range edges[cur] {
			if !reachable[next] {
				reachable[next] = true
				queue = append(queue, next)
			}
		}
	}

	for _, r := range rules {
		if reachable[r.chain] && match(r.tokens) {
			return r.chain, true
		}
	}
	return "", false
}

// tokenizeIptablesRule splits one `iptables -S` line while skipping quoted
// strings and any `--comment <value>` option payload so comments can never
// trigger false positives.
func tokenizeIptablesRule(line string) []string {
	var raw []string
	i := 0
	n := len(line)
	for i < n {
		for i < n && (line[i] == ' ' || line[i] == '\t') {
			i++
		}
		if i >= n {
			break
		}
		if line[i] == '"' {
			// Skip quoted argument entirely; emit a placeholder so callers
			// following `--comment` consume exactly one token without matching
			// words inside the comment text.
			i++
			for i < n {
				if line[i] == '\\' && i+1 < n {
					i += 2
					continue
				}
				if line[i] == '"' {
					i++
					break
				}
				i++
			}
			raw = append(raw, "")
			continue
		}
		start := i
		for i < n && line[i] != ' ' && line[i] != '\t' {
			i++
		}
		raw = append(raw, line[start:i])
	}

	out := make([]string, 0, len(raw))
	for j := 0; j < len(raw); j++ {
		if raw[j] == "--comment" {
			j++ // Skip comment value token too.
			continue
		}
		if raw[j] == "" {
			// Keep a harmless placeholder so adjacent `!` negation stays bound
			// to its original flag instead of shifting onto the next token.
			out = append(out, "\x00")
			continue
		}
		out = append(out, raw[j])
	}
	return out
}

func jumpTarget(tokens []string) string {
	for i := 0; i < len(tokens)-1; i++ {
		if tokens[i] == "-j" || tokens[i] == "--jump" || tokens[i] == "-g" || tokens[i] == "--goto" {
			return tokens[i+1]
		}
	}
	return ""
}

func isTProxyRule(tokens []string) bool {
	for i := 0; i < len(tokens)-1; i++ {
		if (tokens[i] == "-j" || tokens[i] == "--jump") && tokens[i+1] == "TPROXY" {
			return true
		}
	}
	return false
}

func isNatDNSHijackRule(tokens []string) bool {
	hasTarget := false
	for i := 0; i < len(tokens)-1; i++ {
		if (tokens[i] == "-j" || tokens[i] == "--jump") &&
			(tokens[i+1] == "REDIRECT" || tokens[i+1] == "DNAT") {
			hasTarget = true
			break
		}
	}
	return hasTarget && matchPort53(tokens)
}

func matchPort53(tokens []string) bool {
	for i := 0; i < len(tokens)-1; i++ {
		if tokens[i] != "--dport" && tokens[i] != "--dports" {
			continue
		}
		if i > 0 && tokens[i-1] == "!" {
			continue
		}
		for _, part := range strings.Split(tokens[i+1], ",") {
			if part == "53" {
				return true
			}
			if loStr, hiStr, ok := strings.Cut(part, ":"); ok {
				lo, errLo := strconv.Atoi(loStr)
				hi, errHi := strconv.Atoi(hiStr)
				if errLo == nil && errHi == nil && lo <= 53 && hi >= 53 {
					return true
				}
			}
		}
	}
	return false
}
