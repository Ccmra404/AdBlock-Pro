//go:build linux

package tproxy

import (
	"net/netip"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/sockdiag"
)

// Lookup is kept for existing callers; the implementation lives in
// internal/sockdiag.
func Lookup(protocol uint8, src netip.AddrPort) ([]SockDiagResult, error) {
	return sockdiag.Lookup(protocol, src)
}

// ClientUID is kept for existing callers; the implementation lives in
// internal/sockdiag.
func ClientUID(proto string, src, dst netip.AddrPort) (uid, mark uint32, ok bool) {
	return sockdiag.ClientUID(proto, src, dst)
}
