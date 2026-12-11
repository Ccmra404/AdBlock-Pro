package server

import (
	"context"
	"net"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
)

type mockUpstream struct {
	fn func(*dns.Msg) *dns.Msg
}

func (m *mockUpstream) ServeDNS(w dns.ResponseWriter, req *dns.Msg) {
	resp := m.fn(req)
	if resp == nil {
		resp = new(dns.Msg)
		resp.SetRcode(req, dns.RcodeServerFailure)
	}
	_ = w.WriteMsg(resp)
}

func startMockUpstream(t *testing.T, fn func(*dns.Msg) *dns.Msg) string {
	t.Helper()
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen upstream: %v", err)
	}
	srv := &dns.Server{PacketConn: pc, Net: "udp", Handler: &mockUpstream{fn: fn}}
	go func() { _ = srv.ActivateAndServe() }()
	t.Cleanup(func() { _ = srv.Shutdown() })
	return pc.LocalAddr().String()
}

func newUpstream(t *testing.T, addr string) *upstream.Client {
	t.Helper()
	c, err := upstream.New(upstream.Config{
		Servers:   []string{addr},
		Timeout:   2 * time.Second,
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("upstream.New: %v", err)
	}
	t.Cleanup(func() { _ = c.Close() })
	return c
}

func startServer(t *testing.T, cfg Config) *Server {
	t.Helper()
	srv, err := New(cfg)
	if err != nil {
		t.Fatalf("server.New: %v", err)
	}
	if err := srv.Start(); err != nil {
		t.Fatalf("server.Start: %v", err)
	}
	t.Cleanup(func() {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		_ = srv.Shutdown(ctx)
	})
	return srv
}

func exchange(t *testing.T, network string, addr string, name string, qtype uint16) *dns.Msg {
	t.Helper()
	c := &dns.Client{Net: network, Timeout: 2 * time.Second}
	m := new(dns.Msg)
	m.SetQuestion(dns.Fqdn(name), qtype)
	resp, _, err := c.Exchange(m, addr)
	if err != nil {
		t.Fatalf("exchange %s %s: %v", network, name, err)
	}
	return resp
}

func engineWith(t *testing.T, lines ...string) *rules.Engine {
	t.Helper()
	e := rules.New()
	if _, err := e.LoadList("sub", false, strings.NewReader(strings.Join(lines, "\n"))); err != nil {
		t.Fatalf("load rules: %v", err)
	}
	return e
}

func allA(ip string) func(*dns.Msg) *dns.Msg {
	return func(req *dns.Msg) *dns.Msg {
		m := new(dns.Msg)
		m.SetReply(req)
		m.Authoritative = true
		m.Answer = append(m.Answer, &dns.A{
			Hdr: dns.RR_Header{Name: req.Question[0].Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 120},
			A:   net.ParseIP(ip).To4(),
		})
		return m
	}
}

func TestBlockAndForward(t *testing.T) {
	upstreamAddr := startMockUpstream(t, allA("93.184.216.34"))

	var mu sync.Mutex
	var events []QueryEvent
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    engineWith(t, "||ads.example^"),
		OnQuery: func(ev QueryEvent) {
			mu.Lock()
			events = append(events, ev)
			mu.Unlock()
		},
	})
	udpAddr := srv.UDPAddr().String()
	tcpAddr := srv.TCPAddr().String()

	// Blocked A over UDP.
	resp := exchange(t, "udp", udpAddr, "ads.example", dns.TypeA)
	if resp.Rcode != dns.RcodeSuccess || len(resp.Answer) != 1 {
		t.Fatalf("blocked response: rcode=%d answers=%v", resp.Rcode, resp.Answer)
	}
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "0.0.0.0" {
		t.Fatalf("blocked A = %v", resp.Answer)
	}

	// Subdomain is also blocked.
	resp = exchange(t, "udp", udpAddr, "sub.ads.example", dns.TypeA)
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "0.0.0.0" {
		t.Fatalf("blocked subdomain A = %v", resp.Answer)
	}

	// Blocked AAAA returns ::.
	resp = exchange(t, "udp", udpAddr, "ads.example", dns.TypeAAAA)
	if aaaa, ok := resp.Answer[0].(*dns.AAAA); !ok || aaaa.AAAA.String() != "::" {
		t.Fatalf("blocked AAAA = %v", resp.Answer)
	}

	// Blocked over TCP.
	resp = exchange(t, "tcp", tcpAddr, "ads.example", dns.TypeA)
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "0.0.0.0" {
		t.Fatalf("blocked TCP A = %v", resp.Answer)
	}

	// Non-blocked query is forwarded.
	resp = exchange(t, "udp", udpAddr, "ok.example", dns.TypeA)
	if len(resp.Answer) != 1 {
		t.Fatalf("forward answers = %v", resp.Answer)
	}
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "93.184.216.34" {
		t.Fatalf("forwarded A = %v", resp.Answer)
	}

	mu.Lock()
	defer mu.Unlock()
	if len(events) != 5 {
		t.Fatalf("events = %d, want 5", len(events))
	}
	var blocked int
	for _, ev := range events {
		if ev.Blocked {
			blocked++
			if ev.ListID != "sub" || !strings.Contains(ev.Rule, "ads.example") {
				t.Fatalf("bad event: %+v", ev)
			}
		}
	}
	if blocked != 4 {
		t.Fatalf("blocked events = %d, want 4", blocked)
	}
	if events[0].QName != "ads.example" || events[0].QType != dns.TypeA {
		t.Fatalf("event qname/type = %s/%d", events[0].QName, events[0].QType)
	}
}

