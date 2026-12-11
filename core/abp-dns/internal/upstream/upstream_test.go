package upstream

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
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
