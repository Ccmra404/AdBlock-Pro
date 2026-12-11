package server

// This file is the abp-dns ↔ AdGuard Home semantic differential suite: one
// golden assertion per core behaviour the single-engine migration must keep.
// Every case is offline and repeatable (loopback mock upstream only), so it
// runs on CI and on a device without network access.

import (
	"net"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
)

// diffUpstream serves fn on loopback and counts the forwarded queries.
func diffUpstream(t *testing.T, fn func(*dns.Msg) *dns.Msg) (string, *atomic.Int64) {
	t.Helper()
	var calls atomic.Int64
	addr := startMockUpstream(t, func(req *dns.Msg) *dns.Msg {
		calls.Add(1)
		return fn(req)
	})
	return addr, &calls
}

// diffServer filters with engine and forwards through a cache-less upstream.
func diffServer(t *testing.T, addr string, engine *rules.Engine) *Server {
	t.Helper()
	return startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, addr),
		Engine:    engine,
	})
}

// dualAnswer is a mock upstream answering an A or AAAA question.
func dualAnswer(req *dns.Msg, v4, v6 string) *dns.Msg {
	q := req.Question[0]
	m := new(dns.Msg)
	m.SetReply(req)
	m.Authoritative = true
	switch q.Qtype {
	case dns.TypeA:
		if ip := net.ParseIP(v4).To4(); ip != nil {
			m.Answer = append(m.Answer, &dns.A{
				Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 300},
				A:   ip,
			})
		}
	case dns.TypeAAAA:
		if ip := net.ParseIP(v6); ip != nil {
			m.Answer = append(m.Answer, &dns.AAAA{
				Hdr:  dns.RR_Header{Name: q.Name, Rrtype: dns.TypeAAAA, Class: dns.ClassINET, Ttl: 300},
				AAAA: ip,
			})
		}
	}
	return m
}

// engineWithPersonal loads a subscription list and a personal list into one
// engine, exercising the priority bands.
func engineWithPersonal(t *testing.T, sub, personal []string) *rules.Engine {
	t.Helper()
	e := rules.New()
	if _, err := e.LoadList("sub", false, strings.NewReader(strings.Join(sub, "\n"))); err != nil {
		t.Fatalf("load subscription rules: %v", err)
	}
	if _, err := e.LoadList("personal", true, strings.NewReader(strings.Join(personal, "\n"))); err != nil {
		t.Fatalf("load personal rules: %v", err)
	}
	return e
}

func wantA(t *testing.T, resp *dns.Msg, want string) {
	t.Helper()
	if resp.Rcode != dns.RcodeSuccess {
		t.Fatalf("rcode = %s, want NOERROR", dns.RcodeToString[resp.Rcode])
	}
	if len(resp.Answer) != 1 {
		t.Fatalf("answers = %v, want exactly one A record", resp.Answer)
	}
	a, ok := resp.Answer[0].(*dns.A)
	if !ok || a.A.String() != want {
		t.Fatalf("answer = %v, want A %s", resp.Answer[0], want)
	}
}

func wantAAAA(t *testing.T, resp *dns.Msg, want string) {
	t.Helper()
	if resp.Rcode != dns.RcodeSuccess {
		t.Fatalf("rcode = %s, want NOERROR", dns.RcodeToString[resp.Rcode])
	}
	if len(resp.Answer) != 1 {
		t.Fatalf("answers = %v, want exactly one AAAA record", resp.Answer)
	}
	aaaa, ok := resp.Answer[0].(*dns.AAAA)
	if !ok || aaaa.AAAA.String() != want {
		t.Fatalf("answer = %v, want AAAA %s", resp.Answer[0], want)
	}
}

func wantEmptyNOERROR(t *testing.T, resp *dns.Msg) {
	t.Helper()
	if resp.Rcode != dns.RcodeSuccess {
		t.Fatalf("rcode = %s, want NOERROR (NODATA)", dns.RcodeToString[resp.Rcode])
	}
	if len(resp.Answer) != 0 || len(resp.Ns) != 0 || len(resp.Extra) != 0 {
		t.Fatalf("NODATA leaked records: answer=%v ns=%v extra=%v", resp.Answer, resp.Ns, resp.Extra)
	}
}

