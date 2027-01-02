package upstream

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/miekg/dns"
)

type mockHandler struct {
	fn    func(*dns.Msg) *dns.Msg
	delay time.Duration
	count atomic.Int64
}

func (h *mockHandler) ServeDNS(w dns.ResponseWriter, req *dns.Msg) {
	h.count.Add(1)
	if h.delay > 0 {
		time.Sleep(h.delay)
	}
	resp := h.fn(req)
	if resp == nil {
		resp = new(dns.Msg)
		resp.SetRcode(req, dns.RcodeServerFailure)
	}
	_ = w.WriteMsg(resp)
}

func answerA(req *dns.Msg, ip string, ttl uint32) *dns.Msg {
	m := new(dns.Msg)
	m.SetReply(req)
	m.Authoritative = true
	if len(req.Question) > 0 && req.Question[0].Qtype == dns.TypeA {
		q := req.Question[0]
		m.Answer = append(m.Answer, &dns.A{
			Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: ttl},
			A:   net.ParseIP(ip).To4(),
		})
	}
	return m
}

func startUDP(t *testing.T, h dns.Handler) string {
	t.Helper()
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen udp: %v", err)
	}
	srv := &dns.Server{PacketConn: pc, Net: "udp", Handler: h}
	go func() { _ = srv.ActivateAndServe() }()
	t.Cleanup(func() { _ = srv.Shutdown() })
	return pc.LocalAddr().String()
}

func startTCP(t *testing.T, h dns.Handler) string {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen tcp: %v", err)
	}
	srv := &dns.Server{Listener: ln, Net: "tcp", Handler: h}
	go func() { _ = srv.ActivateAndServe() }()
	t.Cleanup(func() { _ = srv.Shutdown() })
	return ln.Addr().String()
}

func startTLS(t *testing.T, h dns.Handler) (string, *x509.CertPool) {
	t.Helper()
	cert, pool := newTestCert(t)
	ln, err := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{cert}})
	if err != nil {
		t.Fatalf("listen tls: %v", err)
	}
	srv := &dns.Server{Listener: ln, Net: "tcp", Handler: h}
	go func() { _ = srv.ActivateAndServe() }()
	t.Cleanup(func() { _ = srv.Shutdown() })
	return ln.Addr().String(), pool
}

func newTestCert(t *testing.T) (tls.Certificate, *x509.CertPool) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate key: %v", err)
	}
	tmpl := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: "dns.test"},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(time.Hour),
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		DNSNames:              []string{"dns.test"},
		IPAddresses:           []net.IP{net.ParseIP("127.0.0.1")},
		BasicConstraintsValid: true,
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &key.PublicKey, key)
	if err != nil {
		t.Fatalf("create certificate: %v", err)
	}
	parsed, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatalf("parse certificate: %v", err)
	}
	pool := x509.NewCertPool()
	pool.AddCert(parsed)
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, pool
}

func startDoH(t *testing.T, h *mockHandler) *httptest.Server {
	t.Helper()
	ts := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, err := io.ReadAll(r.Body)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		req := new(dns.Msg)
		if err := req.Unpack(body); err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		h.count.Add(1)
		resp := h.fn(req)
		payload, err := resp.Pack()
		if err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		w.Header().Set("Content-Type", "application/dns-message")
		_, _ = w.Write(payload)
	}))
	t.Cleanup(ts.Close)
	return ts
}

func query(name string, qtype uint16) *dns.Msg {
	m := new(dns.Msg)
	m.SetQuestion(dns.Fqdn(name), qtype)
	return m
}

func firstA(t *testing.T, msg *dns.Msg) string {
	t.Helper()
	for _, rr := range msg.Answer {
		if a, ok := rr.(*dns.A); ok {
			return a.A.String()
		}
	}
	t.Fatalf("no A record in answer: %v", msg.Answer)
	return ""
}

func TestUDPExchange(t *testing.T) {
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.1", 120) }}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: time.Second})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	resp, err := c.Exchange(context.Background(), query("one.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.1" {
		t.Fatalf("A = %s", got)
	}
	if h.count.Load() != 1 {
		t.Fatalf("queries = %d", h.count.Load())
	}
}

