//go:build !linux

package sockdiag

import (
	"errors"
	"net"
	"net/netip"
)

// Lookup is only available on Linux.
func Lookup(uint8, netip.AddrPort) ([]SockDiagResult, error) {
	return nil, errors.New("sockdiag: only supported on Linux")
}

// ClientUID is only available on Linux.
func ClientUID(string, netip.AddrPort, netip.AddrPort) (uint32, uint32, bool) {
	return 0, 0, false
}

// LookupTCPPeerUID is only available on Linux.
func LookupTCPPeerUID(*net.TCPAddr, *net.TCPAddr) (uint32, error) {
	return 0, errors.New("sockdiag: only supported on Linux")
}
