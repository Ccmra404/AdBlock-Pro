package upstream

import (
	"context"
	"net"
	"net/netip"
	"sync/atomic"
	"testing"
	"time"

	"github.com/miekg/dns"
)

func startFastestMockUDP(t *testing.T, fn func(*dns.Msg) *dns.Msg) string {
	t.Helper()
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen udp: %v", err)
	}
	srv := &dns.Server{
		PacketConn: pc,
		Net:        "udp",
		Handler: dns.HandlerFunc(func(w dns.ResponseWriter, r *dns.Msg) {
			if resp := fn(r); resp != nil {
				_ = w.WriteMsg(resp)
			}
		}),
	}
	go func() { _ = srv.ActivateAndServe() }()
	t.Cleanup(func() { _ = srv.Shutdown() })
	return pc.LocalAddr().String()
}

func TestFastestAddrProbesRanksCachesAndResets(t *testing.T) {
	srvAddr := startFastestMockUDP(t, func(req *dns.Msg) *dns.Msg {
		resp := new(dns.Msg)
		resp.SetReply(req)
		cname, _ := dns.NewRR("cdn.example. 120 IN CNAME edge.example.")
		a1, _ := dns.NewRR("edge.example. 120 IN A 93.184.216.1")
		a2, _ := dns.NewRR("edge.example. 120 IN A 93.184.216.2")
		a3, _ := dns.NewRR("edge.example. 120 IN A 93.184.216.3")
		resp.Answer = []dns.RR{cname, a1, a2, a3}
		return resp
	})

	client, err := New(Config{
		Mode:      ModeFastestAddr,
		Servers:   []string{srvAddr},
		CacheSize: -1, // disable DNS response cache so second query exercises IP RTT cache
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer client.Close()

	var probes atomic.Int32
	client.ipProbe = func(_ context.Context, ip netip.Addr) (time.Duration, bool) {
		probes.Add(1)
		switch ip.String() {
		case "93.184.216.1":
			return 0, false // dead node
		case "93.184.216.2":
			return 45 * time.Millisecond, true
		case "93.184.216.3":
			return 8 * time.Millisecond, true // fastest node
		default:
			return 20 * time.Millisecond, true
		}
	}

	req := new(dns.Msg)
	req.SetQuestion("cdn.example.", dns.TypeA)
	resp, err := client.Exchange(context.Background(), req)
	if err != nil {
		t.Fatalf("Exchange 1: %v", err)
	}
	if got := probes.Load(); got != 3 {
		t.Fatalf("probes = %d, want 3", got)
	}
	// CNAME stays at index 0; A records must be ordered: fastest -> slower -> dead.
	if _, ok := resp.Answer[0].(*dns.CNAME); !ok {
		t.Fatalf("Answer[0] = %T, want CNAME", resp.Answer[0])
	}
	wantOrder := []string{"93.184.216.3", "93.184.216.2", "93.184.216.1"}
	for i, want := range wantOrder {
		got := resp.Answer[i+1].(*dns.A).A.String()
		if got != want {
			t.Fatalf("Answer[%d] = %s, want %s (full=%v)", i+1, got, want, resp.Answer)
		}
	}

	// Second query must reuse IP RTT cache with zero additional probes.
	resp2, err := client.Exchange(context.Background(), req)
	if err != nil {
		t.Fatalf("Exchange 2: %v", err)
	}
	if got := probes.Load(); got != 3 {
		t.Fatalf("cached probes = %d, want 3", got)
	}
	if got := resp2.Answer[1].(*dns.A).A.String(); got != "93.184.216.3" {
		t.Fatalf("cached first IP = %s, want 93.184.216.3", got)
	}

	// ResetNetwork clears the IP RTT cache so changed mobile/Wi-Fi paths re-probe.
	client.ResetNetwork()
	if _, err := client.Exchange(context.Background(), req); err != nil {
		t.Fatalf("Exchange 3: %v", err)
	}
	if got := probes.Load(); got != 6 {
		t.Fatalf("post-reset probes = %d, want 6", got)
	}
}

func TestFastestAddrSkipsNonPublicSingleAndLoadBalance(t *testing.T) {
	srvAddr := startFastestMockUDP(t, func(req *dns.Msg) *dns.Msg {
		resp := new(dns.Msg)
		resp.SetReply(req)
		if req.Question[0].Name == "lan.example." {
			a1, _ := dns.NewRR("lan.example. 60 IN A 192.168.1.10")
			a2, _ := dns.NewRR("lan.example. 60 IN A 10.0.0.10")
			resp.Answer = []dns.RR{a1, a2}
		} else {
			a1, _ := dns.NewRR("pub.example. 60 IN A 93.184.216.10")
			a2, _ := dns.NewRR("pub.example. 60 IN A 93.184.216.11")
			resp.Answer = []dns.RR{a1, a2}
		}
		return resp
	})

	// Private LAN IPs must never be probed even in ModeFastestAddr.
	fastClient, err := New(Config{Mode: ModeFastestAddr, Servers: []string{srvAddr}, CacheSize: -1})
	if err != nil {
		t.Fatalf("New fastest: %v", err)
	}
	defer fastClient.Close()
	var probes atomic.Int32
	fastClient.ipProbe = func(_ context.Context, _ netip.Addr) (time.Duration, bool) {
		probes.Add(1)
		return time.Millisecond, true
	}
	lanReq := new(dns.Msg)
	lanReq.SetQuestion("lan.example.", dns.TypeA)
	if _, err := fastClient.Exchange(context.Background(), lanReq); err != nil {
		t.Fatalf("Exchange lan: %v", err)
	}
	if probes.Load() != 0 {
		t.Fatalf("private IP probes = %d, want 0", probes.Load())
	}

	// Default ModeLoadBalance must incur zero RTT probes.
	lbClient, err := New(Config{Mode: ModeLoadBalance, Servers: []string{srvAddr}, CacheSize: -1})
	if err != nil {
		t.Fatalf("New lb: %v", err)
	}
	defer lbClient.Close()
	lbClient.ipProbe = func(_ context.Context, _ netip.Addr) (time.Duration, bool) {
		probes.Add(1)
		return time.Millisecond, true
	}
	pubReq := new(dns.Msg)
	pubReq.SetQuestion("pub.example.", dns.TypeA)
	if _, err := lbClient.Exchange(context.Background(), pubReq); err != nil {
		t.Fatalf("Exchange lb: %v", err)
	}
	if probes.Load() != 0 {
		t.Fatalf("load_balance probes = %d, want 0", probes.Load())
	}
}

func TestFastestAddrTruncatedOrCanceledBudgetDoesNotPoisonCache(t *testing.T) {
	srvAddr := startFastestMockUDP(t, func(req *dns.Msg) *dns.Msg {
		resp := new(dns.Msg)
		resp.SetReply(req)
		a1, _ := dns.NewRR("trunc.example. 60 IN A 93.184.216.21")
		a2, _ := dns.NewRR("trunc.example. 60 IN A 93.184.216.22")
		resp.Answer = []dns.RR{a1, a2}
		return resp
	})
	client, err := New(Config{Mode: ModeFastestAddr, Servers: []string{srvAddr}, CacheSize: -1})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	defer client.Close()

	var probes atomic.Int32
	client.ipProbe = func(_ context.Context, ip netip.Addr) (time.Duration, bool) {
		probes.Add(1)
		if probes.Load() <= 2 {
			// Simulate failure during truncated-budget window.
			return 0, false
		}
		if ip.String() == "93.184.216.22" {
			return 5 * time.Millisecond, true
		}
		return 30 * time.Millisecond, true
	}

	// Remaining budget < 2 * fastestProbeTimeout -> truncated probe budget; failure must NOT cache dead=true.
	shortCtx, cancelShort := context.WithTimeout(context.Background(), 120*time.Millisecond)
	defer cancelShort()
	req := new(dns.Msg)
	req.SetQuestion("trunc.example.", dns.TypeA)
	if _, err := client.Exchange(shortCtx, req); err != nil {
		t.Fatalf("short Exchange: %v", err)
	}

	// Next query with full budget must re-probe cleanly instead of hitting poisoned dead cache.
	resp, err := client.Exchange(context.Background(), req)
	if err != nil {
		t.Fatalf("full Exchange: %v", err)
	}
	if probes.Load() != 4 {
		t.Fatalf("expected 4 probes (no poisoned cache), got %d", probes.Load())
	}
	if got := resp.Answer[0].(*dns.A).A.String(); got != "93.184.216.22" {
		t.Fatalf("fastest IP = %s, want 93.184.216.22", got)
	}
}
