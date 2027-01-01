package server

import (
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

// sanitizeRebindAnswers strips loopback/unspecified/link-local A/AAAA records
// from upstream replies for public domains. Returns (stripped, allAddrStripped).
// If all address records were stripped, any remaining CNAME chain is kept as a
// clean NOERROR/NODATA reply without breaking DNS semantics.
func sanitizeRebindAnswers(qname string, resp *dns.Msg) (bool, bool) {
	if resp == nil || resp.Rcode != dns.RcodeSuccess || len(resp.Answer) == 0 || isRebindExemptName(qname) {
		return false, false
	}
	addrTotal := 0
	addrStripped := 0
	filtered := make([]dns.RR, 0, len(resp.Answer))
	for _, rr := range resp.Answer {
		var addr netip.Addr
		var isAddr bool
		switch v := rr.(type) {
		case *dns.A:
			if ip4 := v.A.To4(); ip4 != nil {
				addr = netip.AddrFrom4([4]byte(ip4))
				isAddr = true
			}
		case *dns.AAAA:
			if ip16 := v.AAAA.To16(); ip16 != nil && v.AAAA.To4() == nil {
				addr = netip.AddrFrom16([16]byte(ip16))
				isAddr = true
			}
		}
		if isAddr {
			addrTotal++
			if isRebindHostileAddr(addr) {
				addrStripped++
				continue
			}
		}
		filtered = append(filtered, rr)
	}
	if addrStripped == 0 {
		return false, false
	}
	resp.Answer = filtered
	return true, addrStripped == addrTotal
}
