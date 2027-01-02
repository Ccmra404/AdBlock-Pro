package api

import (
	"context"
	"net"
	"net/http"
	"strconv"
	"sync"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
	"github.com/miekg/dns"
)

type localDNSProbeResult struct {
	OK        bool   `json:"ok"`
	LatencyMS int64  `json:"latency_ms"`
	Error     string `json:"error,omitempty"`
}

type selfCheckResponse struct {
	OK             bool                `json:"ok"`
	Verdict        string              `json:"verdict"`
	LocalDNS       localDNSProbeResult `json:"local_dns"`
	Bootstrap      map[string]string   `json:"bootstrap"`
	Upstream       map[string]string   `json:"upstream"`
	Fallback       map[string]string   `json:"fallback"`
	BootstrapOK    int                 `json:"bootstrap_ok"`
	BootstrapTotal int                 `json:"bootstrap_total"`
	UpstreamOK     int                 `json:"upstream_ok"`
	UpstreamTotal  int                 `json:"upstream_total"`
	FallbackOK     int                 `json:"fallback_ok"`
	FallbackTotal  int                 `json:"fallback_total"`
}

func (s *Server) handleSelfCheck(w http.ResponseWriter, r *http.Request) {
	cfg := s.opts.Store.Snapshot()
	host, port := splitHostPort(cfg.DNS.ListenUDP, 53)
	bootstrap := uniqueStrings(cfg.DNS.Bootstrap)
	upstreamServers := uniqueDefaultUpstreams(cfg.DNS.Upstream)
	fallbackServers := uniqueStrings(cfg.DNS.Fallback)

	var (
		localRes     localDNSProbeResult
		bootstrapRes map[string]string
		upstreamRes  map[string]string
		fallbackRes  map[string]string
		wg           sync.WaitGroup
	)

	probeGroup := func(servers, boot []string, dst *map[string]string) {
		if len(servers) == 0 {
			*dst = map[string]string{}
			return
		}
		if s.opts.TestDNS != nil {
			ctx, cancel := context.WithTimeout(r.Context(), s.opts.TestTimeout)
			defer cancel()
			*dst = s.opts.TestDNS(ctx, servers)
			return
		}
		*dst = s.probeUpstreams(servers, boot)
	}

	wg.Add(4)
	go func() {
		defer wg.Done()
		localRes = s.probeLocalListener(r.Context(), host, port)
	}()
	go func() { defer wg.Done(); probeGroup(bootstrap, nil, &bootstrapRes) }()
	go func() { defer wg.Done(); probeGroup(upstreamServers, bootstrap, &upstreamRes) }()
	go func() { defer wg.Done(); probeGroup(fallbackServers, bootstrap, &fallbackRes) }()
	wg.Wait()

	bootOK := countProbeOK(bootstrap, bootstrapRes)
	upOK := countProbeOK(upstreamServers, upstreamRes)
	fbOK := countProbeOK(fallbackServers, fallbackRes)

	verdict := "ok"
	ok := true
	switch {
	case !localRes.OK:
		verdict = "local_listener_failed"
		ok = false
	case len(upstreamServers) > 0 && upOK == 0:
		if len(bootstrap) > 0 && bootOK == 0 {
			verdict = "bootstrap_blocked"
			ok = false
		} else if fbOK > 0 {
			verdict = "degraded_with_fallback"
		} else {
			verdict = "upstream_failed"
			ok = false
		}
	}

	writeJSON(w, http.StatusOK, selfCheckResponse{
		OK:             ok,
		Verdict:        verdict,
		LocalDNS:       localRes,
		Bootstrap:      bootstrapRes,
		Upstream:       upstreamRes,
		Fallback:       fallbackRes,
		BootstrapOK:    bootOK,
		BootstrapTotal: len(bootstrap),
		UpstreamOK:     upOK,
		UpstreamTotal:  len(upstreamServers),
		FallbackOK:     fbOK,
		FallbackTotal:  len(fallbackServers),
	})
}

func (s *Server) probeLocalListener(ctx context.Context, host string, port int) localDNSProbeResult {
	if s.opts.SelfCheckLocal != nil {
		start := time.Now()
		err := s.opts.SelfCheckLocal(ctx)
		ms := time.Since(start).Milliseconds()
		if err != nil {
			return localDNSProbeResult{OK: false, LatencyMS: ms, Error: err.Error()}
		}
		return localDNSProbeResult{OK: true, LatencyMS: ms}
	}
	if port <= 0 {
		return localDNSProbeResult{OK: false, Error: "invalid dns port"}
	}
	probeHost := host
	switch probeHost {
	case "", "0.0.0.0":
		probeHost = "127.0.0.1"
	case "::":
		probeHost = "::1"
	}
	addr := net.JoinHostPort(probeHost, strconv.Itoa(port))
	client := &dns.Client{Net: "udp", Timeout: s.opts.TestTimeout}
	req := new(dns.Msg)
	req.SetQuestion(dns.Fqdn(s.opts.ProbeName), dns.TypeA)
	probeCtx, cancel := context.WithTimeout(ctx, s.opts.TestTimeout)
	defer cancel()
	start := time.Now()
	resp, _, err := client.ExchangeContext(probeCtx, req, addr)
	ms := time.Since(start).Milliseconds()
	if err != nil {
		return localDNSProbeResult{OK: false, LatencyMS: ms, Error: err.Error()}
	}
	if resp == nil {
		return localDNSProbeResult{OK: false, LatencyMS: ms, Error: "empty response"}
	}
	return localDNSProbeResult{OK: true, LatencyMS: ms}
}

func uniqueDefaultUpstreams(values []string) []string {
	out := make([]string, 0, len(values))
	for _, value := range uniqueStrings(values) {
		if _, _, _, isScoped, err := upstream.ParseDomainSpec(value); err == nil && isScoped {
			continue
		}
		out = append(out, value)
	}
	return out
}

func countProbeOK(servers []string, results map[string]string) int {
	okCount := 0
	for _, s := range servers {
		if results[s] == "OK" {
			okCount++
		}
	}
	return okCount
}
