package bootstrap

import (
	"context"
	"net"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/miekg/dns"
)

// startBootstrapDNS answers A/AAAA for the names in answers and counts every
// query it receives.
func startBootstrapDNS(t *testing.T, answers map[string]string) (string, *atomic.Int64) {
	t.Helper()
	queries := new(atomic.Int64)
	handler := dns.HandlerFunc(func(w dns.ResponseWriter, req *dns.Msg) {
		queries.Add(1)
		resp := new(dns.Msg)
		resp.SetReply(req)
		resp.Authoritative = true
		if len(req.Question) > 0 {
			q := req.Question[0]
			name := strings.TrimSuffix(strings.ToLower(q.Name), ".")
			if ip, ok := answers[name]; ok && q.Qtype == dns.TypeA {
				resp.Answer = append(resp.Answer, &dns.A{
					Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60},
					A:   net.ParseIP(ip).To4(),
				})
			}
		}
		_ = w.WriteMsg(resp)
	})
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen udp: %v", err)
	}
	srv := &dns.Server{PacketConn: pc, Net: "udp", Handler: handler}
	go func() { _ = srv.ActivateAndServe() }()
	t.Cleanup(func() { _ = srv.Shutdown() })
	return pc.LocalAddr().String(), queries
}

func TestServersFallbackAndNormalization(t *testing.T) {
	got := Servers(nil)
	want := []string{"223.5.5.5:53", "119.29.29.29:53"}
	if strings.Join(got, ",") != strings.Join(want, ",") {
		t.Fatalf("default servers = %v, want %v", got, want)
	}
	if got := Servers([]string{"1.1.1.1", "[2001:db8::1]", "10.0.0.1:5353"}); strings.Join(got, ",") != "1.1.1.1:53,[2001:db8::1]:53,10.0.0.1:5353" {
		t.Fatalf("normalized servers = %v", got)
	}
	// Host names and unusable addresses must never be used: they would need
	// the resolver this package replaces. (config.ValidateDNS additionally
	// rejects loopback bootstrap servers; tests use loopback addresses.)
	got = Servers([]string{"dns.example", "0.0.0.0", "1.1.1.1:0"})
	if strings.Join(got, ",") != strings.Join(want, ",") {
		t.Fatalf("invalid servers kept: %v", got)
	}
}

func TestLookupHostUsesExplicitServers(t *testing.T) {
	addr, queries := startBootstrapDNS(t, map[string]string{"sub.example": "192.0.2.9"})
	r := New([]string{addr}, time.Second)

	ips, err := r.LookupHost(context.Background(), "sub.example.")
	if err != nil {
		t.Fatalf("LookupHost: %v", err)
	}
	if len(ips) != 1 || ips[0].String() != "192.0.2.9" {
		t.Fatalf("addrs = %v", ips)
	}
	if queries.Load() != 2 {
		// One A and one AAAA query; no system resolver involvement.
		t.Fatalf("queries = %d, want 2", queries.Load())
	}

	// The second lookup is answered from the bootstrap cache.
	if _, err := r.LookupHost(context.Background(), "sub.example"); err != nil {
		t.Fatalf("cached LookupHost: %v", err)
	}
	if queries.Load() != 2 {
		t.Fatalf("cache miss: queries = %d, want 2", queries.Load())
	}
}

func TestLookupHostLiteralIPNeedsNoServer(t *testing.T) {
	r := New([]string{"127.0.0.1:1"}, time.Second)
	ips, err := r.LookupHost(context.Background(), "192.0.2.10")
	if err != nil {
		t.Fatalf("LookupHost: %v", err)
	}
	if len(ips) != 1 || ips[0].String() != "192.0.2.10" {
		t.Fatalf("addrs = %v", ips)
	}
}

func TestDialContextResolvesThenDials(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer ln.Close()
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			_ = conn.Close()
		}
	}()
	_, port, err := net.SplitHostPort(ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}

	addr, _ := startBootstrapDNS(t, map[string]string{"service.example": "127.0.0.1"})
	r := New([]string{addr}, time.Second)

	conn, err := r.DialContext(context.Background(), "tcp", net.JoinHostPort("service.example", port))
	if err != nil {
		t.Fatalf("DialContext: %v", err)
	}
	if err := conn.Close(); err != nil {
		t.Fatalf("close: %v", err)
	}
}

func TestDialContextReportsResolutionFailure(t *testing.T) {
	// No server answers: the returned error must mention the host.
	r := New([]string{"127.0.0.1:1"}, 200*time.Millisecond)
	if _, err := r.DialContext(context.Background(), "tcp", "missing.example:443"); err == nil {
		t.Fatal("expected a resolution error")
	} else if !strings.Contains(err.Error(), "missing.example") {
		t.Fatalf("error = %v", err)
	}
}

