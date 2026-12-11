// Package config implements the persistent JSON configuration of the abp-dns
// core and the rule engine hot-reload that follows configuration changes.
//
// The configuration file is the single source of truth for the DNS listeners,
// upstreams, filter subscriptions, personal rules and query log settings. Rule
// lists themselves live in separate files (the download cache or local
// userfilters); only their metadata is stored here.
package config

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
)

// Version is the schema version of the JSON configuration file.
const Version = 1

// Default paths used when the configuration does not override them.
const (
	DefaultConfigPath  = "/data/adb/adblockpro/abp-dns.json"
	DefaultCacheDir    = "/data/adb/adblockpro/dns-cache"
	DefaultControlAddr = "127.0.0.1:3000"
	DefaultListenUDP   = "127.0.0.1:53"
)

// Upstream modes accepted by the configuration.
const (
	ModeLoadBalance = "load_balance"
	ModeParallel    = "parallel"
	ModeFastestAddr = "fastest_addr"
)

// Block modes accepted by the configuration.
const (
	BlockModeIP       = "ip"
	BlockModeNXDOMAIN = "nxdomain"
)

// DNS holds the listener and resolver settings.
type DNS struct {
	ListenUDP    string   `json:"listen_udp"`
	ListenTCP    string   `json:"listen_tcp,omitempty"`
	Upstream     []string `json:"upstream_dns"`
	Bootstrap    []string `json:"bootstrap_dns"`
	Fallback     []string `json:"fallback_dns"`
	UpstreamMode string   `json:"upstream_mode"`
	BlockMode    string   `json:"block_mode,omitempty"`
	CacheSize    int      `json:"cache_size,omitempty"`
}

// FilterList is the metadata of one subscription list.
type FilterList struct {
	ID          int64     `json:"id"`
	Name        string    `json:"name"`
	URL         string    `json:"url"`
	Enabled     bool      `json:"enabled"`
	RulesCount  int       `json:"rules_count"`
	LastUpdated time.Time `json:"last_updated"`
}

// QueryLog holds the query log settings exposed through the control API.
type QueryLog struct {
	Enabled           bool     `json:"enabled"`
	Interval          uint64   `json:"interval"`
	AnonymizeClientIP bool     `json:"anonymize_client_ip"`
	Ignored           []string `json:"ignored"`
	Size              int      `json:"size"`
}

// Config is the on-disk configuration.
type Config struct {
	Version          int          `json:"version"`
	DNS              DNS          `json:"dns"`
	FilteringEnabled bool         `json:"filtering_enabled"`
	Filters          []FilterList `json:"filters"`
	WhitelistFilters []FilterList `json:"whitelist_filters"`
	UserRules        []string     `json:"user_rules"`
	QueryLog         QueryLog     `json:"querylog"`
	ControlListen    string       `json:"control_listen"`
	CacheDir         string       `json:"cache_dir"`
}

// Errors returned by filter mutations.
var (
	ErrFilterNotFound = errors.New("config: filter was not found")
	ErrFilterExists   = errors.New("config: filter URL already exists")
	ErrNoCredentials  = errors.New("config: credentials required")
)

// Default returns the configuration used for a fresh installation.
func Default() Config {
	return Config{
		Version: Version,
		DNS: DNS{
			ListenUDP:    DefaultListenUDP,
			Upstream:     []string{"223.5.5.5:53", "119.29.29.29:53"},
			Bootstrap:    []string{},
			Fallback:     []string{},
			UpstreamMode: ModeLoadBalance,
			BlockMode:    BlockModeIP,
			CacheSize:    4096,
		},
		FilteringEnabled: true,
		Filters:          []FilterList{},
		WhitelistFilters: []FilterList{},
		UserRules:        []string{},
		QueryLog: QueryLog{
			Enabled:  false,
			Interval: 86400000,
			Ignored:  []string{},
			Size:     2000,
		},
		ControlListen: DefaultControlAddr,
		CacheDir:      DefaultCacheDir,
	}
}

