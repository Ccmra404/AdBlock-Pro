package server

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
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

func httpsAnswer(req *dns.Msg) *dns.Msg {
	q := req.Question[0]
	m := new(dns.Msg)
	m.SetReply(req)
	m.Authoritative = true
	hdr := dns.RR_Header{Name: q.Name, Rrtype: dns.TypeHTTPS, Class: dns.ClassINET, Ttl: 300}
	if q.Qtype == dns.TypeSVCB {
		m.Answer = append(m.Answer, &dns.SVCB{
			Hdr:      dns.RR_Header{Name: q.Name, Rrtype: dns.TypeSVCB, Class: dns.ClassINET, Ttl: 300},
			Priority: 1,
			Target:   ".",
			Value:    []dns.SVCBKeyValue{&dns.SVCBAlpn{Alpn: []string{"h2", "h3"}}},
		})
		return m
	}
	m.Answer = append(m.Answer, &dns.HTTPS{SVCB: dns.SVCB{
		Hdr:      hdr,
		Priority: 1,
		Target:   ".",
		Value:    []dns.SVCBKeyValue{&dns.SVCBAlpn{Alpn: []string{"h2", "h3"}}},
	}})
	return m
}

func TestHTTPSAndSVCBBlockModes(t *testing.T) {
	var calls atomic.Int64
	upstreamAddr := startMockUpstream(t, func(req *dns.Msg) *dns.Msg {
		calls.Add(1)
		return httpsAnswer(req)
	})

	for _, tc := range []struct {
		name  string
		mode  BlockMode
		rcode int
	}{
		{"ip", BlockModeIP, dns.RcodeSuccess},
		{"nxdomain", BlockModeNXDOMAIN, dns.RcodeNameError},
		{"refused", BlockModeRefused, dns.RcodeRefused},
	} {
		t.Run(tc.name, func(t *testing.T) {
			srv := startServer(t, Config{
				ListenUDP: "127.0.0.1:0",
				Upstream:  newUpstream(t, upstreamAddr),
				Engine:    engineWith(t, "||ads.example^"),
				BlockMode: tc.mode,
			})
			addr := srv.UDPAddr().String()
			for _, qtype := range []uint16{dns.TypeHTTPS, dns.TypeSVCB} {
				resp := exchange(t, "udp", addr, "sub.ads.example", qtype)
				if resp.Rcode != tc.rcode {
					t.Fatalf("type %d rcode = %d, want %d", qtype, resp.Rcode, tc.rcode)
				}
				if len(resp.Answer) != 0 || len(resp.Ns) != 0 || len(resp.Extra) != 0 {
					t.Fatalf("type %d blocked response leaked records: answer=%v ns=%v extra=%v",
						qtype, resp.Answer, resp.Ns, resp.Extra)
				}
			}
		})
	}
	if calls.Load() != 0 {
		t.Fatalf("blocked HTTPS/SVCB queries reached the upstream %d times", calls.Load())
	}
}

func TestHTTPSChainBlocking(t *testing.T) {
	upstreamAddr := startMockUpstream(t, func(req *dns.Msg) *dns.Msg {
		q := req.Question[0]
		m := new(dns.Msg)
		m.SetReply(req)
		m.Authoritative = true
		m.Answer = append(m.Answer,
			&dns.CNAME{
				Hdr:    dns.RR_Header{Name: q.Name, Rrtype: dns.TypeCNAME, Class: dns.ClassINET, Ttl: 60},
				Target: "tracker.example.",
			},
			&dns.HTTPS{SVCB: dns.SVCB{
				Hdr:      dns.RR_Header{Name: "tracker.example.", Rrtype: dns.TypeHTTPS, Class: dns.ClassINET, Ttl: 60},
				Priority: 1,
				Target:   ".",
				Value:    []dns.SVCBKeyValue{&dns.SVCBAlpn{Alpn: []string{"h3"}}},
			}},
		)
		return m
	})
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    engineWith(t, "||tracker.example^"),
	})
	resp := exchange(t, "udp", srv.UDPAddr().String(), "cdn.example", dns.TypeHTTPS)
	if resp.Rcode != dns.RcodeSuccess {
		t.Fatalf("rcode = %d, want NOERROR", resp.Rcode)
	}
	if len(resp.Answer) != 0 {
		t.Fatalf("blocked HTTPS chain leaked answer records: %v", resp.Answer)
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

func TestCNAMEIntermediateAllowStopsTraversal(t *testing.T) {
	upstreamAddr := startMockUpstream(t, func(req *dns.Msg) *dns.Msg {
		m := new(dns.Msg)
		m.SetReply(req)
		q := req.Question[0]
		m.Answer = append(m.Answer,
			&dns.CNAME{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeCNAME, Class: dns.ClassINET, Ttl: 60}, Target: "hop.example."},
			&dns.CNAME{Hdr: dns.RR_Header{Name: "hop.example.", Rrtype: dns.TypeCNAME, Class: dns.ClassINET, Ttl: 60}, Target: "tracker.example."},
			&dns.A{Hdr: dns.RR_Header{Name: "tracker.example.", Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60}, A: net.ParseIP("198.51.100.12").To4()},
		)
		return m
	})
	engine := engineWith(t, "||tracker.example^", "@@||hop.example^")
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    engine,
	})
	resp := exchange(t, "udp", srv.UDPAddr().String(), "cdn.example", dns.TypeA)
	if len(resp.Answer) != 3 {
		t.Fatalf("intermediate allowed CNAME hop was blocked: %v", resp.Answer)
	}
}

