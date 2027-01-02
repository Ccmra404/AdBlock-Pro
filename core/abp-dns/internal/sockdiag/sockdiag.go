// Package sockdiag provides NETLINK_SOCK_DIAG request construction, response
// parsing and socket owner UID lookups for TCP and UDP sockets. Everything in
// this file is pure so it can be unit-tested without a netlink socket.
package sockdiag

import (
	"encoding/binary"
	"errors"
	"fmt"
	"net"
	"net/netip"
)

const (
	// sockDiagByFamily is SOCK_DIAG_BY_FAMILY from linux/sock_diag.h.
	sockDiagByFamily = 0x14
	// inetDiagMark is INET_DIAG_MARK from linux/inet_diag.h.
	inetDiagMark = 15
	// nlmsgDone/nlmsgError are the netlink control message types.
	nlmsgDone  = 3
	nlmsgError = 2

	nlmsgHdrLen    = 16
	sockDiagReqLen = 56
	inetDiagMsgLen = 72

	afInet  = 2
	afInet6 = 10

	ipProtoTCP = 6
	ipProtoUDP = 17

	// sk_state values from include/net/tcp_states.h. Connected TCP and UDP
	// sockets are TCP_ESTABLISHED; an unconnected UDP socket stays TCP_CLOSE
	// (ss displays it as UNCONN).
	tcpStateEstablished = 1
	tcpStateClose       = 7
)

// Exported aliases let other internal packages adapt sockdiag to their own
// wrappers (internal/tproxy) without duplicating the wire layout constants.
const (
	SockDiagByFamily    = sockDiagByFamily
	InetDiagMark        = inetDiagMark
	NLMsgDone           = nlmsgDone
	NLMsgError          = nlmsgError
	NLMsgHdrLen         = nlmsgHdrLen
	SockDiagReqLen      = sockDiagReqLen
	InetDiagMsgLen      = inetDiagMsgLen
	AFInet              = afInet
	AFInet6             = afInet6
	IPProtoTCP          = ipProtoTCP
	IPProtoUDP          = ipProtoUDP
	TCPStateEstablished = tcpStateEstablished
	TCPStateClose       = tcpStateClose
)

// SockDiagResult is one socket entry from an INET_DIAG dump.
type SockDiagResult struct {
	Family uint8
	State  uint8
	UID    uint32
	Mark   uint32
	Inode  uint32
	Src    netip.AddrPort
	Dst    netip.AddrPort
}

// sockDiagStates returns the inet_diag_req_v2.idiag_states bitmask for the
// socket states that can own a DNS query. The kernel treats idiag_states as a
// bitmask of 1<<sk_state (TCPF_*), not as a state number: TCP_ESTABLISHED is
// bit 1 (value 2), and value 1 matches no valid state at all.
func sockDiagStates(protocol uint8) uint32 {
	states := uint32(1 << tcpStateEstablished)
	if protocol == ipProtoUDP {
		// sendto()-only UDP clients never call connect(); their socket stays
		// in TCP_CLOSE and would be skipped by an established-only mask.
		states |= 1 << tcpStateClose
	}
	return states
}

// buildSockDiagRequest fills an inet_diag_req_v2 that asks for sockets whose
// local address is src. The request filters on the sockid's local endpoint
// (sport + src), which identifies the sending socket for connected TCP/UDP
// sockets and for unconnected UDP sockets alike; an unconnected UDP socket has
// no remote address to match against.
func buildSockDiagRequest(protocol uint8, src netip.AddrPort) []byte {
	family := uint8(afInet)
	if src.Addr().Is6() {
		family = afInet6
	}
	req := make([]byte, sockDiagReqLen)
	req[0] = family
	req[1] = protocol
	binary.NativeEndian.PutUint32(req[4:], sockDiagStates(protocol)) // idiag_states
	binary.BigEndian.PutUint16(req[8:], src.Port())
	if raw := src.Addr().AsSlice(); len(raw) > 0 {
		copy(req[12:28], raw)
	}
	binary.NativeEndian.PutUint32(req[48:], ^uint32(0)) // idiag_cookie[0]: any
	binary.NativeEndian.PutUint32(req[52:], ^uint32(0)) // idiag_cookie[1]: any
	return req
}

