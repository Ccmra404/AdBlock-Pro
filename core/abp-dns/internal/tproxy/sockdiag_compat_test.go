package tproxy

import (
	"net/netip"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/sockdiag"
)

// Compatibility hooks so the original sockdiag_test.go stays byte-for-byte
// unchanged after the implementation moved to internal/sockdiag.

func buildSockDiagRequest(protocol uint8, src netip.AddrPort) []byte {
	return sockdiag.BuildSockDiagRequest(protocol, src)
}

func sockDiagRequest(protocol uint8, src netip.AddrPort) []byte {
	return sockdiag.SockDiagRequest(protocol, src)
}

func parseSockDiagResp(b []byte) ([]SockDiagResult, bool, error) {
	return sockdiag.ParseSockDiagResp(b)
}

func matchClientSocket(r SockDiagResult, protocol uint8, src, dst netip.AddrPort) bool {
	return sockdiag.MatchClientSocket(r, protocol, src, dst)
}
