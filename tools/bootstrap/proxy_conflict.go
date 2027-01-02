package main

import (
	"context"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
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
		"ADGUARD_TPROXY_DNS":   true,
		"ADGUARD_TPROXY_DNS6":  true,
		"ADGUARD_TPROXY_PROBE": true,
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
	nftReservedChains = map[string]bool{
		"ADGUARD_TPROXY_DNS":    true,
		"ADGUARD_TPROXY_DNS6":   true,
		"ADGUARD_REDIRECT_DNS":  true,
		"ADGUARD_REDIRECT_DNS6": true,
		"ADGUARD_HOTSPOT_DNS":   true,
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
	Kind            string `json:"kind"`
	Backend         string `json:"backend,omitempty"`
	Family          string `json:"family,omitempty"`
	Chain           string `json:"chain,omitempty"`
	OwnTakeover     string `json:"own_takeover,omitempty"`
	V4TProxyPresent bool   `json:"-"`
	V6TProxyPresent bool   `json:"-"`
}

func probeProxyConflict() proxyConflictResult {
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	backends := discoverNetfilterBackends(exec.LookPath, filepath.EvalSymlinks)
	return detectProxyConflictParallel(ctx, backends, runNetfilterCommand, exec.LookPath)
}

// detectProxyConflictParallel runs the independent mangle/nat/nft table dumps
// concurrently so the 5-second watchdog probe avoids paying 4+ sequential
// netfilter fork latencies, while preserving the exact deterministic priority
// order of detectProxyConflictWithLookPath (mangle TPROXY > nat DNS > nft).
func detectProxyConflictParallel(
	ctx context.Context,
	backends []netfilterBackend,
	run func(context.Context, string, ...string) ([]byte, error),
	lookPath func(string) (string, error),
) proxyConflictResult {
	type dumpResult struct {
		out []byte
		err error
	}
	mangleRes := make([]dumpResult, len(backends))
	natRes := make([]dumpResult, len(backends))

	var nftPath string
	if lookPath != nil && ctx.Err() == nil {
		if p, err := lookPath("nft"); err == nil && p != "" {
			nftPath = p
		}
	}
	var nftRes dumpResult

	var wg sync.WaitGroup
	for i, b := range backends {
		wg.Add(2)
		go func(idx int, bin string) {
			defer wg.Done()
			out, err := run(ctx, bin, "-w", "1", "-t", "mangle", "-S")
			mangleRes[idx] = dumpResult{out: out, err: err}
		}(i, b.path)
		go func(idx int, bin string) {
			defer wg.Done()
			out, err := run(ctx, bin, "-w", "1", "-t", "nat", "-S")
			natRes[idx] = dumpResult{out: out, err: err}
		}(i, b.path)
	}
	if nftPath != "" {
		wg.Add(1)
		go func(bin string) {
			defer wg.Done()
			out, err := run(ctx, bin, "list", "ruleset")
			nftRes = dumpResult{out: out, err: err}
		}(nftPath)
	}
	wg.Wait()

	base := proxyConflictResult{Kind: conflictNone}
	v4MangleOK := false
	v4NatOK := false
	v4MangleErr := false
	v4NatErr := false
	ownPresent := false
	v4TProxyPresent := false
	v6TProxyPresent := false
	if len(backends) > 0 {
		seenOK := false
		for i, b := range backends {
			if mangleRes[i].err != nil {
				if ctx.Err() != nil {
					return proxyConflictResult{Kind: conflictUnknown}
				}
				if b.family == "v4" {
					v4MangleErr = true
				}
				continue
			}
			seenOK = true
			dump := string(mangleRes[i].out)
			if b.family == "v4" {
				v4MangleOK = true
				if hasBuiltinChainJump(dump, "PREROUTING", "ADGUARD_TPROXY_DNS") {
					ownPresent = true
					v4TProxyPresent = true
				}
			} else if b.family == "v6" && hasBuiltinChainJump(dump, "PREROUTING", "ADGUARD_TPROXY_DNS6") {
				v6TProxyPresent = true
			}
			if chain, ok := findReachableRule(dump, ownMangleChains, nil, isTProxyRule); ok {
				return proxyConflictResult{
					Kind:    conflictTProxy,
					Backend: b.name,
					Family:  b.family,
					Chain:   chain,
				}
			}
		}
		for i, b := range backends {
			if natRes[i].err != nil {
				if ctx.Err() != nil {
					return proxyConflictResult{Kind: conflictUnknown}
				}
				if b.family == "v4" {
					v4NatErr = true
				}
				continue
			}
			seenOK = true
			dump := string(natRes[i].out)
			if b.family == "v4" {
				v4NatOK = true
				if !ownPresent && hasBuiltinChainJump(dump, "OUTPUT", "ADGUARD_REDIRECT_DNS") {
					ownPresent = true
				}
			}
			if chain, ok := findReachableRule(dump, ownNatChains, ignoredNatChains, isNatDNSHijackRule); ok {
				return proxyConflictResult{
					Kind:    conflictNatDNS,
					Backend: b.name,
					Family:  b.family,
					Chain:   chain,
				}
			}
		}
		if ctx.Err() != nil || !seenOK {
			base = proxyConflictResult{Kind: conflictUnknown}
		} else if ownPresent {
			base.OwnTakeover = "present"
			base.V4TProxyPresent = v4TProxyPresent
			base.V6TProxyPresent = v6TProxyPresent
		} else if v4MangleOK && v4NatOK && !v4MangleErr && !v4NatErr {
			base.OwnTakeover = "absent"
		}
	}

	if nftPath != "" && nftRes.err == nil && ctx.Err() == nil {
		if res := parseNFTRuleset(string(nftRes.out)); res.Kind != conflictNone {
			return res
		}
	}
	return base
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
	lookPathFns ...func(string) (string, error),
) proxyConflictResult {
	var lookPath func(string) (string, error)
	if len(lookPathFns) > 0 {
		lookPath = lookPathFns[0]
	}
	return detectProxyConflictWithLookPath(ctx, backends, run, lookPath)
}

// detectProxyConflictWithLookPath extends the xtables probe with a native
// nftables ruleset scan. Native nft rules (sing-box, mihomo, box) are invisible
// to `iptables-nft -S`, so the nft scan runs whenever the iptables probe found
// no conflict. An nft lookup or execution failure never changes the iptables
// conclusion: none stays none (no nft privilege/old kernel) and unknown stays
// unknown.
func detectProxyConflictWithLookPath(
	ctx context.Context,
	backends []netfilterBackend,
	run func(context.Context, string, ...string) ([]byte, error),
	lookPath func(string) (string, error),
) proxyConflictResult {
	base := proxyConflictResult{Kind: conflictNone}
	if len(backends) > 0 {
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
			base = proxyConflictResult{Kind: conflictUnknown}
		}
	}

	if lookPath == nil || ctx.Err() != nil {
		return base
	}
	nftPath, err := lookPath("nft")
	if err != nil || nftPath == "" {
		return base
	}
	out, err := run(ctx, nftPath, "list", "ruleset")
	if err != nil {
		return base
	}
	if res := parseNFTRuleset(string(out)); res.Kind != conflictNone {
		return res
	}
	return base
}

