// Package upstream implements DNS upstream transports (UDP, TCP, DoT, DoH)
// with load balancing, parallel/fastest racing, fallback and a bounded LRU
// response cache.
package upstream

import (
	"bytes"
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptrace"
	"net/netip"
	"net/url"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/bootstrap"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/socketmark"
)

// Mode selects how multiple upstream servers are used.
type Mode string

const (
	// ModeLoadBalance sends each query to the next upstream (round robin).
	ModeLoadBalance Mode = "load_balance"
	// ModeParallel queries all upstreams and returns the first valid reply.
	ModeParallel Mode = "parallel"
	// ModeFastestAddr queries all upstreams and prefers the first reply that
	// carries answer records (appropriate for address lookups).
	ModeFastestAddr Mode = "fastest_addr"
)

// ParseMode normalizes a mode name. The empty string selects load_balance.
func ParseMode(s string) (Mode, error) {
	switch strings.ToLower(strings.ReplaceAll(strings.TrimSpace(s), "-", "_")) {
	case "", string(ModeLoadBalance):
		return ModeLoadBalance, nil
	case string(ModeParallel):
		return ModeParallel, nil
	case string(ModeFastestAddr):
		return ModeFastestAddr, nil
	}
	return "", fmt.Errorf("upstream: unknown mode %q", s)
}

// Config configures a Client.
type Config struct {
	// Mode defaults to ModeLoadBalance.
	Mode Mode
	// Servers is a list of upstream endpoints. Supported forms:
	//   host[:port]        UDP (port 53)
	//   udp://host[:port]  UDP
	//   tcp://host[:port]  TCP
	//   tls://host[:port]  DNS over TLS (port 853)
	//   https://host/path  DNS over HTTPS (path defaults to /dns-query)
	Servers []string
	// Fallback is used when every primary server fails.
	Fallback []string
	// Timeout bounds a single upstream exchange. Defaults to 5s.
	Timeout time.Duration
	// HedgeDelay bounds how long load_balance waits on the primary endpoint
	// before hedging a parallel query to the next healthy peer. 0 uses
	// defaultHedgeDelay (400ms); negative disables hedging.
	HedgeDelay time.Duration
	// CacheSize is the number of cached responses. 0 selects the default
	// (4096), a negative value disables caching.
	CacheSize int
	// CacheMaxTTL caps how long responses may stay cached. Defaults to 1h.
	CacheMaxTTL time.Duration
	// OptimisticCache serves expired cache entries (TTL lowered to 5s) while
	// a single background lookup refreshes them. Missing means enabled.
	OptimisticCache *bool
	// OptimisticGrace bounds how long an expired entry may still be served.
	// Defaults to 24h.
	OptimisticGrace time.Duration
	// Bootstrap lists the plain-IP DNS servers used to resolve DoT/DoH host
	// names. Empty selects 223.5.5.5:53 and 119.29.29.29:53. The system
	// resolver is never used, because the module redirects port 53 to itself.
	Bootstrap []string
	// TLSConfig is used for DoT and (unless HTTPClient is set) DoH.
	TLSConfig *tls.Config
	// HTTPClient overrides the client used for DoH. Useful for tests.
	HTTPClient *http.Client
	// SocketMark is the SO_MARK applied to every outgoing resolver socket so
	// per-app policy routing lets the resolver's own upstream bypass the
	// takeover. 0 disables it.
	SocketMark int

	// resolver is built once in New when an encrypted endpoint needs it.
	resolver *bootstrap.Resolver
}

// Client is a concurrency-safe DNS upstream client.
type Client struct {
	mode               Mode
	servers            []*endpoint
	domainRoutes       []domainRoute
	unqualifiedServers []*endpoint
	scopedEndpoints    []*endpoint
	fallbacks          []*endpoint
	timeout    time.Duration
	hedgeDelay time.Duration
	cache      *Cache
	next      atomic.Uint64
	closed    atomic.Bool

	optimistic bool
	grace      time.Duration
	bgCtx      context.Context
	bgCancel   context.CancelFunc
	bgWG       sync.WaitGroup
	// resolver, when set, resolves encrypted endpoint host names through the
	// bootstrap servers. ResetNetwork flushes its cached addresses.
	resolver *bootstrap.Resolver
	// refreshMu guards the single-flight keys and the refresh breaker state.
	refreshMu  sync.Mutex
	refreshing map[cacheKey]struct{}
	// refreshQ is the bounded queue drained by the fixed refresh worker pool.
	// A full queue drops the refresh instead of growing goroutines, so a weak
	// or offline network cannot turn a burst of expired names into an
	// unbounded upstream storm, and Exchange never waits on it.
	refreshQ chan *dns.Msg
	// failures counts consecutive upstream errors; once it reaches
	// refreshFailLimit the breaker pauses background refreshes for
	// refreshCooldown. Any successful exchange clears it again.
	failures      int
	cooldownUntil time.Time
	// healMu guards automatic connection self-heal state. It is a leaf lock
	// and is never held while closing idle pools or flushing bootstrap cache.
	healMu       sync.Mutex
	connFailures int
	lastAutoHeal time.Time
	// now overrides time.Now in tests; nil uses time.Now.
	now        func() time.Time
	socketMark int
	ipProbe    func(ctx context.Context, ip netip.Addr) (time.Duration, bool)
	rttCache   *ipRTTCache
	closeOnce  sync.Once
	// inflightMu coalesces concurrent cache-miss queries for the same question
	// so cold starts and network switches send one upstream query instead of N.
	inflightMu sync.Mutex
	inflight   map[cacheKey]*inflightCall
}

type domainRoute struct {
	domain    string
	endpoints []*endpoint
}

type inflightCall struct {
	done    chan struct{}
	waiters int
	resp    *dns.Msg
	err     error
}

// ErrClosed is returned after Close.
var ErrClosed = errors.New("upstream: client closed")

// ErrNoPlainEndpoint is returned by ExchangePlain when no plaintext upstream
// is configured.
var ErrNoPlainEndpoint = errors.New("upstream: no plaintext upstream configured")

const (
	defaultCacheSize       = 4096
	defaultOptimisticGrace = 24 * time.Hour
	// refreshWorkers is the fixed background refresh pool size.
	refreshWorkers = 6
	// refreshQueueSize bounds the pending refresh queue. Extra refreshes are
	// dropped: a stale answer is already on the wire, and the next query for
	// the name retries the refresh.
	refreshQueueSize = 64
	// refreshFailLimit is the number of consecutive upstream failures that
	// trips the refresh breaker.
	refreshFailLimit = 5
	// refreshCooldown is how long the tripped breaker pauses refreshes. After
	// the cooldown one failed refresh trips it again, so an offline device
	// probes upstream at most once per cooldown instead of every query.
	refreshCooldown = 30 * time.Second
	// refreshTimeout bounds one background refresh. It is shorter than the
	// interactive timeout: a stale answer is already on the wire, so a slow
	// refresh must not hold a worker slot for the whole request budget.
	refreshTimeout = 3 * time.Second
	// autoHealFailThreshold is the number of consecutive connection errors
	// that triggers a lightweight network self-heal (drop idle pools + flush
	// bootstrap cache) without clearing the DNS response cache.
	autoHealFailThreshold = 2
	// autoHealCooldown debounces automatic self-heals so sustained weak or
	// offline networks cannot trigger repeated pool/bootstrap thrashing.
	autoHealCooldown = 3 * time.Second
	// endpointPenaltyDuration briefly deprioritizes an endpoint in
	// load_balance mode after a connection error so subsequent queries prefer
	// healthy peers instead of repeatedly hitting a dead socket.
	endpointPenaltyDuration = 10 * time.Second
	// defaultHedgeDelay is how long load_balance waits on the primary upstream
	// before racing a second healthy peer in parallel to hide packet loss and
	// stalled sockets on weak mobile networks.
	defaultHedgeDelay = 400 * time.Millisecond
	// ewmaLatencySpreadThreshold is the minimum EWMA latency gap between the
	// fastest and slowest healthy peers before load_balance routes traffic to
	// lower-latency peers instead of round-robin.
	ewmaLatencySpreadThreshold = 15 * time.Millisecond
	// ewmaProbeInterval lets one in every N load_balance queries use round-robin
	// order so a slower peer is periodically re-measured and can reclaim traffic
	// once its latency recovers.
	ewmaProbeInterval = 16
	// dotMaxIdleConns and dotIdleTTL bound the per-endpoint DoT idle pool so
	// warm DoT queries reuse TLS connections without keeping dead mobile NAT
	// sockets open indefinitely.
	dotMaxIdleConns = 4
	dotIdleTTL      = 25 * time.Second
)