const (
	diffV4 = "93.184.216.34"
	diffV6 = "2606:2800:220:1::1"
)

// 1. A 记录命中拦截返回 0.0.0.0，正常域名原样放行。
func TestDiff01ARecordBlockAndPass(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg { return dualAnswer(req, diffV4, diffV6) })
	srv := diffServer(t, addr, engineWith(t, "||ads.example^"))
	udp := srv.UDPAddr().String()

	blocked := exchange(t, "udp", udp, "ads.example", dns.TypeA)
	wantA(t, blocked, "0.0.0.0")
	// TTL 0 keeps the synthesized answer out of the Android netd shared
	// cache, so excluded apps and a paused filter are never poisoned.
	if ttl := blocked.Answer[0].Header().Ttl; ttl != 0 {
		t.Fatalf("blocked A TTL = %d, want 0", ttl)
	}
	// The whole subtree is covered, like AdGuard Home's ||domain^ rule.
	wantA(t, exchange(t, "udp", udp, "sub.ads.example", dns.TypeA), "0.0.0.0")
	wantA(t, exchange(t, "udp", udp, "ok.example", dns.TypeA), diffV4)
}

// 2. AAAA 记录命中拦截返回 ::，正常域名原样放行。
func TestDiff02AAAARecordBlockAndPass(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg { return dualAnswer(req, diffV4, diffV6) })
	srv := diffServer(t, addr, engineWith(t, "||ads.example^"))
	udp := srv.UDPAddr().String()

	blocked := exchange(t, "udp", udp, "ads.example", dns.TypeAAAA)
	wantAAAA(t, blocked, "::")
	if ttl := blocked.Answer[0].Header().Ttl; ttl != 0 {
		t.Fatalf("blocked AAAA TTL = %d, want 0", ttl)
	}
	wantAAAA(t, exchange(t, "udp", udp, "ok.example", dns.TypeAAAA), diffV6)
}

// 3. CNAME 链正常透传（未命中规则的链原样返回）。
func TestDiff03CNAMEChainPassthrough(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg {
		q := req.Question[0]
		m := new(dns.Msg)
		m.SetReply(req)
		m.Authoritative = true
		m.Answer = append(m.Answer,
			&dns.CNAME{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeCNAME, Class: dns.ClassINET, Ttl: 60}, Target: "edge.cdn.example."},
			&dns.A{Hdr: dns.RR_Header{Name: "edge.cdn.example.", Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60}, A: net.ParseIP("198.51.100.20").To4()},
		)
		return m
	})
	srv := diffServer(t, addr, engineWith(t, "||tracker.example^"))

	resp := exchange(t, "udp", srv.UDPAddr().String(), "cdn.example", dns.TypeA)
	if resp.Rcode != dns.RcodeSuccess || len(resp.Answer) != 2 {
		t.Fatalf("chain answers = %v (rcode %s), want CNAME + A", resp.Answer, dns.RcodeToString[resp.Rcode])
	}
	if cname, ok := resp.Answer[0].(*dns.CNAME); !ok || cname.Target != "edge.cdn.example." {
		t.Fatalf("first answer = %v, want the untouched CNAME", resp.Answer[0])
	}
	if a, ok := resp.Answer[1].(*dns.A); !ok || a.A.String() != "198.51.100.20" {
		t.Fatalf("second answer = %v, want the untouched A", resp.Answer[1])
	}
}

// 4. CNAME 链中途目标命中拦截规则时整体阻断。
func TestDiff04CNAMEChainBlockedAtTarget(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg {
		q := req.Question[0]
		m := new(dns.Msg)
		m.SetReply(req)
		m.Authoritative = true
		m.Answer = append(m.Answer,
			&dns.CNAME{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeCNAME, Class: dns.ClassINET, Ttl: 60}, Target: "hop.example."},
			&dns.CNAME{Hdr: dns.RR_Header{Name: "hop.example.", Rrtype: dns.TypeCNAME, Class: dns.ClassINET, Ttl: 60}, Target: "tracker.example."},
			&dns.A{Hdr: dns.RR_Header{Name: "tracker.example.", Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60}, A: net.ParseIP("198.51.100.9").To4()},
		)
		return m
	})
	srv := diffServer(t, addr, engineWith(t, "||tracker.example^"))

	wantA(t, exchange(t, "udp", srv.UDPAddr().String(), "cdn.example", dns.TypeA), "0.0.0.0")
}

