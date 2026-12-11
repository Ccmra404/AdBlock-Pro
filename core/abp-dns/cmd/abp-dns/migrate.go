package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
)

// The bundled module defaults. They mirror the entries the installer used to
// write into AdGuardHome.yaml, including the two module-managed local lists.
var defaultFilters = []config.FilterList{
	{
		ID:      10007,
		Name:    "10007 Reward-Preserving Ads",
		URL:     "https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward",
		Enabled: true,
	},
	{
		ID:      1791638912,
		Name:    "AWAvenue Ads (Wang Fugui mirror)",
		URL:     "https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt",
		Enabled: true,
	},
	{
		ID:      1791638914,
		Name:    "AdBlock Pro Shared App Rules",
		URL:     "/data/adb/adblockpro/bin/userfilters/adblock-pro-shared-app-rules.txt",
		Enabled: true,
	},
	{
		ID:      1791638913,
		Name:    "AdBlock Pro Personal Rules",
		URL:     "/data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt",
		Enabled: true,
	},
}

type migrateOptions struct {
	configPath   string
	cacheDir     string
	cacheOut     string
	listenUDP    string
	controlAddr  string
	legacyYAML   string
	legacyCache  string
	seedDefaults bool
}

// migrationStatus is the lightweight audit record written next to
// abp-dns.json. It tells a later upgrade, the WebUI or a support session what
// the one-time AdGuard Home migration moved, without keeping the legacy file
// open or re-parsing it.
type migrationStatus struct {
	MigratedAt string   `json:"migrated_at"`
	LegacyYAML string   `json:"legacy_yaml"`
	BlockLists int      `json:"block_lists"`
	AllowLists int      `json:"allow_lists"`
	Warnings   []string `json:"warnings"`
}

// writeMigrationStatus atomically replaces <dir>/migration-status.json.
func writeMigrationStatus(dir string, status migrationStatus) error {
	raw, err := json.MarshalIndent(status, "", "  ")
	if err != nil {
		return fmt.Errorf("encode migration status: %w", err)
	}
	raw = append(raw, '\n')
	tmp, err := os.CreateTemp(dir, ".migration-status-*")
	if err != nil {
		return fmt.Errorf("create migration status: %w", err)
	}
	tmpName := tmp.Name()
	defer os.Remove(tmpName)
	if err := tmp.Chmod(0o600); err != nil {
		tmp.Close()
		return fmt.Errorf("chmod migration status: %w", err)
	}
	if _, err := tmp.Write(raw); err != nil {
		tmp.Close()
		return fmt.Errorf("write migration status: %w", err)
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		return fmt.Errorf("sync migration status: %w", err)
	}
	if err := tmp.Close(); err != nil {
		return fmt.Errorf("close migration status: %w", err)
	}
	if err := os.Rename(tmpName, filepath.Join(dir, "migration-status.json")); err != nil {
		return fmt.Errorf("replace migration status: %w", err)
	}
	return nil
}