func TestHTTPSAndSVCBAliasModeBlockingReportsRule(t *testing.T) {
	upstreamAddr := startMockUpstream(t, func(req *dns.Msg) *dns.Msg {
		q := req.Question[0]
		m := new(dns.Msg)
		m.SetReply(req)
		m.Authoritative = true
		switch q.Qtype {
		case dns.TypeHTTPS:
			m.Answer = append(m.Answer, &dns.HTTPS{SVCB: dns.SVCB{
				Hdr:      dns.RR_Header{Name: q.Name, Rrtype: dns.TypeHTTPS, Class: dns.ClassINET, Ttl: 60},
				Priority: 0,
				Target:   "tracker.example.",
			}})
		case dns.TypeSVCB:
			m.Answer = append(m.Answer, &dns.SVCB{
				Hdr:      dns.RR_Header{Name: q.Name, Rrtype: dns.TypeSVCB, Class: dns.ClassINET, Ttl: 60},
				Priority: 0,
				Target:   "tracker.example.",
			})
		}
		return m
	})
	var events []QueryEvent
	var mu sync.Mutex
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    engineWith(t, "||tracker.example^"),
		OnQuery: func(ev QueryEvent) {
			mu.Lock()
			events = append(events, ev)
			mu.Unlock()
		},
	})
	for _, qtype := range []uint16{dns.TypeHTTPS, dns.TypeSVCB} {
		resp := exchange(t, "udp", srv.UDPAddr().String(), "alias.example", qtype)
		if resp.Rcode != dns.RcodeSuccess || len(resp.Answer) != 0 {
			t.Fatalf("qtype %d alias block leaked answer: %+v", qtype, resp)
		}
	}
	mu.Lock()
	defer mu.Unlock()
	if len(events) != 2 {
		t.Fatalf("events = %d, want 2", len(events))
	}
	for i, ev := range events {
		if !ev.Blocked || ev.Verdict != rules.VerdictBlock || ev.CNAME != "tracker.example" || ev.Rule != "||tracker.example^" || ev.ListID != "sub" {
			t.Fatalf("event[%d] = %+v, want blocked alias with rule & listID", i, ev)
		}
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

// TestReloadFromDiskWhileServing exercises the whole SIGHUP/API reload path:
// the store rebuilds the engine from abp-dns.json while queries are in flight,
// every query keeps succeeding, and the new rule applies as soon as the reload
// returns.
func TestReloadFromDiskWhileServing(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "abp-dns.json")
	cfg := config.Default()
	cfg.CacheDir = filepath.Join(dir, "cache")
	cfg.DNS.Upstream = []string{"223.5.5.5:53"}
	cfg.UserRules = []string{"||old.example^"}
	if err := config.Save(path, &cfg); err != nil {
		t.Fatal(err)
	}
	store, err := config.Open(path, nil)
	if err != nil {
		t.Fatal(err)
	}

	upstreamAddr := startMockUpstream(t, allA("93.184.216.34"))
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    store.Engine(),
	})
	store.SetEngineSink(srv.SetEngine)
	addr := srv.UDPAddr().String()

	next := store.Snapshot()
	next.UserRules = []string{"||old.example^", "||new.example^"}
	if err := config.Save(path, &next); err != nil {
		t.Fatal(err)
	}

	var wg sync.WaitGroup
	errCh := make(chan error, 128)
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			cl := &dns.Client{Net: "udp", Timeout: 2 * time.Second}
			for j := 0; j < 50; j++ {
				for _, name := range []string{"old.example.", "ok.example."} {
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
	for i := 0; i < 10; i++ {
		if _, err := store.Reload(); err != nil {
			t.Fatalf("reload %d: %v", i, err)
		}
	}
	wg.Wait()
	close(errCh)
	for err := range errCh {
		t.Fatalf("query failed during reload: %v", err)
	}

	// The reloaded rules apply immediately, with no restart.
	if resp := exchange(t, "udp", addr, "new.example", dns.TypeA); len(resp.Answer) != 1 {
		t.Fatalf("new.example answers = %v, want a blocked A", resp.Answer)
	} else if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "0.0.0.0" {
		t.Fatalf("new rule did not take effect immediately: %v", resp.Answer)
	}
	if resp := exchange(t, "udp", addr, "old.example", dns.TypeA); len(resp.Answer) != 1 {
		t.Fatalf("old.example answers = %v, want a blocked A", resp.Answer)
	} else if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "0.0.0.0" {
		t.Fatalf("existing rule was lost during reload: %v", resp.Answer)
	}
}

func TestHotSwapReleasesMemoryWithoutBlocking(t *testing.T) {
	srv, err := New(Config{ListenUDP: "127.0.0.1:0"})
	if err != nil {
		t.Fatal(err)
	}

	start := time.Now()
	for i := 0; i < 100; i++ {
		srv.SetEngine(rules.New())
	}
	// The heavy part (GC + FreeOSMemory) runs in the background: swapping the
	// engine must never wait for it.
	if elapsed := time.Since(start); elapsed > 2*time.Second {
		t.Fatalf("SetEngine blocked for %v", elapsed)
	}
	if srv.Engine() == nil {
		t.Fatal("engine was not installed")
	}

	// Rapid swaps coalesce into at most one running pass plus one trailing
	// pass; the release must still settle.
	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) {
		if !srv.gcBusy.Load() && srv.gcPending.Load() == 0 {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatalf("memory release did not settle (busy=%v pending=%d)", srv.gcBusy.Load(), srv.gcPending.Load())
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

// A blocked NAT64 probe would break IPv4-only applications on IPv6-only
// networks, so the rule engine must not see it at all.
func TestNAT64ProbeIsNeverBlocked(t *testing.T) {
	upstreamAddr := startMockUpstream(t, allA("192.0.0.170"))
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		Engine:    engineWith(t, "||ipv4only.arpa^", "ipv4only.arpa"),
	})
	resp := exchange(t, "udp", srv.UDPAddr().String(), "ipv4only.arpa", dns.TypeA)
	if resp.Rcode != dns.RcodeSuccess {
		t.Fatalf("rcode = %s, want success", dns.RcodeToString[resp.Rcode])
	}
	if len(resp.Answer) != 1 {
		t.Fatalf("answers = %d, want the upstream answer", len(resp.Answer))
	}
	if a, ok := resp.Answer[0].(*dns.A); !ok || a.A.String() != "192.0.0.170" {
		t.Fatalf("answer = %v, want the upstream A record", resp.Answer[0])
	}
}

func TestDoHCanaryAnswersNXDOMAINOnlyWhenEnabled(t *testing.T) {
	upstreamAddr := startMockUpstream(t, allA("192.0.2.99"))
	for _, name := range dohCanaryNames {
		off := startServer(t, Config{
			ListenUDP: "127.0.0.1:0",
			Upstream:  newUpstream(t, upstreamAddr),
		})
		resp := exchange(t, "udp", off.UDPAddr().String(), name, dns.TypeA)
		if resp.Rcode != dns.RcodeSuccess || len(resp.Answer) != 1 {
			t.Fatalf("%s with the canary disabled = %+v, want the upstream answer", name, resp)
		}
		on := startServer(t, Config{
			ListenUDP:      "127.0.0.1:0",
			Upstream:       newUpstream(t, upstreamAddr),
			BlockDoHCanary: true,
		})
		resp = exchange(t, "udp", on.UDPAddr().String(), name, dns.TypeA)
		if resp.Rcode != dns.RcodeNameError || len(resp.Answer) != 0 {
			t.Fatalf("%s with the canary enabled = %+v, want NXDOMAIN", name, resp)
		}
		if name == "_dns.resolver.arpa" {
			svcb := exchange(t, "udp", on.UDPAddr().String(), name, dns.TypeSVCB)
			if svcb.Rcode != dns.RcodeNameError || len(svcb.Answer) != 0 {
				t.Fatalf("SVCB %s with the canary enabled = %+v, want NXDOMAIN", name, svcb)
			}
		}
	}
}

// An environment without usable IPv6 must still answer on IPv4.
func TestBrokenIPv6ListenerKeepsIPv4Service(t *testing.T) {
	var warnings []string
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Listen6:   "not-an-address",
		OnWarn:    func(msg string) { warnings = append(warnings, msg) },
	})
	if udp6, _ := srv.IPv6Addrs(); udp6 != nil {
		t.Fatalf("IPv6 UDP listener unexpectedly bound: %v", udp6)
	}
	if len(warnings) != 1 || !strings.Contains(warnings[0], "ipv6 udp listener") {
		t.Fatalf("warnings = %v, want one IPv6 warning", warnings)
	}
	resp := exchange(t, "udp", srv.UDPAddr().String(), "example.com", dns.TypeA)
	if resp.Rcode != dns.RcodeServerFailure {
		t.Fatalf("rcode = %s, want SERVFAIL from the IPv4 listener", dns.RcodeToString[resp.Rcode])
	}
}