// 5. $dnstype=A 正选：只拦 A，放行 AAAA。
func TestDiff05DnsTypeInclude(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg { return dualAnswer(req, diffV4, diffV6) })
	srv := diffServer(t, addr, engineWith(t, "||dtype.example^$dnstype=A"))
	udp := srv.UDPAddr().String()

	wantA(t, exchange(t, "udp", udp, "dtype.example", dns.TypeA), "0.0.0.0")
	wantAAAA(t, exchange(t, "udp", udp, "dtype.example", dns.TypeAAAA), diffV6)
}

// 6. $dnstype=~AAAA 反选：拦 A，放行 AAAA。
func TestDiff06DnsTypeExclude(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg { return dualAnswer(req, diffV4, diffV6) })
	srv := diffServer(t, addr, engineWith(t, "||nodtype.example^$dnstype=~AAAA"))
	udp := srv.UDPAddr().String()

	wantA(t, exchange(t, "udp", udp, "nodtype.example", dns.TypeA), "0.0.0.0")
	wantAAAA(t, exchange(t, "udp", udp, "nodtype.example", dns.TypeAAAA), diffV6)
}

// 7. @@||domain^ 例外放行覆盖同层的普通阻断。
func TestDiff07AllowExceptionWins(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg { return dualAnswer(req, diffV4, diffV6) })
	srv := diffServer(t, addr, engineWith(t, "||allow7.example^", "@@||allow7.example^"))

	wantA(t, exchange(t, "udp", srv.UDPAddr().String(), "allow7.example", dns.TypeA), diffV4)
}

// 8. $important 阻断覆盖普通 @@ 放行。
func TestDiff08ImportantBlockWins(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg { return dualAnswer(req, diffV4, diffV6) })
	srv := diffServer(t, addr, engineWith(t, "@@||imp8.example^", "||imp8.example^$important"))

	wantA(t, exchange(t, "udp", srv.UDPAddr().String(), "imp8.example", dns.TypeA), "0.0.0.0")
}

// 9. 个人规则优先级高于订阅规则，包括个人 @@ 覆盖订阅 $important。
func TestDiff09PersonalRulesOverrideSubscription(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg { return dualAnswer(req, diffV4, diffV6) })
	srv := diffServer(t, addr, engineWithPersonal(t,
		[]string{"||prio-a.example^$important", "@@||prio-b.example^"},
		[]string{"@@||prio-a.example^", "||prio-b.example^"},
	))
	udp := srv.UDPAddr().String()

	// Personal allow beats subscription $important.
	wantA(t, exchange(t, "udp", udp, "prio-a.example", dns.TypeA), diffV4)
	// Personal block beats subscription allow.
	wantA(t, exchange(t, "udp", udp, "prio-b.example", dns.TypeA), "0.0.0.0")
}

