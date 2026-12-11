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
	"net/url"
	"strings"
	"sync/atomic"
	"time"

	"github.com/miekg/dns"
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
	// CacheSize is the number of cached responses. 0 selects the default
	// (4096), a negative value disables caching.
	CacheSize int
	// CacheMaxTTL caps how long responses may stay cached. Defaults to 1h.
	CacheMaxTTL time.Duration
	// TLSConfig is used for DoT and (unless HTTPClient is set) DoH.
	TLSConfig *tls.Config
	// HTTPClient overrides the client used for DoH. Useful for tests.
	HTTPClient *http.Client
}

// Client is a concurrency-safe DNS upstream client.
type Client struct {
	mode      Mode
	servers   []*endpoint
	fallbacks []*endpoint
	timeout   time.Duration
	cache     *Cache
	next      atomic.Uint64
	closed    atomic.Bool
}

// ErrClosed is returned after Close.
var ErrClosed = errors.New("upstream: client closed")

const defaultCacheSize = 4096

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

	c := &Client{mode: mode, timeout: timeout}
	for _, raw := range cfg.Servers {
		ep, err := newEndpoint(raw, cfg, timeout)
		if err != nil {
			return nil, err
		}
		c.servers = append(c.servers, ep)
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
	return c, nil
}

func effectiveMaxTTL(d time.Duration) time.Duration {
	if d <= 0 {
		return time.Hour
	}
	return d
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
		if msg, ok := c.cache.Get(req.Question[0]); ok {
			return msg, nil
		}
	}

	resp, err := c.query(ctx, req)
	if err != nil {
		return nil, err
	}
	if c.cache != nil {
		c.cache.Put(req.Question[0], resp)
	}
	return resp, nil
}

func (c *Client) query(ctx context.Context, req *dns.Msg) (*dns.Msg, error) {
	resp, err := c.queryEndpoints(ctx, c.servers, req)
	if err == nil {
		return resp, nil
	}
	primaryErr := err
	if len(c.fallbacks) == 0 {
		return nil, err
	}
	resp, ferr := c.queryEndpoints(ctx, c.fallbacks, req)
	if ferr == nil {
		return resp, nil
	}
	return nil, fmt.Errorf("upstream: primary failed: %w; fallback failed: %w", primaryErr, ferr)
}

func (c *Client) queryEndpoints(ctx context.Context, eps []*endpoint, req *dns.Msg) (*dns.Msg, error) {
	if len(eps) == 0 {
		return nil, errors.New("upstream: no endpoints")
	}
	switch c.mode {
	case ModeParallel:
		return raceEndpoints(ctx, eps, req, false)
	case ModeFastestAddr:
		return raceEndpoints(ctx, eps, req, true)
	default:
		return loadBalance(ctx, eps, &c.next, req)
	}
}

func loadBalance(ctx context.Context, eps []*endpoint, next *atomic.Uint64, req *dns.Msg) (*dns.Msg, error) {
	start := int(next.Add(1)-1) % len(eps)
	var lastErr error
	for i := 0; i < len(eps); i++ {
		ep := eps[(start+i)%len(eps)]
		resp, err := ep.exchange(ctx, req)
		if err == nil && resp != nil {
			return resp, nil
		}
		if err == nil {
			err = errors.New("empty response")
		}
		lastErr = err
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
	}
	return nil, fmt.Errorf("upstream: all servers failed: %w", lastErr)
}

type exchangeResult struct {
	resp *dns.Msg
	err  error
}

func raceEndpoints(ctx context.Context, eps []*endpoint, req *dns.Msg, preferAnswers bool) (*dns.Msg, error) {
	raceCtx, cancel := context.WithCancel(ctx)
	defer cancel()

	ch := make(chan exchangeResult, len(eps))
	for _, ep := range eps {
		ep := ep
		go func() {
			resp, err := ep.exchange(raceCtx, req)
			ch <- exchangeResult{resp: resp, err: err}
		}()
	}

	var first *dns.Msg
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
	if lastErr == nil {
		lastErr = errors.New("no upstream response")
	}
	return nil, fmt.Errorf("upstream: all servers failed: %w", lastErr)
}

// Describe returns a short human-readable summary of the configured
// upstreams (mode and server addresses). It is used for query log reporting.
func (c *Client) Describe() string {
	if c == nil || len(c.servers) == 0 {
		return ""
	}
	parts := make([]string, 0, len(c.servers))
	for _, ep := range c.servers {
		parts = append(parts, ep.raw)
	}
	return string(c.mode) + " " + strings.Join(parts, ",")
}