// EndpointHealth is a read-only snapshot of one primary upstream's live health
// and EWMA latency, exposed on /api/v1/status.
type EndpointHealth struct {
	Server    string `json:"server"`
	AvgMS     int64  `json:"avg_ms"`
	Successes uint64 `json:"successes"`
	Failures  uint64 `json:"failures"`
	Penalized bool   `json:"penalized"`
}

// New creates a Client from cfg.
func New(cfg Config) (*Client, error) {
	if len(cfg.Servers) == 0 {
		return nil, errors.New("upstream: no servers configured")
	}
	mode := cfg.Mode
	if mode == "" {
		mode = ModeLoadBalance
	}
	switch mode {
	case ModeLoadBalance, ModeParallel, ModeFastestAddr:
	default:
		return nil, fmt.Errorf("upstream: unknown mode %q", mode)
	}
	timeout := cfg.Timeout
	if timeout <= 0 {
		timeout = 5 * time.Second
	}
	optimistic := true
	if cfg.OptimisticCache != nil {
		optimistic = *cfg.OptimisticCache
	}
	grace := cfg.OptimisticGrace
	if grace <= 0 {
		grace = defaultOptimisticGrace
	}

	hedgeDelay := cfg.HedgeDelay
	if hedgeDelay == 0 {
		hedgeDelay = defaultHedgeDelay
	}
	if hedgeDelay > 0 && timeout > 0 && hedgeDelay > timeout/2 {
		hedgeDelay = timeout / 2
	}

	c := &Client{
		mode:       mode,
		timeout:    timeout,
		hedgeDelay: hedgeDelay,
		optimistic: optimistic,
		grace:      grace,
		socketMark: cfg.SocketMark,
		refreshing: make(map[cacheKey]struct{}),
		refreshQ:   make(chan *dns.Msg, refreshQueueSize),
	}
	if mode == ModeFastestAddr {
		c.rttCache = newIPRTTCache()
	}
	c.bgCtx, c.bgCancel = context.WithCancel(context.Background())
	if needsBootstrap(cfg.Servers, cfg.Fallback) {
		cfg.resolver = bootstrap.New(cfg.Bootstrap, timeout)
		cfg.resolver.SetSocketMark(cfg.SocketMark)
	}
	c.resolver = cfg.resolver
	routeMap := make(map[string][]*endpoint)
	for _, raw := range cfg.Servers {
		domains, unqualifiedOnly, target, isScoped, parseErr := ParseDomainSpec(raw)
		if parseErr != nil {
			return nil, parseErr
		}
		ep, err := newEndpoint(target, cfg, timeout)
		if err != nil {
			return nil, err
		}
		ep.raw = strings.TrimSpace(raw)
		if !isScoped {
			c.servers = append(c.servers, ep)
			continue
		}
		c.scopedEndpoints = append(c.scopedEndpoints, ep)
		if unqualifiedOnly {
			c.unqualifiedServers = append(c.unqualifiedServers, ep)
			continue
		}
		for _, domain := range domains {
			routeMap[domain] = append(routeMap[domain], ep)
		}
	}
	if len(c.servers) == 0 {
		return nil, errors.New("upstream: at least one unscoped default server is required")
	}
	if len(routeMap) > 0 {
		c.domainRoutes = make([]domainRoute, 0, len(routeMap))
		for domain, eps := range routeMap {
			c.domainRoutes = append(c.domainRoutes, domainRoute{domain: domain, endpoints: eps})
		}
		// Sort longest domain first so the first match during lookup is the longest suffix match.
		sort.Slice(c.domainRoutes, func(i, j int) bool {
			if len(c.domainRoutes[i].domain) != len(c.domainRoutes[j].domain) {
				return len(c.domainRoutes[i].domain) > len(c.domainRoutes[j].domain)
			}
			return c.domainRoutes[i].domain < c.domainRoutes[j].domain
		})
	}
	for _, raw := range cfg.Fallback {
		ep, err := newEndpoint(raw, cfg, timeout)
		if err != nil {
			return nil, err
		}
		c.fallbacks = append(c.fallbacks, ep)
	}

	switch {
	case cfg.CacheSize < 0:
		// caching disabled
	case cfg.CacheSize == 0:
		c.cache = NewCache(defaultCacheSize, effectiveMaxTTL(cfg.CacheMaxTTL))
	default:
		c.cache = NewCache(cfg.CacheSize, effectiveMaxTTL(cfg.CacheMaxTTL))
	}
	// Stale serving is the only producer of refresh jobs.
	if c.cache != nil && c.optimistic {
		for i := 0; i < refreshWorkers; i++ {
			c.bgWG.Add(1)
			go c.refreshWorker()
		}
	}
	return c, nil
}

func effectiveMaxTTL(d time.Duration) time.Duration {
	if d <= 0 {
		return time.Hour
	}
	return d
}

// ParseDomainSpec parses an AdGuard-style domain-scoped upstream specification:
// `[/dom1/dom2/]server` or `[//]server` (single-label unqualified hostnames).
// Unscoped servers (including bracketed IPv6 literals) return isScoped=false.
func ParseDomainSpec(raw string) (domains []string, unqualifiedOnly bool, server string, isScoped bool, err error) {
	trimmed := strings.TrimSpace(raw)
	if !strings.HasPrefix(trimmed, "[/") {
		return nil, false, trimmed, false, nil
	}
	if strings.HasPrefix(trimmed, "[//]") {
		server = strings.TrimSpace(trimmed[len("[//]"):])
		if server == "" {
			return nil, false, "", true, fmt.Errorf("upstream: empty server in unqualified domain rule %q", raw)
		}
		return nil, true, server, true, nil
	}
	end := strings.Index(trimmed[2:], "/]")
	if end <= 0 {
		return nil, false, "", true, fmt.Errorf("upstream: invalid domain-scoped rule %q", raw)
	}
	spec := trimmed[2 : 2+end]
	server = strings.TrimSpace(trimmed[2+end+2:])
	if server == "" {
		return nil, false, "", true, fmt.Errorf("upstream: empty server in domain-scoped rule %q", raw)
	}
	parts := strings.Split(spec, "/")
	seen := make(map[string]struct{}, len(parts))
	domains = make([]string, 0, len(parts))
	for _, part := range parts {
		norm, ok := normalizeScopedDomain(part)
		if !ok {
			return nil, false, "", true, fmt.Errorf("upstream: invalid domain %q in rule %q", part, raw)
		}
		if _, dup := seen[norm]; dup {
			continue
		}
		seen[norm] = struct{}{}
		domains = append(domains, norm)
	}
	return domains, false, server, true, nil
}

