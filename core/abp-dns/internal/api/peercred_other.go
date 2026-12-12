//go:build !linux

package api

import "net"

// newPeerListener is a compile-time placeholder for non-Linux hosts, where
// SO_PEERCRED does not exist. The control socket targets Android/Linux only.
func newPeerListener(ln net.Listener) net.Listener {
	return ln
}