func TestIPv6ListenerServesBothTransports(t *testing.T) {
	upstreamAddr := startMockUpstream(t, allA("192.0.2.7"))
	var warnings []string
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Listen6:   "[::1]:0",
		Upstream:  newUpstream(t, upstreamAddr),
		OnWarn:    func(msg string) { warnings = append(warnings, msg) },
	})
	udp6, tcp6 := srv.IPv6Addrs()
	if udp6 == nil || tcp6 == nil {
		t.Skipf("IPv6 loopback is unavailable in this environment: %v", warnings)
	}
	for _, network := range []string{"udp", "tcp"} {
		resp := exchange(t, network, udp6.String(), "example.com", dns.TypeA)
		if len(resp.Answer) != 1 {
			t.Fatalf("%s IPv6 answer = %+v, want the upstream answer", network, resp)
		}
	}
}

func blockedAnswerTTL(t *testing.T, cfg Config) uint32 {
	t.Helper()
	if cfg.ListenUDP == "" {
		cfg.ListenUDP = "127.0.0.1:0"
	}
	srv, err := New(cfg)
	if err != nil {
		t.Fatal(err)
	}
	req := new(dns.Msg)
	req.SetQuestion("ads.example.", dns.TypeA)
	m := srv.blockedResponse(req, req.Question[0])
	if len(m.Answer) != 1 {
		t.Fatalf("blocked answer = %v, want one A record", m.Answer)
	}
	return m.Answer[0].Header().Ttl
}

func TestBlockedResponseTTLZero(t *testing.T) {
	// Default: TTL 0 so netd never shares a cached block across apps.
	if ttl := blockedAnswerTTL(t, Config{}); ttl != 0 {
		t.Fatalf("default blocked TTL = %d, want 0", ttl)
	}
	// A configured positive TTL is honored outside per-app mode.
	if ttl := blockedAnswerTTL(t, Config{BlockTTL: 45}); ttl != 45 {
		t.Fatalf("configured blocked TTL = %d, want 45", ttl)
	}
	// Per-app mode always forces 0, whatever the configuration says.
	if ttl := blockedAnswerTTL(t, Config{BlockTTL: 60, PerAppMode: true}); ttl != 0 {
		t.Fatalf("per-app blocked TTL = %d, want 0", ttl)
	}
}