func normalizeScopedDomain(raw string) (string, bool) {
	d := strings.ToLower(strings.TrimSuffix(strings.TrimPrefix(strings.TrimSpace(raw), "*."), "."))
	if d == "" || len(d) > 253 {
		return "", false
	}
	for _, label := range strings.Split(d, ".") {
		if label == "" || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return "", false
		}
		for i := 0; i < len(label); i++ {
			c := label[i]
			if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-') {
				return "", false
			}
		}
	}
	return d, true
}

// needsBootstrap reports whether any endpoint carries a host name, which only
// DoT and DoH may do. Plain UDP/TCP upstreams are validated as literal IPs.
func needsBootstrap(groups ...[]string) bool {
	for _, group := range groups {
		for _, raw := range group {
			if _, _, target, isScoped, err := ParseDomainSpec(raw); err == nil && isScoped {
				raw = target
			}
			lower := strings.ToLower(strings.TrimSpace(raw))
			if strings.HasPrefix(lower, "https://") || strings.HasPrefix(lower, "tls://") {
				return true
			}
		}
	}
	return false
}

// Exchange resolves req, honoring the configured mode, fallback and cache.
func (c *Client) Exchange(ctx context.Context, req *dns.Msg) (*dns.Msg, error) {
	if c == nil {
		return nil, errors.New("upstream: nil client")
	}
	if req == nil || len(req.Question) == 0 {
		return nil, errors.New("upstream: request has no question")
	}
	if c.closed.Load() {
		return nil, ErrClosed
	}
	if c.cache != nil {
		var staleFallback *dns.Msg
		if msg, stale, shouldPrefetch, ok := c.cache.lookupWithPrefetch(req.Question[0], c.grace); ok {
			// The cached answer carries the transaction ID of the query that
			// populated it; DNS clients drop replies whose ID does not match.
			msg.Id = req.Id
			if !stale {
				if shouldPrefetch && c.optimistic {
					c.refresh(req)
				}
				return msg, nil
			}
			if c.optimistic {
				c.refresh(req)
				return msg, nil
			}
			// RFC 8767 serve-stale fallback: when optimistic caching is off,
			// still try upstream first, keeping the expired entry ready if
			// every upstream fails or returns SERVFAIL/REFUSED.
			staleFallback = msg
		}
		if err := ctx.Err(); err != nil {
			return nil, err
		}
		resp, err := c.exchangeCoalesced(ctx, req)
		if (err != nil || isRetryableRcode(resp)) && staleFallback != nil && ctx.Err() == nil {
			return staleFallback, nil
		}
		return resp, err
	}

	resp, err := c.query(ctx, req)
	if err != nil {
		// Foreground failures are the same offline signal as a failed
		// refresh: they must be able to trip the breaker too.
		c.recordFailure()
		return nil, err
	}
	c.recordSuccess()
	return resp, nil
}

// exchangeCoalesced collapses concurrent cache-miss lookups for the same DNS
// question into one upstream exchange. Followers wait on the leader's result,
// clone the response with their own transaction ID, and retry once if the
// leader's context was cancelled while the follower is still active.
func (c *Client) exchangeCoalesced(ctx context.Context, req *dns.Msg) (*dns.Msg, error) {
	key := keyFromQuestion(req.Question[0])
	for {
		c.inflightMu.Lock()
		if call, ok := c.inflight[key]; ok {
			call.waiters++
			c.inflightMu.Unlock()
			select {
			case <-call.done:
			case <-ctx.Done():
				return nil, ctx.Err()
			}
			if call.err != nil {
				// If the leader's caller cancelled, retry as a fresh leader
				// instead of failing still-active followers.
				if errors.Is(call.err, context.Canceled) && ctx.Err() == nil {
					continue
				}
				return nil, call.err
			}
			if call.resp == nil {
				return nil, errors.New("upstream: empty response")
			}
			clone := call.resp.Copy()
			clone.Id = req.Id
			return clone, nil
		}
		if c.inflight == nil {
			c.inflight = make(map[cacheKey]*inflightCall)
		}
		call := &inflightCall{done: make(chan struct{})}
		c.inflight[key] = call
		c.inflightMu.Unlock()

		var startGen uint64
		if c.cache != nil {
			startGen = c.cache.Generation()
		}
		resp, err := c.query(ctx, req)
		if err != nil {
			c.recordFailure()
		} else {
			c.recordSuccess()
			if c.cache != nil {
				if stored, genChanged := c.cache.PutIfGeneration(req.Question[0], resp, startGen); !genChanged && !stored && !isRetryableRcode(resp) {
					c.cache.Delete(req.Question[0])
				}
			}
		}
		// Remove from map first so no new followers can attach, then only pay
		// for a detached Copy() when at least one follower is actually waiting.
		c.inflightMu.Lock()
		hasWaiters := call.waiters > 0
		delete(c.inflight, key)
		c.inflightMu.Unlock()
		if hasWaiters && err == nil && resp != nil {
			call.resp = resp.Copy()
		}
		call.err = err
		close(call.done)

		if err != nil {
			return nil, err
		}
		return resp, nil
	}
}

// ExchangePlain resolves req through plaintext UDP/TCP endpoints only and
// bypasses the response cache. It exists for the RFC 7050 NAT64 prefix probe,
// which must work on an IPv6-only network where the configured DoH/DoT
// endpoints are unreachable.
func (c *Client) ExchangePlain(ctx context.Context, req *dns.Msg) (*dns.Msg, error) {
	if c == nil {
		return nil, errors.New("upstream: nil client")
	}
	if req == nil || len(req.Question) == 0 {
		return nil, errors.New("upstream: request has no question")
	}
	if c.closed.Load() {
		return nil, ErrClosed
	}
	eps := plainEndpoints(c.servers)
	if len(eps) == 0 {
		eps = plainEndpoints(c.fallbacks)
	}
	if len(eps) == 0 {
		return nil, ErrNoPlainEndpoint
	}
	resp, err := c.queryEndpoints(ctx, eps, req)
	if err != nil {
		return nil, err
	}
	if resp == nil {
		return nil, errors.New("upstream: empty response")
	}
	return resp, nil
}

// plainEndpoints keeps the endpoints that need no TLS and no bootstrap lookup.
func plainEndpoints(in []*endpoint) []*endpoint {
	out := make([]*endpoint, 0, len(in))
	for _, ep := range in {
		if ep.kind == endpointUDP || ep.kind == endpointTCP {
			out = append(out, ep)
		}
	}
	return out
}

// refresh queues at most one background refresh per cache key. Concurrent
// stale hits share the in-flight refresh instead of hammering the upstream.
// It never blocks: a full queue or an open breaker drops the refresh, and the
// stale answer stays on the wire.
func (c *Client) refresh(req *dns.Msg) {
	if c == nil || c.cache == nil || req == nil || len(req.Question) == 0 {
		return
	}
	key := keyFromQuestion(req.Question[0])
	c.refreshMu.Lock()
	defer c.refreshMu.Unlock()
	if c.closed.Load() || time.Now().Before(c.cooldownUntil) {
		return
	}
	if _, busy := c.refreshing[key]; busy {
		return
	}
	// The caller may reuse its request message once Exchange returns, so the
	// queued copy is private.
	select {
	case c.refreshQ <- req.Copy():
		c.refreshing[key] = struct{}{}
	default:
		// Queue full: drop this refresh.
	}
}

func (c *Client) refreshWorker() {
	defer c.bgWG.Done()
	for {
		select {
		case <-c.bgCtx.Done():
			return
		case req := <-c.refreshQ:
			c.runRefresh(req)
		}
	}
}

