// Package bootstrap resolves the host names of encrypted upstreams (DoT/DoH)
// and of remote subscription downloads through explicit IP DNS servers.
//
// The module redirects port 53 to its own listener, and inside the root
// network namespace there is no reliable /etc/resolv.conf. Go's default
// resolver then falls back to 127.0.0.1:53, which is the very listener that is
// waiting for this lookup: every DoT/DoH dial or subscription download would
// deadlock against itself. This package never consults net.DefaultResolver; it
// asks configured plain-IP servers (default 223.5.5.5 and 119.29.29.29) and
// dials the returned addresses directly.
//
// Offline tests that inject their own *http.Client or DialContext never reach
// this resolver, and literal IP addresses are dialed without any lookup.
package bootstrap

import (
	"context"
	"errors"
	"fmt"
	"net"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/socketmark"
)

const (
	// DefaultTimeout bounds one bootstrap lookup.
	DefaultTimeout = 3 * time.Second
	// maxCacheTTL caps how long a resolved address is reused.
	maxCacheTTL = 10 * time.Minute
	// minCacheTTL keeps very short TTLs from hammering the bootstrap servers.
	minCacheTTL = 30 * time.Second
	// defaultHappyEyeballsStagger matches RFC 8305's 250ms connection attempt delay.
	defaultHappyEyeballsStagger = 250 * time.Millisecond
	// maxSiblingGrace bounds how long resolve waits for the second address
	// family (e.g. AAAA) once the first family already returned usable IPs.
	maxSiblingGrace = 300 * time.Millisecond
	// maxDialCandidates caps concurrent Happy Eyeballs dial attempts per host.
	maxDialCandidates = 6
)

// defaultServers answer bootstrap lookups when the configuration names none.
var defaultServers = []string{"223.5.5.5:53", "119.29.29.29:53"}

// Servers normalizes configured bootstrap servers. Only literal IP addresses
// are accepted: a host name would need the resolver this package replaces.
// An empty or fully invalid list falls back to defaultServers.
func Servers(configured []string) []string {
	out := make([]string, 0, len(configured))
	for _, raw := range configured {
		if server, ok := normalizeServer(raw); ok {
			out = append(out, server)
		}
	}
	if len(out) == 0 {
		return append([]string(nil), defaultServers...)
	}
	return out
}

func normalizeServer(raw string) (string, bool) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return "", false
	}
	host, port, err := net.SplitHostPort(raw)
	if err != nil {
		host, port = raw, "53"
	}
	host = strings.Trim(host, "[]")
	ip := net.ParseIP(host)
	if ip == nil || ip.IsUnspecified() || ip.IsMulticast() {
		return "", false
	}
	n, err := strconv.Atoi(port)
	if err != nil || n < 1 || n > 65535 {
		return "", false
	}
	return net.JoinHostPort(host, strconv.Itoa(n)), true
}

type cacheEntry struct {
	addrs   []net.IP
	expires time.Time
}

type inflightLookup struct {
	done  chan struct{}
	addrs []net.IP
	err   error
}

// Resolver resolves host names through explicit IP DNS servers and dials the
// result directly. It is safe for concurrent use.
type Resolver struct {
	servers []string
	timeout time.Duration
	// staggerDelay overrides defaultHappyEyeballsStagger in unit tests.
	staggerDelay time.Duration
	// mark is the SO_MARK of outgoing bootstrap lookups (0 disables it).
	// SetSocketMark must run before the first lookup.
	mark int

	mu       sync.Mutex
	gen      uint64
	cache    map[string]cacheEntry
	inflight map[string]*inflightLookup
}

// New builds a resolver. An empty server list selects the public defaults.
func New(configured []string, timeout time.Duration) *Resolver {
	if timeout <= 0 {
		timeout = DefaultTimeout
	}
	return &Resolver{
		servers:  Servers(configured),
		timeout:  timeout,
		cache:    make(map[string]cacheEntry),
		inflight: make(map[string]*inflightLookup),
	}
}

// SetSocketMark marks outgoing bootstrap sockets with SO_MARK so per-app
// policy routing lets them reach the configured plain servers. 0 disables it.
func (r *Resolver) SetSocketMark(mark int) {
	if r == nil {
		return
	}
	r.mark = mark
}