func TestClientUIDHookFillsQueryEvent(t *testing.T) {
	upstreamAddr := startMockUpstream(t, allA("93.184.216.34"))
	var mu sync.Mutex
	var uid *uint32
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upstreamAddr),
		ClientUID: func(net.Addr, net.Addr) (uint32, bool) { return 10123, true },
		OnQuery: func(ev QueryEvent) {
			mu.Lock()
			uid = ev.ClientUID
			mu.Unlock()
		},
	})
	exchange(t, "udp", srv.UDPAddr().String(), "ok.example", dns.TypeA)
	mu.Lock()
	defer mu.Unlock()
	if uid == nil || *uid != 10123 {
		t.Fatalf("ClientUID = %v, want 10123", uid)
	}
}

func TestTPROXYModeForcesPerAppBlockedTTLZero(t *testing.T) {
	// A transparent listener only serves selected apps, so it must force the
	// per-app TTL-0 rule even when the stored config asks for a longer TTL.
	srv, err := New(Config{
		ListenUDP:    "127.0.0.1:0",
		TPROXYListen: "127.0.0.1:5592",
		BlockTTL:     300,
	})
	if err != nil {
		t.Fatal(err)
	}
	if !srv.cfg.PerAppMode {
		t.Fatal("TPROXY listener did not force per-app mode")
	}
	req := new(dns.Msg)
	req.SetQuestion("ads.example.", dns.TypeA)
	m := srv.blockedResponse(req, req.Question[0])
	if len(m.Answer) != 1 {
		t.Fatalf("blocked answer = %v, want one A record", m.Answer)
	}
	if ttl := m.Answer[0].Header().Ttl; ttl != 0 {
		t.Fatalf("TPROXY blocked TTL = %d, want 0", ttl)
	}
}

func TestTPROXYHandlerPropagatesClientUIDAndZeroTTL(t *testing.T) {
	// The transparent UDP path recovers src/dst from the kernel and must pass
	// them to the UID lookup and the query event with a TTL-0 block answer.
	var got QueryEvent
	hookSrc, hookDst := netip.MustParseAddrPort("192.0.2.10:40000"), netip.MustParseAddrPort("223.5.5.5:53")
	srv, err := New(Config{
		ListenUDP:    "127.0.0.1:0",
		TPROXYListen: "127.0.0.1:5592",
		Engine:       engineWith(t, "||ads.example^"),
		BlockTTL:     120,
		ClientUID: func(client, local net.Addr) (uint32, bool) {
			if client == nil || client.String() != hookSrc.String() {
				t.Errorf("UID hook client = %v, want %s", client, hookSrc)
			}
			if local == nil || local.String() != hookDst.String() {
				t.Errorf("UID hook local = %v, want %s", local, hookDst)
			}
			return 10234, true
		},
		OnQuery: func(ev QueryEvent) { got = ev },
	})
	if err != nil {
		t.Fatal(err)
	}
	req := new(dns.Msg)
	req.SetQuestion("ads.example.", dns.TypeA)
	resp := srv.handle(req, udpAddr(hookSrc), udpAddr(hookDst))
	if resp == nil || len(resp.Answer) != 1 {
		t.Fatalf("blocked response = %v, want one A record", resp)
	}
	if ttl := resp.Answer[0].Header().Ttl; ttl != 0 {
		t.Fatalf("TPROXY blocked TTL = %d, want 0", ttl)
	}
	if got.ClientUID == nil || *got.ClientUID != 10234 {
		t.Fatalf("event ClientUID = %v, want 10234", got.ClientUID)
	}
	if got.ClientIP != "192.0.2.10" {
		t.Fatalf("event ClientIP = %q, want 192.0.2.10", got.ClientIP)
	}
	if got.Proto != "udp" {
		t.Fatalf("event Proto = %q, want udp", got.Proto)
	}
}