// 10. 上游 NXDOMAIN 原样返回，并按负缓存 TTL 命中缓存。
func TestDiff10NXDOMAINPassthroughAndNegativeCache(t *testing.T) {
	addr, calls := diffUpstream(t, func(req *dns.Msg) *dns.Msg {
		m := new(dns.Msg)
		m.SetRcode(req, dns.RcodeNameError)
		m.Authoritative = true
		m.Ns = append(m.Ns, &dns.SOA{
			Hdr:     dns.RR_Header{Name: "example.", Rrtype: dns.TypeSOA, Class: dns.ClassINET, Ttl: 60},
			Ns:      "ns.example.",
			Mbox:    "hostmaster.example.",
			Serial:  1,
			Refresh: 3600,
			Retry:   600,
			Expire:  86400,
			Minttl:  60,
		})
		return m
	})
	c, err := upstream.New(upstream.Config{Servers: []string{addr}, Timeout: time.Second})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = c.Close() })
	srv := startServer(t, Config{ListenUDP: "127.0.0.1:0", Upstream: c})
	udp := srv.UDPAddr().String()

	client := &dns.Client{Net: "udp", Timeout: 2 * time.Second}
	for i := 0; i < 2; i++ {
		req := new(dns.Msg)
		req.SetQuestion("missing.example.", dns.TypeA)
		// Distinct IDs per query: the cached answer must echo the current one.
		req.Id = 0x2000 + uint16(i)
		resp, _, err := client.Exchange(req, udp)
		if err != nil {
			t.Fatalf("query %d: %v", i, err)
		}
		if resp.Id != req.Id {
			t.Fatalf("query %d: transaction id = %d, want %d", i, resp.Id, req.Id)
		}
		if resp.Rcode != dns.RcodeNameError {
			t.Fatalf("query %d rcode = %s, want NXDOMAIN", i, dns.RcodeToString[resp.Rcode])
		}
		if len(resp.Answer) != 0 {
			t.Fatalf("query %d answers = %v, want none", i, resp.Answer)
		}
	}
	if got := calls.Load(); got != 1 {
		t.Fatalf("upstream lookups = %d, want 1 (negative cache hit)", got)
	}
}

// 11. 上游 NODATA（NOERROR 空应答）原样返回。
func TestDiff11NODATAPassthrough(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg {
		m := new(dns.Msg)
		m.SetReply(req)
		m.Authoritative = true
		m.Ns = append(m.Ns, &dns.SOA{
			Hdr:     dns.RR_Header{Name: "example.", Rrtype: dns.TypeSOA, Class: dns.ClassINET, Ttl: 60},
			Ns:      "ns.example.",
			Mbox:    "hostmaster.example.",
			Serial:  1,
			Refresh: 3600,
			Retry:   600,
			Expire:  86400,
			Minttl:  60,
		})
		return m
	})
	srv := diffServer(t, addr, nil)

	resp := exchange(t, "udp", srv.UDPAddr().String(), "nodata.example", dns.TypeA)
	if resp.Rcode != dns.RcodeSuccess {
		t.Fatalf("rcode = %s, want NOERROR", dns.RcodeToString[resp.Rcode])
	}
	if len(resp.Answer) != 0 {
		t.Fatalf("answers = %v, want none", resp.Answer)
	}
	if len(resp.Ns) != 1 {
		t.Fatalf("authority = %v, want the upstream SOA", resp.Ns)
	}
}

// 12. Type 65/64 命中拦截规则时返回空 NOERROR（NODATA），不泄露 QUIC/ECH。
func TestDiff12HTTPSAndSVCBBlockedAsNODATA(t *testing.T) {
	addr, calls := diffUpstream(t, httpsAnswer)
	srv := diffServer(t, addr, engineWith(t, "||ads.example^"))
	udp := srv.UDPAddr().String()

	for _, qtype := range []uint16{dns.TypeHTTPS, dns.TypeSVCB} {
		resp := exchange(t, "udp", udp, "sub.ads.example", qtype)
		wantEmptyNOERROR(t, resp)
	}
	if got := calls.Load(); got != 0 {
		t.Fatalf("blocked HTTPS/SVCB queries reached the upstream %d times", got)
	}
}

// 13. Type 65/64 未命中规则的正常域名 100% 原样透传。
func TestDiff13HTTPSAndSVCBPassthrough(t *testing.T) {
	addr, calls := diffUpstream(t, httpsAnswer)
	srv := diffServer(t, addr, engineWith(t, "||ads.example^"))
	udp := srv.UDPAddr().String()

	for _, qtype := range []uint16{dns.TypeHTTPS, dns.TypeSVCB} {
		resp := exchange(t, "udp", udp, "ok.example", qtype)
		if resp.Rcode != dns.RcodeSuccess || len(resp.Answer) != 1 {
			t.Fatalf("type %d passthrough = %v (rcode %s)", qtype, resp.Answer, dns.RcodeToString[resp.Rcode])
		}
		expectedReq := new(dns.Msg)
		expectedReq.SetQuestion("ok.example.", qtype)
		expected := httpsAnswer(expectedReq).Answer[0]
		if got := resp.Answer[0].String(); got != expected.String() {
			t.Fatalf("type %d answer = %q, want %q", qtype, got, expected.String())
		}
	}
	if got := calls.Load(); got != 2 {
		t.Fatalf("upstream lookups = %d, want 2 (every query forwarded)", got)
	}
}