// Normalize fills defaults and replaces nil slices with empty ones so that
// API responses never contain JSON null where an array is expected.
func Normalize(c *Config) {
	if c == nil {
		return
	}
	if c.Version <= 0 {
		c.Version = Version
	}
	if c.DNS.ListenUDP == "" {
		c.DNS.ListenUDP = DefaultListenUDP
	}
	if c.DNS.UpstreamMode == "" {
		c.DNS.UpstreamMode = ModeLoadBalance
	}
	if c.DNS.BlockMode == "" {
		c.DNS.BlockMode = BlockModeIP
	}
	if c.DNS.CacheSize == 0 {
		c.DNS.CacheSize = 4096
	}
	if c.DNS.Upstream == nil {
		c.DNS.Upstream = []string{}
	}
	if c.DNS.Bootstrap == nil {
		c.DNS.Bootstrap = []string{}
	}
	if c.DNS.Fallback == nil {
		c.DNS.Fallback = []string{}
	}
	if c.Filters == nil {
		c.Filters = []FilterList{}
	}
	if c.WhitelistFilters == nil {
		c.WhitelistFilters = []FilterList{}
	}
	if c.UserRules == nil {
		c.UserRules = []string{}
	}
	if c.QueryLog.Ignored == nil {
		c.QueryLog.Ignored = []string{}
	}
	if c.QueryLog.Interval == 0 {
		c.QueryLog.Interval = 86400000
	}
	if c.QueryLog.Size <= 0 {
		c.QueryLog.Size = 2000
	}
	if c.ControlListen == "" {
		c.ControlListen = DefaultControlAddr
	}
	if c.CacheDir == "" {
		c.CacheDir = DefaultCacheDir
	}
}

// Clone returns a deep copy suitable for modification. Empty but non-nil
// slices stay non-nil so that JSON responses keep using [] instead of null.
func (c Config) Clone() Config {
	out := c
	out.DNS.Upstream = cloneStrings(c.DNS.Upstream)
	out.DNS.Bootstrap = cloneStrings(c.DNS.Bootstrap)
	out.DNS.Fallback = cloneStrings(c.DNS.Fallback)
	out.Filters = make([]FilterList, len(c.Filters))
	copy(out.Filters, c.Filters)
	out.WhitelistFilters = make([]FilterList, len(c.WhitelistFilters))
	copy(out.WhitelistFilters, c.WhitelistFilters)
	out.UserRules = cloneStrings(c.UserRules)
	out.QueryLog.Ignored = cloneStrings(c.QueryLog.Ignored)
	return out
}

func cloneStrings(in []string) []string {
	if in == nil {
		return nil
	}
	out := make([]string, len(in))
	copy(out, in)
	return out
}

// Load reads path. A missing file yields the default configuration and a
// boolean false.
func Load(path string) (Config, bool, error) {
	raw, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		cfg := Default()
		return cfg, false, nil
	}
	if err != nil {
		return Config{}, false, fmt.Errorf("config: read %s: %w", path, err)
	}
	var cfg Config
	dec := json.NewDecoder(strings.NewReader(string(raw)))
	if err := dec.Decode(&cfg); err != nil {
		return Config{}, true, fmt.Errorf("config: parse %s: %w", path, err)
	}
	if err := dec.Decode(new(any)); !errors.Is(err, io.EOF) {
		return Config{}, true, fmt.Errorf("config: parse %s: trailing data", path)
	}
	Normalize(&cfg)
	return cfg, true, nil
}

// Save writes cfg to path atomically (temporary file + fsync + rename) with
// private permissions.
func Save(path string, cfg *Config) error {
	if cfg == nil {
		return errors.New("config: nil configuration")
	}
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return fmt.Errorf("config: create directory: %w", err)
	}
	raw, err := json.MarshalIndent(cfg, "", "  ")
	if err != nil {
		return fmt.Errorf("config: encode: %w", err)
	}
	raw = append(raw, '\n')

	tmp, err := os.CreateTemp(dir, ".abp-dns-config-*")
	if err != nil {
		return fmt.Errorf("config: create temporary file: %w", err)
	}
	tmpName := tmp.Name()
	defer os.Remove(tmpName)
	if err := tmp.Chmod(0o600); err != nil {
		tmp.Close()
		return fmt.Errorf("config: chmod temporary file: %w", err)
	}
	if _, err := tmp.Write(raw); err != nil {
		tmp.Close()
		return fmt.Errorf("config: write temporary file: %w", err)
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		return fmt.Errorf("config: sync temporary file: %w", err)
	}
	if err := tmp.Close(); err != nil {
		return fmt.Errorf("config: close temporary file: %w", err)
	}
	if err := os.Rename(tmpName, path); err != nil {
		return fmt.Errorf("config: replace %s: %w", path, err)
	}
	return nil
}

