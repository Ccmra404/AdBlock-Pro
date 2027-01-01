package server

import (
	"strings"
	"sync"
	"testing"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
)

func TestRebindGuardProtectsPublicAndExemptsLocalAllowRewriteAndRFC1918(t *testing.T) {
	upAddr := startMockUpstream(t, func(req *dns.Msg) *dns.Msg {
		resp := new(dns.Msg)
		resp.SetReply(req)
		q := req.Question[0]
		switch q.Name {
		case "evil.example.":
			rr, _ := dns.NewRR("evil.example. 60 IN A 127.0.0.1")
			resp.Answer = append(resp.Answer, rr)
		case "evil6.example.":
			rr, _ := dns.NewRR("evil6.example. 60 IN AAAA ::1")
			resp.Answer = append(resp.Answer, rr)
		case "mapped6.example.":
			rr, _ := dns.NewRR("mapped6.example. 60 IN AAAA ::ffff:127.0.0.1")
			resp.Answer = append(resp.Answer, rr)
		case "svcb.example.":
			rr, _ := dns.NewRR("svcb.example. 60 IN HTTPS 1 . ipv4hint=127.0.0.1")
			ex, _ := dns.NewRR("svcb.example. 60 IN A 127.0.0.1")
			resp.Answer = append(resp.Answer, rr)
			resp.Extra = append(resp.Extra, ex)
		case "aaaa-pref-rebind.example.":
			if q.Qtype == dns.TypeA {
				rr, _ := dns.NewRR("aaaa-pref-rebind.example. 60 IN A 127.0.0.1")
				resp.Answer = append(resp.Answer, rr)
			} else if q.Qtype == dns.TypeAAAA {
				rr, _ := dns.NewRR("aaaa-pref-rebind.example. 60 IN AAAA 2606:2800:220:1::1")
				resp.Answer = append(resp.Answer, rr)
			}
		case "linklocal.example.":
			rr, _ := dns.NewRR("linklocal.example. 60 IN A 169.254.169.254")
			resp.Answer = append(resp.Answer, rr)
		case "mixed.example.":
			rr1, _ := dns.NewRR("mixed.example. 60 IN A 127.0.0.1")
			rr2, _ := dns.NewRR("mixed.example. 60 IN A 93.184.216.34")
			resp.Answer = append(resp.Answer, rr1, rr2)
		case "nas.example.":
			rr, _ := dns.NewRR("nas.example. 60 IN A 192.168.1.50")
			resp.Answer = append(resp.Answer, rr)
		case "printer.local.":
			rr, _ := dns.NewRR("printer.local. 60 IN A 127.0.0.1")
			resp.Answer = append(resp.Answer, rr)
		case "localtest.example.":
			rr, _ := dns.NewRR("localtest.example. 60 IN A 127.0.0.1")
			resp.Answer = append(resp.Answer, rr)
		}
		return resp
	})

	eng := rules.New()
	if _, err := eng.LoadList("1", false, strings.NewReader("@@||localtest.example^\n||rewritten.example^$dnsrewrite=127.0.0.1\n")); err != nil {
		t.Fatalf("LoadList: %v", err)
	}

	var (
		eventsMu sync.Mutex
		events   []QueryEvent
	)
	srv := startServer(t, Config{
		ListenUDP: "127.0.0.1:0",
		Upstream:  newUpstream(t, upAddr),
		Engine:    eng,
		OnQuery: func(ev QueryEvent) {
			eventsMu.Lock()
			events = append(events, ev)
			eventsMu.Unlock()
		},
	})
	udp := srv.UDPAddr().String()

	// Public domains returning loopback / mapped-IPv6 / link-local must be stripped to NODATA.
	for _, tc := range []struct {
		name  string
		qtype uint16
	}{
		{"evil.example", dns.TypeA},
		{"evil6.example", dns.TypeAAAA},
		{"mapped6.example", dns.TypeAAAA},
		{"linklocal.example", dns.TypeA},
	} {
		resp := exchange(t, "udp", udp, tc.name, tc.qtype)
		if resp.Rcode != dns.RcodeSuccess || len(resp.Answer) != 0 {
			t.Fatalf("%s: got rcode=%d answers=%v, want empty NOERROR", tc.name, resp.Rcode, resp.Answer)
		}
	}

	// Hostile HTTPS/SVCB ipv4hint and Extra A records are also stripped.
	svcbResp := exchange(t, "udp", udp, "svcb.example", dns.TypeHTTPS)
	if len(svcbResp.Answer) != 1 || len(svcbResp.Extra) != 0 {
		t.Fatalf("svcb.example answer/extra = %v / %v, want 1 Answer (no hint) and 0 Extra", svcbResp.Answer, svcbResp.Extra)
	}
	if h, ok := svcbResp.Answer[0].(*dns.HTTPS); !ok || len(h.Value) != 0 {
		t.Fatalf("svcb.example HTTPS hints not stripped: %+v", svcbResp.Answer[0])
	}

	// Hostile A=127.0.0.1 must not cause AAAAPolicyIPv4Preferred to suppress valid public AAAA.
	prefSrv := startServer(t, Config{
		ListenUDP:  "127.0.0.1:0",
		Upstream:   newUpstream(t, upAddr),
		AAAAPolicy: AAAAPolicyIPv4Preferred,
	})
	prefResp := exchange(t, "udp", prefSrv.UDPAddr().String(), "aaaa-pref-rebind.example", dns.TypeAAAA)
	if len(prefResp.Answer) != 1 || prefResp.Answer[0].(*dns.AAAA).AAAA.String() != "2606:2800:220:1::1" {
		t.Fatalf("aaaa-pref-rebind = %v, want 2606:2800:220:1::1", prefResp.Answer)
	}
	eventsMu.Lock()
	gotEvents := append([]QueryEvent(nil), events...)
	eventsMu.Unlock()
	if len(gotEvents) < 3 || gotEvents[0].Rule != dnsRebindGuardRule {
		t.Fatalf("expected dns-rebind-guard event rule, got %+v", gotEvents)
	}

	// Mixed reply keeps the legitimate public IP while dropping 127.0.0.1.
	mixed := exchange(t, "udp", udp, "mixed.example", dns.TypeA)
	if len(mixed.Answer) != 1 || mixed.Answer[0].(*dns.A).A.String() != "93.184.216.34" {
		t.Fatalf("mixed.example = %v, want only 93.184.216.34", mixed.Answer)
	}

	// RFC1918 LAN IP, .local domain, explicit allowlist, and local rewrite all pass untouched.
	for _, tc := range []struct {
		name string
		want string
	}{
		{"nas.example", "192.168.1.50"},
		{"printer.local", "127.0.0.1"},
		{"localtest.example", "127.0.0.1"},
		{"rewritten.example", "127.0.0.1"},
	} {
		resp := exchange(t, "udp", udp, tc.name, dns.TypeA)
		if len(resp.Answer) != 1 || resp.Answer[0].(*dns.A).A.String() != tc.want {
			t.Fatalf("%s = %v, want %s", tc.name, resp.Answer, tc.want)
		}
	}
}