// ClearCache drops all cached responses.
func (c *Client) ClearCache() {
	if c == nil || c.cache == nil {
		return
	}
	c.cache.Clear()
}

// CacheLen reports the number of cached responses (0 when caching is off).
func (c *Client) CacheLen() int {
	if c == nil || c.cache == nil {
		return 0
	}
	return c.cache.Len()
}

// Close releases resources. The client must not be used afterwards.
func (c *Client) Close() error {
	if c == nil {
		return nil
	}
	c.closed.Store(true)
	c.ClearCache()
	return nil
}

type endpointKind uint8

const (
	endpointUDP endpointKind = iota
	endpointTCP
	endpointTLS
	endpointHTTPS
)

type endpoint struct {
	raw     string
	kind    endpointKind
	addr    string
	url     string
	timeout time.Duration
	udp     *dns.Client
	stream  *dns.Client
	http    *http.Client
}

func newEndpoint(raw string, cfg Config, timeout time.Duration) (*endpoint, error) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return nil, errors.New("upstream: empty server address")
	}
	lower := strings.ToLower(raw)

	switch {
	case strings.HasPrefix(lower, "https://"):
		u, err := url.Parse(raw)
		if err != nil {
			return nil, fmt.Errorf("upstream: invalid DoH URL %q: %w", raw, err)
		}
		if u.Path == "" || u.Path == "/" {
			u.Path = "/dns-query"
		}
		hc := cfg.HTTPClient
		if hc == nil {
			transport := &http.Transport{
				TLSClientConfig:   cloneTLSConfig(cfg.TLSConfig),
				ForceAttemptHTTP2: true,
				DialContext:       (&net.Dialer{Timeout: timeout}).DialContext,
			}
			hc = &http.Client{Transport: transport, Timeout: timeout}
		}
		return &endpoint{raw: raw, kind: endpointHTTPS, url: u.String(), timeout: timeout, http: hc}, nil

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
			raw:     raw,
			kind:    endpointTLS,
			addr:    addr,
			timeout: timeout,
			stream:  &dns.Client{Net: "tcp-tls", Timeout: timeout, TLSConfig: tlsCfg},
		}, nil

	case strings.HasPrefix(lower, "tcp://"):
		return &endpoint{
			raw:     raw,
			kind:    endpointTCP,
			addr:    ensurePort(raw[len("tcp://"):], "53"),
			timeout: timeout,
			stream:  &dns.Client{Net: "tcp", Timeout: timeout},
		}, nil

	case strings.HasPrefix(lower, "udp://"):
		return newUDPEndpoint(raw, ensurePort(raw[len("udp://"):], "53"), timeout), nil

	case strings.Contains(raw, "://"):
		return nil, fmt.Errorf("upstream: unsupported scheme in %q", raw)

	default:
		return newUDPEndpoint(raw, ensurePort(raw, "53"), timeout), nil
	}
}

func newUDPEndpoint(raw, addr string, timeout time.Duration) *endpoint {
	return &endpoint{
		raw:     raw,
		kind:    endpointUDP,
		addr:    addr,
		timeout: timeout,
		udp:     &dns.Client{Net: "udp", Timeout: timeout},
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
			tcpClient := &dns.Client{Net: "tcp", Timeout: e.timeout}
			if retry, _, retryErr := tcpClient.ExchangeContext(ctx, req, e.addr); retryErr == nil {
				return retry, nil
			}
		}
		return resp, nil
	case endpointTCP, endpointTLS:
		resp, _, err := e.stream.ExchangeContext(ctx, req, e.addr)
		return resp, err
	case endpointHTTPS:
		return e.exchangeDoH(ctx, req)
	default:
		return nil, errors.New("upstream: invalid endpoint kind")
	}
}

func (e *endpoint) exchangeDoH(ctx context.Context, req *dns.Msg) (*dns.Msg, error) {
	payload, err := req.Pack()
	if err != nil {
		return nil, fmt.Errorf("upstream: pack DoH request: %w", err)
	}
	httpReq, err := http.NewRequestWithContext(ctx, http.MethodPost, e.url, bytes.NewReader(payload))
	if err != nil {
		return nil, fmt.Errorf("upstream: build DoH request: %w", err)
	}
	httpReq.Header.Set("Content-Type", "application/dns-message")
	httpReq.Header.Set("Accept", "application/dns-message")

	httpResp, err := e.http.Do(httpReq)
	if err != nil {
		return nil, fmt.Errorf("upstream: DoH request: %w", err)
	}
	defer httpResp.Body.Close()
	if httpResp.StatusCode != http.StatusOK {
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
	if in != nil {
		return in.Clone()
	}
	return &tls.Config{MinVersion: tls.VersionTLS12}
}