// ValidateDNS checks the editable DNS settings against the same constraints as
// the bootstrap CLI: at least one upstream, bounded groups, a known mode and
// addresses that cannot point back at the local resolver.
func ValidateDNS(d DNS) error {
	if len(d.Upstream) == 0 {
		return errors.New("config: at least one upstream DNS is required")
	}
	switch d.UpstreamMode {
	case "", ModeLoadBalance, ModeParallel, ModeFastestAddr:
	default:
		return fmt.Errorf("config: unknown upstream mode %q", d.UpstreamMode)
	}
	switch d.BlockMode {
	case "", BlockModeIP, BlockModeNXDOMAIN:
	default:
		return fmt.Errorf("config: unknown block mode %q", d.BlockMode)
	}
	for kind, servers := range [][]string{d.Upstream, d.Bootstrap, d.Fallback} {
		if len(servers) > 8 {
			return errors.New("config: at most 8 DNS addresses per group")
		}
		for _, server := range servers {
			if !validDNSServer(server, kind == 1) {
				return fmt.Errorf("config: unsupported DNS address %q", server)
			}
		}
	}
	return nil
}

func validDNSServer(server string, bootstrap bool) bool {
	if len(server) == 0 || len(server) > 2048 || strings.ContainsAny(server, " \t\r\n\x00") {
		return false
	}
	host, port := server, "53"
	if strings.Contains(server, "://") {
		if bootstrap {
			return false
		}
		u, err := url.Parse(server)
		if err != nil || u.User != nil || u.Fragment != "" || u.Opaque != "" || u.Hostname() == "" {
			return false
		}
		if u.Scheme != "https" && u.Scheme != "tls" {
			return false
		}
		if u.Scheme == "tls" && (u.Path != "" || u.RawQuery != "") {
			return false
		}
		host, port = u.Hostname(), u.Port()
		if port == "" {
			if u.Scheme == "https" {
				port = "443"
			} else {
				port = "853"
			}
		}
	} else if _, err := netip.ParseAddr(server); err != nil {
		var splitErr error
		host, port, splitErr = net.SplitHostPort(server)
		if splitErr != nil {
			return false
		}
	}
	n, err := strconv.Atoi(port)
	if err != nil || n < 1 || n > 65535 {
		return false
	}
	ip, err := netip.ParseAddr(host)
	if err == nil {
		if ip.IsUnspecified() || ip.IsMulticast() || ip.Zone() != "" {
			return false
		}
		if ip.Unmap().IsLoopback() {
			return false
		}
		return true
	}
	if bootstrap || !strings.Contains(server, "://") || len(host) > 253 || !strings.Contains(host, ".") {
		return false
	}
	for _, label := range strings.Split(host, ".") {
		if label == "" || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return false
		}
		for _, c := range label {
			if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-') {
				return false
			}
		}
	}
	return true
}

// FilterSource returns the local file a subscription is loaded from. Local
// URLs (absolute paths) are used verbatim; remote URLs are read from the
// download cache.
func (c *Config) FilterSource(f FilterList) string {
	if strings.HasPrefix(f.URL, "/") {
		return f.URL
	}
	return filepath.Join(c.CacheDir, fmt.Sprintf("filter-%d.txt", f.ID))
}

// QueryLogUpdate carries optional query log settings.
type QueryLogUpdate struct {
	Enabled           *bool
	Interval          *uint64
	AnonymizeClientIP *bool
	Ignored           *[]string
	Size              *int
}

// Store owns the configuration, the currently installed rule engine and the
// atomic save/reload cycle. It is safe for concurrent use.
type Store struct {
	mu       sync.RWMutex
	path     string
	cfg      Config
	engine   *rules.Engine
	rules    int
	onEngine func(*rules.Engine)
}

// Open loads path (or creates the default configuration when it is missing),
// builds the initial rule engine and returns a store. onEngine may be nil; it
// is called whenever a new engine becomes active.
func Open(path string, onEngine func(*rules.Engine)) (*Store, error) {
	cfg, existed, err := Load(path)
	if err != nil {
		return nil, err
	}
	s := &Store{path: path, cfg: cfg, onEngine: onEngine}
	if !existed {
		if err := Save(path, &cfg); err != nil {
			return nil, err
		}
	}
	engine, count, err := buildEngine(&cfg)
	if err != nil {
		return nil, err
	}
	s.cfg = cfg
	s.engine = engine
	s.rules = count
	return s, nil
}

// Path reports the configuration file path.
func (s *Store) Path() string {
	if s == nil {
		return ""
	}
	return s.path
}