func TestDNSRewriteResponsesAndPrecedence(t *testing.T) {
	eng := rules.New()
	if _, err := eng.LoadRewriteList("2001", strings.NewReader(
		"140.82.114.4 github.com\n"+
			"140.82.114.3 github.com\n"+
			"140.82.114.5 blocked-and-rewritten.example\n"+
			"2606:4700::1 dual.example\n"+
			"104.16.1.1 dual.example\n",
	)); err != nil {
		t.Fatal(err)
	}
	// Block rule must beat rewrite; allow rule lets rewrite still apply.
	eng.AddRule("1001", false, "||blocked-and-rewritten.example^")
	eng.AddRule("personal", true, "@@||github.com^")

	var lastEvent QueryEvent
	srv, err := New(Config{
		ListenUDP: "127.0.0.1:0",
		Engine:    eng,
		OnQuery:   func(ev QueryEvent) { lastEvent = ev },
	})
	if err != nil {
		t.Fatal(err)
	}

	// 1. A query on IPv4-only rewrite returns both A records with TTL 60.
	reqA := new(dns.Msg)
	reqA.SetQuestion("github.com.", dns.TypeA)
	respA := srv.handle(reqA, nil, nil)
	if respA == nil || respA.Rcode != dns.RcodeSuccess || !respA.Authoritative || len(respA.Answer) != 2 {
		t.Fatalf("rewrite A response = %+v", respA)
	}
	if respA.Answer[0].(*dns.A).A.String() != "140.82.114.4" || respA.Answer[1].(*dns.A).A.String() != "140.82.114.3" {
		t.Fatalf("rewrite A answers = %v", respA.Answer)
	}
	if respA.Answer[0].Header().Ttl != defaultRewriteTTL {
		t.Fatalf("rewrite TTL = %d, want %d", respA.Answer[0].Header().Ttl, defaultRewriteTTL)
	}
	if lastEvent.Blocked || lastEvent.Upstream != "rewrite" || lastEvent.ListID != "2001" {
		t.Fatalf("rewrite event = %+v", lastEvent)
	}

	// 2. AAAA and HTTPS queries on IPv4-only rewrite return authoritative NODATA (never bypass to upstream).
	for _, qt := range []uint16{dns.TypeAAAA, dns.TypeHTTPS} {
		req := new(dns.Msg)
		req.SetQuestion("github.com.", qt)
		resp := srv.handle(req, nil, nil)
		if resp == nil || resp.Rcode != dns.RcodeSuccess || !resp.Authoritative || len(resp.Answer) != 0 {
			t.Fatalf("rewrite qtype %d = %+v, want authoritative empty NOERROR", qt, resp)
		}
	}

	// 3. TXT query is not rewritten (passes to upstream; nil upstream yields SERVFAIL).
	reqTXT := new(dns.Msg)
	reqTXT.SetQuestion("github.com.", dns.TypeTXT)
	respTXT := srv.handle(reqTXT, nil, nil)
	if respTXT == nil || respTXT.Rcode != dns.RcodeServerFailure {
		t.Fatalf("TXT response = %+v, want upstream path (SERVFAIL with nil upstream)", respTXT)
	}

	// 4. Dual-stack rewrite answers AAAA with IPv6.
	reqV6 := new(dns.Msg)
	reqV6.SetQuestion("dual.example.", dns.TypeAAAA)
	respV6 := srv.handle(reqV6, nil, nil)
	if respV6 == nil || len(respV6.Answer) != 1 || respV6.Answer[0].(*dns.AAAA).AAAA.String() != "2606:4700::1" {
		t.Fatalf("dual AAAA response = %+v", respV6)
	}

	// 5. Block rule beats rewrite rule.
	reqBlk := new(dns.Msg)
	reqBlk.SetQuestion("blocked-and-rewritten.example.", dns.TypeA)
	respBlk := srv.handle(reqBlk, nil, nil)
	if respBlk == nil || len(respBlk.Answer) != 1 || respBlk.Answer[0].(*dns.A).A.String() != "0.0.0.0" {
		t.Fatalf("block precedence response = %+v, want 0.0.0.0", respBlk)
	}
	if !lastEvent.Blocked {
		t.Fatalf("expected Blocked=true when block beats rewrite: %+v", lastEvent)
	}

	// 6. Per-app mode forces rewrite TTL to 0.
	srvPerApp, err := New(Config{
		ListenUDP:  "127.0.0.1:0",
		PerAppMode: true,
		Engine:     eng,
	})
	if err != nil {
		t.Fatal(err)
	}
	respPerApp := srvPerApp.handle(reqA, nil, nil)
	if respPerApp == nil || len(respPerApp.Answer) != 2 || respPerApp.Answer[0].Header().Ttl != 0 {
		t.Fatalf("PerAppMode rewrite TTL = %+v, want 0", respPerApp)
	}
}

func TestAAAAPolicyNoDataAll(t *testing.T) {
	eng := rules.New()
	eng.AddRule("1001", false, "||ads.example^")
	if _, err := eng.LoadRewriteList("2001", strings.NewReader("2606:4700::1 rewrite.example\n")); err != nil {
		t.Fatal(err)
	}
	var lastEvent QueryEvent
	srv, err := New(Config{
		ListenUDP:  "127.0.0.1:0",
		AAAAPolicy: AAAAPolicyNoDataAll,
		Engine:     eng,
		OnQuery:    func(ev QueryEvent) { lastEvent = ev },
	})
	if err != nil {
		t.Fatal(err)
	}

	// 1. Allowed AAAA returns authoritative empty NOERROR (NODATA) without upstream.
	reqAAAA := new(dns.Msg)
	reqAAAA.SetQuestion("ok.example.", dns.TypeAAAA)
	resp := srv.handle(reqAAAA, nil, nil)
	if resp == nil || resp.Rcode != dns.RcodeSuccess || !resp.Authoritative || len(resp.Answer) != 0 {
		t.Fatalf("AAAA nodata_all = %+v, want authoritative empty NOERROR", resp)
	}
	if lastEvent.Blocked || lastEvent.Upstream != "aaaa_policy" {
		t.Fatalf("event = %+v, want Blocked=false Upstream=aaaa_policy", lastEvent)
	}

	// 2. Blocked AAAA keeps block verdict and :: answer.
	reqBlocked := new(dns.Msg)
	reqBlocked.SetQuestion("ads.example.", dns.TypeAAAA)
	respBlocked := srv.handle(reqBlocked, nil, nil)
	if respBlocked == nil || len(respBlocked.Answer) != 1 || respBlocked.Answer[0].(*dns.AAAA).AAAA.String() != "::" {
		t.Fatalf("blocked AAAA = %+v, want ::", respBlocked)
	}
	if !lastEvent.Blocked {
		t.Fatalf("expected Blocked=true for blocked AAAA: %+v", lastEvent)
	}

	// 3. Explicit AAAA rewrite wins over nodata_all.
	reqRewrite := new(dns.Msg)
	reqRewrite.SetQuestion("rewrite.example.", dns.TypeAAAA)
	respRewrite := srv.handle(reqRewrite, nil, nil)
	if respRewrite == nil || len(respRewrite.Answer) != 1 || respRewrite.Answer[0].(*dns.AAAA).AAAA.String() != "2606:4700::1" {
		t.Fatalf("rewrite AAAA = %+v, want 2606:4700::1", respRewrite)
	}

	// 4. Non-AAAA (A) and RFC 7050 NAT64 probe bypass nodata_all (SERVFAIL with nil upstream).
	for _, tc := range []struct {
		name  string
		qtype uint16
	}{
		{"ok.example.", dns.TypeA},
		{nat64ProbeName + ".", dns.TypeAAAA},
	} {
		req := new(dns.Msg)
		req.SetQuestion(tc.name, tc.qtype)
		r := srv.handle(req, nil, nil)
		if r == nil || r.Rcode != dns.RcodeServerFailure {
			t.Fatalf("%s/%d = %+v, want SERVFAIL (upstream path)", tc.name, tc.qtype, r)
		}
	}

	// 5. Invalid policy rejected at construction.
	if _, err := New(Config{ListenUDP: "127.0.0.1:0", AAAAPolicy: "suppress_blocked"}); err == nil {
		t.Fatal("expected unknown aaaa policy error")
	}
}