func TestNXDOMAINBlockMode(t *testing.T) {
	upstreamAddr := startMockUpstream(t, allA("93.184.216.34"))
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    engineWith(t, "||ads.example^"),
		BlockMode: BlockModeNXDOMAIN,
	})
	resp := exchange(t, "udp", srv.UDPAddr().String(), "ads.example", dns.TypeA)
	if resp.Rcode != dns.RcodeNameError {
		t.Fatalf("rcode = %d, want NXDOMAIN", resp.Rcode)
	}
	if len(resp.Answer) != 0 {
		t.Fatalf("NXDOMAIN answers = %v", resp.Answer)
	}
}

func TestCNAMEChainBlocking(t *testing.T) {
	upstreamAddr := startMockUpstream(t, func(req *dns.Msg) *dns.Msg {
		m := new(dns.Msg)
		m.SetReply(req)
		m.Authoritative = true
		q := req.Question[0]
		name := strings.TrimSuffix(q.Name, ".")
		if strings.HasPrefix(name, "safe.") {
			m.Answer = append(m.Answer, &dns.A{
				Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60},
				A:   net.ParseIP("203.0.113.5").To4(),
			})
			return m
		}
		// cdn.example -> hop.example -> tracker.example (blocked)
		m.Answer = append(m.Answer,
			&dns.CNAME{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeCNAME, Class: dns.ClassINET, Ttl: 60}, Target: "hop.example."},
			&dns.CNAME{Hdr: dns.RR_Header{Name: "hop.example.", Rrtype: dns.TypeCNAME, Class: dns.ClassINET, Ttl: 60}, Target: "tracker.example."},
			&dns.A{Hdr: dns.RR_Header{Name: "tracker.example.", Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60}, A: net.ParseIP("198.51.100.9").To4()},
		)
		return m
	})

	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    engineWith(t, "||tracker.example^"),
	})
	addr := srv.UDPAddr().String()

	resp := exchange(t, "udp", addr, "cdn.example", dns.TypeA)
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "0.0.0.0" {
		t.Fatalf("CNAME chain was not blocked: %v", resp.Answer)
	}

	resp = exchange(t, "udp", addr, "safe.example", dns.TypeA)
	if len(resp.Answer) != 1 {
		t.Fatalf("safe answer = %v", resp.Answer)
	}
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "203.0.113.5" {
		t.Fatalf("safe A = %v", resp.Answer)
	}
}

func TestCNAMEChainAllowed(t *testing.T) {
	upstreamAddr := startMockUpstream(t, func(req *dns.Msg) *dns.Msg {
		m := new(dns.Msg)
		m.SetReply(req)
		q := req.Question[0]
		m.Answer = append(m.Answer,
			&dns.CNAME{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeCNAME, Class: dns.ClassINET, Ttl: 60}, Target: "tracker.example."},
			&dns.A{Hdr: dns.RR_Header{Name: "tracker.example.", Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60}, A: net.ParseIP("198.51.100.10").To4()},
		)
		return m
	})
	engine := engineWith(t, "||tracker.example^", "@@||tracker.example^")
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    engine,
	})
	resp := exchange(t, "udp", srv.UDPAddr().String(), "cdn.example", dns.TypeA)
	if len(resp.Answer) != 2 {
		t.Fatalf("allowed CNAME chain was blocked: %v", resp.Answer)
	}
}

