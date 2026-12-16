//go:build linux

package sockdiag

import (
	"errors"
	"fmt"
	"net"
	"net/netip"

	"golang.org/x/sys/unix"
)

// Lookup sends one INET_DIAG dump and returns the sockets whose local address
// is src. It talks to the kernel only; no DNS or network traffic is involved.
func Lookup(protocol uint8, src netip.AddrPort) ([]SockDiagResult, error) {
	fd, err := unix.Socket(unix.AF_NETLINK, unix.SOCK_DGRAM|unix.SOCK_CLOEXEC, unix.NETLINK_SOCK_DIAG)
	if err != nil {
		return nil, fmt.Errorf("sockdiag: netlink socket: %w", err)
	}
	defer unix.Close(fd)
	if err := unix.Bind(fd, &unix.SockaddrNetlink{Family: unix.AF_NETLINK}); err != nil {
		return nil, fmt.Errorf("sockdiag: bind netlink: %w", err)
	}
	if err := unix.Sendto(fd, sockDiagRequest(protocol, src), 0, &unix.SockaddrNetlink{Family: unix.AF_NETLINK}); err != nil {
		return nil, fmt.Errorf("sockdiag: send sock_diag: %w", err)
	}
	var out []SockDiagResult
	buf := make([]byte, 32*1024)
	for {
		n, _, err := unix.Recvfrom(fd, buf, 0)
		if err != nil {
			return out, fmt.Errorf("sockdiag: read sock_diag: %w", err)
		}
		entries, done, perr := parseSockDiagResp(buf[:n])
		out = append(out, entries...)
		if perr != nil {
			return out, perr
		}
		if done {
			return out, nil
		}
	}
}

// ClientUID identifies the owner UID and fwmark of the socket that sent a
// query from src to dst. ok is false when no live socket matches; a marked
// socket (the resolver's own upstream) is reported so the caller can skip it.
func ClientUID(proto string, src, dst netip.AddrPort) (uid, mark uint32, ok bool) {
	protocol := uint8(ipProtoUDP)
	if proto == "tcp" {
		protocol = ipProtoTCP
	}
	results, err := Lookup(protocol, src)
	if err != nil {
		return 0, 0, false
	}
	for _, r := range results {
		if matchClientSocket(r, protocol, src, dst) {
			return r.UID, r.Mark, true
		}
	}
	return 0, 0, false
}

// LookupTCPPeerUID returns the owner UID of the TCP peer that is connected to
// local from remote. local is the local endpoint of the accepted connection
// (conn.LocalAddr()) and remote is the peer endpoint (conn.RemoteAddr()). The
// kernel dump is queried by the peer's local endpoint (remote) and the result
// is matched against the accepted connection's local endpoint (local).
func LookupTCPPeerUID(local, remote *net.TCPAddr) (uint32, error) {
	localAP, ok := tcpAddrPort(local)
	if !ok {
		return 0, errors.New("sockdiag: invalid local TCP address")
	}
	peerAP, ok := tcpAddrPort(remote)
	if !ok {
		return 0, errors.New("sockdiag: invalid remote TCP address")
	}
	results, err := Lookup(ipProtoTCP, peerAP)
	if err != nil {
		return 0, fmt.Errorf("sockdiag: lookup TCP peer: %w", err)
	}
	uid, matched := matchTCPPeer(results, peerAP, localAP)
	if !matched {
		return 0, fmt.Errorf("sockdiag: no TCP socket matched peer %s -> %s", peerAP, localAP)
	}
	return uid, nil
}