// migrateLegacy writes a first abp-dns.json. It never overwrites an existing
// configuration. When legacyYAML exists it inherits the subscriptions, their
// rule caches and the user rules of the previous AdGuard Home install.
func migrateLegacy(opts migrateOptions) error {
	if opts.configPath == "" {
		return errors.New("missing -config path")
	}
	if _, err := os.Stat(opts.configPath); err == nil {
		fmt.Printf("abp-dns configuration already exists: %s\n", opts.configPath)
		return nil
	} else if !errors.Is(err, os.ErrNotExist) {
		return fmt.Errorf("check %s: %w", opts.configPath, err)
	}

	cfg := config.Default()
	cfg.FilteringEnabled = true
	cfg.Filters = []config.FilterList{}
	cfg.WhitelistFilters = []config.FilterList{}
	cfg.UserRules = []string{}
	var legacyWarnings []string
	if opts.listenUDP != "" {
		cfg.DNS.ListenUDP = opts.listenUDP
	}
	if opts.controlAddr != "" {
		cfg.ControlListen = opts.controlAddr
	}
	if opts.cacheDir != "" {
		cfg.CacheDir = opts.cacheDir
	}

	if opts.legacyYAML != "" {
		if _, err := os.Stat(opts.legacyYAML); err == nil {
			legacy, err := readLegacyYAML(opts.legacyYAML)
			if err != nil {
				return fmt.Errorf("migrate %s: %w", opts.legacyYAML, err)
			}
			// Unmappable legacy settings are reported, never fatal: migration
			// must succeed on an unexpected AdGuardHome.yaml, and the original
			// file stays on disk for the user to consult.
			for _, warning := range legacy.warnings {
				fmt.Fprintf(os.Stderr, "abp-dns: 迁移提示: %s\n", warning)
			}
			legacyWarnings = legacy.warnings
			cfg.Filters = append(cfg.Filters, legacy.block...)
			cfg.WhitelistFilters = append(cfg.WhitelistFilters, legacy.allow...)
			cfg.UserRules = append(cfg.UserRules, legacy.userRules...)
			if legacy.filteringEnabled != nil {
				cfg.FilteringEnabled = *legacy.filteringEnabled
			}
			applyLegacyDNS(&cfg, legacy)
		} else if !errors.Is(err, os.ErrNotExist) {
			return fmt.Errorf("read %s: %w", opts.legacyYAML, err)
		}
	}
	if opts.seedDefaults {
		cfg.Filters = mergeDefaults(cfg.Filters, defaultFilters)
	}

	if err := os.MkdirAll(cfg.CacheDir, 0o700); err != nil {
		return fmt.Errorf("create cache directory: %w", err)
	}
	cacheOut := opts.cacheOut
	if cacheOut == "" {
		cacheOut = cfg.CacheDir
	}
	if err := os.MkdirAll(cacheOut, 0o700); err != nil {
		return fmt.Errorf("create cache output directory: %w", err)
	}
	copyFilterCaches(cfg.Filters, opts.legacyCache, cacheOut)
	copyFilterCaches(cfg.WhitelistFilters, opts.legacyCache, cacheOut)

	config.Normalize(&cfg)
	if err := config.Save(opts.configPath, &cfg); err != nil {
		return err
	}
	status := migrationStatus{
		MigratedAt: time.Now().UTC().Format(time.RFC3339),
		LegacyYAML: opts.legacyYAML,
		BlockLists: len(cfg.Filters),
		AllowLists: len(cfg.WhitelistFilters),
		Warnings:   legacyWarnings,
	}
	if status.Warnings == nil {
		status.Warnings = []string{}
	}
	if err := writeMigrationStatus(filepath.Dir(opts.configPath), status); err != nil {
		// The audit record is diagnostics: it must never fail an upgrade.
		fmt.Fprintf(os.Stderr, "abp-dns: 迁移审计记录写入失败: %v\n", err)
	}
	fmt.Printf("abp-dns configuration created: %s (%d block, %d allow lists)\n",
		opts.configPath, len(cfg.Filters), len(cfg.WhitelistFilters))
	return nil
}

func mergeDefaults(current, defaults []config.FilterList) []config.FilterList {
	seen := make(map[string]bool, len(current))
	hasManagedSource := false
	for _, list := range current {
		seen[list.URL] = true
		if strings.Contains(list.URL, "/userfilters/adblock-pro-source-") {
			hasManagedSource = true
		}
	}
	out := current
	for _, list := range defaults {
		if seen[list.URL] {
			continue
		}
		// When upgrading from an existing module install that already manages
		// subscriptions via local rendered userfilters, never re-seed duplicate
		// remote default subscriptions.
		if hasManagedSource && config.IsRemoteURL(list.URL) {
			continue
		}
		seen[list.URL] = true
		out = append(out, list)
	}
	return out
}

func copyFilterCaches(lists []config.FilterList, sourceDir, cacheDir string) {
	if sourceDir == "" || len(lists) == 0 {
		return
	}
	for _, list := range lists {
		if list.ID <= 0 || strings.HasPrefix(list.URL, "/") {
			continue
		}
		src := filepath.Join(sourceDir, strconv.FormatInt(list.ID, 10)+".txt")
		dst := filepath.Join(cacheDir, fmt.Sprintf("filter-%d.txt", list.ID))
		if _, err := os.Stat(dst); err == nil {
			continue
		}
		raw, err := os.ReadFile(src)
		if err != nil {
			continue
		}
		tmp := dst + ".tmp"
		if err := os.WriteFile(tmp, raw, 0o600); err != nil {
			continue
		}
		_ = os.Rename(tmp, dst)
	}
}

type legacyConfig struct {
	block            []config.FilterList
	allow            []config.FilterList
	userRules        []string
	filteringEnabled *bool
	upstream         []string
	bootstrap        []string
	fallback         []string
	upstreamMode     string
	// warnings lists legacy settings that cannot be mapped onto abp-dns.
	// They are printed during migration and never block it.
	warnings []string
}

// warn records a diagnostic once. The legacy file is left untouched, so the
// message has to explain what the user keeps using AdGuard Home for.
func (l *legacyConfig) warn(format string, args ...any) {
	message := fmt.Sprintf(format, args...)
	for _, existing := range l.warnings {
		if existing == message {
			return
		}
	}
	l.warnings = append(l.warnings, message)
}