func (c *Client) runRefresh(req *dns.Msg) {
	q := req.Question[0]
	defer func() {
		c.refreshMu.Lock()
		delete(c.refreshing, keyFromQuestion(q))
		c.refreshMu.Unlock()
	}()
	ctx, cancel := context.WithTimeout(c.bgCtx, refreshTimeout)
	defer cancel()
	startGen := c.cache.Generation()
	resp, err := c.query(ctx, req)
	if err != nil || resp == nil {
		c.recordFailure()
		return
	}
	c.recordSuccess()
	if c.closed.Load() {
		return
	}
	if stored, genChanged := c.cache.PutIfGeneration(q, resp, startGen); !genChanged && !stored {
		// The refreshed answer is not cacheable (for example NXDOMAIN
		// without SOA); stop serving the outdated stale entry.
		c.cache.Delete(q)
	}
}

// recordFailure counts one upstream error and trips the breaker at the limit.
func (c *Client) recordFailure() {
	c.refreshMu.Lock()
	c.failures++
	if c.failures >= refreshFailLimit {
		c.cooldownUntil = time.Now().Add(refreshCooldown)
	}
	c.refreshMu.Unlock()
}

// recordSuccess clears the breaker: one answered query means the network is
// back, so refreshing may resume immediately instead of after the cooldown.
func (c *Client) recordSuccess() {
	c.refreshMu.Lock()
	c.failures = 0
	c.cooldownUntil = time.Time{}
	c.refreshMu.Unlock()
}

func (c *Client) routeQuery(req *dns.Msg) ([]*endpoint, bool) {
	if (len(c.domainRoutes) == 0 && len(c.unqualifiedServers) == 0) || req == nil || len(req.Question) == 0 {
		return c.servers, false
	}
	qname := strings.ToLower(strings.TrimSuffix(req.Question[0].Name, "."))
	if qname == "" {
		return c.servers, false
	}
	for _, route := range c.domainRoutes {
		if qname == route.domain || (len(qname) > len(route.domain) && strings.HasSuffix(qname, route.domain) && qname[len(qname)-len(route.domain)-1] == '.') {
			return route.endpoints, true
		}
	}
	if !strings.Contains(qname, ".") && len(c.unqualifiedServers) > 0 {
		return c.unqualifiedServers, true
	}
	return c.servers, false
}

func (c *Client) query(ctx context.Context, req *dns.Msg) (*dns.Msg, error) {
	endpoints, scoped := c.routeQuery(req)
	// Scoped split-DNS queries must not fall back to public fallbacks to avoid leaking internal names.
	allowFallback := !scoped && len(c.fallbacks) > 0
	primaryCtx := ctx
	var cancelPrimary context.CancelFunc
	if allowFallback {
		if budget, ok := splitDeadlineBudget(ctx); ok {
			primaryCtx, cancelPrimary = context.WithTimeout(ctx, budget)
		}
	}
	resp, err := c.queryEndpoints(primaryCtx, endpoints, req)
	if cancelPrimary != nil {
		cancelPrimary()
	}
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	if err == nil && resp != nil && !isRetryableRcode(resp) {
		return resp, nil
	}
	if !allowFallback {
		if err == nil && resp != nil {
			return resp, nil
		}
		return nil, err
	}
	fresp, ferr := c.queryEndpoints(ctx, c.fallbacks, req)
	if ferr == nil && fresp != nil && !isRetryableRcode(fresp) {
		return fresp, nil
	}
	if err == nil && resp != nil {
		return resp, nil
	}
	if ferr == nil && fresp != nil {
		return fresp, nil
	}
	return nil, fmt.Errorf("upstream: primary failed: %w; fallback failed: %w", err, ferr)
}

// splitDeadlineBudget reserves 35% of ctx's remaining deadline so a blackholed
// primary tier (or first hedged pair) cannot starve fallback/remaining peers.
func splitDeadlineBudget(ctx context.Context) (time.Duration, bool) {
	if ctx == nil {
		return 0, false
	}
	dl, ok := ctx.Deadline()
	if !ok {
		return 0, false
	}
	remaining := time.Until(dl)
	if remaining <= 100*time.Millisecond {
		return 0, false
	}
	return remaining * 65 / 100, true
}

// isRetryableRcode reports whether a DNS reply indicates a transient upstream
// failure (SERVFAIL or REFUSED) that another peer or fallback may resolve
// cleanly. Authoritative negative replies such as NXDOMAIN are never retried.
func isRetryableRcode(msg *dns.Msg) bool {
	if msg == nil {
		return false
	}
	return msg.Rcode == dns.RcodeServerFailure || msg.Rcode == dns.RcodeRefused
}

func (c *Client) queryEndpoints(ctx context.Context, eps []*endpoint, req *dns.Msg) (*dns.Msg, error) {
	if len(eps) == 0 {
		return nil, errors.New("upstream: no endpoints")
	}
	switch c.mode {
	case ModeParallel:
		return c.raceEndpoints(ctx, eps, req, false)
	case ModeFastestAddr:
		return c.fastestAddrQuery(ctx, eps, req)
	default:
		return c.loadBalance(ctx, eps, req)
	}
}

func (c *Client) currentTime() time.Time {
	if c != nil && c.now != nil {
		return c.now()
	}
	return time.Now()
}

// healNetwork drops idle upstream connections, clears endpoint failure
// penalties and flushes cached bootstrap addresses without touching the DNS
// response cache.
func (c *Client) healNetwork() {
	for _, ep := range c.servers {
		ep.resetConnections()
		ep.markHealthy()
	}
	for _, ep := range c.scopedEndpoints {
		ep.resetConnections()
		ep.markHealthy()
	}
	for _, ep := range c.fallbacks {
		ep.resetConnections()
		ep.markHealthy()
	}
	if c.resolver != nil {
		c.resolver.Flush()
	}
}

// recordConnFailure records one transport/connection failure and runs a
// debounced lightweight self-heal once consecutive failures reach
// autoHealFailThreshold. It reports whether a full healNetwork ran.
func (c *Client) recordConnFailure() bool {
	if c == nil || c.closed.Load() {
		return false
	}
	now := c.currentTime()
	shouldHeal := false
	c.healMu.Lock()
	c.connFailures++
	if c.connFailures >= autoHealFailThreshold &&
		(c.lastAutoHeal.IsZero() || now.Sub(c.lastAutoHeal) >= autoHealCooldown) {
		c.connFailures = 0
		c.lastAutoHeal = now
		shouldHeal = true
	}
	c.healMu.Unlock()
	if shouldHeal {
		c.healNetwork()
	}
	return shouldHeal
}

func (c *Client) recordConnSuccess() {
	if c == nil {
		return
	}
	c.healMu.Lock()
	c.connFailures = 0
	c.healMu.Unlock()
}

func (c *Client) exchangeEndpoint(ctx context.Context, ep *endpoint, req *dns.Msg) (*dns.Msg, error) {
	start := time.Now()
	resp, err := ep.exchange(ctx, req)
	if err != nil {
		if !errors.Is(err, context.Canceled) && (ctx == nil || !errors.Is(ctx.Err(), context.Canceled)) {
			ep.recordFailure()
		}
		if isConnError(err, ctx) {
			ep.markUnhealthy(c.currentTime())
			if !c.recordConnFailure() {
				// Evict stale keep-alive sockets on this endpoint immediately
				// even before the global self-heal threshold is reached or
				// while global self-heal is cooling down.
				ep.resetConnections()
			}
		}
		return nil, err
	}
	if resp != nil {
		if isRetryableRcode(resp) {
			// A fast SERVFAIL/REFUSED reply must penalize the peer instead of
			// rewarding it with low EWMA latency in load_balance selection.
			ep.recordFailure()
			ep.markUnhealthy(c.currentTime())
		} else {
			ep.recordSuccess(time.Since(start))
			ep.markHealthy()
			c.recordConnSuccess()
		}
	}
	return resp, nil
}