func TestTCPExchange(t *testing.T) {
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.2", 120) }}
	addr := startTCP(t, h)
	c, err := New(Config{Servers: []string{"tcp://" + addr}, Timeout: time.Second})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	resp, err := c.Exchange(context.Background(), query("tcp.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.2" {
		t.Fatalf("A = %s", got)
	}
}

func TestDoTExchange(t *testing.T) {
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.3", 120) }}
	addr, pool := startTLS(t, h)
	c, err := New(Config{
		Servers:   []string{"tls://" + addr},
		Timeout:   2 * time.Second,
		TLSConfig: &tls.Config{RootCAs: pool, ServerName: "dns.test", MinVersion: tls.VersionTLS12},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	resp, err := c.Exchange(context.Background(), query("dot.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.3" {
		t.Fatalf("A = %s", got)
	}
}

func TestDoHExchange(t *testing.T) {
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.4", 120) }}
	ts := startDoH(t, h)
	c, err := New(Config{
		Servers:    []string{ts.URL},
		Timeout:    2 * time.Second,
		HTTPClient: ts.Client(),
	})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	resp, err := c.Exchange(context.Background(), query("doh.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.4" {
		t.Fatalf("A = %s", got)
	}
	if h.count.Load() != 1 {
		t.Fatalf("DoH queries = %d", h.count.Load())
	}
}

func TestDoHHTTPError(t *testing.T) {
	ts := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "nope", http.StatusInternalServerError)
	}))
	defer ts.Close()
	c, err := New(Config{Servers: []string{ts.URL}, Timeout: time.Second, HTTPClient: ts.Client()})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	if _, err := c.Exchange(context.Background(), query("err.example", dns.TypeA)); err == nil {
		t.Fatalf("expected DoH error")
	}
}

func TestLoadBalance(t *testing.T) {
	h1 := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.10", 60) }}
	h2 := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.11", 60) }}
	a1 := startUDP(t, h1)
	a2 := startUDP(t, h2)

	c, err := New(Config{Mode: ModeLoadBalance, Servers: []string{a1, a2}, Timeout: time.Second})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	seen := map[string]bool{}
	for i := 0; i < 4; i++ {
		resp, err := c.Exchange(context.Background(), query("lb"+string(rune('a'+i))+".example", dns.TypeA))
		if err != nil {
			t.Fatalf("Exchange %d: %v", i, err)
		}
		seen[firstA(t, resp)] = true
	}
	if !seen["192.0.2.10"] || !seen["192.0.2.11"] {
		t.Fatalf("load balancing did not use both servers: %v", seen)
	}
}

func TestParallelFailover(t *testing.T) {
	deadLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	deadAddr := deadLn.Addr().String()
	deadLn.Close()

	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.20", 60) }}
	good := startUDP(t, h)

	c, err := New(Config{
		Mode:    ModeParallel,
		Servers: []string{"tcp://" + deadAddr, good},
		Timeout: 2 * time.Second,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	start := time.Now()
	resp, err := c.Exchange(context.Background(), query("parallel.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.20" {
		t.Fatalf("A = %s", got)
	}
	if elapsed := time.Since(start); elapsed > time.Second {
		t.Fatalf("parallel mode too slow: %v", elapsed)
	}
}

func TestFastestAddr(t *testing.T) {
	hSlow := &mockHandler{delay: 300 * time.Millisecond, fn: func(req *dns.Msg) *dns.Msg {
		return answerA(req, "192.0.2.30", 60)
	}}
	hFast := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.31", 60) }}
	slow := startUDP(t, hSlow)
	fast := startUDP(t, hFast)

	c, err := New(Config{Mode: ModeFastestAddr, Servers: []string{slow, fast}, Timeout: 2 * time.Second})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	start := time.Now()
	resp, err := c.Exchange(context.Background(), query("fastest.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.31" {
		t.Fatalf("A = %s, want fast server", got)
	}
	if elapsed := time.Since(start); elapsed >= 250*time.Millisecond {
		t.Fatalf("fastest_addr returned slow response after %v", elapsed)
	}
}

func TestFallback(t *testing.T) {
	deadLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	deadAddr := deadLn.Addr().String()
	deadLn.Close()

	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.40", 60) }}
	good := startUDP(t, h)

	c, err := New(Config{
		Servers:   []string{"tcp://" + deadAddr},
		Fallback:  []string{good},
		Timeout:   time.Second,
		CacheSize: -1,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	resp, err := c.Exchange(context.Background(), query("fallback.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.40" {
		t.Fatalf("A = %s", got)
	}
}

func TestClientCache(t *testing.T) {
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.50", 300) }}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: time.Second, CacheMaxTTL: 2 * time.Second})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	ctx := context.Background()
	q := query("cached.example", dns.TypeA)
	resp1, err := c.Exchange(ctx, q)
	if err != nil {
		t.Fatal(err)
	}
	if resp1.Answer[0].Header().Ttl != 300 {
		t.Fatalf("server TTL = %d", resp1.Answer[0].Header().Ttl)
	}
	resp2, err := c.Exchange(ctx, q)
	if err != nil {
		t.Fatal(err)
	}
	if h.count.Load() != 1 {
		t.Fatalf("upstream queried %d times, want cache hit", h.count.Load())
	}
	if ttl := resp2.Answer[0].Header().Ttl; ttl > 2 {
		t.Fatalf("cached TTL = %d, want <= 2 (CacheMaxTTL)", ttl)
	}
	if c.CacheLen() != 1 {
		t.Fatalf("CacheLen = %d", c.CacheLen())
	}
	c.ClearCache()
	if c.CacheLen() != 0 {
		t.Fatalf("ClearCache left %d entries", c.CacheLen())
	}
	if _, err := c.Exchange(ctx, q); err != nil {
		t.Fatal(err)
	}
	if h.count.Load() != 2 {
		t.Fatalf("upstream queried %d times after ClearCache", h.count.Load())
	}
}

func TestCacheExpiryAndLRU(t *testing.T) {
	q := func(name string) dns.Question {
		return dns.Question{Name: dns.Fqdn(name), Qtype: dns.TypeA, Qclass: dns.ClassINET}
	}
	msg := func(ip string, ttl uint32) *dns.Msg {
		m := new(dns.Msg)
		m.Question = []dns.Question{q("x.example")}
		m.Answer = []dns.RR{&dns.A{
			Hdr: dns.RR_Header{Name: "x.example.", Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: ttl},
			A:   net.ParseIP(ip).To4(),
		}}
		return m
	}

	c := NewCache(2, 0)
	if !c.Put(q("a.example"), msg("192.0.2.60", 60)) {
		t.Fatalf("Put failed")
	}
	if !c.Put(q("b.example"), msg("192.0.2.61", 60)) {
		t.Fatalf("Put failed")
	}
	if !c.Put(q("c.example"), msg("192.0.2.62", 60)) {
		t.Fatalf("Put failed")
	}
	if c.Len() != 2 {
		t.Fatalf("Len = %d, want 2 (LRU bound)", c.Len())
	}
	if _, ok := c.Get(q("a.example")); ok {
		t.Fatalf("oldest entry was not evicted")
	}

	exp := NewCache(4, 0)
	if !exp.Put(q("short.example"), msg("192.0.2.63", 1)) {
		t.Fatalf("Put failed")
	}
	if _, ok := exp.Get(q("short.example")); !ok {
		t.Fatalf("entry should be present")
	}
	time.Sleep(1100 * time.Millisecond)
	if _, ok := exp.Get(q("short.example")); ok {
		t.Fatalf("entry should have expired")
	}
}

func boolPtr(v bool) *bool { return &v }

func TestOptimisticCacheServesStaleThenRefreshes(t *testing.T) {
	var h *mockHandler
	h = &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		if h.count.Load() == 1 {
			return answerA(req, "192.0.2.70", 1)
		}
		return answerA(req, "192.0.2.71", 300)
	}}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: time.Second, OptimisticCache: boolPtr(true)})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	ctx := context.Background()
	q := query("optimistic.example", dns.TypeA)
	resp, err := c.Exchange(ctx, q)
	if err != nil {
		t.Fatal(err)
	}
	if got := firstA(t, resp); got != "192.0.2.70" {
		t.Fatalf("first A = %s", got)
	}

	time.Sleep(1100 * time.Millisecond)
	resp, err = c.Exchange(ctx, q)
	if err != nil {
		t.Fatalf("stale Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.70" {
		t.Fatalf("stale A = %s, want the expired value", got)
	}
	if ttl := resp.Answer[0].Header().Ttl; ttl != 5 {
		t.Fatalf("stale TTL = %d, want 5 (netd must not re-pin stale data)", ttl)
	}

	// The background refresh eventually replaces the stale entry.
	deadline := time.Now().Add(3 * time.Second)
	for {
		resp, err = c.Exchange(ctx, q)
		if err != nil {
			t.Fatal(err)
		}
		if got := firstA(t, resp); got == "192.0.2.71" {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("background refresh did not update the cache (hits=%d)", h.count.Load())
		}
		time.Sleep(20 * time.Millisecond)
	}
	if hits := h.count.Load(); hits != 2 {
		t.Fatalf("upstream lookups = %d, want 2 (initial + one refresh)", hits)
	}
}

func TestOptimisticCacheSingleFlight(t *testing.T) {
	h := &mockHandler{delay: 80 * time.Millisecond, fn: func(req *dns.Msg) *dns.Msg {
		return answerA(req, "192.0.2.80", 1)
	}}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: 2 * time.Second})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	ctx := context.Background()
	q := query("flight.example", dns.TypeA)
	if _, err := c.Exchange(ctx, q); err != nil {
		t.Fatal(err)
	}
	time.Sleep(1100 * time.Millisecond)

	var wg sync.WaitGroup
	for i := 0; i < 20; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if _, err := c.Exchange(ctx, q); err != nil {
				t.Errorf("Exchange: %v", err)
			}
		}()
	}
	wg.Wait()

	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if h.count.Load() >= 2 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	time.Sleep(150 * time.Millisecond)
	if hits := h.count.Load(); hits != 2 {
		t.Fatalf("upstream lookups = %d, want exactly 2 (single-flight refresh)", hits)
	}
}

func TestOptimisticCacheCanBeDisabled(t *testing.T) {
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.90", 1) }}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: time.Second, OptimisticCache: boolPtr(false)})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	q := query("disabled.example", dns.TypeA)
	if _, err := c.Exchange(context.Background(), q); err != nil {
		t.Fatal(err)
	}
	time.Sleep(1100 * time.Millisecond)
	if _, err := c.Exchange(context.Background(), q); err != nil {
		t.Fatal(err)
	}
	if hits := h.count.Load(); hits != 2 {
		t.Fatalf("upstream lookups = %d, want 2 without optimistic cache", hits)
	}
}

func TestCloseCancelsBackgroundRefresh(t *testing.T) {
	var calls atomic.Int64
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		if calls.Add(1) > 1 {
			time.Sleep(2 * time.Second)
		}
		return answerA(req, "192.0.2.95", 1)
	}}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: 5 * time.Second})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	q := query("close.example", dns.TypeA)
	if _, err := c.Exchange(context.Background(), q); err != nil {
		t.Fatal(err)
	}

	// Trigger a background refresh and close immediately; Close must cancel
	// the lookup instead of waiting for the slow upstream.
	time.Sleep(1100 * time.Millisecond)
	if _, err := c.Exchange(context.Background(), q); err != nil {
		t.Fatal(err)
	}

	start := time.Now()
	if err := c.Close(); err != nil {
		t.Fatal(err)
	}
	if elapsed := time.Since(start); elapsed > time.Second {
		t.Fatalf("Close waited %v for a cancelled refresh", elapsed)
	}
	if err := c.Close(); err != nil {
		t.Fatalf("second Close: %v", err)
	}
	if _, err := c.Exchange(context.Background(), q); !errors.Is(err, ErrClosed) {
		t.Fatalf("Exchange after Close = %v, want ErrClosed", err)
	}
}

// TestOptimisticRefreshConcurrencyIsBounded locks the fixed 16-worker refresh
// pool: a burst of distinct expired names must not spawn unbounded upstream
// lookups (offline or weak networks would otherwise thrash).
func TestOptimisticRefreshConcurrencyIsBounded(t *testing.T) {
	var active, peak atomic.Int64
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		current := active.Add(1)
		for {
			observed := peak.Load()
			if current <= observed || peak.CompareAndSwap(observed, current) {
				break
			}
		}
		time.Sleep(120 * time.Millisecond)
		active.Add(-1)
		return answerA(req, "192.0.2.100", 1)
	}}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: 5 * time.Second})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	const names = 48
	ctx := context.Background()
	for i := 0; i < names; i++ {
		if _, err := c.Exchange(ctx, query(fmt.Sprintf("worker-%02d.example", i), dns.TypeA)); err != nil {
			t.Fatalf("prime %d: %v", i, err)
		}
	}
	// Every entry expires after one second; the next round of hits is served
	// stale and triggers one background refresh per name.
	time.Sleep(1100 * time.Millisecond)

	var wg sync.WaitGroup
	for i := 0; i < names; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			if _, err := c.Exchange(ctx, query(fmt.Sprintf("worker-%02d.example", i), dns.TypeA)); err != nil {
				t.Errorf("stale %d: %v", i, err)
			}
		}(i)
	}
	wg.Wait()

	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) {
		if h.count.Load() >= 2*names && active.Load() == 0 {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	if got := peak.Load(); got > refreshWorkers {
		t.Fatalf("peak concurrent refreshes = %d, want <= %d", got, refreshWorkers)
	}
	if got := peak.Load(); got < 2 {
		t.Fatalf("refreshes did not overlap (peak = %d); the bound was never exercised", got)
	}
}

// TestOptimisticCacheSkipsErrorResponses ensures SERVFAIL/REFUSED answers are
// neither cached nor replayed stale: only NOERROR and NXDOMAIN describe data.
// TestOptimisticRefreshQueueFullDoesNotBlock locks the bounded refresh queue:
// a burst of distinct expired names larger than workers+queue must drop the
// excess refreshes immediately instead of blocking the stale answer or piling
// up goroutines.
func TestOptimisticRefreshQueueFullDoesNotBlock(t *testing.T) {
	const names = refreshWorkers + refreshQueueSize + 6
	var calls atomic.Int64
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		calls.Add(1)
		time.Sleep(50 * time.Millisecond)
		return answerA(req, "192.0.2.110", 1)
	}}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: 5 * time.Second})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	ctx := context.Background()
	name := func(i int) string { return fmt.Sprintf("queue-%03d.example", i) }

	var wg sync.WaitGroup
	for i := 0; i < names; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			if _, err := c.Exchange(ctx, query(name(i), dns.TypeA)); err != nil {
				t.Errorf("prime %d: %v", i, err)
			}
		}(i)
	}
	wg.Wait()
	if got := calls.Load(); got != names {
		t.Fatalf("prime lookups = %d, want %d", got, names)
	}
	time.Sleep(1100 * time.Millisecond)

	// Every entry is now stale; each hit must answer from the cache even
	// though there are more names than the queue can hold.
	start := time.Now()
	for i := 0; i < names; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			if _, err := c.Exchange(ctx, query(name(i), dns.TypeA)); err != nil {
				t.Errorf("stale %d: %v", i, err)
			}
		}(i)
	}
	wg.Wait()
	if elapsed := time.Since(start); elapsed > time.Second {
		t.Fatalf("stale round blocked for %v behind a full refresh queue", elapsed)
	}

	// Wait until the accepted refreshes drain, then count them.
	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) {
		c.refreshMu.Lock()
		pending := len(c.refreshing)
		c.refreshMu.Unlock()
		if pending == 0 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	refreshes := calls.Load() - names
	if low := int64(refreshWorkers); refreshes < low {
		t.Fatalf("refreshes = %d, want at least %d", refreshes, low)
	}
	if high := int64(refreshWorkers + refreshQueueSize); refreshes > high {
		t.Fatalf("refreshes = %d, want at most %d (bounded queue)", refreshes, high)
	}
}

// waitRefreshIdle blocks until no refresh job is queued or running.
func waitRefreshIdle(t *testing.T, c *Client) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		c.refreshMu.Lock()
		pending := len(c.refreshing)
		c.refreshMu.Unlock()
		if pending == 0 {
			return
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatal("refresh jobs did not settle")
}