// applyLegacyDNS imports the upstream settings of the previous AdGuard Home
// install. Every group is validated with the same rules as the JSON
// configuration; missing or unsupported entries are dropped and the module
// defaults remain in place, so a malformed legacy file can never block an
// upgrade.
func applyLegacyDNS(cfg *config.Config, legacy legacyConfig) {
	upstream := validDNSServers(legacy.upstream, false)
	if len(upstream) > 0 {
		cfg.DNS.Upstream = upstream
	}
	bootstrap := validDNSServers(legacy.bootstrap, true)
	if len(bootstrap) > 0 {
		cfg.DNS.Bootstrap = bootstrap
	}
	fallback := validDNSServers(legacy.fallback, false)
	if len(fallback) > 0 {
		cfg.DNS.Fallback = fallback
	}
	switch legacy.upstreamMode {
	case config.ModeLoadBalance, config.ModeParallel, config.ModeFastestAddr:
		cfg.DNS.UpstreamMode = legacy.upstreamMode
	}
}

func validDNSServers(servers []string, bootstrap bool) []string {
	var out []string
	for _, server := range servers {
		server = strings.TrimSpace(server)
		if server == "" {
			continue
		}
		candidate := config.Default().DNS
		candidate.Upstream = []string{"223.5.5.5:53"}
		candidate.Bootstrap = []string{}
		candidate.Fallback = []string{}
		if bootstrap {
			candidate.Bootstrap = []string{server}
		} else {
			candidate.Upstream = []string{server}
		}
		if err := config.ValidateDNS(candidate); err != nil {
			continue
		}
		out = append(out, server)
		if len(out) == 8 {
			// ValidateDNS allows at most 8 addresses per group.
			break
		}
	}
	return out
}

// readLegacyYAML extracts only the stable, machine-written fields of an
// AdGuardHome.yaml: the filter metadata and the native user rules. It does not
// attempt to be a general YAML parser.
func readLegacyYAML(path string) (legacyConfig, error) {
	file, err := os.Open(path)
	if err != nil {
		return legacyConfig{}, err
	}
	defer file.Close()
	return parseLegacyYAML(file)
}

func parseLegacyYAML(r io.Reader) (legacyConfig, error) {
	var (
		out     legacyConfig
		section string
		dnsList string
		current *config.FilterList
		flush   func()
	)
	reset := func() {
		if current == nil {
			return
		}
		if current.URL == "" {
			current = nil
			return
		}
		switch section {
		case "filters":
			out.block = append(out.block, *current)
		case "whitelist_filters":
			out.allow = append(out.allow, *current)
		}
		current = nil
	}
	flush = reset

	scanner := bufio.NewScanner(r)
	scanner.Buffer(make([]byte, 64*1024), 1024*1024)
	for scanner.Scan() {
		line := strings.TrimRight(scanner.Text(), "\r")
		if line == "" || strings.HasPrefix(strings.TrimSpace(line), "#") {
			continue
		}
		indent := len(line) - len(strings.TrimLeft(line, " "))
		if indent == 0 {
			flush()
			key := strings.TrimSuffix(strings.TrimSpace(line), ":")
			switch key {
			case "filters", "whitelist_filters", "user_rules":
				section = key
			case "filtering":
				section = key
			case "dns":
				section = key
			default:
				section = ""
			}
			dnsList = ""
			continue
		}
		trimmed := strings.TrimSpace(line)
		if section == "dns" {
			if strings.HasPrefix(trimmed, "- ") || strings.HasPrefix(trimmed, "-\t") {
				value := unquoteYAML(strings.TrimSpace(strings.TrimPrefix(trimmed, "-")))
				appendLegacyDNS(&out, dnsList, value)
				continue
			}
			key, value, ok := splitYAMLField(trimmed)
			if !ok {
				continue
			}
			switch key {
			case "upstream_dns", "bootstrap_dns", "fallback_dns":
				dnsList = key
				for _, item := range splitYAMLList(value) {
					appendLegacyDNS(&out, key, item)
				}
			case "upstream_mode":
				dnsList = ""
				out.upstreamMode = strings.ToLower(value)
			case "rewrites", "dns_rewrites":
				dnsList = ""
				out.warn("AdGuard Home 的域名重写（%s）未迁移；原 AdGuardHome.yaml 保留，请在新 WebUI 的个人规则中手动补充。", key)
			case "blocking_mode":
				dnsList = ""
				out.warn("AdGuard Home 的 blocking_mode=%q 未迁移；abp-dns 使用 block_mode（ip/nxdomain/refused），需要时请在 WebUI 重新选择。", value)
			default:
				dnsList = ""
			}
			continue
		}
		if section == "filters" || section == "whitelist_filters" {
			if strings.HasPrefix(trimmed, "- ") || strings.HasPrefix(trimmed, "-\t") {
				flush()
				current = &config.FilterList{Enabled: true}
				trimmed = strings.TrimSpace(strings.TrimPrefix(trimmed, "-"))
			}
			if current == nil {
				continue
			}
			key, value, ok := splitYAMLField(trimmed)
			if !ok {
				continue
			}
			switch key {
			case "enabled":
				current.Enabled = strings.EqualFold(value, "true")
			case "url":
				current.URL = value
			case "name":
				current.Name = value
			case "id":
				if id, err := strconv.ParseInt(value, 10, 64); err == nil {
					current.ID = id
				}
			}
			continue
		}
		if section == "user_rules" {
			if strings.HasPrefix(trimmed, "- ") || strings.HasPrefix(trimmed, "-\t") {
				rule := unquoteYAML(strings.TrimSpace(strings.TrimPrefix(trimmed, "-")))
				if rule != "" && !strings.HasPrefix(rule, "#") {
					out.userRules = append(out.userRules, rule)
				}
			}
			continue
		}
		if section == "filtering" {
			key, value, ok := splitYAMLField(trimmed)
			if !ok {
				continue
			}
			if key == "filtering_enabled" || key == "protection_enabled" {
				enabled := strings.EqualFold(value, "true")
				// filtering_enabled is the switch the user sees; let it win
				// when both keys are present.
				if key == "filtering_enabled" || out.filteringEnabled == nil {
					out.filteringEnabled = &enabled
				}
			}
		}
	}
	flush()
	if err := scanner.Err(); err != nil {
		return legacyConfig{}, err
	}
	return out, nil
}