// Health returns a point-in-time health and latency snapshot for every primary
// and domain-scoped upstream server in configuration order.
func (c *Client) Health() []EndpointHealth {
	if c == nil || (len(c.servers) == 0 && len(c.scopedEndpoints) == 0) {
		return nil
	}
	now := c.currentTime()
	out := make([]EndpointHealth, 0, len(c.servers)+len(c.scopedEndpoints))
	for _, ep := range c.servers {
		out = append(out, ep.health(now))
	}
	for _, ep := range c.scopedEndpoints {
		out = append(out, ep.health(now))
	}
	return out
}

// isConnError reports whether err indicates a transport or connection failure
// (timeout, EOF, broken pipe, connection reset, dial/read/write error) rather
// than a caller cancellation or an application-level HTTP/DNS error.
func isConnError(err error, ctx context.Context) bool {
	if err == nil {
		return false
	}
	if errors.Is(err, context.Canceled) {
		return false
	}
	if ctx != nil && errors.Is(ctx.Err(), context.Canceled) {
		return false
	}
	if errors.Is(err, context.DeadlineExceeded) ||
		errors.Is(err, io.EOF) ||
		errors.Is(err, io.ErrUnexpectedEOF) {
		return true
	}
	var netErr net.Error
	if errors.As(err, &netErr) && netErr.Timeout() {
		return true
	}
	var opErr *net.OpError
	if errors.As(err, &opErr) {
		return true
	}
	msg := strings.ToLower(err.Error())
	return strings.Contains(msg, "broken pipe") ||
		strings.Contains(msg, "connection reset") ||
		strings.Contains(msg, "connection refused") ||
		strings.Contains(msg, "use of closed network connection") ||
		strings.Contains(msg, "unexpected eof") ||
		msg == "eof" ||
		strings.HasSuffix(msg, ": eof") ||
		strings.Contains(msg, "i/o timeout") ||
		strings.Contains(msg, "tls handshake timeout")
}

func orderHealthyByEWMA(healthy []*endpoint, seq uint64) {
	n := len(healthy)
	if n <= 1 {
		return
	}
	type scored struct {
		ep *endpoint
		us int64
	}
	items := make([]scored, n)
	hasUnmeasured := false
	minUS := int64(0)
	maxUS := int64(0)
	for i, ep := range healthy {
		us := ep.ewma()
		items[i] = scored{ep: ep, us: us}
		if us == 0 {
			hasUnmeasured = true
			continue
		}
		if minUS == 0 || us < minUS {
			minUS = us
		}
		if us > maxUS {
			maxUS = us
		}
	}
	if hasUnmeasured {
		// Probe unmeasured healthy peers first (preserving round-robin order)
		// so every upstream gets an initial latency measurement.
		sort.SliceStable(items, func(i, j int) bool {
			if items[i].us == 0 && items[j].us != 0 {
				return true
			}
			if items[i].us != 0 && items[j].us == 0 {
				return false
			}
			return items[i].us < items[j].us
		})
		for i, item := range items {
			healthy[i] = item.ep
		}
		return
	}
	if seq%ewmaProbeInterval == 0 {
		return
	}
	if maxUS-minUS < ewmaLatencySpreadThreshold.Microseconds() {
		return
	}
	sort.SliceStable(items, func(i, j int) bool {
		return items[i].us < items[j].us
	})
	for i, item := range items {
		healthy[i] = item.ep
	}
}

func (c *Client) loadBalance(ctx context.Context, eps []*endpoint, req *dns.Msg) (*dns.Msg, error) {
	seq := c.next.Add(1) - 1
	start := int(seq % uint64(len(eps)))
	now := c.currentTime()
	healthy := make([]*endpoint, 0, len(eps))
	var penalized []*endpoint
	for i := 0; i < len(eps); i++ {
		ep := eps[(start+i)%len(eps)]
		if len(eps) > 1 && ep.isPenalized(now) {
			penalized = append(penalized, ep)
			continue
		}
		healthy = append(healthy, ep)
	}
	orderHealthyByEWMA(healthy, seq)
	ordered := append(healthy, penalized...)

	var lastErr error
	var retryableResp *dns.Msg
	nextIdx := 0
	// Hedged fast failover: when at least two peers exist and the first does
	// not answer within hedgeDelay, race the second peer in parallel so one
	// dropped packet or stalled socket never blocks for the full timeout.
	if len(ordered) >= 2 && c.hedgeDelay > 0 {
		pairCtx := ctx
		var cancelPair context.CancelFunc
		if len(ordered) > 2 {
			if budget, ok := splitDeadlineBudget(ctx); ok {
				pairCtx, cancelPair = context.WithTimeout(ctx, budget)
			}
		}
		resp, err, tried := c.exchangeHedgedPair(pairCtx, ordered[0], ordered[1], req)
		if cancelPair != nil {
			cancelPair()
		}
		if err == nil && resp != nil {
			if !isRetryableRcode(resp) {
				return resp, nil
			}
			retryableResp = resp
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		lastErr = err
		nextIdx = tried
	}

	for i := nextIdx; i < len(ordered); i++ {
		resp, err := c.exchangeEndpoint(ctx, ordered[i], req)
		if err == nil && resp != nil {
			if !isRetryableRcode(resp) {
				return resp, nil
			}
			if retryableResp == nil {
				retryableResp = resp
			}
			continue
		}
		if err == nil {
			err = errors.New("empty response")
		}
		lastErr = err
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
	}
	if retryableResp != nil {
		return retryableResp, nil
	}
	return nil, fmt.Errorf("upstream: all servers failed: %w", lastErr)
}

func (c *Client) exchangeHedgedPair(ctx context.Context, primary, backup *endpoint, req *dns.Msg) (*dns.Msg, error, int) {
	hedgeCtx, cancel := context.WithCancel(ctx)
	defer cancel()

	ch0 := make(chan exchangeResult, 1)
	go func() {
		resp, err := c.exchangeEndpoint(hedgeCtx, primary, req)
		ch0 <- exchangeResult{resp: resp, err: err}
	}()

	timer := time.NewTimer(c.hedgeDelay)
	defer timer.Stop()

	select {
	case <-ctx.Done():
		return nil, ctx.Err(), 1
	case res := <-ch0:
		if res.err == nil && res.resp != nil {
			return res.resp, nil, 1
		}
		if res.err == nil {
			res.err = errors.New("empty response")
		}
		return nil, res.err, 1
	case <-timer.C:
	}

	ch1 := make(chan exchangeResult, 1)
	go func() {
		resp, err := c.exchangeEndpoint(hedgeCtx, backup, req)
		ch1 <- exchangeResult{resp: resp, err: err}
	}()

	var lastErr error
	var retryableResp *dns.Msg
	pending := 2
	c0, c1 := ch0, ch1
	for pending > 0 {
		select {
		case <-ctx.Done():
			return nil, ctx.Err(), 2
		case res := <-c0:
			c0 = nil
			pending--
			if res.err == nil && res.resp != nil {
				if !isRetryableRcode(res.resp) {
					return res.resp, nil, 2
				}
				if retryableResp == nil {
					retryableResp = res.resp
				}
				continue
			}
			if res.err != nil {
				lastErr = res.err
			} else {
				lastErr = errors.New("empty response")
			}
		case res := <-c1:
			c1 = nil
			pending--
			if res.err == nil && res.resp != nil {
				if !isRetryableRcode(res.resp) {
					return res.resp, nil, 2
				}
				if retryableResp == nil {
					retryableResp = res.resp
				}
				continue
			}
			if res.err != nil {
				lastErr = res.err
			} else {
				lastErr = errors.New("empty response")
			}
		}
	}
	if retryableResp != nil {
		return retryableResp, nil, 2
	}
	if lastErr == nil {
		lastErr = errors.New("no upstream response")
	}
	return nil, lastErr, 2
}

type exchangeResult struct {
	resp *dns.Msg
	err  error
}

func (c *Client) raceEndpoints(ctx context.Context, eps []*endpoint, req *dns.Msg, preferAnswers bool) (*dns.Msg, error) {
	raceCtx, cancel := context.WithCancel(ctx)
	defer cancel()

	ch := make(chan exchangeResult, len(eps))
	for _, ep := range eps {
		ep := ep
		go func() {
			resp, err := c.exchangeEndpoint(raceCtx, ep, req)
			ch <- exchangeResult{resp: resp, err: err}
		}()
	}

	var first *dns.Msg
	var retryableResp *dns.Msg
	var lastErr error
	for i := 0; i < len(eps); i++ {
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case res := <-ch:
			if res.err != nil || res.resp == nil {
				if res.err != nil {
					lastErr = res.err
				}
				continue
			}
			if isRetryableRcode(res.resp) {
				if retryableResp == nil {
					retryableResp = res.resp
				}
				continue
			}
			if !preferAnswers {
				return res.resp, nil
			}
			if first == nil {
				first = res.resp
			}
			if len(res.resp.Answer) > 0 {
				return res.resp, nil
			}
		}
	}
	if first != nil {
		return first, nil
	}
	if retryableResp != nil {
		return retryableResp, nil
	}
	if lastErr == nil {
		lastErr = errors.New("no upstream response")
	}
	return nil, fmt.Errorf("upstream: all servers failed: %w", lastErr)
}