// matchClientSocket reports whether r is the socket that sent a query from src
// to dst. Connected sockets carry dst as their remote endpoint. Unconnected
// UDP sockets report state TCP_CLOSE with a zero remote endpoint (and may keep
// a wildcard local address 0.0.0.0 / :: when using sendto() without bind).
func matchClientSocket(r SockDiagResult, protocol uint8, src, dst netip.AddrPort) bool {
	if r.Src.Port() != src.Port() {
		return false
	}
	if r.Src == src {
		if r.Dst == dst {
			return true
		}
		return protocol == ipProtoUDP && r.State == tcpStateClose && r.Dst.Addr().IsUnspecified() && r.Dst.Port() == 0
	}
	if protocol != ipProtoUDP || r.State != tcpStateClose {
		return false
	}
	return r.Src.Addr().IsUnspecified() && r.Src.Addr().Is4() == src.Addr().Is4() &&
		r.Dst.Addr().IsUnspecified() && r.Dst.Port() == 0
}

func dualStackAddrPort(ap netip.AddrPort) (netip.AddrPort, bool) {
	if !ap.Addr().Is4() {
		return netip.AddrPort{}, false
	}
	return netip.AddrPortFrom(netip.AddrFrom16(ap.Addr().As16()), ap.Port()), true
}

func lookupClientUIDOnce(lookupFn func(uint8, netip.AddrPort) ([]SockDiagResult, error), protocol uint8, src, dst netip.AddrPort) (uint32, uint32, bool) {
	results, err := lookupFn(protocol, src)
	if err == nil {
		for _, r := range results {
			if matchClientSocket(r, protocol, src, dst) {
				return r.UID, r.Mark, true
			}
		}
	}
	// Unconnected sendto() UDP sockets stay bound to 0.0.0.0 / ::, which
	// idiag_src filtering skips when queried with the routed interface IP.
	if protocol == ipProtoUDP && !src.Addr().IsUnspecified() {
		wild := netip.IPv6Unspecified()
		if src.Addr().Is4() {
			wild = netip.IPv4Unspecified()
		}
		results, err := lookupFn(ipProtoUDP, netip.AddrPortFrom(wild, src.Port()))
		if err == nil {
			for _, r := range results {
				if matchClientSocket(r, ipProtoUDP, src, dst) {
					return r.UID, r.Mark, true
				}
			}
		}
	}
	return 0, 0, false
}

func lookupClientUIDWithLookup(lookupFn func(uint8, netip.AddrPort) ([]SockDiagResult, error), protocol uint8, src, dst netip.AddrPort) (uid, mark uint32, ok bool) {
	if uid, mark, ok := lookupClientUIDOnce(lookupFn, protocol, src, dst); ok {
		return uid, mark, true
	}
	// Android apps commonly send IPv4 traffic over dual-stack AF_INET6 sockets.
	if src6, okSrc := dualStackAddrPort(src); okSrc {
		if dst6, okDst := dualStackAddrPort(dst); okDst {
			return lookupClientUIDOnce(lookupFn, protocol, src6, dst6)
		}
	}
	return 0, 0, false
}

func lookupTCPPeerUIDWithLookup(lookupFn func(uint8, netip.AddrPort) ([]SockDiagResult, error), localAP, peerAP netip.AddrPort) (uint32, error) {
	results, err := lookupFn(ipProtoTCP, peerAP)
	if err == nil {
		if uid, matched := matchTCPPeer(results, peerAP, localAP); matched {
			return uid, nil
		}
	}
	if peer6, okPeer := dualStackAddrPort(peerAP); okPeer {
		if local6, okLocal := dualStackAddrPort(localAP); okLocal {
			results6, err6 := lookupFn(ipProtoTCP, peer6)
			if err6 != nil {
				if err != nil {
					return 0, fmt.Errorf("sockdiag: lookup TCP peer: %w", err)
				}
				return 0, fmt.Errorf("sockdiag: lookup TCP peer (dual-stack): %w", err6)
			}
			if uid, matched := matchTCPPeer(results6, peer6, local6); matched {
				return uid, nil
			}
		}
	}
	if err != nil {
		return 0, fmt.Errorf("sockdiag: lookup TCP peer: %w", err)
	}
	return 0, fmt.Errorf("sockdiag: no TCP socket matched peer %s -> %s", peerAP, localAP)
}

