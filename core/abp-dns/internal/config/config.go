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
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/fetcher"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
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
	BlockModeRefused        = "refused"
	AAAAPolicyOff           = "off"
	AAAAPolicyIPv4Preferred = "ipv4_preferred"
	AAAAPolicyNoDataAll     = "nodata_all"
)

// DNS holds the listener and resolver settings.
type DNS struct {
	ListenUDP string `json:"listen_udp"`
	ListenTCP string `json:"listen_tcp,omitempty"`
	// Listen6 optionally adds an IPv6 UDP/TCP listener (for example
	// [::1]:5591) that the IPv6 DNS redirect targets. A missing IPv6 stack
	// only produces a warning; IPv4 service keeps running.
	Listen6 string `json:"listen6,omitempty"`
	// BlockDoHCanary answers NXDOMAIN for the well-known DoH canary names.
	// Off by default: it can disable Firefox DoH and iCloud Private Relay.
	BlockDoHCanary bool     `json:"block_doh_canary,omitempty"`
	Upstream       []string `json:"upstream_dns"`
	Bootstrap      []string `json:"bootstrap_dns"`
	Fallback       []string `json:"fallback_dns"`
	UpstreamMode   string   `json:"upstream_mode"`
	BlockMode      string   `json:"block_mode,omitempty"`
	// AAAAPolicy controls pure-DNS AAAA handling without touching ip6tables.
	// Supported values: "" / "off" (default), "ipv4_preferred" (returns empty
	// authoritative NOERROR only when an A record exists, preserving pure IPv6
	// hosts), and "nodata_all" (suppresses all non-blocked, non-NAT64 AAAA).
	AAAAPolicy string `json:"aaaa_policy,omitempty"`
	CacheSize      int      `json:"cache_size,omitempty"`
	// OptimisticCache keeps serving expired cache entries for a short grace
	// window while refreshing them in the background. Missing defaults to
	// enabled; set it to false to disable.
	OptimisticCache *bool `json:"optimistic_cache,omitempty"`
}

// OptimisticCacheEnabled reports whether the optimistic cache is active. A
// missing setting means enabled.
func (d DNS) OptimisticCacheEnabled() bool {
	return d.OptimisticCache == nil || *d.OptimisticCache
}

// FilterList is the metadata of one subscription list.
type FilterList struct {
	ID           int64     `json:"id"`
	Name         string    `json:"name"`
	URL          string    `json:"url"`
	Enabled      bool      `json:"enabled"`
	RulesCount   int       `json:"rules_count"`
	LastUpdated  time.Time `json:"last_updated"`
	ETag         string    `json:"etag,omitempty"`
	LastModified string    `json:"last_modified,omitempty"`
	// Status is the outcome of the last load attempt ("ok", "cache_missing"
	// or "parse_error"). It is runtime state only: the JSON tag keeps it out
	// of abp-dns.json so the on-disk schema stays unchanged, and it is empty
	// for disabled lists and while filtering is off.
	Status string `json:"-"`
	// DuplicateRules is the count of rules in this list skipped as duplicates
	// of already-loaded rules during the last engine build (runtime only).
	DuplicateRules int `json:"-"`
}

// Load status values reported per subscription list. RulesCount of a list
// that is not FilterStatusOK is zero, so a stale count from an earlier load
// is never reported as if the subscription were active.
const (
	FilterStatusOK           = "ok"
	FilterStatusCacheMissing = "cache_missing"
	FilterStatusParseError   = "parse_error"
)

// QueryLog holds the query log settings exposed through the control API.
type QueryLog struct {
	Enabled           bool     `json:"enabled"`
	Interval          uint64   `json:"interval"`
	AnonymizeClientIP bool     `json:"anonymize_client_ip"`
	Ignored           []string `json:"ignored"`
	Size              int      `json:"size"`
}

// Subscription list kinds.
const (
	ListBlock   = "block"
	ListAllow   = "allow"
	ListRewrite = "rewrite"
	// ListAll is accepted only by refresh operations to update every list kind
	// concurrently with a single engine rebuild.
	ListAll = "all"
)