func describeEndpoints(mode Mode, eps []*endpoint) string {
	if len(eps) == 0 {
		return ""
	}
	parts := make([]string, 0, len(eps))
	for _, ep := range eps {
		parts = append(parts, ep.raw)
	}
	return string(mode) + " " + strings.Join(parts, ",")
}

// Describe returns a short human-readable summary of the configured
// upstreams (mode and server addresses). It is used for diagnostics and fallback reporting.
func (c *Client) Describe() string {
	if c == nil || (len(c.servers) == 0 && len(c.scopedEndpoints) == 0) {
		return ""
	}
	if len(c.scopedEndpoints) == 0 {
		return describeEndpoints(c.mode, c.servers)
	}
	all := make([]*endpoint, 0, len(c.servers)+len(c.scopedEndpoints))
	all = append(all, c.servers...)
	all = append(all, c.scopedEndpoints...)
	return describeEndpoints(c.mode, all)
}

// DescribeForQuery returns the mode and upstream endpoints matching req so
// QueryLog entries attribute split-DNS domains without dumping unrelated routes.
func (c *Client) DescribeForQuery(req *dns.Msg) string {
	if c == nil {
		return ""
	}
	if len(c.domainRoutes) == 0 && len(c.unqualifiedServers) == 0 {
		return c.Describe()
	}
	eps, _ := c.routeQuery(req)
	return describeEndpoints(c.mode, eps)
}

// ClearCache drops all cached responses.
func (c *Client) ClearCache() {
	if c == nil || c.cache == nil {
		return
	}
	c.cache.Clear()
}

// ResetNetwork re-arms the client after a network switch (Wi-Fi <-> mobile,
// captive portal, VPN teardown). It releases pooled connections that belong to
// the previous network, invalidates cached answers and bootstrap addresses
// resolved there, and resets the background-refresh breaker so recovery is
// immediate instead of waiting for the cooldown.
//
// In-flight lookups keep using the connection they already established; only
// idle pool entries are dropped, so no query is interrupted.
func (c *Client) ResetNetwork() {
	if c == nil {
		return
	}
	c.healNetwork()
	if c.rttCache != nil {
		c.rttCache.Clear()
	}
	for _, ep := range c.servers {
		ep.resetStats()
	}
	for _, ep := range c.scopedEndpoints {
		ep.resetStats()
	}
	for _, ep := range c.fallbacks {
		ep.resetStats()
	}
	if c.cache != nil {
		c.cache.BumpGeneration()
	}
	c.refreshMu.Lock()
	c.failures = 0
	c.cooldownUntil = time.Time{}
	for key := range c.refreshing {
		delete(c.refreshing, key)
	}
	c.refreshMu.Unlock()
	c.healMu.Lock()
	c.connFailures = 0
	c.lastAutoHeal = time.Time{}
	c.healMu.Unlock()
}

// CacheLen reports the number of cached responses (0 when caching is off).
func (c *Client) CacheLen() int {
	if c == nil || c.cache == nil {
		return 0
	}
	return c.cache.Len()
}

// SaveCache persists a bounded warm-cache snapshot when caching is enabled.
func (c *Client) SaveCache(path string) error {
	if c == nil || c.cache == nil || c.closed.Load() {
		return nil
	}
	return c.cache.SaveToFile(path)
}

// LoadCache restores unexpired entries from a previous warm-cache snapshot.
func (c *Client) LoadCache(path string) int {
	if c == nil || c.cache == nil || c.closed.Load() {
		return 0
	}
	return c.cache.LoadFromFile(path)
}

// Close releases resources and waits for background optimistic refreshes to
// finish or be cancelled. The client must not be used afterwards.
func (c *Client) Close() error {
	if c == nil {
		return nil
	}
	c.closeOnce.Do(func() {
		c.refreshMu.Lock()
		c.closed.Store(true)
		c.refreshMu.Unlock()
		if c.bgCancel != nil {
			c.bgCancel()
		}
		c.bgWG.Wait()
		for _, ep := range c.servers {
			ep.closeConnections()
		}
		for _, ep := range c.scopedEndpoints {
			ep.closeConnections()
		}
		for _, ep := range c.fallbacks {
			ep.closeConnections()
		}
		c.ClearCache()
	})
	return nil
}

type endpointKind uint8

const (
	endpointUDP endpointKind = iota
	endpointTCP
	endpointTLS
	endpointHTTPS
)

type pooledTLSConn struct {
	conn   *dns.Conn
	idleAt time.Time
}

type endpoint struct {
	raw     string
	kind    endpointKind
	addr    string
	url     string
	timeout time.Duration
	udp           *dns.Client
	stream        *dns.Client
	httpClient    atomic.Pointer[http.Client]
	newHTTPClient func() *http.Client
	// dialer is the marked dialer of the endpoint (Control is nil when the
	// SO_MARK option is disabled).
	dialer *net.Dialer
	// dialContext resolves encrypted endpoint host names through the
	// bootstrap servers instead of the system resolver.
	dialContext func(ctx context.Context, network, address string) (net.Conn, error)
	tlsConfig   *tls.Config
	tlsPoolMu   sync.Mutex
	tlsPool     []pooledTLSConn
	tlsGen      uint64
	// unhealthyUntil stores a UnixNano deadline until which load_balance
	// deprioritizes this endpoint after a connection error.
	unhealthyUntil atomic.Int64
	statsMu        sync.Mutex
	ewmaMicros     int64
	successes      uint64
	failures       uint64
}

func (e *endpoint) recordSuccess(d time.Duration) {
	if e == nil {
		return
	}
	us := d.Microseconds()
	if us < 1 {
		us = 1
	}
	e.statsMu.Lock()
	e.successes++
	if e.ewmaMicros == 0 {
		e.ewmaMicros = us
	} else {
		e.ewmaMicros = (e.ewmaMicros*3 + us) / 4
	}
	e.statsMu.Unlock()
}

func (e *endpoint) ewma() int64 {
	if e == nil {
		return 0
	}
	e.statsMu.Lock()
	us := e.ewmaMicros
	e.statsMu.Unlock()
	return us
}