// TestOptimisticRefreshBreakerPausesAndRecovers covers the offline breaker: a
// run of failed refreshes pauses background refreshing, and one successful
// query clears it again without waiting for the cooldown.
func TestOptimisticRefreshBreakerPausesAndRecovers(t *testing.T) {
	var failing atomic.Bool
	var calls atomic.Int64
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		calls.Add(1)
		m := new(dns.Msg)
		m.SetReply(req)
		m.Authoritative = true
		if failing.Load() {
			// A mismatched ID is rejected by the client, so the lookup fails
			// fast instead of waiting for a timeout.
			m.Id = req.Id ^ 0xFFFF
			return m
		}
		m.Answer = append(m.Answer, &dns.A{
			Hdr: dns.RR_Header{Name: req.Question[0].Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 1},
			A:   net.ParseIP("192.0.2.120").To4(),
		})
		return m
	}}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: time.Second})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	ctx := context.Background()
	const primed = 7
	name := func(i int) string { return fmt.Sprintf("breaker-%d.example", i) }
	for i := 0; i < primed; i++ {
		if _, err := c.Exchange(ctx, query(name(i), dns.TypeA)); err != nil {
			t.Fatalf("prime %d: %v", i, err)
		}
	}

	failing.Store(true)
	time.Sleep(1100 * time.Millisecond)

	// Trip the breaker: one failed refresh per distinct name.
	for i := 0; i < refreshFailLimit; i++ {
		if _, err := c.Exchange(ctx, query(name(i), dns.TypeA)); err != nil {
			t.Fatalf("stale %d: %v", i, err)
		}
		waitRefreshIdle(t, c)
	}
	c.refreshMu.Lock()
	failures, cooldown := c.failures, c.cooldownUntil
	c.refreshMu.Unlock()
	if failures < refreshFailLimit {
		t.Fatalf("failures = %d, want >= %d", failures, refreshFailLimit)
	}
	if !time.Now().Before(cooldown) {
		t.Fatalf("breaker did not enter its cooldown (until %v)", cooldown)
	}

	// While cooling down no refresh reaches the upstream.
	before := calls.Load()
	if _, err := c.Exchange(ctx, query(name(refreshFailLimit), dns.TypeA)); err != nil {
		t.Fatalf("stale while cooling down: %v", err)
	}
	time.Sleep(200 * time.Millisecond)
	if got := calls.Load(); got != before {
		t.Fatalf("cooling breaker queried the upstream %d times", got-before)
	}
	c.refreshMu.Lock()
	pending := len(c.refreshing)
	c.refreshMu.Unlock()
	if pending != 0 {
		t.Fatalf("cooling breaker queued %d refreshes", pending)
	}

	// The network comes back: one answered foreground query clears the breaker.
	failing.Store(false)
	resp, err := c.Exchange(ctx, query("recovered.example", dns.TypeA))
	if err != nil {
		t.Fatalf("foreground query after recovery: %v", err)
	}
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "192.0.2.120" {
		t.Fatalf("recovered answer = %v", resp.Answer)
	}
	c.refreshMu.Lock()
	failures, cooldown = c.failures, c.cooldownUntil
	c.refreshMu.Unlock()
	if failures != 0 || !cooldown.IsZero() {
		t.Fatalf("breaker not cleared: failures=%d cooldown=%v", failures, cooldown)
	}

	// Refreshing resumes immediately for the remaining stale name.
	before = calls.Load()
	if _, err := c.Exchange(ctx, query(name(primed-1), dns.TypeA)); err != nil {
		t.Fatalf("stale after recovery: %v", err)
	}
	waitRefreshIdle(t, c)
	if got := calls.Load(); got <= before {
		t.Fatalf("refresh did not resume after recovery (calls %d -> %d)", before, got)
	}
}

func TestOptimisticCacheSkipsErrorResponses(t *testing.T) {
	for _, rcode := range []int{dns.RcodeServerFailure, dns.RcodeRefused} {
		t.Run(dns.RcodeToString[rcode], func(t *testing.T) {
			h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
				m := new(dns.Msg)
				m.SetRcode(req, rcode)
				return m
			}}
			addr := startUDP(t, h)
			c, err := New(Config{Servers: []string{addr}, Timeout: time.Second})
			if err != nil {
				t.Fatal(err)
			}
			defer c.Close()

			ctx := context.Background()
			q := query("error.example", dns.TypeA)
			resp, err := c.Exchange(ctx, q)
			if err != nil {
				t.Fatalf("Exchange: %v", err)
			}
			if resp.Rcode != rcode {
				t.Fatalf("rcode = %d, want %d", resp.Rcode, rcode)
			}
			if c.CacheLen() != 0 {
				t.Fatalf("error response was cached (%d entries)", c.CacheLen())
			}
			if _, err := c.Exchange(ctx, q); err != nil {
				t.Fatalf("second Exchange: %v", err)
			}
			if hits := h.count.Load(); hits != 2 {
				t.Fatalf("upstream lookups = %d, want 2 (no cached error)", hits)
			}

			// The cache itself must refuse error responses as well.
			cache := NewCache(4, 0)
			errMsg := new(dns.Msg)
			errMsg.SetRcode(query("error.example", dns.TypeA), rcode)
			if cache.Put(q.Question[0], errMsg) {
				t.Fatalf("Put accepted a %s response", dns.RcodeToString[rcode])
			}
		})
	}
}