// writeSockDiagRequest encodes a netlink SOCK_DIAG_BY_FAMILY dump message
// with the given sequence number into dst, which must be at least
// nlmsgHdrLen+sockDiagReqLen bytes. Zero heap allocations on the hot path.
func writeSockDiagRequest(dst []byte, protocol uint8, src netip.AddrPort, seq uint32) {
	clear(dst[:nlmsgHdrLen+sockDiagReqLen])
	binary.NativeEndian.PutUint32(dst[0:], nlmsgHdrLen+sockDiagReqLen)
	binary.NativeEndian.PutUint16(dst[4:], sockDiagByFamily)
	binary.NativeEndian.PutUint16(dst[6:], 0x301) // NLM_F_REQUEST|NLM_F_DUMP
	binary.NativeEndian.PutUint32(dst[8:], seq)   // nlmsg_seq

	req := dst[nlmsgHdrLen:]
	family := uint8(afInet)
	if src.Addr().Is6() {
		family = afInet6
	}
	req[0] = family
	req[1] = protocol
	binary.NativeEndian.PutUint32(req[4:], sockDiagStates(protocol)) // idiag_states
	binary.BigEndian.PutUint16(req[8:], src.Port())
	if raw := src.Addr().AsSlice(); len(raw) > 0 {
		copy(req[12:28], raw)
	}
	binary.NativeEndian.PutUint32(req[48:], ^uint32(0)) // idiag_cookie[0]: any
	binary.NativeEndian.PutUint32(req[52:], ^uint32(0)) // idiag_cookie[1]: any
}

// sockDiagRequest wraps the request in a netlink dump message.
func sockDiagRequest(protocol uint8, src netip.AddrPort) []byte {
	msg := make([]byte, nlmsgHdrLen+sockDiagReqLen)
	writeSockDiagRequest(msg, protocol, src, 1)
	return msg
}

// parseSockDiagResp parses a NETLINK_SOCK_DIAG dump chunk. done reports that
// NLMSG_DONE was seen, so a multi-part dump can stop reading.
func parseSockDiagResp(b []byte) (out []SockDiagResult, done bool, err error) {
	return parseSockDiagRespSeq(b, 0)
}

// parseSockDiagRespSeq parses a NETLINK_SOCK_DIAG dump chunk and, when
// expectedSeq != 0, rejects any netlink frame whose nlmsg_seq does not match
// so pooled netlink sockets can never confuse replies across lookups.
func parseSockDiagRespSeq(b []byte, expectedSeq uint32) (out []SockDiagResult, done bool, err error) {
	for len(b) >= nlmsgHdrLen {
		msgLen := int(binary.NativeEndian.Uint32(b[0:]))
		if msgLen < nlmsgHdrLen || msgLen > len(b) {
			return out, done, fmt.Errorf("sockdiag: bad netlink message length %d", msgLen)
		}
		if expectedSeq != 0 {
			if seq := binary.NativeEndian.Uint32(b[8:]); seq != expectedSeq {
				return out, done, fmt.Errorf("sockdiag: unexpected netlink seq %d, want %d", seq, expectedSeq)
			}
		}
		typ := binary.NativeEndian.Uint16(b[4:])
		body := b[nlmsgHdrLen:msgLen]
		switch typ {
		case nlmsgDone:
			return out, true, nil
		case nlmsgError:
			if len(body) < 4 {
				return out, done, errors.New("sockdiag: short netlink error")
			}
			if code := int32(binary.NativeEndian.Uint32(body)); code != 0 {
				return out, done, fmt.Errorf("sockdiag: netlink error %d", -code)
			}
		case sockDiagByFamily:
			if len(body) >= inetDiagMsgLen {
				out = append(out, parseInetDiagMsg(body))
			}
		}
		pad := (msgLen + 3) &^ 3
		if pad > len(b) {
			break
		}
		b = b[pad:]
	}
	return out, done, nil
}