func (e *endpoint) resetStats() {
	if e == nil {
		return
	}
	e.statsMu.Lock()
	e.ewmaMicros = 0
	e.statsMu.Unlock()
}

func (e *endpoint) recordFailure() {
	if e == nil {
		return
	}
	e.statsMu.Lock()
	e.failures++
	e.statsMu.Unlock()
}

func (e *endpoint) health(now time.Time) EndpointHealth {
	e.statsMu.Lock()
	avgMS := (e.ewmaMicros + 500) / 1000
	successes := e.successes
	failures := e.failures
	e.statsMu.Unlock()
	return EndpointHealth{
		Server:    e.raw,
		AvgMS:     avgMS,
		Successes: successes,
		Failures:  failures,
		Penalized: e.isPenalized(now),
	}
}

func (e *endpoint) markUnhealthy(now time.Time) {
	if e == nil {
		return
	}
	e.unhealthyUntil.Store(now.Add(endpointPenaltyDuration).UnixNano())
}

func (e *endpoint) markHealthy() {
	if e == nil {
		return
	}
	e.unhealthyUntil.Store(0)
}

func (e *endpoint) isPenalized(now time.Time) bool {
	if e == nil {
		return false
	}
	until := e.unhealthyUntil.Load()
	return until > 0 && now.UnixNano() < until
}

// directDialer is the fallback for endpoints without a bootstrap resolver
// (plain IP literals never need one).
func directDialer(timeout time.Duration, mark int) func(context.Context, string, string) (net.Conn, error) {
	return (&net.Dialer{Timeout: timeout, Control: socketmark.Control(mark)}).DialContext
}

func (cfg Config) dialContext(timeout time.Duration) func(context.Context, string, string) (net.Conn, error) {
	if cfg.resolver != nil {
		return cfg.resolver.DialContext
	}
	return directDialer(timeout, cfg.SocketMark)
}

func newEndpoint(raw string, cfg Config, timeout time.Duration) (*endpoint, error) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return nil, errors.New("upstream: empty server address")
	}
	lower := strings.ToLower(raw)
	dialer := &net.Dialer{Timeout: timeout, Control: socketmark.Control(cfg.SocketMark)}

	switch {
	case strings.HasPrefix(lower, "https://"):
		u, err := url.Parse(raw)
		if err != nil {
			return nil, fmt.Errorf("upstream: invalid DoH URL %q: %w", raw, err)
		}
		if u.Path == "" || u.Path == "/" {
			u.Path = "/dns-query"
		}
		ep := &endpoint{raw: raw, kind: endpointHTTPS, url: u.String(), timeout: timeout, dialer: dialer}
		if cfg.HTTPClient != nil {
			ep.httpClient.Store(cfg.HTTPClient)
		} else {
			baseTLS := cloneTLSConfig(cfg.TLSConfig)
			dialCtx := cfg.dialContext(timeout)
			ep.newHTTPClient = func() *http.Client {
				return buildDoHClient(baseTLS, timeout, dialCtx)
			}
			ep.httpClient.Store(ep.newHTTPClient())
		}
		return ep, nil

	case strings.HasPrefix(lower, "tls://"):
		addr := ensurePort(raw[len("tls://"):], "853")
		tlsCfg := cloneTLSConfig(cfg.TLSConfig)
		if tlsCfg.ServerName == "" {
			host, _, err := net.SplitHostPort(addr)
			if err == nil && net.ParseIP(host) == nil {
				tlsCfg.ServerName = host
			}
		}
		return &endpoint{
			raw:         raw,
			kind:        endpointTLS,
			addr:        addr,
			timeout:     timeout,
			dialer:      dialer,
			tlsConfig:   tlsCfg,
			dialContext: cfg.dialContext(timeout),
		}, nil

	case strings.HasPrefix(lower, "tcp://"):
		return &endpoint{
			raw:     raw,
			kind:    endpointTCP,
			addr:    ensurePort(raw[len("tcp://"):], "53"),
			timeout: timeout,
			dialer:  dialer,
			stream:  &dns.Client{Net: "tcp", Timeout: timeout, Dialer: dialer},
		}, nil

	case strings.HasPrefix(lower, "udp://"):
		return newUDPEndpoint(raw, ensurePort(raw[len("udp://"):], "53"), timeout, dialer), nil

	case strings.Contains(raw, "://"):
		return nil, fmt.Errorf("upstream: unsupported scheme in %q", raw)

	default:
		return newUDPEndpoint(raw, ensurePort(raw, "53"), timeout, dialer), nil
	}
}

func newUDPEndpoint(raw, addr string, timeout time.Duration, dialer *net.Dialer) *endpoint {
	return &endpoint{
		raw:     raw,
		kind:    endpointUDP,
		addr:    addr,
		timeout: timeout,
		dialer:  dialer,
		udp:     &dns.Client{Net: "udp", Timeout: timeout, Dialer: dialer},
	}
}

func buildDoHClient(tlsCfg *tls.Config, timeout time.Duration, dialCtx func(context.Context, string, string) (net.Conn, error)) *http.Client {
	transport := &http.Transport{
		TLSClientConfig:     cloneTLSConfig(tlsCfg),
		ForceAttemptHTTP2:   true,
		MaxIdleConnsPerHost: 4,
		IdleConnTimeout:     30 * time.Second,
		TLSHandshakeTimeout: timeout,
		DialContext:         dialCtx,
		HTTP2: &http.HTTP2Config{
			// Health-check idle HTTP/2 sockets before mobile NAT silently drops
			// them, and close stale sockets cleanly within 30s to avoid Doze wakeups.
			SendPingTimeout:  15 * time.Second,
			PingTimeout:      3 * time.Second,
			WriteByteTimeout: timeout,
		},
	}
	return &http.Client{Transport: transport, Timeout: timeout}
}

// rotateHTTPClient atomically replaces the DoH http.Client with a fresh
// transport when rotating past a dead/switched network. Unlike
// CloseIdleConnections alone, rotating guarantees new queries and retries
// never multiplex back onto a zombie HTTP/2 socket that still has in-flight
// streams from other goroutines.
func (e *endpoint) rotateHTTPClient(failed *http.Client) {
	if e == nil {
		return
	}
	cur := e.httpClient.Load()
	if cur == nil {
		return
	}
	if failed != nil && cur != failed {
		return
	}
	if e.newHTTPClient == nil {
		cur.CloseIdleConnections()
		return
	}
	next := e.newHTTPClient()
	if e.httpClient.CompareAndSwap(cur, next) {
		cur.CloseIdleConnections()
	} else {
		next.CloseIdleConnections()
	}
}

// closeConnections releases idle pools during shutdown without allocating new transports.
func (e *endpoint) closeConnections() {
	if e == nil {
		return
	}
	if cur := e.httpClient.Load(); cur != nil {
		cur.CloseIdleConnections()
	}
	e.dropTLSConns()
}

// resetConnections drops idle keep-alive connections held by the endpoint
// (rotating DoH HTTP transport pools and closing pooled DoT TLS sockets) so
// the next exchange dials through the current network instead of a dead one.
func (e *endpoint) resetConnections() {
	if e == nil {
		return
	}
	e.rotateHTTPClient(nil)
	e.dropTLSConns()
}

func (e *endpoint) dropTLSConns() {
	e.tlsPoolMu.Lock()
	e.tlsGen++
	stale := e.tlsPool
	e.tlsPool = nil
	e.tlsPoolMu.Unlock()
	for _, p := range stale {
		_ = p.conn.Close()
	}
}