// TestDoTExchangeUsesBootstrapHostname proves DoT host names are resolved by
// the configured bootstrap servers (never the system resolver) and that the
// TLS ServerName still validates the certificate.
func TestDoTExchangeUsesBootstrapHostname(t *testing.T) {
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.31", 120) }}
	tlsAddr, pool := startTLS(t, h)
	_, port, err := net.SplitHostPort(tlsAddr)
	if err != nil {
		t.Fatal(err)
	}

	var bootstrapQueries atomic.Int64
	bootstrapHandler := dns.HandlerFunc(func(w dns.ResponseWriter, req *dns.Msg) {
		bootstrapQueries.Add(1)
		resp := new(dns.Msg)
		resp.SetReply(req)
		resp.Authoritative = true
		if len(req.Question) > 0 && req.Question[0].Qtype == dns.TypeA && req.Question[0].Name == "dns.test." {
			resp.Answer = append(resp.Answer, &dns.A{
				Hdr: dns.RR_Header{Name: "dns.test.", Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60},
				A:   net.ParseIP("127.0.0.1").To4(),
			})
		}
		_ = w.WriteMsg(resp)
	})
	bootstrapAddr := startUDP(t, bootstrapHandler)

	c, err := New(Config{
		Servers:   []string{"tls://" + net.JoinHostPort("dns.test", port)},
		Timeout:   3 * time.Second,
		Bootstrap: []string{bootstrapAddr},
		TLSConfig: &tls.Config{RootCAs: pool, ServerName: "dns.test", MinVersion: tls.VersionTLS12},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()

	resp, err := c.Exchange(context.Background(), query("dot-bootstrap.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.31" {
		t.Fatalf("A = %s", got)
	}
	if bootstrapQueries.Load() == 0 {
		t.Fatal("the bootstrap servers were not queried")
	}
}

func TestNewValidation(t *testing.T) {
	if _, err := New(Config{}); err == nil {
		t.Fatalf("expected error for empty server list")
	}
	if _, err := New(Config{Servers: []string{"ftp://example.com"}}); err == nil {
		t.Fatalf("expected error for unsupported scheme")
	}
	if _, err := New(Config{Mode: "bogus", Servers: []string{"127.0.0.1:53"}}); err == nil {
		t.Fatalf("expected error for unknown mode")
	}
	if _, err := ParseMode("parallel"); err != nil {
		t.Fatalf("ParseMode: %v", err)
	}
	if _, err := ParseMode("nope"); err == nil {
		t.Fatalf("expected ParseMode error")
	}
}

func TestEnsurePort(t *testing.T) {
	tests := map[string]string{
		"8.8.8.8":            "8.8.8.8:53",
		"8.8.8.8:5353":       "8.8.8.8:5353",
		"[2001:db8::1]":      "[2001:db8::1]:53",
		"[2001:db8::1]:5353": "[2001:db8::1]:5353",
	}
	for in, want := range tests {
		if got := ensurePort(in, "53"); got != want {
			t.Errorf("ensurePort(%q) = %q, want %q", in, got, want)
		}
	}
}

// The NAT64 prefix probe must be answerable through a plaintext server even
// when the first configured upstream is an unreachable encrypted endpoint.
func TestExchangePlainSkipsEncryptedEndpoints(t *testing.T) {
	plain := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.80", 60) }}
	plainAddr := startUDP(t, plain)
	doh := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.81", 60) }}
	dohServer := startDoH(t, doh)

	c, err := New(Config{
		Mode:      ModeLoadBalance,
		Servers:   []string{dohServer.URL, plainAddr},
		Timeout:   time.Second,
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	resp, err := c.ExchangePlain(context.Background(), query("ipv4only.arpa", dns.TypeA))
	if err != nil {
		t.Fatalf("ExchangePlain: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.80" {
		t.Fatalf("ExchangePlain answered %s, want the plaintext upstream", got)
	}
	if doh.count.Load() != 0 {
		t.Fatalf("ExchangePlain used the DoH endpoint %d times", doh.count.Load())
	}
	if plain.count.Load() != 1 {
		t.Fatalf("plaintext upstream received %d queries, want 1", plain.count.Load())
	}
}

func TestExchangePlainWithoutPlainEndpoint(t *testing.T) {
	doh := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.81", 60) }}
	dohServer := startDoH(t, doh)
	c, err := New(Config{Servers: []string{dohServer.URL}, Timeout: time.Second, CacheSize: -1})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()
	if _, err := c.ExchangePlain(context.Background(), query("ipv4only.arpa", dns.TypeA)); !errors.Is(err, ErrNoPlainEndpoint) {
		t.Fatalf("ExchangePlain error = %v, want ErrNoPlainEndpoint", err)
	}
}

// closeIdleTransport records CloseIdleConnections calls so the DoH pool reset
// can be asserted without real network traffic.
type closeIdleTransport struct {
	closed atomic.Int64
}

func (t *closeIdleTransport) RoundTrip(*http.Request) (*http.Response, error) {
	return nil, errors.New("closeIdleTransport does not serve requests")
}

func (t *closeIdleTransport) CloseIdleConnections() { t.closed.Add(1) }

func TestResetNetworkClosesDoHIdleConnections(t *testing.T) {
	tr := &closeIdleTransport{}
	c, err := New(Config{
		Servers:    []string{"https://dns.example/dns-query"},
		HTTPClient: &http.Client{Transport: tr},
		CacheSize:  -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()
	c.ResetNetwork()
	if got := tr.closed.Load(); got != 1 {
		t.Fatalf("CloseIdleConnections called %d times, want 1", got)
	}
}

func TestResetNetworkInvalidatesCacheGeneration(t *testing.T) {
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.90", 300) }}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: time.Second})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	ctx := context.Background()
	q := query("gen.example", dns.TypeA)
	if _, err := c.Exchange(ctx, q); err != nil {
		t.Fatalf("first Exchange: %v", err)
	}
	if c.CacheLen() != 1 {
		t.Fatalf("CacheLen = %d, want 1", c.CacheLen())
	}

	// An answer cached on the previous network must never be replayed.
	c.ResetNetwork()
	if _, err := c.Exchange(ctx, q); err != nil {
		t.Fatalf("Exchange after ResetNetwork: %v", err)
	}
	if got := h.count.Load(); got != 2 {
		t.Fatalf("upstream queried %d times, want 2 (fresh lookup after ResetNetwork)", got)
	}
}

func TestResetNetworkResetsBreaker(t *testing.T) {
	c, err := New(Config{Servers: []string{"127.0.0.1:9"}, Timeout: 100 * time.Millisecond})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	c.refreshMu.Lock()
	c.failures = refreshFailLimit + 2
	c.cooldownUntil = time.Now().Add(time.Hour)
	c.refreshing[cacheKey{name: "stale.example", qtype: dns.TypeA, qclass: dns.ClassINET}] = struct{}{}
	c.refreshMu.Unlock()

	c.ResetNetwork()

	c.refreshMu.Lock()
	failures, cooldown, refreshing := c.failures, c.cooldownUntil, len(c.refreshing)
	c.refreshMu.Unlock()
	if failures != 0 {
		t.Fatalf("failures = %d, want 0 after ResetNetwork", failures)
	}
	if !cooldown.IsZero() {
		t.Fatalf("cooldownUntil = %v, want zero after ResetNetwork", cooldown)
	}
	if refreshing != 0 {
		t.Fatalf("in-flight refreshes = %d, want 0 after ResetNetwork", refreshing)
	}
}

type flakyDoHTransport struct {
	closed    atomic.Int64
	calls     atomic.Int64
	failCount int64
	failErr   error
	answerIP  string
}

func (t *flakyDoHTransport) RoundTrip(r *http.Request) (*http.Response, error) {
	if err := r.Context().Err(); err != nil {
		return nil, err
	}
	n := t.calls.Add(1)
	if t.failCount < 0 || n <= t.failCount {
		return nil, t.failErr
	}
	body, err := io.ReadAll(r.Body)
	if err != nil {
		return nil, err
	}
	req := new(dns.Msg)
	if err := req.Unpack(body); err != nil {
		return nil, err
	}
	payload, err := answerA(req, t.answerIP, 60).Pack()
	if err != nil {
		return nil, err
	}
	return &http.Response{
		StatusCode: http.StatusOK,
		Header:     http.Header{"Content-Type": []string{"application/dns-message"}},
		Body:       io.NopCloser(bytes.NewReader(payload)),
	}, nil
}

func (t *flakyDoHTransport) CloseIdleConnections() { t.closed.Add(1) }

func TestDoHConnErrorClosesIdleAndRecovers(t *testing.T) {
	for _, tc := range []struct {
		name string
		err  error
	}{
		{name: "eof", err: io.EOF},
		{name: "timeout", err: context.DeadlineExceeded},
		{name: "broken_pipe", err: errors.New("write tcp: broken pipe")},
		{name: "conn_reset", err: errors.New("read tcp: connection reset by peer")},
	} {
		t.Run(tc.name, func(t *testing.T) {
			tr := &flakyDoHTransport{failCount: 1, failErr: tc.err, answerIP: "192.0.2.201"}
			c, err := New(Config{
				Servers:    []string{"https://dns.test/dns-query"},
				Timeout:    time.Second,
				HTTPClient: &http.Client{Transport: tr},
				CacheSize:  -1,
			})
			if err != nil {
				t.Fatalf("New: %v", err)
			}
			defer c.Close()

			if _, err := c.Exchange(context.Background(), query("stale.example", dns.TypeA)); err == nil {
				t.Fatal("first Exchange unexpectedly succeeded")
			}
			if got := tr.closed.Load(); got != 1 {
				t.Fatalf("CloseIdleConnections = %d, want 1 after connection error", got)
			}

			resp, err := c.Exchange(context.Background(), query("stale.example", dns.TypeA))
			if err != nil {
				t.Fatalf("recovery Exchange: %v", err)
			}
			if got := firstA(t, resp); got != "192.0.2.201" {
				t.Fatalf("recovered A = %s, want 192.0.2.201", got)
			}
			c.healMu.Lock()
			connFailures := c.connFailures
			c.healMu.Unlock()
			if connFailures != 0 {
				t.Fatalf("connFailures = %d, want 0 after recovery", connFailures)
			}
		})
	}

	// Caller cancellation must not evict healthy idle connections.
	tr := &flakyDoHTransport{failCount: -1, failErr: context.Canceled, answerIP: "192.0.2.201"}
	c, err := New(Config{
		Servers:    []string{"https://dns.test/dns-query"},
		Timeout:    time.Second,
		HTTPClient: &http.Client{Transport: tr},
		CacheSize:  -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := c.Exchange(ctx, query("cancel.example", dns.TypeA)); err == nil {
		t.Fatal("cancelled Exchange unexpectedly succeeded")
	}
	if got := tr.closed.Load(); got != 0 {
		t.Fatalf("CloseIdleConnections = %d on context.Canceled, want 0", got)
	}
}

func TestDoTConnErrorRecoversOnNextQuery(t *testing.T) {
	cert, pool := newTestCert(t)
	ln, err := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{cert}})
	if err != nil {
		t.Fatalf("listen tls: %v", err)
	}
	t.Cleanup(func() { _ = ln.Close() })

	var accepted atomic.Int64
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			attempt := accepted.Add(1)
			go func(c net.Conn, n int64) {
				defer c.Close()
				dc := &dns.Conn{Conn: c}
				req, err := dc.ReadMsg()
				if err != nil {
					return
				}
				if n == 1 {
					// Simulate a half-open / abruptly dropped TLS socket.
					return
				}
				_ = dc.WriteMsg(answerA(req, "192.0.2.202", 60))
			}(conn, attempt)
		}
	}()

	c, err := New(Config{
		Servers:   []string{"tls://" + ln.Addr().String()},
		Timeout:   2 * time.Second,
		TLSConfig: &tls.Config{RootCAs: pool, ServerName: "dns.test", MinVersion: tls.VersionTLS12},
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	if _, err := c.Exchange(context.Background(), query("dot-eof.example", dns.TypeA)); err == nil {
		t.Fatal("first DoT Exchange unexpectedly succeeded")
	}
	resp, err := c.Exchange(context.Background(), query("dot-eof.example", dns.TypeA))
	if err != nil {
		t.Fatalf("second DoT Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.202" {
		t.Fatalf("DoT recovered A = %s, want 192.0.2.202", got)
	}
}

func TestDoTConnectionReuseAndReset(t *testing.T) {
	cert, pool := newTestCert(t)
	ln, err := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{cert}})
	if err != nil {
		t.Fatalf("listen tls: %v", err)
	}
	t.Cleanup(func() { _ = ln.Close() })

	var accepted atomic.Int64
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			accepted.Add(1)
			go func(c net.Conn) {
				defer c.Close()
				dc := &dns.Conn{Conn: c}
				for {
					req, err := dc.ReadMsg()
					if err != nil {
						return
					}
					if err := dc.WriteMsg(answerA(req, "192.0.2.203", 60)); err != nil {
						return
					}
				}
			}(conn)
		}
	}()

	c, err := New(Config{
		Servers:   []string{"tls://" + ln.Addr().String()},
		Timeout:   2 * time.Second,
		TLSConfig: &tls.Config{RootCAs: pool, ServerName: "dns.test", MinVersion: tls.VersionTLS12},
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	for i := 0; i < 3; i++ {
		resp, err := c.Exchange(context.Background(), query("dot-reuse.example", dns.TypeA))
		if err != nil {
			t.Fatalf("query %d: %v", i, err)
		}
		if got := firstA(t, resp); got != "192.0.2.203" {
			t.Fatalf("query %d A = %s, want 192.0.2.203", i, got)
		}
	}
	if got := accepted.Load(); got != 1 {
		t.Fatalf("TLS connections accepted = %d, want 1 (reused)", got)
	}

	c.ResetNetwork()
	if _, err := c.Exchange(context.Background(), query("dot-after-reset.example", dns.TypeA)); err != nil {
		t.Fatalf("after ResetNetwork: %v", err)
	}
	if got := accepted.Load(); got != 2 {
		t.Fatalf("TLS connections after ResetNetwork = %d, want 2", got)
	}
}

func TestDoTStalePooledConnRedialsTransparently(t *testing.T) {
	cert, pool := newTestCert(t)
	ln, err := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{cert}})
	if err != nil {
		t.Fatalf("listen tls: %v", err)
	}
	t.Cleanup(func() { _ = ln.Close() })

	var accepted atomic.Int64
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			accepted.Add(1)
			go func(c net.Conn) {
				// Answer exactly one query then close, leaving the client pool
				// holding a peer-closed socket for the next exchange.
				defer c.Close()
				dc := &dns.Conn{Conn: c}
				req, err := dc.ReadMsg()
				if err != nil {
					return
				}
				_ = dc.WriteMsg(answerA(req, "192.0.2.204", 60))
			}(conn)
		}
	}()

	c, err := New(Config{
		Servers:   []string{"tls://" + ln.Addr().String()},
		Timeout:   2 * time.Second,
		TLSConfig: &tls.Config{RootCAs: pool, ServerName: "dns.test", MinVersion: tls.VersionTLS12},
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	if _, err := c.Exchange(context.Background(), query("dot-stale-1.example", dns.TypeA)); err != nil {
		t.Fatalf("first query: %v", err)
	}
	time.Sleep(30 * time.Millisecond)
	resp, err := c.Exchange(context.Background(), query("dot-stale-2.example", dns.TypeA))
	if err != nil {
		t.Fatalf("second query should transparently redial: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.204" {
		t.Fatalf("second query A = %s, want 192.0.2.204", got)
	}
	if got := accepted.Load(); got != 2 {
		t.Fatalf("accepted connections = %d, want 2", got)
	}
}

func TestExchangeCoalescesConcurrentCacheMisses(t *testing.T) {
	var hits atomic.Int64
	gate := make(chan struct{})
	firstHit := make(chan struct{}, 1)
	addr := startUDP(t, dns.HandlerFunc(func(w dns.ResponseWriter, req *dns.Msg) {
		if hits.Add(1) == 1 {
			select {
			case firstHit <- struct{}{}:
			default:
			}
		}
		<-gate
		_ = w.WriteMsg(answerA(req, "192.0.2.210", 60))
	}))

	c, err := New(Config{
		Servers: []string{addr},
		Timeout: 2 * time.Second,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	const waiters = 8
	var wg sync.WaitGroup
	errs := make(chan error, waiters)
	for i := 0; i < waiters; i++ {
		id := uint16(1000 + i)
		wg.Add(1)
		go func(txID uint16) {
			defer wg.Done()
			q := query("coalesce.example", dns.TypeA)
			q.Id = txID
			resp, err := c.Exchange(context.Background(), q)
			if err != nil {
				errs <- err
				return
			}
			if resp.Id != txID {
				errs <- fmt.Errorf("resp.Id = %d, want %d", resp.Id, txID)
				return
			}
			if got := firstA(t, resp); got != "192.0.2.210" {
				errs <- fmt.Errorf("A = %s, want 192.0.2.210", got)
			}
		}(id)
	}
	<-firstHit
	time.Sleep(40 * time.Millisecond)
	close(gate)
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Fatal(err)
	}
	if got := hits.Load(); got != 1 {
		t.Fatalf("upstream hits = %d, want 1 (coalesced across %d concurrent callers)", got, waiters)
	}
}

func TestAutoHealThresholdDebounceAndPreservesCache(t *testing.T) {
	var bootstrapQueries atomic.Int64
	bootstrapAddr := startUDP(t, dns.HandlerFunc(func(w dns.ResponseWriter, req *dns.Msg) {
		bootstrapQueries.Add(1)
		resp := new(dns.Msg)
		resp.SetReply(req)
		resp.Authoritative = true
		if len(req.Question) > 0 && req.Question[0].Qtype == dns.TypeA && req.Question[0].Name == "dns.test." {
			resp.Answer = append(resp.Answer, &dns.A{
				Hdr: dns.RR_Header{Name: "dns.test.", Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60},
				A:   net.ParseIP("127.0.0.1").To4(),
			})
		}
		_ = w.WriteMsg(resp)
	}))

	tr := &flakyDoHTransport{failCount: -1, failErr: io.EOF, answerIP: "192.0.2.205"}
	c, err := New(Config{
		Servers:    []string{"https://dns.test/dns-query"},
		Bootstrap:  []string{bootstrapAddr},
		Timeout:    time.Second,
		HTTPClient: &http.Client{Transport: tr},
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	var clockMu sync.Mutex
	current := time.Date(2026, 12, 24, 12, 0, 0, 0, time.UTC)
	c.now = func() time.Time {
		clockMu.Lock()
		defer clockMu.Unlock()
		return current
	}
	advance := func(d time.Duration) {
		clockMu.Lock()
		current = current.Add(d)
		clockMu.Unlock()
	}

	ctx := context.Background()
	if _, err := c.resolver.LookupHost(ctx, "dns.test"); err != nil {
		t.Fatalf("prime bootstrap: %v", err)
	}
	primedBootstrap := bootstrapQueries.Load()
	if primedBootstrap == 0 {
		t.Fatal("bootstrap server was not queried")
	}

	// Prime the DNS response cache; automatic self-heal must keep it intact.
	cachedQ := query("cached-survives.example", dns.TypeA)
	if !c.cache.Put(cachedQ.Question[0], answerA(cachedQ, "192.0.2.210", 300)) {
		t.Fatal("cache Put failed")
	}

	// Failure 1: below threshold, only drops endpoint idle pool; bootstrap stays cached.
	if _, err := c.Exchange(ctx, query("miss1.example", dns.TypeA)); err == nil {
		t.Fatal("miss1 unexpectedly succeeded")
	}
	if _, err := c.resolver.LookupHost(ctx, "dns.test"); err != nil {
		t.Fatalf("lookup after failure 1: %v", err)
	}
	if got := bootstrapQueries.Load(); got != primedBootstrap {
		t.Fatalf("bootstrap flushed too early after 1 failure: queries %d -> %d", primedBootstrap, got)
	}

	// Failure 2: reaches threshold -> triggers lightweight self-heal (bootstrap flushed).
	if _, err := c.Exchange(ctx, query("miss2.example", dns.TypeA)); err == nil {
		t.Fatal("miss2 unexpectedly succeeded")
	}
	if _, err := c.resolver.LookupHost(ctx, "dns.test"); err != nil {
		t.Fatalf("lookup after failure 2: %v", err)
	}
	afterFirstHeal := bootstrapQueries.Load()
	if afterFirstHeal <= primedBootstrap {
		t.Fatalf("bootstrap was not flushed on 2nd consecutive failure (queries stayed %d)", afterFirstHeal)
	}

	// DNS response cache must remain intact after auto-heal.
	resp, err := c.Exchange(ctx, cachedQ)
	if err != nil {
		t.Fatalf("cached query failed after auto-heal: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.210" {
		t.Fatalf("cached A = %s, want 192.0.2.210", got)
	}

	// Within the 3s cooldown window, further failures must not repeatedly flush bootstrap.
	advance(time.Second)
	for i := 3; i <= 5; i++ {
		_, _ = c.Exchange(ctx, query(fmt.Sprintf("miss%d.example", i), dns.TypeA))
	}
	if _, err := c.resolver.LookupHost(ctx, "dns.test"); err != nil {
		t.Fatalf("lookup during cooldown: %v", err)
	}
	if got := bootstrapQueries.Load(); got != afterFirstHeal {
		t.Fatalf("auto-heal was not debounced during cooldown: queries %d -> %d", afterFirstHeal, got)
	}

	// Once cooldown expires, the next connection failure may self-heal again.
	advance(autoHealCooldown)
	_, _ = c.Exchange(ctx, query("miss6.example", dns.TypeA))
	if _, err := c.resolver.LookupHost(ctx, "dns.test"); err != nil {
		t.Fatalf("lookup after cooldown: %v", err)
	}
	if got := bootstrapQueries.Load(); got <= afterFirstHeal {
		t.Fatalf("auto-heal did not re-arm after cooldown (queries stayed %d)", got)
	}
}

func TestLoadBalancePenalizesFailedEndpoint(t *testing.T) {
	badLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen bad tcp: %v", err)
	}
	t.Cleanup(func() { _ = badLn.Close() })

	var badHits atomic.Int64
	go func() {
		for {
			conn, err := badLn.Accept()
			if err != nil {
				return
			}
			badHits.Add(1)
			_ = conn.Close()
		}
	}()

	goodH := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.220", 60) }}
	goodAddr := startUDP(t, goodH)

	c, err := New(Config{
		Mode:      ModeLoadBalance,
		Servers:   []string{"tcp://" + badLn.Addr().String(), goodAddr},
		Timeout:   time.Second,
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	for i := 0; i < 6; i++ {
		resp, err := c.Exchange(context.Background(), query(fmt.Sprintf("lb-failover-%d.example", i), dns.TypeA))
		if err != nil {
			t.Fatalf("Exchange %d: %v", i, err)
		}
		if got := firstA(t, resp); got != "192.0.2.220" {
			t.Fatalf("Exchange %d A = %s, want 192.0.2.220", i, got)
		}
	}
	if got := badHits.Load(); got != 1 {
		t.Fatalf("bad endpoint hit %d times, want 1 (penalized after first failure)", got)
	}
	if got := goodH.count.Load(); got != 6 {
		t.Fatalf("good endpoint hit %d times, want 6", got)
	}
}

func TestLoadBalanceHedgedFailoverBeatsStalledPeer(t *testing.T) {
	slowH := &mockHandler{
		delay: 1200 * time.Millisecond,
		fn:    func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.10", 60) },
	}
	fastH := &mockHandler{
		fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.20", 60) },
	}
	slowAddr := startUDP(t, slowH)
	fastAddr := startUDP(t, fastH)

	c, err := New(Config{
		Mode:       ModeLoadBalance,
		Servers:    []string{slowAddr, fastAddr},
		Timeout:    2 * time.Second,
		HedgeDelay: 50 * time.Millisecond,
		CacheSize:  -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	start := time.Now()
	resp, err := c.Exchange(context.Background(), query("hedged.example", dns.TypeA))
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.20" {
		t.Fatalf("A = %s, want 192.0.2.20 from fast hedge peer", got)
	}
	if elapsed > 600*time.Millisecond {
		t.Fatalf("hedged failover took %v, expected < 600ms", elapsed)
	}
	health := c.Health()
	if len(health) != 2 || health[1].Server != fastAddr || health[1].Successes != 1 || health[1].Penalized {
		t.Fatalf("unexpected health snapshot: %+v", health)
	}
}

func TestLoadBalanceFastPeerSkipsHedge(t *testing.T) {
	p0 := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.30", 60) }}
	p1 := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.31", 60) }}
	addr0 := startUDP(t, p0)
	addr1 := startUDP(t, p1)

	c, err := New(Config{
		Mode:       ModeLoadBalance,
		Servers:    []string{addr0, addr1},
		Timeout:    2 * time.Second,
		HedgeDelay: 300 * time.Millisecond,
		CacheSize:  -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	resp, err := c.Exchange(context.Background(), query("fast-no-hedge.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.30" {
		t.Fatalf("A = %s, want 192.0.2.30", got)
	}
	if p0.count.Load() != 1 || p1.count.Load() != 0 {
		t.Fatalf("counts = (%d, %d), want (1, 0) without triggering hedge", p0.count.Load(), p1.count.Load())
	}
}

func TestLoadBalanceFailsOverOnRetryableRcode(t *testing.T) {
	for _, rcode := range []int{dns.RcodeServerFailure, dns.RcodeRefused} {
		t.Run(dns.RcodeToString[rcode], func(t *testing.T) {
			badH := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
				m := new(dns.Msg)
				m.SetRcode(req, rcode)
				return m
			}}
			goodH := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.41", 60) }}
			badAddr := startUDP(t, badH)
			goodAddr := startUDP(t, goodH)

			c, err := New(Config{
				Mode:       ModeLoadBalance,
				Servers:    []string{badAddr, goodAddr},
				Timeout:    time.Second,
				HedgeDelay: 200 * time.Millisecond,
				CacheSize:  -1,
			})
			if err != nil {
				t.Fatalf("New: %v", err)
			}
			defer c.Close()

			resp, err := c.Exchange(context.Background(), query("retryable.example", dns.TypeA))
			if err != nil {
				t.Fatalf("Exchange: %v", err)
			}
			if resp.Rcode != dns.RcodeSuccess || firstA(t, resp) != "192.0.2.41" {
				t.Fatalf("got rcode=%d answer=%v, want NOERROR 192.0.2.41", resp.Rcode, resp.Answer)
			}
			if badH.count.Load() != 1 || goodH.count.Load() != 1 {
				t.Fatalf("counts = (%d, %d), want (1, 1)", badH.count.Load(), goodH.count.Load())
			}
		})
	}
}

func TestLoadBalanceDoesNotFailOverOnNXDOMAIN(t *testing.T) {
	nxH := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		m := new(dns.Msg)
		m.SetRcode(req, dns.RcodeNameError)
		return m
	}}
	goodH := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.42", 60) }}
	nxAddr := startUDP(t, nxH)
	goodAddr := startUDP(t, goodH)

	c, err := New(Config{
		Mode:       ModeLoadBalance,
		Servers:    []string{nxAddr, goodAddr},
		Timeout:    time.Second,
		HedgeDelay: 200 * time.Millisecond,
		CacheSize:  -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	resp, err := c.Exchange(context.Background(), query("missing.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if resp.Rcode != dns.RcodeNameError {
		t.Fatalf("rcode = %d, want NXDOMAIN", resp.Rcode)
	}
	if goodH.count.Load() != 0 {
		t.Fatalf("backup peer hit %d times on NXDOMAIN, want 0", goodH.count.Load())
	}
}

func TestParallelPrefersHealthyOverFastSERVFAIL(t *testing.T) {
	badH := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		m := new(dns.Msg)
		m.SetRcode(req, dns.RcodeServerFailure)
		return m
	}}
	goodH := &mockHandler{
		delay: 40 * time.Millisecond,
		fn:    func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.43", 60) },
	}
	badAddr := startUDP(t, badH)
	goodAddr := startUDP(t, goodH)

	c, err := New(Config{
		Mode:      ModeParallel,
		Servers:   []string{badAddr, goodAddr},
		Timeout:   time.Second,
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	resp, err := c.Exchange(context.Background(), query("parallel-sf.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if resp.Rcode != dns.RcodeSuccess || firstA(t, resp) != "192.0.2.43" {
		t.Fatalf("got rcode=%d answer=%v, want NOERROR 192.0.2.43", resp.Rcode, resp.Answer)
	}
}

func TestFallbackRecoversFromPrimarySERVFAIL(t *testing.T) {
	primaryH := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		m := new(dns.Msg)
		m.SetRcode(req, dns.RcodeServerFailure)
		return m
	}}
	fallbackH := &mockHandler{fn: func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.44", 60) }}
	primaryAddr := startUDP(t, primaryH)
	fallbackAddr := startUDP(t, fallbackH)

	c, err := New(Config{
		Mode:      ModeLoadBalance,
		Servers:   []string{primaryAddr},
		Fallback:  []string{fallbackAddr},
		Timeout:   time.Second,
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	resp, err := c.Exchange(context.Background(), query("fallback-sf.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange: %v", err)
	}
	if resp.Rcode != dns.RcodeSuccess || firstA(t, resp) != "192.0.2.44" {
		t.Fatalf("got rcode=%d answer=%v, want NOERROR 192.0.2.44", resp.Rcode, resp.Answer)
	}
}

func TestServeStaleOnUpstreamFailureWhenOptimisticDisabled(t *testing.T) {
	var mode atomic.Int32 // 0 = healthy, 1 = SERVFAIL, 2 = bad txid (transport error)
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		switch mode.Load() {
		case 1:
			m := new(dns.Msg)
			m.SetRcode(req, dns.RcodeServerFailure)
			return m
		case 2:
			m := new(dns.Msg)
			m.SetReply(req)
			m.Id = req.Id ^ 0xFFFF
			return m
		default:
			return answerA(req, "192.0.2.45", 1)
		}
	}}
	addr := startUDP(t, h)
	c, err := New(Config{
		Servers:         []string{addr},
		Timeout:         300 * time.Millisecond,
		OptimisticCache: boolPtr(false),
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	ctx := context.Background()
	q := query("rfc8767.example", dns.TypeA)
	if resp, err := c.Exchange(ctx, q); err != nil || firstA(t, resp) != "192.0.2.45" {
		t.Fatalf("prime failed: resp=%v err=%v", resp, err)
	}
	time.Sleep(1100 * time.Millisecond)

	// SERVFAIL from upstream falls back to the expired cache entry with stale TTL.
	mode.Store(1)
	resp, err := c.Exchange(ctx, query("rfc8767.example", dns.TypeA))
	if err != nil {
		t.Fatalf("stale fallback on SERVFAIL failed: %v", err)
	}
	if resp.Rcode != dns.RcodeSuccess || firstA(t, resp) != "192.0.2.45" {
		t.Fatalf("got rcode=%d answer=%v, want stale 192.0.2.45", resp.Rcode, resp.Answer)
	}
	if ttl := resp.Answer[0].Header().Ttl; ttl != 5 {
		t.Fatalf("stale TTL = %d, want 5", ttl)
	}

	// Transport failure also falls back to the retained stale entry.
	mode.Store(2)
	resp, err = c.Exchange(ctx, query("rfc8767.example", dns.TypeA))
	if err != nil || firstA(t, resp) != "192.0.2.45" {
		t.Fatalf("stale fallback on transport error: resp=%v err=%v", resp, err)
	}

	// Network reset invalidates stale fallback across networks.
	c.ResetNetwork()
	if _, err := c.Exchange(ctx, query("rfc8767.example", dns.TypeA)); err == nil {
		t.Fatal("expected error after ResetNetwork invalidated stale cache")
	}
}

func TestLoadBalancePrefersFasterPeerByEWMAAndReprobes(t *testing.T) {
	var slowFirst atomic.Bool
	slowFirst.Store(true)

	h1 := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		if slowFirst.Load() {
			time.Sleep(55 * time.Millisecond)
		}
		return answerA(req, "192.0.2.51", 60)
	}}
	h2 := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		if !slowFirst.Load() {
			time.Sleep(55 * time.Millisecond)
		}
		return answerA(req, "192.0.2.52", 60)
	}}
	a1 := startUDP(t, h1)
	a2 := startUDP(t, h2)

	c, err := New(Config{
		Mode:       ModeLoadBalance,
		Servers:    []string{a1, a2},
		Timeout:    time.Second,
		HedgeDelay: -1, // disable hedging so counts reflect direct EWMA routing
		CacheSize:  -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	ctx := context.Background()
	// Warm up both peers so both have measured EWMA latency.
	for i := 0; i < 2; i++ {
		if _, err := c.Exchange(ctx, query("warmup"+string(rune('a'+i))+".example", dns.TypeA)); err != nil {
			t.Fatalf("warmup %d: %v", i, err)
		}
	}

	fastHits := 0
	slowHits := 0
	for i := 0; i < 14; i++ {
		resp, err := c.Exchange(ctx, query("phase1-"+string(rune('a'+i))+".example", dns.TypeA))
		if err != nil {
			t.Fatalf("phase1 %d: %v", i, err)
		}
		if firstA(t, resp) == "192.0.2.52" {
			fastHits++
		} else {
			slowHits++
		}
	}
	if fastHits < 11 {
		t.Fatalf("expected EWMA routing to prefer fast peer (192.0.2.52): fast=%d slow=%d", fastHits, slowHits)
	}

	// Flip which peer is fast; periodic re-probes must eventually shift traffic to h1.
	slowFirst.Store(false)
	for i := 0; i < 36; i++ {
		if _, err := c.Exchange(ctx, query("flip"+string(rune('a'+(i%26)))+string(rune('0'+(i/26)))+".example", dns.TypeA)); err != nil {
			t.Fatalf("flip %d: %v", i, err)
		}
	}
	h1After := 0
	h2After := 0
	for i := 0; i < 12; i++ {
		resp, err := c.Exchange(ctx, query("phase2-"+string(rune('a'+i))+".example", dns.TypeA))
		if err != nil {
			t.Fatalf("phase2 %d: %v", i, err)
		}
		if firstA(t, resp) == "192.0.2.51" {
			h1After++
		} else {
			h2After++
		}
	}
	if h1After < 9 {
		t.Fatalf("expected periodic re-probe to flip preference to recovered peer (192.0.2.51): h1=%d h2=%d", h1After, h2After)
	}

	// ResetNetwork clears stale EWMA stats so the next network probes fresh.
	c.ResetNetwork()
	for _, h := range c.Health() {
		if h.AvgMS != 0 {
			t.Fatalf("expected AvgMS=0 after ResetNetwork, got %+v", h)
		}
	}
}

func TestCacheProactivePrefetchForHotDomains(t *testing.T) {
	var upstreamHits atomic.Int32
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		n := upstreamHits.Add(1)
		if n == 1 {
			return answerA(req, "192.0.2.81", 60)
		}
		return answerA(req, "192.0.2.82", 60)
	}}
	addr := startUDP(t, h)
	c, err := New(Config{
		Servers: []string{addr},
		Timeout: time.Second,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	ctx := context.Background()
	q := query("hot.example", dns.TypeA)
	// Initial miss populates cache (hits=0).
	if resp, err := c.Exchange(ctx, q); err != nil || firstA(t, resp) != "192.0.2.81" {
		t.Fatalf("prime failed: resp=%v err=%v", resp, err)
	}
	// First cache hit (hits=1, still early in TTL) must not trigger prefetch.
	if resp, err := c.Exchange(ctx, query("hot.example", dns.TypeA)); err != nil || firstA(t, resp) != "192.0.2.81" {
		t.Fatalf("first hit failed: resp=%v err=%v", resp, err)
	}
	if upstreamHits.Load() != 1 {
		t.Fatalf("early hit triggered upstream: %d", upstreamHits.Load())
	}

	// Age the cached entry into the final 10% of its 60s TTL (56s elapsed, 4s remaining).
	key := keyFromQuestion(q.Question[0])
	c.cache.mu.Lock()
	el := c.cache.items[key]
	entry := el.Value.(*cacheEntry)
	now := time.Now()
	entry.stored = now.Add(-56 * time.Second)
	entry.expires = now.Add(4 * time.Second)
	c.cache.mu.Unlock()

	// Second cache hit inside final 10% returns cached IP immediately and prefetches in background.
	if resp, err := c.Exchange(ctx, query("hot.example", dns.TypeA)); err != nil || firstA(t, resp) != "192.0.2.81" {
		t.Fatalf("prefetch hit failed: resp=%v err=%v", resp, err)
	}
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if upstreamHits.Load() >= 2 {
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	if upstreamHits.Load() < 2 {
		t.Fatalf("expected proactive prefetch upstream call, hits=%d", upstreamHits.Load())
	}

	// Subsequent query now serves the refreshed IP before expiry!
	deadline = time.Now().Add(2 * time.Second)
	gotNew := false
	for time.Now().Before(deadline) {
		resp, err := c.Exchange(ctx, query("hot.example", dns.TypeA))
		if err == nil && firstA(t, resp) == "192.0.2.82" {
			gotNew = true
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	if !gotNew {
		t.Fatal("cache was not refreshed to 192.0.2.82 by proactive prefetch")
	}
}

func TestDoHRFC8484ZeroIDAndStalePooledConnRetry(t *testing.T) {
	var sawZeroID atomic.Bool
	var hits atomic.Int64

	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		n := hits.Add(1)
		body, err := io.ReadAll(r.Body)
		if err != nil {
			http.Error(w, "bad body", http.StatusBadRequest)
			return
		}
		req := new(dns.Msg)
		if err := req.Unpack(body); err != nil {
			http.Error(w, "bad dns", http.StatusBadRequest)
			return
		}
		if req.Id == 0 {
			sawZeroID.Store(true)
		}
		if n == 2 {
			// Simulate mobile NAT silently killing a pooled keep-alive socket mid-request.
			if hj, ok := w.(http.Hijacker); ok {
				if conn, _, err := hj.Hijack(); err == nil {
					_ = conn.Close()
					return
				}
			}
		}
		out, err := answerA(req, "192.0.2.91", 60).Pack()
		if err != nil {
			http.Error(w, "pack", http.StatusInternalServerError)
			return
		}
		w.Header().Set("Content-Type", "application/dns-message")
		_, _ = w.Write(out)
	}))
	defer srv.Close()

	// Disable HTTP/2 so the Hijack simulates an HTTP/1.1 pooled keep-alive EOF deterministically.
	tr := srv.Client().Transport.(*http.Transport).Clone()
	tr.ForceAttemptHTTP2 = false
	tr.TLSNextProto = map[string]func(string, *tls.Conn) http.RoundTripper{}
	hc := &http.Client{Transport: tr, Timeout: 2 * time.Second}

	c, err := New(Config{
		Servers:    []string{srv.URL + "/dns-query"},
		HTTPClient: hc,
		Timeout:    2 * time.Second,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	ctx := context.Background()
	q1 := query("doh-id.example", dns.TypeA)
	q1.Id = 0x4242
	resp1, err := c.Exchange(ctx, q1)
	if err != nil {
		t.Fatalf("first DoH Exchange: %v", err)
	}
	if resp1.Id != 0x4242 {
		t.Fatalf("resp1.Id = %#x, want 0x4242", resp1.Id)
	}
	if !sawZeroID.Load() {
		t.Fatal("DoH wire request did not use RFC 8484 ID=0")
	}

	// Second query reuses the pooled connection, hits abrupt close on hit #2,
	// transparently redials on hit #3, and succeeds without error!
	q2 := query("doh-retry.example", dns.TypeA)
	q2.Id = 0x5151
	resp2, err := c.Exchange(ctx, q2)
	if err != nil {
		t.Fatalf("stale pooled DoH conn did not transparently retry: %v", err)
	}
	if resp2.Id != 0x5151 || firstA(t, resp2) != "192.0.2.91" {
		t.Fatalf("unexpected retry response: id=%#x ip=%s", resp2.Id, firstA(t, resp2))
	}
	if got := hits.Load(); got != 3 {
		t.Fatalf("hits = %d, want 3 (1 prime + 1 stale EOF + 1 fresh retry)", got)
	}
}

func TestLoadBalancePenalizesServfailInsteadOfRewardingLatency(t *testing.T) {
	badH := &mockHandler{
		fn: func(req *dns.Msg) *dns.Msg {
			m := new(dns.Msg)
			m.SetRcode(req, dns.RcodeServerFailure)
			return m
		},
	}
	goodH := &mockHandler{
		delay: 25 * time.Millisecond,
		fn:    func(req *dns.Msg) *dns.Msg { return answerA(req, "192.0.2.222", 60) },
	}
	badAddr := startUDP(t, badH)
	goodAddr := startUDP(t, goodH)

	c, err := New(Config{
		Mode:      ModeLoadBalance,
		Servers:   []string{badAddr, goodAddr},
		Timeout:   time.Second,
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	for i := 0; i < 6; i++ {
		resp, err := c.Exchange(context.Background(), query(fmt.Sprintf("sf-%d.example", i), dns.TypeA))
		if err != nil {
			t.Fatalf("Exchange %d: %v", i, err)
		}
		if got := firstA(t, resp); got != "192.0.2.222" {
			t.Fatalf("Exchange %d A = %s, want 192.0.2.222", i, got)
		}
	}
	if got := badH.count.Load(); got != 1 {
		t.Fatalf("fast SERVFAIL peer hit %d times, want 1 (must be penalized, not rewarded by EWMA)", got)
	}
	health := c.Health()
	if len(health) != 2 || !health[0].Penalized || health[0].Failures == 0 || health[0].Successes != 0 {
		t.Fatalf("unexpected SERVFAIL peer health: %+v", health)
	}
}

func TestCacheConcurrentGetAndPut(t *testing.T) {
	cache := NewCache(32, 60*time.Second)
	q := dns.Question{Name: "hot.example.", Qtype: dns.TypeA, Qclass: dns.ClassINET}
	req := query("hot.example", dns.TypeA)
	cache.Put(q, answerA(req, "192.0.2.10", 30))

	var wg sync.WaitGroup
	for g := 0; g < 8; g++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			for i := 0; i < 200; i++ {
				if id%2 == 0 {
					msg, ok := cache.Get(q)
					if !ok || msg == nil || len(msg.Answer) != 1 {
						t.Errorf("cache miss or corrupt answer on hot key")
						return
					}
					// Mutate returned copy to confirm no aliasing with cached entry.
					msg.Answer[0].Header().Ttl = 9999
				} else {
					cache.Put(q, answerA(req, "192.0.2.10", 30))
				}
			}
		}(g)
	}
	wg.Wait()
}

func TestDoTRejectsMismatchedResponseID(t *testing.T) {
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		resp := answerA(req, "192.0.2.55", 60)
		resp.Id = req.Id ^ 0xFFFF
		return resp
	}}
	addr, pool := startTLS(t, h)
	c, err := New(Config{
		Servers:   []string{"tls://" + addr},
		Timeout:   time.Second,
		TLSConfig: &tls.Config{RootCAs: pool, ServerName: "127.0.0.1"},
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	q := query("dot-bad-id.example", dns.TypeA)
	q.Id = 0x1234
	if resp, err := c.Exchange(context.Background(), q); err == nil {
		t.Fatalf("expected error on mismatched DoT DNS ID, got resp id=%#x", resp.Id)
	}
}

func TestExchangeCoalescedConcurrentFollowersPreserveDistinctIDs(t *testing.T) {
	started := make(chan struct{})
	release := make(chan struct{})
	var calls atomic.Int32
	h := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		if calls.Add(1) == 1 {
			close(started)
			<-release
		}
		return answerA(req, "192.0.2.77", 60)
	}}
	addr := startUDP(t, h)
	c, err := New(Config{Servers: []string{addr}, Timeout: 2 * time.Second})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	const n = 6
	results := make([]*dns.Msg, n)
	errs := make([]error, n)
	var wg sync.WaitGroup
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			if idx > 0 {
				<-started
			}
			q := query("coalesce-fastpath.example", dns.TypeA)
			q.Id = uint16(0x2000 + idx)
			results[idx], errs[idx] = c.Exchange(context.Background(), q)
		}(i)
	}
	<-started
	time.Sleep(30 * time.Millisecond)
	close(release)
	wg.Wait()

	if got := calls.Load(); got != 1 {
		t.Fatalf("upstream calls = %d, want 1", got)
	}
	for i := 0; i < n; i++ {
		if errs[i] != nil {
			t.Fatalf("caller %d err = %v", i, errs[i])
		}
		if results[i].Id != uint16(0x2000+i) {
			t.Fatalf("caller %d id = %#x, want %#x", i, results[i].Id, uint16(0x2000+i))
		}
	}
}

func TestDoHResetNetworkRotatesActiveHTTP2Client(t *testing.T) {
	started := make(chan struct{})
	release := make(chan struct{})
	var reqCount atomic.Int32

	ts := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		raw, err := io.ReadAll(r.Body)
		if err != nil {
			http.Error(w, "read", http.StatusBadRequest)
			return
		}
		var req dns.Msg
		if err := req.Unpack(raw); err != nil {
			http.Error(w, "unpack", http.StatusBadRequest)
			return
		}
		n := reqCount.Add(1)
		if n == 1 {
			close(started)
			<-release
		}
		resp := answerA(&req, "192.0.2.88", 60)
		wire, _ := resp.Pack()
		w.Header().Set("Content-Type", "application/dns-message")
		_, _ = w.Write(wire)
	}))
	ts.EnableHTTP2 = true
	ts.StartTLS()
	defer ts.Close()

	c, err := New(Config{
		Servers:   []string{ts.URL + "/dns-query"},
		Timeout:   2 * time.Second,
		TLSConfig: &tls.Config{InsecureSkipVerify: true},
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	ep := c.servers[0]
	before := ep.httpClient.Load()
	tr, ok := before.Transport.(*http.Transport)
	if !ok || tr.HTTP2 == nil || tr.HTTP2.SendPingTimeout <= 0 || tr.HTTP2.PingTimeout <= 0 {
		t.Fatalf("expected DoH transport with HTTP2 ping timeouts configured, got %+v", before.Transport)
	}

	// Keep one HTTP/2 stream actively in flight while ResetNetwork runs:
	// CloseIdleConnections alone would keep the old HTTP/2 ClientConn in the pool,
	// whereas rotating swaps in a fresh http.Client immediately.
	done := make(chan error, 1)
	go func() {
		_, err := c.Exchange(context.Background(), query("inflight-h2.example", dns.TypeA))
		done <- err
	}()
	<-started

	c.ResetNetwork()
	after := ep.httpClient.Load()
	if after == before {
		t.Fatal("ResetNetwork did not rotate DoH http.Client away from active HTTP/2 transport")
	}

	// A new query must succeed immediately on the rotated client while the old
	// in-flight stream is still blocked on the retired transport.
	resp, err := c.Exchange(context.Background(), query("fresh-after-reset.example", dns.TypeA))
	if err != nil {
		close(release)
		t.Fatalf("Exchange after ResetNetwork: %v", err)
	}
	if got := firstA(t, resp); got != "192.0.2.88" {
		close(release)
		t.Fatalf("A = %s, want 192.0.2.88", got)
	}

	close(release)
	if err := <-done; err != nil {
		t.Fatalf("in-flight query on retired transport failed: %v", err)
	}
}

func TestFallbackRecoversWhenPrimaryBlackholesBoundedContext(t *testing.T) {
	// Blackhole primary never replies; before reserving fallback deadline budget,
	// primary consumed 100% of ctx's timeout and fallback was never attempted.
	releaseBlackhole := make(chan struct{})
	defer close(releaseBlackhole)
	cancelProbeEntered := make(chan struct{})
	var cancelProbeOnce sync.Once
	blackhole := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		if len(req.Question) > 0 && req.Question[0].Name == "canceled.example." {
			cancelProbeOnce.Do(func() { close(cancelProbeEntered) })
		}
		<-releaseBlackhole
		return nil
	}}
	var fallbackHits atomic.Int32
	fallback := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		fallbackHits.Add(1)
		return answerA(req, "198.51.100.77", 60)
	}}
	primaryAddr := startUDP(t, blackhole)
	fallbackAddr := startUDP(t, fallback)

	c, err := New(Config{
		Mode:      ModeLoadBalance,
		Servers:   []string{primaryAddr},
		Fallback:  []string{fallbackAddr},
		Timeout:   2 * time.Second,
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	ctx, cancel := context.WithTimeout(context.Background(), 600*time.Millisecond)
	defer cancel()
	resp, err := c.Exchange(ctx, query("blackhole-fallback.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange with bounded ctx failed to reach fallback: %v", err)
	}
	if got := firstA(t, resp); got != "198.51.100.77" {
		t.Fatalf("A = %s, want 198.51.100.77", got)
	}

	// Explicit parent cancellation must stop immediately without calling fallback.
	beforeHits := fallbackHits.Load()
	cancelCtx, cancelNow := context.WithCancel(context.Background())
	go func() {
		<-cancelProbeEntered
		cancelNow()
	}()
	if _, err := c.Exchange(cancelCtx, query("canceled.example", dns.TypeA)); !errors.Is(err, context.Canceled) {
		t.Fatalf("canceled Exchange err = %v, want context.Canceled", err)
	}
	if fallbackHits.Load() != beforeHits {
		t.Fatal("fallback should not be invoked when caller cancels context")
	}
}

func TestLoadBalanceThirdPeerRecoversWhenHedgedPairBlackholes(t *testing.T) {
	blackhole := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		time.Sleep(2 * time.Second)
		return nil
	}}
	good := &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		return answerA(req, "203.0.113.33", 60)
	}}
	bh1 := startUDP(t, blackhole)
	bh2 := startUDP(t, blackhole)
	goodAddr := startUDP(t, good)

	c, err := New(Config{
		Mode:       ModeLoadBalance,
		Servers:    []string{bh1, bh2, goodAddr},
		Timeout:    2 * time.Second,
		HedgeDelay: 40 * time.Millisecond,
		CacheSize:  -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	ctx, cancel := context.WithTimeout(context.Background(), 600*time.Millisecond)
	defer cancel()
	resp, err := c.Exchange(ctx, query("third-peer.example", dns.TypeA))
	if err != nil {
		t.Fatalf("Exchange failed to reach 3rd peer: %v", err)
	}
	if got := firstA(t, resp); got != "203.0.113.33" {
		t.Fatalf("A = %s, want 203.0.113.33", got)
	}
}

func TestParseDomainSpec(t *testing.T) {
	domains, unqualified, server, scoped, err := ParseDomainSpec("[/Corp.LAN/*.internal.home./]192.168.1.1")
	if err != nil || !scoped || unqualified || server != "192.168.1.1" {
		t.Fatalf("unexpected parse: domains=%v unqualified=%v server=%q scoped=%v err=%v", domains, unqualified, server, scoped, err)
	}
	if len(domains) != 2 || domains[0] != "corp.lan" || domains[1] != "internal.home" {
		t.Fatalf("domains = %v, want [corp.lan internal.home]", domains)
	}

	_, unqualified, server, scoped, err = ParseDomainSpec("[//]192.168.1.1:5353")
	if err != nil || !scoped || !unqualified || server != "192.168.1.1:5353" {
		t.Fatalf("unqualified parse failed: unqualified=%v server=%q scoped=%v err=%v", unqualified, server, scoped, err)
	}

	for _, plain := range []string{"1.1.1.1", "[2400:3200::1]:53", "https://dns.alidns.com/dns-query"} {
		_, _, gotServer, isScoped, err := ParseDomainSpec(plain)
		if err != nil || isScoped || gotServer != plain {
			t.Fatalf("plain %q parsed wrong: server=%q scoped=%v err=%v", plain, gotServer, isScoped, err)
		}
	}

	for _, bad := range []string{"[/]1.1.1.1", "[/corp.lan/]", "[/-bad/]1.1.1.1", "[//]", "[/corp//lan/]1.1.1.1"} {
		if _, _, _, _, err := ParseDomainSpec(bad); err == nil {
			t.Errorf("expected error for invalid spec %q", bad)
		}
	}
}

func TestSplitDNSRoutingPrecedenceAndIsolation(t *testing.T) {
	defaultSrv := startUDP(t, &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		return answerA(req, "1.1.1.1", 60)
	}})
	corpSrv := startUDP(t, &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		return answerA(req, "10.0.0.10", 60)
	}})
	subCorpSrv := startUDP(t, &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		return answerA(req, "10.20.0.20", 60)
	}})
	unqualifiedSrv := startUDP(t, &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		return answerA(req, "192.168.1.50", 60)
	}})
	var fallbackHits atomic.Int64
	fallbackSrv := startUDP(t, &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		fallbackHits.Add(1)
		return answerA(req, "8.8.8.8", 60)
	}})

	if _, err := New(Config{
		Servers: []string{"[/corp.lan/]" + corpSrv},
	}); err == nil {
		t.Fatal("expected error when no unscoped default server is configured")
	}

	c, err := New(Config{
		Mode:      ModeLoadBalance,
		Servers:   []string{defaultSrv, "[/corp.lan/]" + corpSrv, "[/dev.corp.lan/]" + subCorpSrv, "[//]" + unqualifiedSrv, "[/dead.internal/]127.0.0.1:1"},
		Fallback:  []string{fallbackSrv},
		Timeout:   200 * time.Millisecond,
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	cases := []struct {
		name string
		want string
	}{
		{"example.com", "1.1.1.1"},
		{"notcorp.lan", "1.1.1.1"},
		{"git.corp.lan", "10.0.0.10"},
		{"corp.lan", "10.0.0.10"},
		{"api.dev.corp.lan", "10.20.0.20"},
		{"nas", "192.168.1.50"},
	}
	for _, tc := range cases {
		resp, err := c.Exchange(context.Background(), query(tc.name, dns.TypeA))
		if err != nil {
			t.Fatalf("Exchange(%s): %v", tc.name, err)
		}
		if got := firstA(t, resp); got != tc.want {
			t.Fatalf("Exchange(%s) = %s, want %s", tc.name, got, tc.want)
		}
	}

	// Failing scoped upstream must never leak internal query to public fallback.
	if _, err := c.Exchange(context.Background(), query("secret.dead.internal", dns.TypeA)); err == nil {
		t.Fatal("expected error from dead scoped upstream")
	}
	if fallbackHits.Load() != 0 {
		t.Fatalf("scoped split-DNS query leaked to fallback (%d hits)", fallbackHits.Load())
	}

	// healNetwork must also clear unhealthy penalties on scopedEndpoints.
	c.scopedEndpoints[0].markUnhealthy(time.Now())
	if !c.scopedEndpoints[0].health(time.Now()).Penalized {
		t.Fatal("expected scoped endpoint to be penalized")
	}
	c.healNetwork()
	if c.scopedEndpoints[0].health(time.Now()).Penalized {
		t.Fatal("healNetwork failed to clear penalty on scoped endpoint")
	}

	describeCases := []struct {
		name string
		want string
	}{
		{"example.com", string(ModeLoadBalance) + " " + defaultSrv},
		{"git.corp.lan", string(ModeLoadBalance) + " [/corp.lan/]" + corpSrv},
		{"api.dev.corp.lan", string(ModeLoadBalance) + " [/dev.corp.lan/]" + subCorpSrv},
		{"nas", string(ModeLoadBalance) + " [//]" + unqualifiedSrv},
	}
	for _, tc := range describeCases {
		if got := c.DescribeForQuery(query(tc.name, dns.TypeA)); got != tc.want {
			t.Fatalf("DescribeForQuery(%s) = %q, want %q", tc.name, got, tc.want)
		}
	}
}

func TestExchangeDoesNotCacheAcrossResetNetwork(t *testing.T) {
	entered := make(chan struct{})
	release := make(chan struct{})
	var releaseOnce sync.Once
	defer releaseOnce.Do(func() { close(release) })
	var hits atomic.Int32
	srv := startUDP(t, &mockHandler{fn: func(req *dns.Msg) *dns.Msg {
		n := hits.Add(1)
		if n == 1 {
			close(entered)
			<-release
			return answerA(req, "198.51.100.1", 60)
		}
		return answerA(req, "203.0.113.2", 60)
	}})
	c, err := New(Config{
		Servers:   []string{srv},
		CacheSize: 64,
		Timeout:   time.Second,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer c.Close()

	done := make(chan string, 1)
	go func() {
		resp, err := c.Exchange(context.Background(), query("epoch.example", dns.TypeA))
		if err != nil {
			done <- err.Error()
			return
		}
		done <- firstA(t, resp)
	}()

	<-entered
	c.ResetNetwork()
	releaseOnce.Do(func() { close(release) })
	if got := <-done; got != "198.51.100.1" {
		t.Fatalf("in-flight answer = %s, want 198.51.100.1", got)
	}

	// Next query must not hit the pre-ResetNetwork answer from cache.
	resp2, err := c.Exchange(context.Background(), query("epoch.example", dns.TypeA))
	if err != nil {
		t.Fatalf("post-reset Exchange: %v", err)
	}
	if got := firstA(t, resp2); got != "203.0.113.2" {
		t.Fatalf("post-reset answer = %s, want 203.0.113.2", got)
	}
}