// Config is the on-disk configuration.
type Config struct {
	Version          int          `json:"version"`
	DNS              DNS          `json:"dns"`
	FilteringEnabled bool         `json:"filtering_enabled"`
	Filters          []FilterList `json:"filters"`
	WhitelistFilters []FilterList        `json:"whitelist_filters"`
	RewriteFilters   []FilterList        `json:"rewrite_filters"`
	UserRules        []string            `json:"user_rules"`
	AppRules         map[string][]string `json:"app_rules,omitempty"`
	AppRulePackages  map[string]string   `json:"app_rule_packages,omitempty"`
	QueryLog         QueryLog            `json:"querylog"`
	ControlListen    string       `json:"control_listen"`
	CacheDir         string       `json:"cache_dir"`
}

// Errors returned by filter mutations.
var (
	ErrFilterNotFound = errors.New("config: filter was not found")
	ErrFilterExists   = errors.New("config: filter URL already exists")
	ErrNoCredentials  = errors.New("config: credentials required")
	ErrNoFetcher      = errors.New("config: subscription fetcher is not configured")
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
		RewriteFilters:   []FilterList{},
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
	if c.DNS.AAAAPolicy == "" {
		c.DNS.AAAAPolicy = AAAAPolicyOff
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
	if c.RewriteFilters == nil {
		c.RewriteFilters = []FilterList{}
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
	if c.DNS.OptimisticCache != nil {
		enabled := *c.DNS.OptimisticCache
		out.DNS.OptimisticCache = &enabled
	}
	out.Filters = make([]FilterList, len(c.Filters))
	copy(out.Filters, c.Filters)
	out.WhitelistFilters = make([]FilterList, len(c.WhitelistFilters))
	copy(out.WhitelistFilters, c.WhitelistFilters)
	out.RewriteFilters = make([]FilterList, len(c.RewriteFilters))
	copy(out.RewriteFilters, c.RewriteFilters)
	out.UserRules = cloneStrings(c.UserRules)
	if len(c.AppRules) > 0 {
		out.AppRules = make(map[string][]string, len(c.AppRules))
		for k, v := range c.AppRules {
			out.AppRules[k] = cloneStrings(v)
		}
	}
	if len(c.AppRulePackages) > 0 {
		out.AppRulePackages = make(map[string]string, len(c.AppRulePackages))
		for k, v := range c.AppRulePackages {
			out.AppRulePackages[k] = v
		}
	}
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
	case "", BlockModeIP, BlockModeNXDOMAIN, BlockModeRefused:
	default:
		return fmt.Errorf("config: unknown block mode %q", d.BlockMode)
	}
	switch d.AAAAPolicy {
	case "", AAAAPolicyOff, AAAAPolicyIPv4Preferred, AAAAPolicyNoDataAll:
	default:
		return fmt.Errorf("config: unknown aaaa policy %q", d.AAAAPolicy)
	}
	for kind, servers := range [][]string{d.Upstream, d.Bootstrap, d.Fallback} {
		if len(servers) > 8 {
			return errors.New("config: at most 8 DNS addresses per group")
		}
		defaultUpstreams := 0
		for _, server := range servers {
			if !validDNSServerForGroup(server, kind == 0, kind == 1) {
				return fmt.Errorf("config: unsupported DNS address %q", server)
			}
			if kind == 0 {
				if _, _, _, isScoped, err := upstream.ParseDomainSpec(server); err == nil && !isScoped {
					defaultUpstreams++
				}
			}
		}
		if kind == 0 && defaultUpstreams == 0 {
			return errors.New("config: at least one default (unscoped) upstream DNS is required")
		}
	}
	return nil
}

func validDNSServer(server string, bootstrap bool) bool {
	return validDNSServerForGroup(server, !bootstrap, bootstrap)
}

func validDNSServerForGroup(server string, allowScoped, bootstrap bool) bool {
	if len(server) == 0 || len(server) > 2048 || strings.ContainsAny(server, " \t\r\n\x00") {
		return false
	}
	if _, _, endpoint, isScoped, err := upstream.ParseDomainSpec(server); err != nil {
		return false
	} else if isScoped {
		if !allowScoped || bootstrap {
			return false
		}
		server = endpoint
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

// IsRemoteURL reports whether rawURL addresses a remote subscription. Local
// lists are stored as absolute paths.
func IsRemoteURL(rawURL string) bool {
	return !strings.HasPrefix(rawURL, "/")
}

// SubscriptionFetcher downloads one remote subscription into dest atomically.
// It is implemented by internal/fetcher; tests may substitute a fake.
type SubscriptionFetcher interface {
	Download(ctx context.Context, rawURL, dest string) (int64, error)
}

type conditionalSubscriptionFetcher interface {
	DownloadConditional(ctx context.Context, rawURL, dest string, validators fetcher.Validators) (fetcher.DownloadResult, error)
}

// Store owns the configuration, the currently installed rule engine and the
// atomic save/reload cycle. It is safe for concurrent use.
type Store struct {
	mu        sync.RWMutex
	refreshMu sync.Mutex
	path      string
	cfg       Config
	engine    *rules.Engine
	rules     int
	// rev counts committed configuration/engine changes. Reload uses it to
	// detect a concurrent Update that installed a newer state while the new
	// engine was compiling, so the stale disk snapshot is never applied.
	rev      uint64
	onEngine func(*rules.Engine)
	fetcher       SubscriptionFetcher
	customFetcher bool
}

// Open loads path (or creates the default configuration when it is missing),
// builds the initial rule engine and returns a store. onEngine may be nil; it
// is called whenever a new engine becomes active.
func Open(path string, onEngine func(*rules.Engine)) (*Store, error) {
	cfg, existed, err := Load(path)
	if err != nil {
		return nil, err
	}
	s := &Store{
		path:     path,
		cfg:      cfg,
		onEngine: onEngine,
		// Remote subscriptions resolve their host names through the bootstrap
		// servers stored at startup (empty selects the public defaults).
		fetcher: fetcher.New(fetcher.Options{Bootstrap: cfg.DNS.Bootstrap}),
	}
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

// SetFetcher replaces the subscription downloader. Tests use it to run
// completely offline; the default is internal/fetcher with the production
// https-only policy.
func (s *Store) SetFetcher(f SubscriptionFetcher) {
	if s == nil {
		return
	}
	s.mu.Lock()
	s.fetcher = f
	s.customFetcher = true
	s.mu.Unlock()
}

func equalBootstrapServers(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

func (s *Store) syncFetcherBootstrapLocked(prevBootstrap []string) {
	if s.customFetcher || equalBootstrapServers(prevBootstrap, s.cfg.DNS.Bootstrap) {
		return
	}
	s.fetcher = fetcher.New(fetcher.Options{Bootstrap: s.cfg.DNS.Bootstrap})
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
	prevBootstrap := s.cfg.DNS.Bootstrap
	s.cfg = next
	s.engine = engine
	s.rules = count
	s.syncFetcherBootstrapLocked(prevBootstrap)
	s.rev++
	if s.onEngine != nil {
		s.onEngine(engine)
	}
	return nil
}

// updateMetadataOnly persists non-rule metadata updates (such as LastUpdated
// timestamps and HTTP validators after a 304 Not Modified refresh) without
// rebuilding or swapping the active rule engine.
func (s *Store) updateMetadataOnly(fn func(*Config) error) error {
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
	if err := Save(s.path, &next); err != nil {
		return err
	}
	s.cfg = next
	s.rev++
	return nil
}

// Reload re-reads the configuration file from disk and rebuilds the rule
// engine from the local rule caches (filter files) and user rules. It is the
// SIGHUP/POST /api/v1/reload path and never touches the running DNS listeners.
//
// The new engine compiles into a fresh Engine while the previous one keeps
// serving queries; only a successful build is published atomically through the
// engine sink. A parse or load failure returns an error and leaves the current
// engine in place, so a broken configuration cannot cause downtime.
func (s *Store) Reload() (int, error) {
	if s == nil {
		return 0, errors.New("config: nil store")
	}
	s.mu.RLock()
	path := s.path
	startRev := s.rev
	s.mu.RUnlock()

	cfg, existed, err := Load(path)
	if err != nil {
		return 0, err
	}
	if !existed {
		return 0, fmt.Errorf("config: reload %s: file does not exist", path)
	}
	// Compile without holding Store.mu so running queries and read-only API
	// calls are never blocked behind a large rule set.
	engine, count, err := buildEngine(&cfg)
	if err != nil {
		return 0, err
	}

	s.mu.Lock()
	if s.rev != startRev {
		// A concurrent Update installed a newer state while the engine was
		// compiling. Applying this stale disk snapshot would roll it back.
		current := s.rules
		s.mu.Unlock()
		return current, nil
	}
	prevBootstrap := s.cfg.DNS.Bootstrap
	s.cfg = cfg
	s.engine = engine
	s.rules = count
	s.syncFetcherBootstrapLocked(prevBootstrap)
	s.rev++
	if s.onEngine != nil {
		s.onEngine(engine)
	}
	s.mu.Unlock()
	return count, nil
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

func filterSlice(c *Config, kind string) (*[]FilterList, error) {
	switch kind {
	case "", ListBlock:
		return &c.Filters, nil
	case ListAllow:
		return &c.WhitelistFilters, nil
	case ListRewrite:
		return &c.RewriteFilters, nil
	default:
		return nil, fmt.Errorf("config: unknown filter list kind %q", kind)
	}
}

func kindFromWhitelist(whitelist bool) string {
	if whitelist {
		return ListAllow
	}
	return ListBlock
}

// AddFilter appends a block or allow subscription list and returns it.
func (s *Store) AddFilter(name, rawURL string, whitelist bool) (FilterList, error) {
	return s.AddFilterKind(name, rawURL, kindFromWhitelist(whitelist))
}

// AddFilterKind appends a subscription list of kind ("block", "allow", "rewrite").
func (s *Store) AddFilterKind(name, rawURL, kind string) (FilterList, error) {
	var added FilterList
	err := s.Update(func(c *Config) error {
		list, err := filterSlice(c, kind)
		if err != nil {
			return err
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
		if !IsRemoteURL(rawURL) {
			if info, statErr := os.Stat(rawURL); statErr == nil && !info.IsDir() {
				added.LastUpdated = time.Now().UTC().Truncate(time.Second)
			}
		}
		*list = append(*list, added)
		return nil
	})
	if err != nil {
		return FilterList{}, err
	}
	return s.filterByID(added.ID), nil
}

// RemoveFilter deletes a block or allow subscription list by URL.
func (s *Store) RemoveFilter(rawURL string, whitelist bool) error {
	return s.RemoveFilterKind(rawURL, kindFromWhitelist(whitelist))
}

// RemoveFilterKind deletes a subscription list of kind by URL.
func (s *Store) RemoveFilterKind(rawURL, kind string) error {
	return s.Update(func(c *Config) error {
		list, err := filterSlice(c, kind)
		if err != nil {
			return err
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
	return s.UpdateFilterKind(rawURL, kindFromWhitelist(whitelist), update)
}

// UpdateFilterKind changes the metadata of an entry in the specified list kind.
func (s *Store) UpdateFilterKind(rawURL, kind string, update FilterUpdate) error {
	return s.Update(func(c *Config) error {
		list, err := filterSlice(c, kind)
		if err != nil {
			return err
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
			entry.ETag = ""
			entry.LastModified = ""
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

const maxTrackedAppRuleUIDs = 64

// NormalizeAppPackageKey validates and normalizes an Android app binding key
// to "<userId>:<packageName>" (matching scripts/app-filter.sh). A bare package
// name defaults to user 0.
func NormalizeAppPackageKey(raw string) (string, bool) {
	s := strings.TrimSpace(raw)
	if s == "" || len(s) > 265 {
		return "", false
	}
	userStr := "0"
	pkg := s
	if idx := strings.IndexByte(s, ':'); idx >= 0 {
		userStr = s[:idx]
		pkg = s[idx+1:]
		if userStr == "" || len(userStr) > 5 {
			return "", false
		}
		if len(userStr) > 1 && userStr[0] == '0' {
			return "", false
		}
		u, err := strconv.Atoi(userStr)
		if err != nil || u < 0 || u > 21473 {
			return "", false
		}
	}
	if len(userStr)+1+len(pkg) > 265 {
		return "", false
	}
	if !isValidAndroidPackageName(pkg) {
		return "", false
	}
	return userStr + ":" + pkg, true
}

func isValidAndroidPackageName(pkg string) bool {
	if pkg == "" || !strings.Contains(pkg, ".") {
		return false
	}
	parts := strings.Split(pkg, ".")
	if len(parts) < 2 {
		return false
	}
	for _, part := range parts {
		if len(part) == 0 {
			return false
		}
		first := part[0]
		if !((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z')) {
			return false
		}
		for i := 1; i < len(part); i++ {
			ch := part[i]
			if !((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == '_') {
				return false
			}
		}
	}
	return true
}

// SetAppRules replaces the per-app DNS override rule lines for one Android UID.
// An empty slice deletes the UID's override entry cleanly.
func (s *Store) SetAppRules(uid uint32, lines []string) error {
	return s.SetAppRulesWithPackage(uid, "", lines)
}

// SetAppRulesWithPackage replaces the per-app DNS override rule lines for one
// Android UID and optionally binds the UID to a "<userId>:<packageName>" key so
// boot/restore rebinding can follow the app across reinstalls and ROM restores.
func (s *Store) SetAppRulesWithPackage(uid uint32, pkg string, lines []string) error {
	if uid == 0 {
		return errors.New("config: app uid must be positive")
	}
	normalizedPkg := ""
	if trimmedPkg := strings.TrimSpace(pkg); trimmedPkg != "" {
		expectedUser := strconv.FormatUint(uint64(uid/100000), 10)
		if !strings.Contains(trimmedPkg, ":") {
			trimmedPkg = expectedUser + ":" + trimmedPkg
		}
		var ok bool
		normalizedPkg, ok = NormalizeAppPackageKey(trimmedPkg)
		if !ok {
			return fmt.Errorf("config: invalid app package binding %q", pkg)
		}
		if !strings.HasPrefix(normalizedPkg, expectedUser+":") {
			return fmt.Errorf("config: app package user mismatch for uid %d (%q)", uid, pkg)
		}
	}
	cleaned := make([]string, 0, len(lines))
	for _, raw := range lines {
		line := strings.TrimSpace(raw)
		if line != "" {
			cleaned = append(cleaned, line)
		}
	}
	key := strconv.FormatUint(uint64(uid), 10)
	return s.Update(func(c *Config) error {
		if len(cleaned) == 0 {
			delete(c.AppRules, key)
			if len(c.AppRules) == 0 {
				c.AppRules = nil
			}
			delete(c.AppRulePackages, key)
			if len(c.AppRulePackages) == 0 {
				c.AppRulePackages = nil
			}
			return nil
		}
		if c.AppRules == nil {
			c.AppRules = make(map[string][]string)
		}
		if _, exists := c.AppRules[key]; !exists && len(c.AppRules) >= maxTrackedAppRuleUIDs {
			return fmt.Errorf("config: at most %d apps can carry per-app rules", maxTrackedAppRuleUIDs)
		}
		c.AppRules[key] = cleaned
		if normalizedPkg != "" {
			if c.AppRulePackages == nil {
				c.AppRulePackages = make(map[string]string)
			}
			c.AppRulePackages[key] = normalizedPkg
		}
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

// RefreshReport summarizes one subscription refresh run.
type RefreshReport struct {
	// Updated counts the subscriptions whose cache file was refreshed or
	// confirmed unchanged (304 Not Modified) in this run.
	Updated int
	// NotModified counts the subset of Updated subscriptions whose upstream
	// answered 304 Not Modified, avoiding re-download and unnecessary rebuilds.
	NotModified int
	// Failures maps the subscription URL to the download error. Lists that
	// failed keep their previous cache file and stay active.
	Failures map[string]string
}

// AddRemoteFilter registers a remote block/allow subscription.
func (s *Store) AddRemoteFilter(ctx context.Context, name, rawURL string, whitelist bool) (FilterList, error) {
	return s.AddRemoteFilterKind(ctx, name, rawURL, kindFromWhitelist(whitelist))
}

// AddRemoteFilterKind registers a remote subscription of kind ("block", "allow", "rewrite"),
// downloads the first copy into the cache and rebuilds the rule engine.
func (s *Store) AddRemoteFilterKind(ctx context.Context, name, rawURL, kind string) (FilterList, error) {
	if s == nil {
		return FilterList{}, errors.New("config: nil store")
	}
	s.refreshMu.Lock()
	defer s.refreshMu.Unlock()

	if s.filterURLExistsKind(rawURL, kind) {
		return FilterList{}, ErrFilterExists
	}
	s.mu.RLock()
	f := s.fetcher
	cacheDir := s.cfg.CacheDir
	id := nextFilterID(&s.cfg)
	s.mu.RUnlock()

	if f == nil {
		return FilterList{}, ErrNoFetcher
	}
	dest := filepath.Join(cacheDir, fmt.Sprintf("filter-%d.txt", id))
	var validators fetcher.Validators
	if cf, ok := f.(conditionalSubscriptionFetcher); ok {
		res, err := cf.DownloadConditional(ctx, rawURL, dest, fetcher.Validators{})
		if err != nil {
			return FilterList{}, err
		}
		validators.ETag = res.ETag
		validators.LastModified = res.LastModified
	} else {
		if _, err := f.Download(ctx, rawURL, dest); err != nil {
			return FilterList{}, err
		}
	}

	now := time.Now().UTC().Truncate(time.Second)
	var added FilterList
	err := s.Update(func(c *Config) error {
		list, err := filterSlice(c, kind)
		if err != nil {
			return err
		}
		for _, item := range *list {
			if item.URL == rawURL {
				return ErrFilterExists
			}
			if item.ID == id {
				return fmt.Errorf("config: filter id %d is already in use", id)
			}
		}
		added = FilterList{
			ID:           id,
			Name:         name,
			URL:          rawURL,
			Enabled:      true,
			LastUpdated:  now,
			ETag:         validators.ETag,
			LastModified: validators.LastModified,
		}
		*list = append(*list, added)
		return nil
	})
	if err != nil {
		// Nothing references the download, do not leave it behind.
		_ = os.Remove(dest)
		return FilterList{}, err
	}
	return s.filterByID(added.ID), nil
}

func (s *Store) filterURLExistsKind(rawURL, kind string) bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	list, err := filterSlice(&s.cfg, kind)
	if err != nil {
		return false
	}
	for _, f := range *list {
		if f.URL == rawURL {
			return true
		}
	}
	return false
}

func (s *Store) filterByID(id int64) FilterList {
	snap := s.Snapshot()
	all := make([]FilterList, 0, len(snap.Filters)+len(snap.WhitelistFilters)+len(snap.RewriteFilters))
	all = append(all, snap.Filters...)
	all = append(all, snap.WhitelistFilters...)
	all = append(all, snap.RewriteFilters...)
	for _, f := range all {
		if f.ID == id {
			return f
		}
	}
	return FilterList{}
}

// RefreshRemote downloads every enabled block/allow subscription and atomically
// swaps in a freshly built rule engine afterwards.
func (s *Store) RefreshRemote(ctx context.Context, whitelist bool, concurrency int) (RefreshReport, error) {
	return s.RefreshRemoteKind(ctx, kindFromWhitelist(whitelist), concurrency)
}

func refreshKinds(kind string) ([]string, error) {
	switch kind {
	case "", ListBlock:
		return []string{ListBlock}, nil
	case ListAllow:
		return []string{ListAllow}, nil
	case ListRewrite:
		return []string{ListRewrite}, nil
	case ListAll:
		return []string{ListBlock, ListAllow, ListRewrite}, nil
	default:
		return nil, fmt.Errorf("config: unknown filter list kind %q", kind)
	}
}

// RefreshRemoteKind downloads every enabled subscription of kind ("block",
// "allow", "rewrite", or "all") and atomically swaps in a freshly built rule
// engine afterwards.
func (s *Store) RefreshRemoteKind(ctx context.Context, kind string, concurrency int) (RefreshReport, error) {
	if s == nil {
		return RefreshReport{}, errors.New("config: nil store")
	}
	kinds, err := refreshKinds(kind)
	if err != nil {
		return RefreshReport{}, err
	}
	return s.RefreshRemoteKinds(ctx, kinds, concurrency)
}

// RefreshRemoteKinds downloads every enabled subscription across kinds
// concurrently and performs a single Store.Update / engine rebuild afterwards.
func (s *Store) RefreshRemoteKinds(ctx context.Context, kinds []string, concurrency int) (RefreshReport, error) {
	if s == nil {
		return RefreshReport{}, errors.New("config: nil store")
	}
	if len(kinds) == 0 {
		return RefreshReport{}, errors.New("config: at least one filter list kind is required")
	}
	if concurrency <= 0 {
		concurrency = 4
	}

	normalized := make([]string, 0, len(kinds))
	seen := make(map[string]bool, len(kinds))
	for _, k := range kinds {
		canonical := k
		if canonical == "" {
			canonical = ListBlock
		}
		if canonical != ListBlock && canonical != ListAllow && canonical != ListRewrite {
			return RefreshReport{}, fmt.Errorf("config: unknown filter list kind %q", k)
		}
		if !seen[canonical] {
			seen[canonical] = true
			normalized = append(normalized, canonical)
		}
	}

	s.refreshMu.Lock()
	defer s.refreshMu.Unlock()

	snap := s.Snapshot()
	s.mu.RLock()
	f := s.fetcher
	s.mu.RUnlock()

	type refreshTarget struct {
		kind string
		list FilterList
	}
	type refreshKey struct {
		kind string
		id   int64
	}

	var targets []refreshTarget
	for _, k := range normalized {
		targetPtr, err := filterSlice(&snap, k)
		if err != nil {
			return RefreshReport{}, err
		}
		for _, list := range *targetPtr {
			targets = append(targets, refreshTarget{kind: k, list: list})
		}
	}

	type refreshOutcome struct {
		changed      bool
		etag         string
		lastModified string
	}

	report := RefreshReport{Failures: make(map[string]string)}
	outcomes := make(map[refreshKey]refreshOutcome)
	anyChanged := false
	var (
		mu  sync.Mutex
		wg  sync.WaitGroup
		sem = make(chan struct{}, concurrency)
	)
	recordUpdated := func(kind string, id int64, outcome refreshOutcome) {
		mu.Lock()
		report.Updated++
		if outcome.changed {
			anyChanged = true
		} else {
			report.NotModified++
		}
		outcomes[refreshKey{kind: kind, id: id}] = outcome
		mu.Unlock()
	}
	recordFailure := func(url string, err error) {
		mu.Lock()
		report.Failures[url] = err.Error()
		mu.Unlock()
	}

	for _, item := range targets {
		list := item.list
		if !list.Enabled {
			continue
		}
		if !IsRemoteURL(list.URL) {
			info, err := os.Stat(list.URL)
			if err != nil {
				recordFailure(list.URL, err)
				continue
			}
			if info.IsDir() {
				recordFailure(list.URL, fmt.Errorf("local filter path is a directory"))
				continue
			}
			recordUpdated(item.kind, list.ID, refreshOutcome{changed: true})
			continue
		}
		if f == nil {
			recordFailure(list.URL, ErrNoFetcher)
			continue
		}
		wg.Add(1)
		sem <- struct{}{}
		go func(item refreshTarget) {
			defer wg.Done()
			defer func() { <-sem }()
			dest := snap.FilterSource(item.list)
			if cf, ok := f.(conditionalSubscriptionFetcher); ok {
				var validators fetcher.Validators
				if item.list.Status == FilterStatusOK {
					validators = fetcher.Validators{
						ETag:         item.list.ETag,
						LastModified: item.list.LastModified,
					}
				}
				res, err := cf.DownloadConditional(ctx, item.list.URL, dest, validators)
				if err != nil {
					recordFailure(item.list.URL, err)
					return
				}
				recordUpdated(item.kind, item.list.ID, refreshOutcome{
					changed:      !res.NotModified || item.list.Status != FilterStatusOK,
					etag:         res.ETag,
					lastModified: res.LastModified,
				})
				return
			}
			if _, err := f.Download(ctx, item.list.URL, dest); err != nil {
				recordFailure(item.list.URL, err)
				return
			}
			recordUpdated(item.kind, item.list.ID, refreshOutcome{changed: true})
		}(item)
	}
	wg.Wait()

	if report.Updated == 0 {
		return report, nil
	}
	now := time.Now().UTC().Truncate(time.Second)
	applyMeta := func(c *Config) error {
		for _, k := range normalized {
			lists, sliceErr := filterSlice(c, k)
			if sliceErr != nil {
				return sliceErr
			}
			for i := range *lists {
				if out, ok := outcomes[refreshKey{kind: k, id: (*lists)[i].ID}]; ok {
					(*lists)[i].LastUpdated = now
					if IsRemoteURL((*lists)[i].URL) {
						(*lists)[i].ETag = out.etag
						(*lists)[i].LastModified = out.lastModified
					}
				}
			}
		}
		return nil
	}
	var err error
	if anyChanged {
		err = s.Update(applyMeta)
	} else {
		err = s.updateMetadataOnly(applyMeta)
	}
	if err != nil {
		return report, err
	}
	return report, nil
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
	for _, f := range c.RewriteFilters {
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
		// No engine is active, so a per-list load status would claim rules
		// that are not filtering anything.
		for i := range c.Filters {
			c.Filters[i].Status = ""
			c.Filters[i].DuplicateRules = 0
		}
		for i := range c.WhitelistFilters {
			c.WhitelistFilters[i].Status = ""
			c.WhitelistFilters[i].DuplicateRules = 0
		}
		for i := range c.RewriteFilters {
			c.RewriteFilters[i].Status = ""
			c.RewriteFilters[i].DuplicateRules = 0
		}
		return nil, 0, nil
	}
	engine := rules.New()

	for i := range c.Filters {
		loadList(c, engine, &c.Filters[i], ListBlock)
	}
	for i := range c.WhitelistFilters {
		loadList(c, engine, &c.WhitelistFilters[i], ListAllow)
	}
	for i := range c.RewriteFilters {
		loadList(c, engine, &c.RewriteFilters[i], ListRewrite)
	}

	if len(c.UserRules) > 0 {
		source := strings.Join(c.UserRules, "\n")
		if _, err := engine.LoadList("personal", true, strings.NewReader(source)); err != nil {
			return nil, 0, fmt.Errorf("config: load personal rules: %w", err)
		}
	}
	for uidStr, lines := range c.AppRules {
		parsed, err := strconv.ParseUint(strings.TrimSpace(uidStr), 10, 32)
		if err != nil || parsed == 0 || len(lines) == 0 {
			continue
		}
		engine.LoadUIDLines(uint32(parsed), "app:"+strconv.FormatUint(parsed, 10), lines)
	}
	return engine, engine.Len(), nil
}

// loadList loads one subscription file into engine and records what actually
// happened. A list that cannot be read or parsed reports zero rules and a
// status instead of the count of a previous, no longer active load.
func loadList(c *Config, engine *rules.Engine, list *FilterList, kind string) {
	if !list.Enabled {
		list.Status = ""
		list.DuplicateRules = 0
		return
	}
	source := c.FilterSource(*list)
	f, err := os.Open(source)
	if err != nil {
		list.RulesCount = 0
		list.DuplicateRules = 0
		list.Status = FilterStatusCacheMissing
		log.Printf("WARN: filter %d: cannot open %s: %v", list.ID, source, err)
		return
	}
	defer f.Close()

	listID := strconv.FormatInt(list.ID, 10)
	var stats rules.LoadStats
	switch kind {
	case ListAllow:
		stats, err = loadAllowList(engine, listID, f)
	case ListRewrite:
		stats, err = engine.LoadRewriteList(listID, f)
	default:
		stats, err = engine.LoadList(listID, isPersonalFilterURL(list.URL), f)
	}
	if err != nil {
		list.RulesCount = 0
		list.DuplicateRules = 0
		list.Status = FilterStatusParseError
		log.Printf("WARN: filter %d: cannot parse %s: %v", list.ID, source, err)
		return
	}
	list.RulesCount = stats.Added
	list.DuplicateRules = stats.Duplicates
	list.Status = FilterStatusOK
}

func isPersonalFilterURL(rawURL string) bool {
	u := strings.TrimSpace(filepath.ToSlash(rawURL))
	return strings.HasPrefix(u, "/") && strings.HasSuffix(u, "/adblock-pro-user-rules.txt")
}

// loadAllowList loads a whitelist subscription. Whitelist lists contain the
// domains to allow, so every non-comment line is turned into an exception
// rule unless it already is one.
func loadAllowList(engine *rules.Engine, listID string, r io.Reader) (rules.LoadStats, error) {
	stats := rules.LoadStats{}
	beforeDup := engine.DuplicateCount()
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
	stats.Duplicates = engine.DuplicateCount() - beforeDup
	if err := sc.Err(); err != nil {
		return stats, fmt.Errorf("config: scan whitelist %q: %w", listID, err)
	}
	return stats, nil
}