func parseInetDiagMsg(msg []byte) SockDiagResult {
	r := SockDiagResult{
		Family: msg[0],
		State:  msg[1],
		Src:    sockDiagAddr(msg[4:6], msg[8:24], msg[0]),
		Dst:    sockDiagAddr(msg[6:8], msg[24:40], msg[0]),
		UID:    binary.NativeEndian.Uint32(msg[64:]),
		Inode:  binary.NativeEndian.Uint32(msg[68:]),
	}
	for attrs := msg[inetDiagMsgLen:]; len(attrs) >= 4; {
		attrLen := int(binary.NativeEndian.Uint16(attrs[0:]))
		attrType := binary.NativeEndian.Uint16(attrs[2:])
		if attrLen < 4 || attrLen > len(attrs) {
			break
		}
		if attrType == inetDiagMark && attrLen >= 8 {
			r.Mark = binary.NativeEndian.Uint32(attrs[4:])
		}
		pad := (attrLen + 3) &^ 3
		if pad > len(attrs) {
			break
		}
		attrs = attrs[pad:]
	}
	return r
}

// sockDiagAddr decodes inet_diag_sockid's port and address part.
func sockDiagAddr(portRaw, addrRaw []byte, family uint8) netip.AddrPort {
	port := binary.BigEndian.Uint16(portRaw)
	switch family {
	case afInet:
		addr, _ := netip.AddrFromSlice(addrRaw[0:4])
		return netip.AddrPortFrom(addr, port)
	case afInet6:
		addr, _ := netip.AddrFromSlice(addrRaw[0:16])
		return netip.AddrPortFrom(addr, port)
	}
	return netip.AddrPort{}
}

// BuildSockDiagRequest is the exported hook used by internal/tproxy's
// compatibility tests.
func BuildSockDiagRequest(protocol uint8, src netip.AddrPort) []byte {
	return buildSockDiagRequest(protocol, src)
}

// SockDiagRequest is the exported hook used by internal/tproxy's
// compatibility tests.
func SockDiagRequest(protocol uint8, src netip.AddrPort) []byte {
	return sockDiagRequest(protocol, src)
}

// ParseSockDiagResp is the exported hook used by internal/tproxy's
// compatibility tests.
func ParseSockDiagResp(b []byte) ([]SockDiagResult, bool, error) {
	return parseSockDiagResp(b)
}

// MatchClientSocket is the exported hook used by internal/tproxy's
// compatibility tests.
func MatchClientSocket(r SockDiagResult, protocol uint8, src, dst netip.AddrPort) bool {
	return matchClientSocket(r, protocol, src, dst)
}

// tcpAddrPort converts a net.TCPAddr into a netip.AddrPort, unmapping
// IPv4-in-IPv6 addresses so the netlink family matches the socket address
// family reported by the kernel.
func tcpAddrPort(addr *net.TCPAddr) (netip.AddrPort, bool) {
	if addr == nil || addr.Port <= 0 || addr.Port > 65535 {
		return netip.AddrPort{}, false
	}
	ip, ok := netip.AddrFromSlice(addr.IP)
	if !ok {
		return netip.AddrPort{}, false
	}
	return netip.AddrPortFrom(ip.Unmap(), uint16(addr.Port)), true
}

// matchTCPPeer picks the peer's socket from a TCP INET_DIAG dump. peerLocal is
// the endpoint conn.RemoteAddr() reports for the accepted connection, while
// serverLocal is conn.LocalAddr().
func matchTCPPeer(results []SockDiagResult, peerLocal, serverLocal netip.AddrPort) (uint32, bool) {
	for _, r := range results {
		if matchClientSocket(r, ipProtoTCP, peerLocal, serverLocal) {
			return r.UID, true
		}
	}
	return 0, false
}