// SetEngineSink installs the callback used to publish rebuilt engines.
func (s *Store) SetEngineSink(fn func(*rules.Engine)) {
	if s == nil {
		return
	}
	s.mu.Lock()
	s.onEngine = fn
	s.mu.Unlock()
}

// Snapshot returns a deep copy of the current configuration.
func (s *Store) Snapshot() Config {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.cfg.Clone()
}

// Engine returns the currently active rule engine (nil when filtering is
// disabled).
func (s *Store) Engine() *rules.Engine {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.engine
}

// RuleCount reports the number of rules in the active engine.
func (s *Store) RuleCount() int {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.rules
}

// Update applies fn to a copy of the configuration, rebuilds the rule engine
// from the local rule caches, saves the configuration atomically and finally
// swaps the engine. A failure at any step leaves the previous state active.
func (s *Store) Update(fn func(*Config) error) error {
	if s == nil {
		return errors.New("config: nil store")
	}
	if fn == nil {
		return errors.New("config: nil update")
	}
	s.mu.Lock()
	defer s.mu.Unlock()

	next := s.cfg.Clone()
	if err := fn(&next); err != nil {
		return err
	}
	Normalize(&next)
	engine, count, err := buildEngine(&next)
	if err != nil {
		return err
	}
	if err := Save(s.path, &next); err != nil {
		return err
	}
	s.cfg = next
	s.engine = engine
	s.rules = count
	if s.onEngine != nil {
		s.onEngine(engine)
	}
	return nil
}

// SetDNS validates and stores the DNS settings.
func (s *Store) SetDNS(d DNS) error {
	return s.Update(func(c *Config) error {
		if d.ListenUDP == "" {
			d.ListenUDP = c.DNS.ListenUDP
		}
		if err := ValidateDNS(d); err != nil {
			return err
		}
		c.DNS = d
		return nil
	})
}

// SetFilteringEnabled toggles filtering.
func (s *Store) SetFilteringEnabled(enabled bool) error {
	return s.Update(func(c *Config) error {
		c.FilteringEnabled = enabled
		return nil
	})
}

// AddFilter appends a subscription list and returns it.
func (s *Store) AddFilter(name, rawURL string, whitelist bool) (FilterList, error) {
	var added FilterList
	err := s.Update(func(c *Config) error {
		list := &c.Filters
		if whitelist {
			list = &c.WhitelistFilters
		}
		for _, f := range *list {
			if f.URL == rawURL {
				return ErrFilterExists
			}
		}
		added = FilterList{
			ID:      nextFilterID(c),
			Name:    name,
			URL:     rawURL,
			Enabled: true,
		}
		*list = append(*list, added)
		return nil
	})
	return added, err
}

// RemoveFilter deletes a subscription list by URL.
func (s *Store) RemoveFilter(rawURL string, whitelist bool) error {
	return s.Update(func(c *Config) error {
		list := &c.Filters
		if whitelist {
			list = &c.WhitelistFilters
		}
		for i, f := range *list {
			if f.URL == rawURL {
				*list = append((*list)[:i], (*list)[i+1:]...)
				return nil
			}
		}
		return ErrFilterNotFound
	})
}

// FilterUpdate carries optional filter metadata changes.
type FilterUpdate struct {
	Name    string
	URL     string
	Enabled *bool
}

// UpdateFilter changes the metadata of the entry identified by rawURL.
func (s *Store) UpdateFilter(rawURL string, whitelist bool, update FilterUpdate) error {
	return s.Update(func(c *Config) error {
		list := &c.Filters
		if whitelist {
			list = &c.WhitelistFilters
		}
		index := -1
		for i, f := range *list {
			if f.URL == rawURL {
				index = i
				break
			}
		}
		if index < 0 {
			return ErrFilterNotFound
		}
		entry := (*list)[index]
		if update.Name != "" {
			entry.Name = update.Name
		}
		if update.URL != "" && update.URL != rawURL {
			for i, f := range *list {
				if i != index && f.URL == update.URL {
					return ErrFilterExists
				}
			}
			entry.URL = update.URL
		}
		if update.Enabled != nil {
			entry.Enabled = *update.Enabled
		}
		(*list)[index] = entry
		return nil
	})
}

// SetUserRules replaces the personal rule lines.
func (s *Store) SetUserRules(lines []string) error {
	return s.Update(func(c *Config) error {
		if lines == nil {
			lines = []string{}
		}
		c.UserRules = append([]string(nil), lines...)
		return nil
	})
}