func TestCNAMEChainAllowedQuestion(t *testing.T) {
	upstreamAddr := startMockUpstream(t, func(req *dns.Msg) *dns.Msg {
		m := new(dns.Msg)
		m.SetReply(req)
		q := req.Question[0]
		m.Answer = append(m.Answer,
			&dns.CNAME{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeCNAME, Class: dns.ClassINET, Ttl: 60}, Target: "tracker.example."},
			&dns.A{Hdr: dns.RR_Header{Name: "tracker.example.", Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60}, A: net.ParseIP("198.51.100.11").To4()},
		)
		return m
	})
	engine := engineWith(t, "||tracker.example^", "@@||cdn.example^")
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    engine,
	})
	resp := exchange(t, "udp", srv.UDPAddr().String(), "cdn.example", dns.TypeA)
	if len(resp.Answer) != 2 {
		t.Fatalf("allowed question was blocked by CNAME target: %v", resp.Answer)
	}
}

func TestHotSwapEngine(t *testing.T) {
	upstreamAddr := startMockUpstream(t, allA("93.184.216.34"))
	blocking := engineWith(t, "||ads.example^")
	allowing := rules.New()

	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    blocking,
	})
	addr := srv.UDPAddr().String()

	resp := exchange(t, "udp", addr, "ads.example", dns.TypeA)
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "0.0.0.0" {
		t.Fatalf("initial engine did not block")
	}

	srv.SetEngine(allowing)
	resp = exchange(t, "udp", addr, "ads.example", dns.TypeA)
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "93.184.216.34" {
		t.Fatalf("engine swap did not take effect: %v", resp.Answer)
	}

	srv.SetEngine(nil)
	resp = exchange(t, "udp", addr, "ads.example", dns.TypeA)
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "93.184.216.34" {
		t.Fatalf("nil engine should not block: %v", resp.Answer)
	}
}

func TestConcurrentHotSwap(t *testing.T) {
	upstreamAddr := startMockUpstream(t, allA("93.184.216.34"))
	blocking := engineWith(t, "||ads.example^")
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    blocking,
	})
	addr := srv.UDPAddr().String()

	var wg sync.WaitGroup
	errCh := make(chan error, 64)
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			cl := &dns.Client{Net: "udp", Timeout: 2 * time.Second}
			for j := 0; j < 20; j++ {
				for _, name := range []string{"ads.example.", "ok.example."} {
					m := new(dns.Msg)
					m.SetQuestion(name, dns.TypeA)
					if _, _, err := cl.Exchange(m, addr); err != nil {
						select {
						case errCh <- err:
						default:
						}
					}
				}
			}
		}()
	}
	for i := 0; i < 50; i++ {
		if i%2 == 0 {
			srv.SetEngine(rules.New())
		} else {
			srv.SetEngine(blocking)
		}
	}
	wg.Wait()
	close(errCh)
	for err := range errCh {
		t.Fatalf("concurrent query failed: %v", err)
	}
}

func TestShutdownStopsListeners(t *testing.T) {
	srv, err := New(Config{ListenUDP: "127.0.0.1:0", Upstream: nil, Engine: rules.New()})
	if err != nil {
		t.Fatal(err)
	}
	if err := srv.Start(); err != nil {
		t.Fatal(err)
	}
	tcpAddr := srv.TCPAddr().String()
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	if err := srv.Shutdown(ctx); err != nil {
		t.Fatalf("Shutdown: %v", err)
	}
	c := &dns.Client{Net: "tcp", Timeout: 500 * time.Millisecond}
	m := new(dns.Msg)
	m.SetQuestion("x.example.", dns.TypeA)
	if _, _, err := c.Exchange(m, tcpAddr); err == nil {
		t.Fatalf("query after shutdown unexpectedly succeeded")
	}
}