func appendLegacyDNS(out *legacyConfig, field, value string) {
	value = strings.TrimSpace(value)
	if value == "" {
		return
	}
	// AdGuard Home's domain-specific upstreams ([/example.com/]1.2.3.4) and
	// inline comments (#note) cannot be expressed as one abp-dns upstream
	// group. Report them instead of silently changing the routing.
	if strings.HasPrefix(value, "[/") {
		out.warn("分流上游 %q 无法映射到 abp-dns 的单一上游组，已忽略；请在 WebUI 中重新配置上游。", value)
		return
	}
	if strings.Contains(value, "#") {
		out.warn("上游 %q 含有 AdGuard Home 专用注释，已忽略；请在 WebUI 中重新配置上游。", value)
		return
	}
	switch field {
	case "upstream_dns":
		out.upstream = append(out.upstream, value)
	case "bootstrap_dns":
		out.bootstrap = append(out.bootstrap, value)
	case "fallback_dns":
		out.fallback = append(out.fallback, value)
	}
}

// splitYAMLList accepts both the block style written by AdGuard Home and a
// compact inline list ("[1.1.1.1, 8.8.8.8]").
func splitYAMLList(value string) []string {
	value = strings.TrimSpace(value)
	if len(value) < 2 || value[0] != '[' || value[len(value)-1] != ']' {
		if value == "" {
			return nil
		}
		return []string{value}
	}
	var out []string
	for _, item := range strings.Split(value[1:len(value)-1], ",") {
		if item = strings.TrimSpace(item); item != "" {
			out = append(out, item)
		}
	}
	return out
}

func splitYAMLField(line string) (key, value string, ok bool) {
	index := strings.Index(line, ":")
	if index <= 0 {
		return "", "", false
	}
	key = strings.TrimSpace(line[:index])
	value = unquoteYAML(strings.TrimSpace(line[index+1:]))
	if value == "[]" || value == "null" {
		value = ""
	}
	return key, value, true
}

func unquoteYAML(value string) string {
	if len(value) >= 2 {
		if (value[0] == '"' && value[len(value)-1] == '"') || (value[0] == '\'' && value[len(value)-1] == '\'') {
			value = value[1 : len(value)-1]
		}
	}
	return value
}

// runCheckConfig validates an installed configuration without starting any
// listener. The installer uses it on a private copy before replacing files.
func runCheckConfig(path string, listenOverride string) error {
	if path == "" {
		return errors.New("missing -config path")
	}
	if _, err := os.Stat(path); err != nil {
		return fmt.Errorf("configuration is not readable: %w", err)
	}
	cfg, existed, err := config.Load(path)
	if err != nil {
		return err
	}
	if !existed {
		return errors.New("configuration file is missing")
	}
	if listenOverride != "" {
		cfg.DNS.ListenUDP = listenOverride
	}
	if err := config.ValidateDNS(cfg.DNS); err != nil {
		return err
	}
	store, err := config.Open(path, nil)
	if err != nil {
		return err
	}
	fmt.Printf("abp-dns configuration ok: listen=%s rules=%d filters=%d whitelist=%d\n",
		cfg.DNS.ListenUDP, store.RuleCount(), len(cfg.Filters), len(cfg.WhitelistFilters))
	return nil
}