// SetQueryLog updates query log settings.
func (s *Store) SetQueryLog(update QueryLogUpdate) error {
	return s.Update(func(c *Config) error {
		if update.Enabled != nil {
			c.QueryLog.Enabled = *update.Enabled
		}
		if update.Interval != nil {
			c.QueryLog.Interval = *update.Interval
		}
		if update.AnonymizeClientIP != nil {
			c.QueryLog.AnonymizeClientIP = *update.AnonymizeClientIP
		}
		if update.Ignored != nil {
			c.QueryLog.Ignored = append([]string(nil), (*update.Ignored)...)
		}
		if update.Size != nil && *update.Size > 0 {
			c.QueryLog.Size = *update.Size
		}
		return nil
	})
}

// RefreshFilters records the refresh time of enabled lists and reloads their
// rules. It returns the number of refreshed lists.
func (s *Store) RefreshFilters(whitelist bool) (int, error) {
	updated := 0
	err := s.Update(func(c *Config) error {
		updated = 0
		target := &c.Filters
		if whitelist {
			target = &c.WhitelistFilters
		}
		now := time.Now().UTC().Truncate(time.Second)
		for i := range *target {
			if !(*target)[i].Enabled {
				continue
			}
			if _, err := os.Stat(c.FilterSource((*target)[i])); err != nil {
				continue
			}
			(*target)[i].LastUpdated = now
			updated++
		}
		return nil
	})
	return updated, err
}

func nextFilterID(c *Config) int64 {
	var max int64
	for _, f := range c.Filters {
		if f.ID > max {
			max = f.ID
		}
	}
	for _, f := range c.WhitelistFilters {
		if f.ID > max {
			max = f.ID
		}
	}
	if max < 1000 {
		max = 1000
	}
	return max + 1
}

// buildEngine creates a fresh engine from the local rule caches and updates
// the persisted RulesCount of every loaded list. Filtering disabled yields a
// nil engine, which the DNS server interprets as "no filtering".
func buildEngine(c *Config) (*rules.Engine, int, error) {
	if c == nil {
		return nil, 0, errors.New("config: nil configuration")
	}
	if !c.FilteringEnabled {
		return nil, 0, nil
	}
	engine := rules.New()

	for i := range c.Filters {
		loadList(c, engine, &c.Filters[i], false)
	}
	for i := range c.WhitelistFilters {
		loadList(c, engine, &c.WhitelistFilters[i], true)
	}

	if len(c.UserRules) > 0 {
		source := strings.Join(c.UserRules, "\n")
		if _, err := engine.LoadList("personal", true, strings.NewReader(source)); err != nil {
			return nil, 0, fmt.Errorf("config: load personal rules: %w", err)
		}
	}
	return engine, engine.Len(), nil
}

func loadList(c *Config, engine *rules.Engine, list *FilterList, whitelist bool) {
	if !list.Enabled {
		return
	}
	source := c.FilterSource(*list)
	f, err := os.Open(source)
	if err != nil {
		return
	}
	defer f.Close()

	listID := strconv.FormatInt(list.ID, 10)
	var stats rules.LoadStats
	if whitelist {
		stats, err = loadAllowList(engine, listID, f)
	} else {
		stats, err = engine.LoadList(listID, false, f)
	}
	if err != nil {
		return
	}
	list.RulesCount = stats.Added
}

// loadAllowList loads a whitelist subscription. Whitelist lists contain the
// domains to allow, so every non-comment line is turned into an exception
// rule unless it already is one.
func loadAllowList(engine *rules.Engine, listID string, r io.Reader) (rules.LoadStats, error) {
	stats := rules.LoadStats{}
	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 64*1024), 1024*1024)
	for sc.Scan() {
		line := strings.TrimSpace(strings.TrimPrefix(sc.Text(), "\ufeff"))
		stats.Lines++
		if line == "" || strings.HasPrefix(line, "!") || strings.HasPrefix(line, "#") {
			stats.Skipped++
			continue
		}
		if !strings.HasPrefix(line, "@@") {
			line = "@@" + line
		}
		if engine.AddRule(listID, false, line) {
			stats.Added++
		} else {
			stats.Skipped++
		}
	}
	if err := sc.Err(); err != nil {
		return stats, fmt.Errorf("config: scan whitelist %q: %w", listID, err)
	}
	return stats, nil
}