func hasBuiltinChainJump(tableDump, builtin, target string) bool {
	for _, rawLine := range strings.Split(tableDump, "\n") {
		line := strings.TrimSpace(strings.TrimSuffix(rawLine, "\r"))
		if !strings.HasPrefix(line, "-A ") {
			continue
		}
		tokens := tokenizeIptablesRule(line)
		if len(tokens) >= 3 && tokens[0] == "-A" && tokens[1] == builtin && jumpTarget(tokens[2:]) == target {
			return true
		}
	}
	return false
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

type nftTable struct {
	family    string // "v4" | "v6" | "inet"; empty when unsupported
	name      string
	supported bool
	chains    map[string]*nftChain
	order     []*nftChain
}

type nftChain struct {
	name     string
	base     bool
	reserved bool
	rules    [][]string
	edges    []string
}

type nftFrameKind int

const (
	nftFrameTable nftFrameKind = iota
	nftFrameChain
	nftFrameOther
)

type nftParseFrame struct {
	kind  nftFrameKind
	table *nftTable
	chain *nftChain
	depth int
}

// parseNFTRuleset inspects `nft list ruleset` output for reachable TPROXY or
// DNS port-53 NAT hijack rules. Only chains mounted on prerouting/output hooks
// (plus chains reachable through jump/goto) are analyzed.
func parseNFTRuleset(ruleset string) proxyConflictResult {
	tables := parseNFTTables(ruleset)

	// TPROXY has priority over nat_dns, matching the iptables probe order.
	for _, table := range tables {
		if !table.supported {
			continue
		}
		reachable := reachableNFTChains(table)
		for _, chain := range table.order {
			if chain.reserved || !reachable[chain.name] {
				continue
			}
			for _, tokens := range chain.rules {
				if isNFTTProxyRule(tokens) {
					return proxyConflictResult{
						Kind:    conflictTProxy,
						Backend: "nft",
						Family:  table.family,
						Chain:   table.name + "/" + chain.name,
					}
				}
			}
		}
	}

	for _, table := range tables {
		if !table.supported {
			continue
		}
		reachable := reachableNFTChains(table)
		for _, chain := range table.order {
			if chain.reserved || !reachable[chain.name] {
				continue
			}
			for _, tokens := range chain.rules {
				if isNFTNatDNSRule(tokens) {
					return proxyConflictResult{
						Kind:    conflictNatDNS,
						Backend: "nft",
						Family:  table.family,
						Chain:   table.name + "/" + chain.name,
					}
				}
			}
		}
	}

	return proxyConflictResult{Kind: conflictNone}
}

func mapNFTFamily(family string) (string, bool) {
	switch strings.ToLower(family) {
	case "ip":
		return "v4", true
	case "ip6":
		return "v6", true
	case "inet":
		return "inet", true
	default:
		return "", false
	}
}

func parseNFTTables(ruleset string) []*nftTable {
	cleaned := stripNFTCommentsAndStrings(ruleset)
	var tables []*nftTable
	var stack []nftParseFrame

	for _, rawLine := range strings.Split(cleaned, "\n") {
		line := strings.TrimSpace(strings.TrimSuffix(rawLine, "\r"))
		if line == "" {
			continue
		}
		opens, closes := countNFTBraces(line)
		net := opens - closes

		if len(stack) == 0 {
			fields := strings.Fields(line)
			if len(fields) >= 3 && fields[0] == "table" {
				tableName := strings.TrimSuffix(fields[2], "{")
				if tableName == "" {
					continue
				}
				family, supported := mapNFTFamily(fields[1])
				table := &nftTable{
					family:    family,
					name:      tableName,
					supported: supported,
					chains:    make(map[string]*nftChain),
				}
				tables = append(tables, table)
				depth := net
				if opens == 0 {
					depth = 1
				}
				if depth > 0 {
					stack = append(stack, nftParseFrame{kind: nftFrameTable, table: table, depth: depth})
				}
			}
			continue
		}

		top := &stack[len(stack)-1]
		switch top.kind {
		case nftFrameTable:
			fields := strings.Fields(line)
			if len(fields) >= 2 && fields[0] == "chain" {
				chainName := strings.TrimSuffix(fields[1], "{")
				if chainName == "" {
					continue
				}
				chain := &nftChain{name: chainName, reserved: nftReservedChains[chainName]}
				top.table.chains[chainName] = chain
				top.table.order = append(top.table.order, chain)
				depth := net
				if opens == 0 {
					depth = 1
				}
				if depth > 0 {
					table := top.table
					stack = append(stack, nftParseFrame{kind: nftFrameChain, table: table, chain: chain, depth: depth})
				}
				continue
			}
			if opens > closes {
				stack = append(stack, nftParseFrame{kind: nftFrameOther, table: top.table, depth: net})
				continue
			}
			if closes > opens {
				top.depth += net
				if top.depth <= 0 {
					stack = stack[:len(stack)-1]
				}
			}
		case nftFrameOther:
			top.depth += net
			if top.depth <= 0 {
				stack = stack[:len(stack)-1]
			}
		case nftFrameChain:
			if strings.HasPrefix(line, "}") {
				top.depth += net
				if top.depth <= 0 {
					stack = stack[:len(stack)-1]
				}
				continue
			}
			if strings.HasPrefix(line, "type ") {
				if nftTypeLineIsBaseHook(line) {
					top.chain.base = true
				}
				if net != 0 {
					top.depth += net
					if top.depth <= 0 {
						stack = stack[:len(stack)-1]
					}
				}
				continue
			}
			if strings.HasPrefix(line, "policy ") || strings.HasPrefix(line, "comment ") {
				if net != 0 {
					top.depth += net
					if top.depth <= 0 {
						stack = stack[:len(stack)-1]
					}
				}
				continue
			}
			tokens := tokenizeNFTRule(line)
			if len(tokens) > 0 {
				top.chain.rules = append(top.chain.rules, tokens)
				top.chain.edges = append(top.chain.edges, nftJumpTargets(tokens)...)
			}
			if net != 0 {
				top.depth += net
				if top.depth <= 0 {
					stack = stack[:len(stack)-1]
				}
			}
		}
	}
	return tables
}

// stripNFTCommentsAndStrings removes `# ...` comments and the contents of
// double-quoted strings so comments or `comment "..."` payloads can never
// trigger tproxy/redirect/53 matches or confuse brace tracking.
func stripNFTCommentsAndStrings(s string) string {
	var b strings.Builder
	inString := false
	inComment := false
	for i := 0; i < len(s); i++ {
		c := s[i]
		if inComment {
			if c == '\n' {
				inComment = false
				b.WriteByte(c)
			}
			continue
		}
		if inString {
			if c == '\\' && i+1 < len(s) {
				i++
				if s[i] == '\n' {
					b.WriteByte('\n')
				}
				continue
			}
			if c == '"' {
				inString = false
				b.WriteByte(' ')
				continue
			}
			if c == '\n' {
				inString = false
				b.WriteByte(c)
			}
			continue
		}
		switch c {
		case '#':
			inComment = true
		case '"':
			inString = true
			b.WriteByte(' ')
		default:
			b.WriteByte(c)
		}
	}
	return b.String()
}

func countNFTBraces(line string) (int, int) {
	opens, closes := 0, 0
	for i := 0; i < len(line); i++ {
		switch line[i] {
		case '{':
			opens++
		case '}':
			closes++
		}
	}
	return opens, closes
}

func nftTypeLineIsBaseHook(line string) bool {
	fields := strings.Fields(line)
	for i := 0; i+1 < len(fields); i++ {
		if strings.Trim(fields[i], ";") != "hook" {
			continue
		}
		hook := strings.ToLower(strings.Trim(fields[i+1], ";"))
		if hook == "prerouting" || hook == "output" {
			return true
		}
	}
	return false
}

func tokenizeNFTRule(line string) []string {
	var tokens []string
	var b strings.Builder
	flush := func() {
		if b.Len() > 0 {
			tokens = append(tokens, b.String())
			b.Reset()
		}
	}
	for i := 0; i < len(line); i++ {
		switch line[i] {
		case ' ', '\t', '\r', '\n':
			flush()
		case '{', '}', ',', ';', '(', ')', '!', '=':
			flush()
			tokens = append(tokens, string(line[i]))
		default:
			b.WriteByte(line[i])
		}
	}
	flush()
	return tokens
}

func nftJumpTargets(tokens []string) []string {
	var targets []string
	for i := 0; i+1 < len(tokens); i++ {
		if tokens[i] != "jump" && tokens[i] != "goto" {
			continue
		}
		target := tokens[i+1]
		if target != "" && target != "{" && target != "}" && target != "," {
			targets = append(targets, target)
		}
		i++
	}
	return targets
}

func reachableNFTChains(table *nftTable) map[string]bool {
	reachable := make(map[string]bool, len(table.chains))
	var queue []string
	for _, chain := range table.order {
		if chain.base && !chain.reserved && !reachable[chain.name] {
			reachable[chain.name] = true
			queue = append(queue, chain.name)
		}
	}
	for len(queue) > 0 {
		name := queue[0]
		queue = queue[1:]
		chain := table.chains[name]
		if chain == nil {
			continue
		}
		for _, targetName := range chain.edges {
			if reachable[targetName] {
				continue
			}
			target := table.chains[targetName]
			if target == nil || target.reserved {
				continue
			}
			reachable[targetName] = true
			queue = append(queue, targetName)
		}
	}
	return reachable
}

func isNFTJumpTargetToken(tokens []string, i int) bool {
	return i > 0 && (tokens[i-1] == "jump" || tokens[i-1] == "goto")
}

func isNFTTProxyRule(tokens []string) bool {
	for i, tok := range tokens {
		if tok == "tproxy" && !isNFTJumpTargetToken(tokens, i) {
			return true
		}
	}
	return false
}

func isNFTNatDNSRule(tokens []string) bool {
	hasTarget := false
	for i, tok := range tokens {
		if (tok == "redirect" || tok == "dnat") && !isNFTJumpTargetToken(tokens, i) {
			hasTarget = true
			break
		}
	}
	return hasTarget && nftRuleMatchesDNSDestPort(tokens)
}

func nftRuleMatchesDNSDestPort(tokens []string) bool {
	for i := 0; i < len(tokens); i++ {
		if tokens[i] != "dport" || isNFTJumpTargetToken(tokens, i) {
			continue
		}
		j := i + 1
		if j >= len(tokens) || nftIsNegationToken(tokens[j]) {
			continue
		}
		if tokens[j] == "{" {
			for k := j + 1; k < len(tokens); k++ {
				if tokens[k] == "}" {
					break
				}
				if nftPortTokenMatches53(tokens[k]) {
					return true
				}
			}
			continue
		}
		if nftPortTokenMatches53(tokens[j]) {
			return true
		}
	}
	return false
}

func nftIsNegationToken(tok string) bool {
	return tok == "!" || tok == "!="
}

func nftPortTokenMatches53(tok string) bool {
	if tok == "" {
		return false
	}
	if loStr, hiStr, ok := strings.Cut(tok, "-"); ok {
		lo, loErr := strconv.Atoi(loStr)
		hi, hiErr := strconv.Atoi(hiStr)
		return loErr == nil && hiErr == nil && lo <= 53 && hi >= 53
	}
	port, err := strconv.Atoi(tok)
	return err == nil && port == 53
}
