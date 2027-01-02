package api

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strings"
	"sync"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
)

type dnsSettingsJSON struct {
	Upstream  []string `json:"upstream_dns"`
	Bootstrap []string `json:"bootstrap_dns"`
	Fallback  []string `json:"fallback_dns"`
	Mode      string   `json:"upstream_mode"`
}

type dnsInfoJSON struct {
	dnsSettingsJSON
	File string `json:"upstream_dns_file"`
}

func dnsSettingsFrom(cfg config.DNS) dnsSettingsJSON {
	settings := dnsSettingsJSON{
		Upstream:  append([]string{}, cfg.Upstream...),
		Bootstrap: append([]string{}, cfg.Bootstrap...),
		Fallback:  append([]string{}, cfg.Fallback...),
		Mode:      cfg.UpstreamMode,
	}
	if settings.Mode == "" {
		settings.Mode = config.ModeLoadBalance
	}
	return settings
}

func (s *Server) handleDNSInfo(w http.ResponseWriter, r *http.Request) {
	cfg := s.opts.Store.Snapshot()
	writeJSON(w, http.StatusOK, dnsInfoJSON{
		dnsSettingsJSON: dnsSettingsFrom(cfg.DNS),
		File:            "",
	})
}

func (s *Server) handleDNSConfig(w http.ResponseWriter, r *http.Request) {
	var req dnsSettingsJSON
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid DNS settings: "+err.Error())
		return
	}
	normalizeDNSReq(&req)

	current := s.opts.Store.Snapshot()
	next := current.DNS
	next.Upstream = req.Upstream
	next.Bootstrap = req.Bootstrap
	next.Fallback = req.Fallback
	next.UpstreamMode = req.Mode
	if err := config.ValidateDNS(next); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}

	old := current.DNS
	if err := s.opts.Store.SetDNS(next); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	if s.opts.ApplyDNS != nil {
		if err := s.opts.ApplyDNS(next); err != nil {
			// Restore the previous settings so the reported revision matches
			// the resolver that is actually running.
			_ = s.opts.Store.SetDNS(old)
			writeError(w, http.StatusInternalServerError, "apply DNS settings: "+err.Error())
			return
		}
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

func normalizeDNSReq(req *dnsSettingsJSON) {
	if req.Upstream == nil {
		req.Upstream = []string{}
	}
	if req.Bootstrap == nil {
		req.Bootstrap = []string{}
	}
	if req.Fallback == nil {
		req.Fallback = []string{}
	}
	if req.Mode == "" {
		req.Mode = config.ModeLoadBalance
	}
	for _, group := range [][]string{req.Upstream, req.Bootstrap, req.Fallback} {
		for i := range group {
			group[i] = strings.TrimSpace(group[i])
		}
	}
}

type testUpstreamRequest struct {
	Upstream  []string  `json:"upstream_dns"`
	Bootstrap *[]string `json:"bootstrap_dns"`
}

func (s *Server) handleTestUpstream(w http.ResponseWriter, r *http.Request) {
	var req testUpstreamRequest
	if err := decodeJSON(w, r, &req, true); err != nil {
		writeError(w, http.StatusBadRequest, "invalid test request: "+err.Error())
		return
	}
	servers := uniqueStrings(req.Upstream)
	if len(servers) == 0 {
		writeError(w, http.StatusBadRequest, "at least one upstream DNS is required")
		return
	}
	if len(servers) > 24 {
		writeError(w, http.StatusBadRequest, "too many upstream DNS addresses")
		return
	}
	explicitBootstrap := req.Bootstrap != nil
	var bootstrap []string
	if explicitBootstrap {
		bootstrap = uniqueStrings(*req.Bootstrap)
	}
	if len(bootstrap) > 16 {
		writeError(w, http.StatusBadRequest, "too many bootstrap DNS addresses")
		return
	}

	var results map[string]string
	if s.opts.TestDNS != nil {
		ctx, cancel := context.WithTimeout(r.Context(), s.opts.TestTimeout)
		defer cancel()
		results = s.opts.TestDNS(ctx, servers)
	} else {
		results = s.probeUpstreamsOpt(servers, bootstrap, explicitBootstrap)
	}
	// AdGuard Home clients look results up by the normalized key as well.
	for _, server := range servers {
		if alias := dnsTestResultKey(server); alias != server {
			if result, ok := results[server]; ok {
				if _, exists := results[alias]; !exists {
					results[alias] = result
				}
			}
		}
	}
	writeJSON(w, http.StatusOK, results)
}

func (s *Server) probeUpstreams(servers, bootstrap []string) map[string]string {
	return s.probeUpstreamsOpt(servers, bootstrap, false)
}

func (s *Server) probeUpstreamsOpt(servers, bootstrap []string, explicitBootstrap bool) map[string]string {
	results := make(map[string]string, len(servers))
	var mu sync.Mutex
	var wg sync.WaitGroup
	for _, server := range servers {
		server := server
		wg.Add(1)
		go func() {
			defer wg.Done()
			err := s.probeUpstream(server, bootstrap, explicitBootstrap)
			mu.Lock()
			defer mu.Unlock()
			if err != nil {
				results[server] = err.Error()
			} else {
				results[server] = "OK"
			}
		}()
	}
	wg.Wait()
	return results
}

func (s *Server) resolveTestBootstrap(bootstrap []string, explicitBootstrap bool) []string {
	if !explicitBootstrap && len(bootstrap) == 0 && s.opts.Store != nil {
		return s.opts.Store.Snapshot().DNS.Bootstrap
	}
	return bootstrap
}

func (s *Server) probeUpstream(server string, bootstrap []string, explicitBootstrap bool) error {
	if _, _, target, isScoped, err := upstream.ParseDomainSpec(server); err != nil {
		return err
	} else if isScoped {
		server = target
	}
	bootstrap = s.resolveTestBootstrap(bootstrap, explicitBootstrap)
	client, err := upstream.New(upstream.Config{
		Servers:   []string{server},
		Bootstrap: bootstrap,
		Timeout:   s.opts.TestTimeout,
		CacheSize: -1,
	})
	if err != nil {
		return err
	}
	defer client.Close()

	req := new(dns.Msg)
	req.SetQuestion(dns.Fqdn(s.opts.ProbeName), dns.TypeA)
	ctx, cancel := context.WithTimeout(context.Background(), s.opts.TestTimeout)
	defer cancel()
	resp, err := client.Exchange(ctx, req)
	if err != nil {
		return err
	}
	if resp == nil {
		return errors.New("empty response")
	}
	if resp.Rcode != dns.RcodeSuccess && resp.Rcode != dns.RcodeNameError {
		return fmt.Errorf("unexpected rcode %s", dns.RcodeToString[resp.Rcode])
	}
	return nil
}

// dnsTestResultKey mirrors the key normalization used by the bootstrap tool:
// bare IP addresses include the implicit :53 port and DoH/DoT URLs include
// their default ports.
func dnsTestResultKey(server string) string {
	trimmed := strings.TrimSpace(server)
	prefix := ""
	target := trimmed
	if _, _, parsedTarget, isScoped, err := upstream.ParseDomainSpec(trimmed); err == nil && isScoped {
		target = parsedTarget
		if strings.HasPrefix(trimmed, "[//]") {
			prefix = "[//]"
		} else if end := strings.Index(trimmed[2:], "/]"); end > 0 {
			prefix = trimmed[:2+end+2]
		}
	}
	if _, err := netip.ParseAddr(target); err == nil {
		return prefix + net.JoinHostPort(target, "53")
	}
	u, err := url.Parse(target)
	if err != nil || (u.Scheme != "https" && u.Scheme != "tls") {
		return trimmed
	}
	if u.Port() == "" {
		port := "443"
		if u.Scheme == "tls" {
			port = "853"
		}
		u.Host = net.JoinHostPort(u.Hostname(), port)
	}
	return prefix + u.String()
}

func uniqueStrings(values []string) []string {
	seen := make(map[string]struct{}, len(values))
	out := make([]string, 0, len(values))
	for _, value := range values {
		value = strings.TrimSpace(value)
		if value == "" {
			continue
		}
		if _, ok := seen[value]; ok {
			continue
		}
		seen[value] = struct{}{}
		out = append(out, value)
	}
	return out
}