func TestLookupHostSingleflightCoalescesConcurrentQueries(t *testing.T) {
	queries := new(atomic.Int64)
	handler := dns.HandlerFunc(func(w dns.ResponseWriter, req *dns.Msg) {
		queries.Add(1)
		time.Sleep(40 * time.Millisecond)
		resp := new(dns.Msg)
		resp.SetReply(req)
		if len(req.Question) > 0 && req.Question[0].Qtype == dns.TypeA {
			resp.Answer = append(resp.Answer, &dns.A{
				Hdr: dns.RR_Header{Name: req.Question[0].Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60},
				A:   net.ParseIP("192.0.2.55").To4(),
			})
		}
		_ = w.WriteMsg(resp)
	})
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := &dns.Server{PacketConn: pc, Net: "udp", Handler: handler}
	go func() { _ = srv.ActivateAndServe() }()
	t.Cleanup(func() { _ = srv.Shutdown() })

	r := New([]string{pc.LocalAddr().String()}, 2*time.Second)
	var wg sync.WaitGroup
	errs := make(chan error, 8)
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			ips, err := r.LookupHost(context.Background(), "doh.concurrent.example")
			if err != nil {
				errs <- err
				return
			}
			if len(ips) != 1 || ips[0].String() != "192.0.2.55" {
				errs <- context.DeadlineExceeded
			}
		}()
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Fatalf("concurrent LookupHost failed: %v", err)
	}
	if got := queries.Load(); got != 2 {
		t.Fatalf("singleflight queries = %d, want 2 (1 A + 1 AAAA)", got)
	}
}

func TestResolveDoesNotStallOnDroppedAAAA(t *testing.T) {
	handler := dns.HandlerFunc(func(w dns.ResponseWriter, req *dns.Msg) {
		if len(req.Question) == 0 {
			return
		}
		if req.Question[0].Qtype == dns.TypeAAAA {
			// Simulate blackholed AAAA response (never replies).
			return
		}
		resp := new(dns.Msg)
		resp.SetReply(req)
		resp.Answer = append(resp.Answer, &dns.A{
			Hdr: dns.RR_Header{Name: req.Question[0].Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60},
			A:   net.ParseIP("192.0.2.77").To4(),
		})
		_ = w.WriteMsg(resp)
	})
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := &dns.Server{PacketConn: pc, Net: "udp", Handler: handler}
	go func() { _ = srv.ActivateAndServe() }()
	t.Cleanup(func() { _ = srv.Shutdown() })

	r := New([]string{pc.LocalAddr().String()}, 2*time.Second)
	start := time.Now()
	ips, err := r.LookupHost(context.Background(), "v4fast.example")
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("LookupHost: %v", err)
	}
	if len(ips) != 1 || ips[0].String() != "192.0.2.77" {
		t.Fatalf("ips = %v, want [192.0.2.77]", ips)
	}
	if elapsed > 900*time.Millisecond {
		t.Fatalf("resolve stalled %v waiting for dropped AAAA (want <= maxSiblingGrace)", elapsed)
	}
}

func TestInterleaveAddrsAlternatesV4AndV6(t *testing.T) {
	in := []net.IP{
		net.ParseIP("192.0.2.1"),
		net.ParseIP("192.0.2.2"),
		net.ParseIP("2001:db8::1"),
		net.ParseIP("2001:db8::2"),
	}
	got := interleaveAddrs(in, 6)
	want := []string{"192.0.2.1", "2001:db8::1", "192.0.2.2", "2001:db8::2"}
	if len(got) != len(want) {
		t.Fatalf("len = %d, want %d (%v)", len(got), len(want), got)
	}
	for i := range want {
		if got[i].String() != want[i] {
			t.Fatalf("got[%d] = %s, want %s", i, got[i], want[i])
		}
	}
}

func TestDialHappyEyeballsFallsOverFastOnStalledPrimaryIP(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			_ = c.Close()
		}
	}()
	_, port, _ := net.SplitHostPort(ln.Addr().String())

	// Seed cache with RFC 5737 blackhole IP first, reachable loopback second.
	r := New(nil, 2*time.Second)
	r.staggerDelay = 40 * time.Millisecond
	r.mu.Lock()
	r.cache["eyeballs.example"] = cacheEntry{
		addrs:   []net.IP{net.ParseIP("192.0.2.1"), net.ParseIP("127.0.0.1")},
		expires: time.Now().Add(time.Minute),
	}
	r.mu.Unlock()

	start := time.Now()
	conn, err := r.DialContext(context.Background(), "tcp", net.JoinHostPort("eyeballs.example", port))
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("DialContext failed: %v", err)
	}
	_ = conn.Close()
	if elapsed > 800*time.Millisecond {
		t.Fatalf("Happy Eyeballs failover took %v, expected fast staggered connect", elapsed)
	}
}

func TestLookupHostFallsOverWhenPrimaryBootstrapBlackholes(t *testing.T) {
	// Blackhole UDP socket that silently drops queries so server #1 times out.
	blackhole, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer blackhole.Close()

	// Healthy secondary bootstrap DNS server.
	healthyAddr, _ := startBootstrapDNS(t, map[string]string{
		"failover.example": "93.184.216.34",
	})

	r := New([]string{blackhole.LocalAddr().String(), healthyAddr}, 180*time.Millisecond)
	addrs, err := r.LookupHost(context.Background(), "failover.example")
	if err != nil {
		t.Fatalf("expected secondary bootstrap server to succeed after primary timeout, got %v", err)
	}
	if len(addrs) == 0 || addrs[0].String() != "93.184.216.34" {
		t.Fatalf("addrs = %v, want [93.184.216.34]", addrs)
	}
}