// 14. EDNS0 OPT 记录透传，响应保留客户端的 UDP 大小。
func TestDiff14EDNS0OPTIsPreserved(t *testing.T) {
	addr, _ := diffUpstream(t, func(req *dns.Msg) *dns.Msg {
		m := dualAnswer(req, diffV4, diffV6)
		if opt := req.IsEdns0(); opt != nil {
			m.SetEdns0(opt.UDPSize(), false)
		}
		return m
	})
	srv := diffServer(t, addr, nil)

	req := new(dns.Msg)
	req.SetQuestion("ok.example.", dns.TypeA)
	req.SetEdns0(1232, false)
	client := &dns.Client{Net: "udp", Timeout: 2 * time.Second}
	resp, _, err := client.Exchange(req, srv.UDPAddr().String())
	if err != nil {
		t.Fatalf("exchange: %v", err)
	}
	opt := resp.IsEdns0()
	if opt == nil {
		t.Fatalf("response dropped the EDNS0 OPT record: extra=%v", resp.Extra)
	}
	if opt.UDPSize() != 1232 {
		t.Fatalf("OPT UDP size = %d, want 1232", opt.UDPSize())
	}
}

// 15. 上游超时自动切换 fallback，且同一查询的 UDP 与 TCP 响应一致。
func TestDiff15TimeoutFallsBackAndTransportsAgree(t *testing.T) {
	// A bound socket that never answers: the primary times out.
	blackhole, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = blackhole.Close() })
	go func() {
		buf := make([]byte, 512)
		for {
			if _, _, err := blackhole.ReadFrom(buf); err != nil {
				return
			}
		}
	}()

	addr, calls := diffUpstream(t, func(req *dns.Msg) *dns.Msg { return dualAnswer(req, diffV4, diffV6) })
	c, err := upstream.New(upstream.Config{
		Servers:   []string{blackhole.LocalAddr().String()},
		Fallback:  []string{addr},
		Timeout:   300 * time.Millisecond,
		CacheSize: -1,
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = c.Close() })
	srv := startServer(t, Config{ListenUDP: "127.0.0.1:0", Upstream: c, Timeout: 5 * time.Second})

	start := time.Now()
	udpResp := exchange(t, "udp", srv.UDPAddr().String(), "fallback.example", dns.TypeA)
	if elapsed := time.Since(start); elapsed < 250*time.Millisecond {
		t.Fatalf("primary lookup returned after %v, want a timeout before the fallback", elapsed)
	}
	wantA(t, udpResp, diffV4)

	tcpResp := exchange(t, "tcp", srv.TCPAddr().String(), "fallback.example", dns.TypeA)
	if tcpResp.Rcode != udpResp.Rcode {
		t.Fatalf("tcp rcode = %s, udp rcode = %s", dns.RcodeToString[tcpResp.Rcode], dns.RcodeToString[udpResp.Rcode])
	}
	if len(tcpResp.Answer) != len(udpResp.Answer) {
		t.Fatalf("tcp answers = %v, udp answers = %v", tcpResp.Answer, udpResp.Answer)
	}
	for i := range udpResp.Answer {
		if got, want := tcpResp.Answer[i].String(), udpResp.Answer[i].String(); got != want {
			t.Fatalf("answer %d: tcp %q != udp %q", i, got, want)
		}
	}
	if got := calls.Load(); got != 2 {
		t.Fatalf("fallback lookups = %d, want 2 (one per transport)", got)
	}
}