func TestAAAAPolicyIPv4Preferred(t *testing.T) {
	eng := rules.New()
	eng.AddRule("1001", false, "||tracker.example^")
	if _, err := eng.LoadRewriteList("2001", strings.NewReader("2606:4700::1 rewrite.example\n")); err != nil {
		t.Fatal(err)
	}
	upstreamAddr := startMockUpstream(t, func(req *dns.Msg) *dns.Msg {
		resp := new(dns.Msg)
		resp.SetReply(req)
		if len(req.Question) == 0 {
			return resp
		}
		q := req.Question[0]
		switch {
		case q.Name == "dual.example." && q.Qtype == dns.TypeA:
			rr, _ := dns.NewRR("dual.example. 60 IN A 93.184.216.34")
			resp.Answer = append(resp.Answer, rr)
		case q.Name == "dual.example." && q.Qtype == dns.TypeAAAA:
			rr, _ := dns.NewRR("dual.example. 60 IN AAAA 2606:2800:220:1::1")
			resp.Answer = append(resp.Answer, rr)
		case q.Name == "v6only.example." && q.Qtype == dns.TypeA:
			// Empty NOERROR (no A record).
		case q.Name == "v6only.example." && q.Qtype == dns.TypeAAAA:
			rr, _ := dns.NewRR("v6only.example. 60 IN AAAA 2001:db8::6")
			resp.Answer = append(resp.Answer, rr)
		case q.Name == "cname-ad.example." && q.Qtype == dns.TypeA:
			c, _ := dns.NewRR("cname-ad.example. 60 IN CNAME sub.tracker.example.")
			a, _ := dns.NewRR("sub.tracker.example. 60 IN A 198.51.100.1")
			resp.Answer = append(resp.Answer, c, a)
		case q.Name == nat64ProbeName+"." && q.Qtype == dns.TypeAAAA:
			rr, _ := dns.NewRR(nat64ProbeName + ". 60 IN AAAA 64:ff9b::c000:aa")
			resp.Answer = append(resp.Answer, rr)
		}
		return resp
	})

	var lastEvent QueryEvent
	srv, err := New(Config{
		ListenUDP:  "127.0.0.1:0",
		AAAAPolicy: AAAAPolicyIPv4Preferred,
		Upstream:   newUpstream(t, upstreamAddr),
		Engine:     eng,
		OnQuery:    func(ev QueryEvent) { lastEvent = ev },
	})
	if err != nil {
		t.Fatal(err)
	}

	// 1. Dual-stack host: AAAA suppressed with authoritative NODATA.
	reqDual := new(dns.Msg)
	reqDual.SetQuestion("dual.example.", dns.TypeAAAA)
	respDual := srv.handle(reqDual, nil, nil)
	if respDual == nil || respDual.Rcode != dns.RcodeSuccess || !respDual.Authoritative || len(respDual.Answer) != 0 {
		t.Fatalf("dual.example AAAA = %+v, want authoritative empty NOERROR", respDual)
	}
	if lastEvent.Blocked || lastEvent.Upstream != "aaaa_policy" {
		t.Fatalf("dual.example event = %+v, want aaaa_policy", lastEvent)
	}

	// 2. Pure IPv6-only host: real AAAA record preserved.
	reqV6 := new(dns.Msg)
	reqV6.SetQuestion("v6only.example.", dns.TypeAAAA)
	respV6 := srv.handle(reqV6, nil, nil)
	if respV6 == nil || len(respV6.Answer) != 1 || respV6.Answer[0].(*dns.AAAA).AAAA.String() != "2001:db8::6" {
		t.Fatalf("v6only.example AAAA = %+v, want 2001:db8::6", respV6)
	}

	// 3. CNAME to blocked tracker on A probe stays blocked.
	reqCNAME := new(dns.Msg)
	reqCNAME.SetQuestion("cname-ad.example.", dns.TypeAAAA)
	respCNAME := srv.handle(reqCNAME, nil, nil)
	if respCNAME == nil || len(respCNAME.Answer) != 1 || respCNAME.Answer[0].(*dns.AAAA).AAAA.String() != "::" || !lastEvent.Blocked {
		t.Fatalf("cname-ad.example AAAA = %+v (event=%+v), want blocked ::", respCNAME, lastEvent)
	}

	// 4. Explicit AAAA rewrite wins.
	reqRewrite := new(dns.Msg)
	reqRewrite.SetQuestion("rewrite.example.", dns.TypeAAAA)
	respRewrite := srv.handle(reqRewrite, nil, nil)
	if respRewrite == nil || len(respRewrite.Answer) != 1 || respRewrite.Answer[0].(*dns.AAAA).AAAA.String() != "2606:4700::1" {
		t.Fatalf("rewrite.example AAAA = %+v, want 2606:4700::1", respRewrite)
	}

	// 5. RFC 7050 NAT64 probe bypasses ipv4_preferred.
	reqNAT64 := new(dns.Msg)
	reqNAT64.SetQuestion(nat64ProbeName+".", dns.TypeAAAA)
	respNAT64 := srv.handle(reqNAT64, nil, nil)
	if respNAT64 == nil || len(respNAT64.Answer) != 1 {
		t.Fatalf("ipv4only.arpa AAAA = %+v, want upstream NAT64 answer", respNAT64)
	}
}

