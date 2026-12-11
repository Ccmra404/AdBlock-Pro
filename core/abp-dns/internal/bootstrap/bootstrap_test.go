package bootstrap

import (
	"context"
	"net"
	"strings"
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