func (e *endpoint) takeTLSConn() (*dns.Conn, uint64) {
	now := time.Now()
	var expired []*dns.Conn
	var chosen *dns.Conn
	e.tlsPoolMu.Lock()
	gen := e.tlsGen
	for len(e.tlsPool) > 0 {
		last := e.tlsPool[len(e.tlsPool)-1]
		e.tlsPool = e.tlsPool[:len(e.tlsPool)-1]
		if now.Sub(last.idleAt) <= dotIdleTTL {
			chosen = last.conn
			break
		}
		expired = append(expired, last.conn)
	}
	e.tlsPoolMu.Unlock()
	for _, c := range expired {
		_ = c.Close()
	}
	return chosen, gen
}

func (e *endpoint) putTLSConn(conn *dns.Conn, gen uint64) {
	if conn == nil {
		return
	}
	keep := false
	e.tlsPoolMu.Lock()
	if e.tlsGen == gen && len(e.tlsPool) < dotMaxIdleConns {
		e.tlsPool = append(e.tlsPool, pooledTLSConn{conn: conn, idleAt: time.Now()})
		keep = true
	}
	e.tlsPoolMu.Unlock()
	if !keep {
		_ = conn.Close()
	}
}

func (e *endpoint) exchange(ctx context.Context, req *dns.Msg) (*dns.Msg, error) {
	if e == nil {
		return nil, errors.New("upstream: nil endpoint")
	}
	switch e.kind {
	case endpointUDP:
		resp, _, err := e.udp.ExchangeContext(ctx, req, e.addr)
		if err != nil {
			return nil, err
		}
		if resp != nil && resp.Truncated {
			tcpClient := &dns.Client{Net: "tcp", Timeout: e.timeout, Dialer: e.dialer}
			if retry, _, retryErr := tcpClient.ExchangeContext(ctx, req, e.addr); retryErr == nil {
				return retry, nil
			}
		}
		return resp, nil
	case endpointTCP:
		resp, _, err := e.stream.ExchangeContext(ctx, req, e.addr)
		return resp, err
	case endpointTLS:
		return e.exchangeTLS(ctx, req)
	case endpointHTTPS:
		return e.exchangeDoH(ctx, req)
	default:
		return nil, errors.New("upstream: invalid endpoint kind")
	}
}

// exchangeTLS performs one DNS-over-TLS exchange, reusing a pooled idle TLS
// connection when available and transparently redialing once if a pooled
// socket was closed while idle. Fresh connections are dialed through the
// bootstrap resolver so a host name never depends on /etc/resolv.conf.
func (e *endpoint) exchangeTLS(ctx context.Context, req *dns.Msg) (*dns.Msg, error) {
	deadline, ok := ctx.Deadline()
	maxDeadline := time.Now().Add(e.timeout)
	if !ok || maxDeadline.Before(deadline) {
		deadline = maxDeadline
	}
	if pooled, gen := e.takeTLSConn(); pooled != nil {
		if err := pooled.SetDeadline(deadline); err == nil {
			if err := pooled.WriteMsg(req); err == nil {
				if resp, err := pooled.ReadMsg(); err == nil && resp != nil && resp.Id == req.Id {
					e.putTLSConn(pooled, gen)
					return resp, nil
				}
			}
		}
		_ = pooled.Close()
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
	}

	e.tlsPoolMu.Lock()
	gen := e.tlsGen
	e.tlsPoolMu.Unlock()

	dial := e.dialContext
	if dial == nil {
		if e.dialer != nil {
			dial = e.dialer.DialContext
		} else {
			dial = directDialer(e.timeout, 0)
		}
	}
	rawConn, err := dial(ctx, "tcp", e.addr)
	if err != nil {
		return nil, err
	}
	tlsConn := tls.Client(rawConn, e.tlsConfig)
	if err := tlsConn.SetDeadline(deadline); err != nil {
		_ = tlsConn.Close()
		return nil, err
	}
	if err := tlsConn.HandshakeContext(ctx); err != nil {
		_ = tlsConn.Close()
		return nil, fmt.Errorf("upstream: TLS handshake with %s: %w", e.addr, err)
	}
	conn := &dns.Conn{Conn: tlsConn}
	if err := conn.WriteMsg(req); err != nil {
		_ = conn.Close()
		return nil, err
	}
	resp, err := conn.ReadMsg()
	if err != nil {
		_ = conn.Close()
		return nil, err
	}
	if resp == nil || resp.Id != req.Id {
		_ = conn.Close()
		return nil, fmt.Errorf("upstream: mismatched DNS ID from %s", e.addr)
	}
	e.putTLSConn(conn, gen)
	return resp, nil
}

func (e *endpoint) exchangeDoH(ctx context.Context, req *dns.Msg) (*dns.Msg, error) {
	origID := req.Id
	payload, err := req.Pack()
	if err != nil {
		return nil, fmt.Errorf("upstream: pack DoH request: %w", err)
	}
	// RFC 8484 Section 4.1: DoH requests SHOULD use DNS ID 0. Patch the packed
	// wire header in place to avoid deep-copying req on every DoH query.
	if len(payload) >= 2 {
		payload[0], payload[1] = 0, 0
	}

	var httpResp *http.Response
	for attempt := 0; attempt < 2; attempt++ {
		var reused atomic.Bool
		traceCtx := httptrace.WithClientTrace(ctx, &httptrace.ClientTrace{
			GotConn: func(info httptrace.GotConnInfo) {
				if info.Reused {
					reused.Store(true)
				}
			},
		})
		httpReq, err := http.NewRequestWithContext(traceCtx, http.MethodPost, e.url, bytes.NewReader(payload))
		if err != nil {
			return nil, fmt.Errorf("upstream: build DoH request: %w", err)
		}
		httpReq.Header.Set("Content-Type", "application/dns-message")
		httpReq.Header.Set("Accept", "application/dns-message")

		hc := e.httpClient.Load()
		if hc == nil {
			return nil, errors.New("upstream: nil DoH client")
		}
		httpResp, err = hc.Do(httpReq)
		if err == nil {
			break
		}
		// Go's net/http does not auto-retry POST on a dead idle pooled socket
		// (common after mobile NAT timeout), and CloseIdleConnections alone will
		// not evict a zombie HTTP/2 socket with sibling in-flight streams.
		if attempt == 0 && reused.Load() && ctx.Err() == nil {
			e.rotateHTTPClient(hc)
			continue
		}
		return nil, fmt.Errorf("upstream: DoH request: %w", err)
	}
	defer httpResp.Body.Close()
	if httpResp.StatusCode != http.StatusOK {
		_, _ = io.Copy(io.Discard, io.LimitReader(httpResp.Body, 4096))
		return nil, fmt.Errorf("upstream: DoH status %d", httpResp.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(httpResp.Body, 64*1024))
	if err != nil {
		return nil, fmt.Errorf("upstream: read DoH response: %w", err)
	}
	resp := new(dns.Msg)
	if err := resp.Unpack(body); err != nil {
		return nil, fmt.Errorf("upstream: unpack DoH response: %w", err)
	}
	resp.Id = origID
	return resp, nil
}

func ensurePort(hostport, defaultPort string) string {
	hostport = strings.TrimSpace(hostport)
	if hostport == "" {
		hostport = "127.0.0.1"
	}
	if _, _, err := net.SplitHostPort(hostport); err == nil {
		return hostport
	}
	host := strings.Trim(hostport, "[]")
	if host == "" {
		host = "127.0.0.1"
	}
	return net.JoinHostPort(host, defaultPort)
}

func cloneTLSConfig(in *tls.Config) *tls.Config {
	var out *tls.Config
	if in != nil {
		out = in.Clone()
	} else {
		out = &tls.Config{MinVersion: tls.VersionTLS12}
	}
	if out.ClientSessionCache == nil {
		out.ClientSessionCache = tls.NewLRUClientSessionCache(32)
	}
	return out
}