func TestBlockedResponseStormTTLBackoff(t *testing.T) {
	eng := rules.New()
	eng.AddRule("10007", false, "||storm.ad.example^")
	eng.LoadUIDLines(10201, "app:10201", []string{"||app-only.example^"})

	stormActive := false
	srv, err := New(Config{
		ListenUDP:     "127.0.0.1:0",
		Engine:        eng,
		BlockMode:     BlockModeIP,
		BlockTTL:      0,
		StormBlockTTL: 10,
		IsRetryStorm: func(_ uint32, domain string) bool {
			return stormActive && (domain == "storm.ad.example" || domain == "app-only.example")
		},
	})
	if err != nil {
		t.Fatal(err)
	}

	req := new(dns.Msg)
	req.SetQuestion("storm.ad.example.", dns.TypeA)

	// 1. Normal blocked query keeps TTL=0.
	resp := srv.handle(req, nil, nil)
	if resp == nil || len(resp.Answer) != 1 || resp.Answer[0].Header().Ttl != 0 {
		t.Fatalf("normal blocked TTL = %+v, want 0", resp)
	}

	// 2. Active retry storm in global REDIRECT mode boosts TTL to StormBlockTTL (10s).
	stormActive = true
	resp = srv.handle(req, nil, nil)
	if resp == nil || len(resp.Answer) != 1 || resp.Answer[0].Header().Ttl != 10 {
		t.Fatalf("storm blocked TTL = %+v, want 10", resp)
	}

	// 3. Per-app UID rule block NEVER boosts TTL into shared netd cache.
	srvWithUID, err := New(Config{
		ListenUDP:     "127.0.0.1:0",
		Engine:        eng,
		BlockMode:     BlockModeIP,
		StormBlockTTL: 10,
		ClientUID:     func(_, _ net.Addr) (uint32, bool) { return 10201, true },
		IsRetryStorm:  func(_ uint32, _ string) bool { return true },
	})
	if err != nil {
		t.Fatal(err)
	}
	reqApp := new(dns.Msg)
	reqApp.SetQuestion("app-only.example.", dns.TypeA)
	respApp := srvWithUID.handle(reqApp, nil, nil)
	if respApp == nil || len(respApp.Answer) != 1 || respApp.Answer[0].Header().Ttl != 0 {
		t.Fatalf("per-app rule blocked TTL = %+v, want 0", respApp)
	}

	// 4. PerAppMode (TPROXY) ALWAYS forces TTL=0 even during a retry storm.
	srvPerApp, err := New(Config{
		ListenUDP:     "127.0.0.1:0",
		Engine:        eng,
		BlockMode:     BlockModeIP,
		PerAppMode:    true,
		StormBlockTTL: 10,
		IsRetryStorm:  func(_ uint32, _ string) bool { return true },
	})
	if err != nil {
		t.Fatal(err)
	}
	respPerApp := srvPerApp.handle(req, nil, nil)
	if respPerApp == nil || len(respPerApp.Answer) != 1 || respPerApp.Answer[0].Header().Ttl != 0 {
		t.Fatalf("PerAppMode blocked TTL = %+v, want 0", respPerApp)
	}
}

func TestTruncateUDPResponseHonorsClassic512AndEDNS0(t *testing.T) {
	makeLargeResp := func(req *dns.Msg) *dns.Msg {
		resp := new(dns.Msg)
		resp.SetReply(req)
		for i := 0; i < 20; i++ {
			resp.Answer = append(resp.Answer, &dns.TXT{
				Hdr: dns.RR_Header{Name: req.Question[0].Name, Rrtype: dns.TypeTXT, Class: dns.ClassINET, Ttl: 60},
				Txt: []string{strings.Repeat("a", 60)},
			})
		}
		return resp
	}

	// 1. Classic UDP client without EDNS0: truncated to <= 512 bytes with TC=1.
	reqPlain := new(dns.Msg)
	reqPlain.SetQuestion("big-txt.example.", dns.TypeTXT)
	respPlain := makeLargeResp(reqPlain)
	truncateUDPResponse(reqPlain, respPlain)
	if !respPlain.Truncated {
		t.Fatal("expected classic 512-byte UDP response to set TC=1")
	}
	if packed, err := respPlain.Pack(); err != nil || len(packed) > 512 {
		t.Fatalf("packed classic UDP len = %d (err=%v), want <= 512", len(packed), err)
	}

	// 2. EDNS0 client advertising 2048 bytes: fits without truncation.
	reqEDNS := new(dns.Msg)
	reqEDNS.SetQuestion("big-txt.example.", dns.TypeTXT)
	reqEDNS.SetEdns0(2048, false)
	respEDNS := makeLargeResp(reqEDNS)
	truncateUDPResponse(reqEDNS, respEDNS)
	if respEDNS.Truncated {
		t.Fatal("expected 2048-byte EDNS0 UDP response to fit without truncation")
	}
}

