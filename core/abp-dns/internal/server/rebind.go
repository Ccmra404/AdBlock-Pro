package server

import (
	"net"
	"net/netip"
	"strings"

	"github.com/miekg/dns"
)

const dnsRebindGuardRule = "dns-rebind-guard"

var rebindExemptSuffixes = []string{
	".local",
	".lan",
	".home",
	".home.arpa",
	".internal",
	".localdomain",
	".corp",
	".intranet",
	".localhost",
}

func isRebindExemptName(name string) bool {
	n := strings.TrimSuffix(strings.ToLower(strings.TrimSpace(name)), ".")
	if n == "" || n == "localhost" || n == nat64ProbeName || !strings.Contains(n, ".") {
		return true
	}
	for _, sfx := range rebindExemptSuffixes {
		if strings.HasSuffix(n, sfx) {
			return true
		}
	}
	return false
}

// isRebindHostileAddr reports whether ip points to loopback, unspecified, or
// link-local space (0.0.0.0, 127.0.0.0/8, ::, ::1, 169.254.0.0/16, fe80::/10).
// RFC1918 private LAN addresses (10/8, 172.16/12, 192.168/16) are deliberately
// allowed so enterprise intranet, router, and NAS domains never break.
func isRebindHostileAddr(ip netip.Addr) bool {
	if !ip.IsValid() {
		return false
	}
	ip = ip.Unmap()
	return ip.IsLoopback() || ip.IsUnspecified() || ip.IsLinkLocalUnicast()
}

// sanitizeRebindAnswers strips loopback/unspecified/link-local A, AAAA,
// HTTPS/SVCB hint IPs, and Extra A/AAAA records from upstream replies for
// public domains. Returns (stripped, allAddrStripped). If all address records
// were stripped, any remaining CNAME chain is kept as a clean NOERROR/NODATA
// reply without breaking DNS semantics.
func sanitizeRebindAnswers(qname string, resp *dns.Msg) (bool, bool) {
	if resp == nil || resp.Rcode != dns.RcodeSuccess || (len(resp.Answer) == 0 && len(resp.Extra) == 0) || isRebindExemptName(qname) {
		return false, false
	}
	filteredAns, strippedAns, allAnsStripped := sanitizeRebindRRSlice(resp.Answer)
	filteredExtra, strippedExtra, _ := sanitizeRebindRRSlice(resp.Extra)
	if !strippedAns && !strippedExtra {
		return false, false
	}
	if strippedAns {
		resp.Answer = filteredAns
	}
	if strippedExtra {
		resp.Extra = filteredExtra
	}
	return true, allAnsStripped
}

func sanitizeRebindRRSlice(rrs []dns.RR) ([]dns.RR, bool, bool) {
	if len(rrs) == 0 {
		return rrs, false, false
	}
	addrTotal := 0
	addrStripped := 0
	hintStripped := false
	var filtered []dns.RR

	ensureFiltered := func(copyUpTo int) {
		if filtered == nil {
			filtered = make([]dns.RR, 0, len(rrs))
			filtered = append(filtered, rrs[:copyUpTo]...)
		}
	}

	for i, rr := range rrs {
		var addr netip.Addr
		var isAddr bool
		switch v := rr.(type) {
		case *dns.A:
			if ip4 := v.A.To4(); ip4 != nil {
				addr = netip.AddrFrom4([4]byte(ip4))
				isAddr = true
			}
		case *dns.AAAA:
			// Omit To4()==nil guard so IPv4-mapped IPv6 (::ffff:127.0.0.1) is also caught.
			if ip16 := v.AAAA.To16(); ip16 != nil {
				addr = netip.AddrFrom16([16]byte(ip16))
				isAddr = true
			}
		case *dns.HTTPS:
			if sanitizeSVCBValues(&v.SVCB) {
				hintStripped = true
			}
		case *dns.SVCB:
			if sanitizeSVCBValues(v) {
				hintStripped = true
			}
		}
		if isAddr {
			addrTotal++
			if isRebindHostileAddr(addr) {
				ensureFiltered(i)
				addrStripped++
				continue
			}
		}
		if filtered != nil {
			filtered = append(filtered, rr)
		}
	}
	if addrStripped == 0 && !hintStripped {
		return rrs, false, false
	}
	if filtered == nil {
		filtered = rrs
	}
	return filtered, true, addrTotal > 0 && addrStripped == addrTotal
}

func sanitizeSVCBValues(rr *dns.SVCB) bool {
	if rr == nil || len(rr.Value) == 0 {
		return false
	}
	stripped := false
	kept := rr.Value[:0]
	for _, kv := range rr.Value {
		switch h := kv.(type) {
		case *dns.SVCBIPv4Hint:
			if filtered, changed := filterHostileIPs(h.Hint); changed {
				stripped = true
				if len(filtered) == 0 {
					continue
				}
				h.Hint = filtered
			}
		case *dns.SVCBIPv6Hint:
			if filtered, changed := filterHostileIPs(h.Hint); changed {
				stripped = true
				if len(filtered) == 0 {
					continue
				}
				h.Hint = filtered
			}
		}
		kept = append(kept, kv)
	}
	if stripped {
		rr.Value = kept
	}
	return stripped
}

func filterHostileIPs(ips []net.IP) ([]net.IP, bool) {
	if len(ips) == 0 {
		return ips, false
	}
	changed := false
	out := make([]net.IP, 0, len(ips))
	for _, raw := range ips {
		ip16 := raw.To16()
		if ip16 != nil {
			addr := netip.AddrFrom16([16]byte(ip16))
			if isRebindHostileAddr(addr) {
				changed = true
				continue
			}
		}
		out = append(out, raw)
	}
	if !changed {
		return ips, false
	}
	return out, true
}