// Servers reports the normalized bootstrap servers in use.
func (r *Resolver) Servers() []string {
	if r == nil {
		return Servers(nil)
	}
	return append([]string(nil), r.servers...)
}

// LookupHost resolves host to its addresses. Literal IPs are returned as-is.
func (r *Resolver) LookupHost(ctx context.Context, host string) ([]net.IP, error) {
	host = strings.TrimSuffix(strings.TrimSpace(host), ".")
	if host == "" {
		return nil, errors.New("bootstrap: empty host name")
	}
	if ip := net.ParseIP(host); ip != nil {
		return []net.IP{ip}, nil
	}
	if r == nil {
		return nil, errors.New("bootstrap: nil resolver")
	}
	host = strings.ToLower(host)
	r.mu.Lock()
	if entry, ok := r.cache[host]; ok {
		if time.Now().After(entry.expires) {
			delete(r.cache, host)
		} else {
			addrs := entry.addrs
			r.mu.Unlock()
			return addrs, nil
		}
	}
	if call, ok := r.inflight[host]; ok {
		r.mu.Unlock()
		select {
		case <-call.done:
			return call.addrs, call.err
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	call := &inflightLookup{done: make(chan struct{})}
	if r.inflight == nil {
		r.inflight = make(map[string]*inflightLookup)
	}
	r.inflight[host] = call
	startGen := r.gen
	r.mu.Unlock()

	go func() {
		lookupCtx, cancel := context.WithTimeout(context.Background(), r.lookupTotalTimeout())
		addrs, ttl, err := r.resolve(lookupCtx, host)
		cancel()

		r.mu.Lock()
		if err == nil && r.gen == startGen {
			if ttl < minCacheTTL {
				ttl = minCacheTTL
			}
			if ttl > maxCacheTTL {
				ttl = maxCacheTTL
			}
			if r.cache == nil {
				r.cache = make(map[string]cacheEntry)
			}
			r.cache[host] = cacheEntry{addrs: addrs, expires: time.Now().Add(ttl)}
		}
		if r.inflight[host] == call {
			delete(r.inflight, host)
		}
		r.mu.Unlock()

		call.addrs = addrs
		call.err = err
		close(call.done)
	}()

	select {
	case <-call.done:
		return call.addrs, call.err
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

// DialContext resolves address with the bootstrap servers and dials using
// staggered Happy Eyeballs (RFC 8305) across interleaved IPv4/IPv6 candidates.
// A literal IP is dialed directly, so local test servers never trigger a lookup.
func (r *Resolver) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	host, port, err := net.SplitHostPort(address)
	if err != nil {
		return nil, fmt.Errorf("bootstrap: dial %q: %w", address, err)
	}
	dialer := &net.Dialer{Timeout: r.lookupTimeout(), Control: socketmark.Control(r.mark)}
	if ip := net.ParseIP(host); ip != nil {
		return dialer.DialContext(ctx, network, net.JoinHostPort(host, port))
	}
	addrs, err := r.LookupHost(ctx, host)
	if err != nil {
		return nil, fmt.Errorf("bootstrap: resolve %s: %w", host, err)
	}
	candidates := interleaveAddrs(addrs, maxDialCandidates)
	if len(candidates) == 0 {
		return nil, fmt.Errorf("bootstrap: no usable address for %s", host)
	}
	if len(candidates) == 1 {
		return dialer.DialContext(ctx, network, net.JoinHostPort(candidates[0].String(), port))
	}
	return r.dialHappyEyeballs(ctx, dialer, network, port, candidates)
}

func (r *Resolver) happyEyeballsStagger() time.Duration {
	if r != nil && r.staggerDelay > 0 {
		return r.staggerDelay
	}
	return defaultHappyEyeballsStagger
}

func interleaveAddrs(addrs []net.IP, limit int) []net.IP {
	var v4, v6 []net.IP
	for _, ip := range addrs {
		if ip == nil {
			continue
		}
		if ip.To4() != nil {
			v4 = append(v4, ip)
		} else {
			v6 = append(v6, ip)
		}
	}
	out := make([]net.IP, 0, len(v4)+len(v6))
	for i := 0; (i < len(v4) || i < len(v6)) && (limit <= 0 || len(out) < limit); i++ {
		if i < len(v4) && (limit <= 0 || len(out) < limit) {
			out = append(out, v4[i])
		}
		if i < len(v6) && (limit <= 0 || len(out) < limit) {
			out = append(out, v6[i])
		}
	}
	return out
}

func (r *Resolver) dialHappyEyeballs(
	ctx context.Context,
	dialer *net.Dialer,
	network, port string,
	candidates []net.IP,
) (net.Conn, error) {
	dialCtx, cancel := context.WithCancel(ctx)
	defer cancel()

	type dialOutcome struct {
		conn net.Conn
		err  error
	}
	results := make(chan dialOutcome, len(candidates))
	stagger := r.happyEyeballsStagger()
	var (
		mu      sync.Mutex
		won     bool
		aborted bool
	)

	launch := func(ip net.IP) {
		go func(target string) {
			conn, err := dialer.DialContext(dialCtx, network, target)
			if err == nil && conn != nil {
				mu.Lock()
				take := !aborted && !won && dialCtx.Err() == nil
				if take {
					won = true
				}
				mu.Unlock()
				if !take {
					_ = conn.Close()
					results <- dialOutcome{err: context.Canceled}
					return
				}
			}
			results <- dialOutcome{conn: conn, err: err}
		}(net.JoinHostPort(ip.String(), port))
	}

	drainWinnerOnAbort := func() {
		mu.Lock()
		aborted = true
		hadWinner := won
		mu.Unlock()
		cancel()
		if hadWinner {
			for {
				res := <-results
				if res.conn != nil {
					_ = res.conn.Close()
					return
				}
			}
		}
		for {
			select {
			case res := <-results:
				if res.conn != nil {
					_ = res.conn.Close()
				}
			default:
				return
			}
		}
	}

	started := 1
	completed := 0
	var lastErr error
	launch(candidates[0])

	timer := time.NewTimer(stagger)
	defer timer.Stop()

	for completed < len(candidates) {
		if started >= len(candidates) {
			select {
			case res := <-results:
				completed++
				if res.err == nil && res.conn != nil {
					cancel()
					return res.conn, nil
				}
				if res.err != nil {
					lastErr = res.err
				}
			case <-ctx.Done():
				drainWinnerOnAbort()
				return nil, ctx.Err()
			}
			continue
		}
		select {
		case res := <-results:
			completed++
			if res.err == nil && res.conn != nil {
				cancel()
				return res.conn, nil
			}
			if res.err != nil {
				lastErr = res.err
			}
			// Fast-fail: launch next candidate immediately instead of waiting for stagger.
			launch(candidates[started])
			started++
			if !timer.Stop() {
				select {
				case <-timer.C:
				default:
				}
			}
			timer.Reset(stagger)
		case <-timer.C:
			launch(candidates[started])
			started++
			timer.Reset(stagger)
		case <-ctx.Done():
			drainWinnerOnAbort()
			return nil, ctx.Err()
		}
	}
	if lastErr == nil {
		lastErr = errors.New("bootstrap: all dial attempts failed")
	}
	return nil, lastErr
}

func (r *Resolver) lookupTimeout() time.Duration {
	if r == nil || r.timeout <= 0 {
		return DefaultTimeout
	}
	return r.timeout
}

// lookupTotalTimeout gives multi-server bootstrap failover room for fallback
// servers when the primary bootstrap IP blackholes packets, capped at 2x per-server timeout.
func (r *Resolver) lookupTotalTimeout() time.Duration {
	per := r.lookupTimeout()
	if r == nil || len(r.servers) <= 1 {
		return per
	}
	total := per * time.Duration(len(r.servers))
	if capDur := per * 2; total > capDur {
		total = capDur
	}
	return total
}

// Flush drops every cached bootstrap answer. A network switch invalidates the
// addresses resolved on the previous network, so callers reset them instead of
// dialing a stale encrypted upstream until the entry TTLs out.
func (r *Resolver) Flush() {
	if r == nil {
		return
	}
	r.mu.Lock()
	r.gen++
	r.cache = make(map[string]cacheEntry)
	r.inflight = make(map[string]*inflightLookup)
	r.mu.Unlock()
}

func (r *Resolver) resolve(ctx context.Context, host string) ([]net.IP, time.Duration, error) {
	type famResult struct {
		qtype uint16
		addrs []net.IP
		ttl   uint32
		err   error
	}
	qctx, cancel := context.WithCancel(ctx)
	defer cancel()

	fqdn := dns.Fqdn(host)
	ch := make(chan famResult, 2)
	for _, qt := range []uint16{dns.TypeA, dns.TypeAAAA} {
		go func(qtype uint16) {
			resp, err := r.query(qctx, fqdn, qtype)
			if err != nil {
				ch <- famResult{qtype: qtype, err: err}
				return
			}
			found, minTTL := addressesFrom(resp)
			ch <- famResult{qtype: qtype, addrs: found, ttl: minTTL}
		}(qt)
	}

	var aRes, aaaaRes famResult
	record := func(res famResult) {
		if res.qtype == dns.TypeA {
			aRes = res
		} else {
			aaaaRes = res
		}
	}

	first := <-ch
	record(first)
	if len(first.addrs) > 0 {
		grace := r.lookupTimeout() / 3
		if grace > maxSiblingGrace {
			grace = maxSiblingGrace
		}
		if grace < 20*time.Millisecond {
			grace = 20 * time.Millisecond
		}
		timer := time.NewTimer(grace)
		select {
		case second := <-ch:
			record(second)
		case <-timer.C:
			cancel()
		case <-ctx.Done():
			cancel()
		}
		timer.Stop()
	} else {
		select {
		case second := <-ch:
			record(second)
		case <-ctx.Done():
			cancel()
		}
	}

	var addrs []net.IP
	var ttl uint32
	for _, res := range []famResult{aRes, aaaaRes} {
		if len(res.addrs) == 0 {
			continue
		}
		addrs = append(addrs, res.addrs...)
		if ttl == 0 || (res.ttl > 0 && res.ttl < ttl) {
			ttl = res.ttl
		}
	}
	if len(addrs) == 0 {
		lastErr := aRes.err
		if lastErr == nil {
			lastErr = aaaaRes.err
		}
		if lastErr == nil {
			lastErr = errors.New("no address record")
		}
		return nil, 0, fmt.Errorf("bootstrap: %s: %w", host, lastErr)
	}
	return addrs, time.Duration(ttl) * time.Second, nil
}

func (r *Resolver) query(ctx context.Context, name string, qtype uint16) (*dns.Msg, error) {
	req := new(dns.Msg)
	req.SetQuestion(name, qtype)
	req.RecursionDesired = true
	perServer := r.lookupTimeout()
	if n := len(r.servers); n > 1 {
		if deadline, ok := ctx.Deadline(); ok {
			if rem := time.Until(deadline); rem > 0 {
				if share := rem / time.Duration(n); share < perServer && share > 0 {
					perServer = share
				}
			}
		}
	}
	client := &dns.Client{Timeout: perServer, Dialer: &net.Dialer{Timeout: perServer, Control: socketmark.Control(r.mark)}}
	var lastErr error
	for _, server := range r.servers {
		attemptCtx, cancel := context.WithTimeout(ctx, perServer)
		resp, _, err := client.ExchangeContext(attemptCtx, req, server)
		cancel()
		if err != nil {
			lastErr = err
			continue
		}
		if resp == nil {
			lastErr = errors.New("empty response")
			continue
		}
		if resp.Rcode != dns.RcodeSuccess {
			lastErr = fmt.Errorf("%s answered %s", server, dns.RcodeToString[resp.Rcode])
			continue
		}
		return resp, nil
	}
	if lastErr == nil {
		lastErr = errors.New("no bootstrap servers")
	}
	return nil, lastErr
}

func addressesFrom(msg *dns.Msg) ([]net.IP, uint32) {
	var (
		addrs []net.IP
		ttl   uint32
		seen  = make(map[string]bool)
	)
	for _, rr := range msg.Answer {
		var (
			ip net.IP
			h  dns.RR_Header
		)
		switch record := rr.(type) {
		case *dns.A:
			ip, h = record.A, record.Hdr
		case *dns.AAAA:
			ip, h = record.AAAA, record.Hdr
		default:
			continue
		}
		if ip == nil || ip.IsUnspecified() || ip.IsMulticast() {
			continue
		}
		key := ip.String()
		if seen[key] {
			continue
		}
		seen[key] = true
		addrs = append(addrs, ip)
		if ttl == 0 || h.Ttl < ttl {
			ttl = h.Ttl
		}
	}
	return addrs, ttl
}