func TestAdGuardDNSRewriteAndBadFilterEndToEnd(t *testing.T) {
	eng := rules.New()
	if _, err := eng.LoadList("1001", false, strings.NewReader(strings.Join([]string{
		"||overblock.example^",
		"||lan.example^",
		"||lan.example^$dnsrewrite=192.0.2.9",
		"||dead.example^$dnsrewrite=NXDOMAIN",
		"||deny.example^$dnsrewrite=REFUSED",
		"||empty.example^$dnsrewrite=NOERROR",
		"||overblock.example^$badfilter",
	}, "\n"))); err != nil {
		t.Fatal(err)
	}

	upstreamAddr := startMockUpstream(t, allA("93.184.216.34"))
	srv, err := New(Config{
		ListenUDP: "127.0.0.1:0",
		Engine:    eng,
		Upstream:  newUpstream(t, upstreamAddr),
	})
	if err != nil {
		t.Fatal(err)
	}

	query := func(qname string, qtype uint16) *dns.Msg {
		t.Helper()
		req := new(dns.Msg)
		req.SetQuestion(qname, qtype)
		resp := srv.handle(req, nil, nil)
		if resp == nil {
			t.Fatalf("nil response for %s", qname)
		}
		return resp
	}

	// 1. $badfilter evicted ||overblock.example^, so query reaches upstream cleanly.
	rUp := query("sub.overblock.example.", dns.TypeA)
	if rUp.Rcode != dns.RcodeSuccess || len(rUp.Answer) != 1 || rUp.Answer[0].(*dns.A).A.String() != "93.184.216.34" {
		t.Fatalf("badfiltered query response = %+v", rUp)
	}

	// 2. $dnsrewrite=192.0.2.9 overrides equal-band subscription block on subdomains.
	rRW := query("nas.lan.example.", dns.TypeA)
	if rRW.Rcode != dns.RcodeSuccess || !rRW.Authoritative || len(rRW.Answer) != 1 || rRW.Answer[0].(*dns.A).A.String() != "192.0.2.9" {
		t.Fatalf("$dnsrewrite A response = %+v", rRW)
	}

	// 3. RCODE & NODATA $dnsrewrite apply across query types (including TXT).
	if rNX := query("a.dead.example.", dns.TypeTXT); rNX.Rcode != dns.RcodeNameError || !rNX.Authoritative {
		t.Fatalf("$dnsrewrite=NXDOMAIN response = %+v", rNX)
	}
	if rRF := query("a.deny.example.", dns.TypeA); rRF.Rcode != dns.RcodeRefused || !rRF.Authoritative {
		t.Fatalf("$dnsrewrite=REFUSED response = %+v", rRF)
	}
	if rND := query("a.empty.example.", dns.TypeA); rND.Rcode != dns.RcodeSuccess || !rND.Authoritative || len(rND.Answer) != 0 {
		t.Fatalf("$dnsrewrite=NOERROR response = %+v", rND)
	}
}

func TestServerUpstreamErrorRateLimitedWarnOmitsDomain(t *testing.T) {
	var warnings []string
	srv, err := New(Config{
		Timeout: 100 * time.Millisecond,
		OnWarn: func(msg string) {
			warnings = append(warnings, msg)
		},
	})
	if err != nil {
		t.Fatalf("New() error: %v", err)
	}
	srv.noteUpstreamError(context.DeadlineExceeded)
	srv.noteUpstreamError(errors.New("dial tcp 223.5.5.5:443: connection refused for secret.example"))
	if len(warnings) != 1 {
		t.Fatalf("expected 1 rate-limited warning, got %d (%v)", len(warnings), warnings)
	}
	if !strings.Contains(warnings[0], "cause=deadline_exceeded") {
		t.Fatalf("unexpected warning content: %q", warnings[0])
	}
	if strings.Contains(warnings[0], "secret.example") {
		t.Fatalf("warning leaked domain: %q", warnings[0])
	}
	if got := srv.suppressedUpstreamErrs.Load(); got != 1 {
		t.Fatalf("suppressed count = %d, want 1", got)
	}
}

func TestSplitDNSQueryEventUpstreamAttribution(t *testing.T) {
	defaultAddr := startMockUpstream(t, allA("1.1.1.1"))
	corpAddr := startMockUpstream(t, allA("10.0.0.10"))
	up, err := upstream.New(upstream.Config{
		Mode:      upstream.ModeLoadBalance,
		Servers:   []string{defaultAddr, "[/corp.lan/]" + corpAddr},
		CacheSize: -1,
	})
	if err != nil {
		t.Fatalf("upstream.New: %v", err)
	}
	t.Cleanup(func() { _ = up.Close() })

	var lastEvent QueryEvent
	srv, err := New(Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  up,
		Engine:    rules.New(),
		OnQuery:   func(ev QueryEvent) { lastEvent = ev },
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}

	reqDefault := new(dns.Msg)
	reqDefault.SetQuestion("public.example.", dns.TypeA)
	srv.handle(reqDefault, nil, nil)
	if lastEvent.Upstream != "load_balance "+defaultAddr {
		t.Fatalf("default Upstream = %q, want %q", lastEvent.Upstream, "load_balance "+defaultAddr)
	}

	reqCorp := new(dns.Msg)
	reqCorp.SetQuestion("git.corp.lan.", dns.TypeA)
	srv.handle(reqCorp, nil, nil)
	if lastEvent.Upstream != "load_balance [/corp.lan/]"+corpAddr {
		t.Fatalf("split Upstream = %q, want %q", lastEvent.Upstream, "load_balance [/corp.lan/]"+corpAddr)
	}
}
