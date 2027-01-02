package sockdiag

import (
	"encoding/binary"
	"net"
	"net/netip"
	"strings"
	"testing"
)

// diagMsg builds one inet_diag_msg (with an INET_DIAG_MARK attribute).
func diagMsg(src, dst netip.AddrPort, uid, mark uint32) []byte {
	msg := make([]byte, inetDiagMsgLen+8)
	family := uint8(afInet)
	if src.Addr().Is6() {
		family = afInet6
	}
	msg[0] = family
	msg[1] = 1 // state: TCP_ESTABLISHED
	binary.BigEndian.PutUint16(msg[4:], src.Port())
	binary.BigEndian.PutUint16(msg[6:], dst.Port())
	copy(msg[8:24], src.Addr().AsSlice())
	copy(msg[24:40], dst.Addr().AsSlice())
	binary.NativeEndian.PutUint32(msg[64:], uid)
	binary.NativeEndian.PutUint32(msg[68:], 4242) // inode
	binary.NativeEndian.PutUint16(msg[72:], 8)    // attr len
	binary.NativeEndian.PutUint16(msg[74:], inetDiagMark)
	binary.NativeEndian.PutUint32(msg[76:], mark)
	return msg
}

func nlmsg(typ uint16, body []byte) []byte {
	msg := make([]byte, nlmsgHdrLen+len(body))
	binary.NativeEndian.PutUint32(msg[0:], uint32(len(msg)))
	binary.NativeEndian.PutUint16(msg[4:], typ)
	copy(msg[nlmsgHdrLen:], body)
	return msg
}

func TestSockDiagRequestLayout(t *testing.T) {
	src := netip.MustParseAddrPort("192.0.2.10:40000")
	req := buildSockDiagRequest(ipProtoUDP, src)
	if len(req) != sockDiagReqLen {
		t.Fatalf("request length = %d, want %d", len(req), sockDiagReqLen)
	}
	if req[0] != afInet || req[1] != ipProtoUDP {
		t.Fatalf("family/protocol = %d/%d, want %d/%d", req[0], req[1], afInet, ipProtoUDP)
	}
	if got := binary.NativeEndian.Uint32(req[4:]); got != (1<<1)|(1<<7) {
		t.Fatalf("udp idiag_states = %#x, want %#x", got, (1<<1)|(1<<7))
	}
	if got := binary.BigEndian.Uint16(req[8:]); got != 40000 {
		t.Fatalf("sport = %d, want 40000", got)
	}
	if got, _ := netip.AddrFromSlice(req[12:16]); got != src.Addr() {
		t.Fatalf("src = %s, want %s", got, src.Addr())
	}
	if got := binary.BigEndian.Uint16(req[10:]); got != 0 {
		t.Fatalf("dport = %d, want 0 (no remote filter)", got)
	}
	for i := 16; i < 44; i++ {
		if req[i] != 0 {
			t.Fatalf("request byte %d = %d, want zero remote/if fields", i, req[i])
		}
	}

	msg := sockDiagRequest(ipProtoTCP, src)
	if len(msg) != nlmsgHdrLen+sockDiagReqLen {
		t.Fatalf("netlink message length = %d", len(msg))
	}
	if typ := binary.NativeEndian.Uint16(msg[4:]); typ != sockDiagByFamily {
		t.Fatalf("netlink type = %d, want %d", typ, sockDiagByFamily)
	}
	if flags := binary.NativeEndian.Uint16(msg[6:]); flags != 0x301 {
		t.Fatalf("netlink flags = %#x, want NLM_F_REQUEST|NLM_F_DUMP", flags)
	}
	if got := binary.NativeEndian.Uint32(msg[nlmsgHdrLen+4:]); got != 1<<1 {
		t.Fatalf("tcp idiag_states = %#x, want %#x", got, uint32(1<<1))
	}
}

func TestSockDiagRequestIPv6(t *testing.T) {
	src := netip.MustParseAddrPort("[fd00::7]:40000")
	req := buildSockDiagRequest(ipProtoUDP, src)
	if req[0] != afInet6 {
		t.Fatalf("family = %d, want %d", req[0], afInet6)
	}
	if got := binary.BigEndian.Uint16(req[8:]); got != 40000 {
		t.Fatalf("sport = %d, want 40000", got)
	}
	if got, _ := netip.AddrFromSlice(req[12:28]); got != src.Addr() {
		t.Fatalf("src = %s, want %s", got, src.Addr())
	}
}

func TestMatchClientSocket(t *testing.T) {
	src := netip.MustParseAddrPort("127.0.0.1:40000")
	dst := netip.MustParseAddrPort("223.5.5.5:53")
	connected := SockDiagResult{State: tcpStateEstablished, UID: 10123, Src: src, Dst: dst}
	if !matchClientSocket(connected, ipProtoUDP, src, dst) {
		t.Fatal("connected UDP socket did not match")
	}
	if !matchClientSocket(connected, ipProtoTCP, src, dst) {
		t.Fatal("connected TCP socket did not match")
	}

	unconnected := SockDiagResult{State: tcpStateClose, UID: 10124, Src: src, Dst: netip.MustParseAddrPort("0.0.0.0:0")}
	if !matchClientSocket(unconnected, ipProtoUDP, src, dst) {
		t.Fatal("unconnected UDP socket did not match")
	}
	if matchClientSocket(unconnected, ipProtoTCP, src, dst) {
		t.Fatal("unconnected UDP entry matched a TCP lookup")
	}

	if matchClientSocket(connected, ipProtoUDP, netip.MustParseAddrPort("127.0.0.1:40001"), dst) {
		t.Fatal("socket with another local port matched")
	}
	if matchClientSocket(connected, ipProtoUDP, src, netip.MustParseAddrPort("223.5.5.6:53")) {
		t.Fatal("socket connected to another server matched")
	}
	wrongState := unconnected
	wrongState.State = tcpStateEstablished
	if matchClientSocket(wrongState, ipProtoUDP, src, dst) {
		t.Fatal("entry with zero remote endpoint but a connected state matched")
	}
}

func TestParseSockDiagResp(t *testing.T) {
	src := netip.MustParseAddrPort("192.168.1.7:40123")
	dst := netip.MustParseAddrPort("223.5.5.5:53")
	dump := append(nlmsg(sockDiagByFamily, diagMsg(src, dst, 10123, 1)), nlmsg(nlmsgDone, nil)...)

	got, done, err := parseSockDiagResp(dump)
	if err != nil {
		t.Fatalf("parse: %v", err)
	}
	if !done {
		t.Fatal("NLMSG_DONE was not reported")
	}
	if len(got) != 1 {
		t.Fatalf("entries = %d, want 1", len(got))
	}
	r := got[0]
	if r.UID != 10123 || r.Mark != 1 || r.Inode != 4242 {
		t.Fatalf("uid/mark/inode = %d/%d/%d, want 10123/1/4242", r.UID, r.Mark, r.Inode)
	}
	if r.Src != src || r.Dst != dst {
		t.Fatalf("src/dst = %s/%s, want %s/%s", r.Src, r.Dst, src, dst)
	}
	if r.Family != afInet || r.State != 1 {
		t.Fatalf("family/state = %d/%d", r.Family, r.State)
	}
}

func TestParseSockDiagRespIPv6(t *testing.T) {
	src := netip.MustParseAddrPort("[fd00::7]:40123")
	dst := netip.MustParseAddrPort("[2001:db8::53]:53")
	got, _, err := parseSockDiagResp(nlmsg(sockDiagByFamily, diagMsg(src, dst, 10000, 0)))
	if err != nil {
		t.Fatalf("parse: %v", err)
	}
	if len(got) != 1 || got[0].Src != src || got[0].Dst != dst {
		t.Fatalf("IPv6 entry = %+v", got)
	}
}

func TestParseSockDiagRespErrors(t *testing.T) {
	errBody := make([]byte, 4)
	binary.NativeEndian.PutUint32(errBody, uint32(0xfffffff3)) // -13 EACCES
	got, _, err := parseSockDiagResp(nlmsg(nlmsgError, errBody))
	if err == nil || !strings.Contains(err.Error(), "netlink error 13") {
		t.Fatalf("netlink error = %v, want the decoded errno", err)
	}
	if len(got) != 0 {
		t.Fatalf("entries = %v, want none", got)
	}

	if _, _, err := parseSockDiagResp([]byte{1, 2, 3}); err != nil {
		t.Fatalf("partial header must be ignored, got %v", err)
	}
	badLen := make([]byte, nlmsgHdrLen)
	binary.NativeEndian.PutUint32(badLen, 12)
	if _, _, err := parseSockDiagResp(badLen); err == nil {
		t.Fatal("bad netlink message length parsed without error")
	}
	if _, _, err := parseSockDiagResp(nlmsg(sockDiagByFamily, []byte{0, 1})); err != nil {
		t.Fatalf("short socket entry must be skipped, got %v", err)
	}
}

func TestTCPAddrPort(t *testing.T) {
	got, ok := tcpAddrPort(&net.TCPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 5353})
	if !ok || got != netip.MustParseAddrPort("127.0.0.1:5353") {
		t.Fatalf("ipv4 addr = %v, %v", got, ok)
	}
	// A 16-byte IPv4-mapped address must be unmapped to the IPv4 family.
	got, ok = tcpAddrPort(&net.TCPAddr{IP: net.ParseIP("127.0.0.1"), Port: 5353})
	if !ok || !got.Addr().Is4() || got != netip.MustParseAddrPort("127.0.0.1:5353") {
		t.Fatalf("mapped ipv4 addr = %v, %v", got, ok)
	}
	got, ok = tcpAddrPort(&net.TCPAddr{IP: net.ParseIP("::1"), Port: 443})
	if !ok || got != netip.MustParseAddrPort("[::1]:443") {
		t.Fatalf("ipv6 addr = %v, %v", got, ok)
	}
	for _, bad := range []*net.TCPAddr{
		nil,
		{IP: net.IPv4(127, 0, 0, 1), Port: 0},
		{IP: net.IPv4(127, 0, 0, 1), Port: 70000},
		{IP: nil, Port: 80},
	} {
		if _, ok := tcpAddrPort(bad); ok {
			t.Fatalf("tcpAddrPort(%+v) accepted invalid address", bad)
		}
	}
}

func TestMatchTCPPeer(t *testing.T) {
	server := netip.MustParseAddrPort("127.0.0.1:3000")
	client := netip.MustParseAddrPort("127.0.0.1:45000")
	results := []SockDiagResult{
		// The server's accepted socket belongs to the resolver process, not the peer.
		{State: tcpStateEstablished, UID: 0, Src: server, Dst: client},
		{State: tcpStateEstablished, UID: 10123, Src: client, Dst: server},
	}
	uid, ok := matchTCPPeer(results, client, server)
	if !ok || uid != 10123 {
		t.Fatalf("peer uid = %d, %v; want 10123, true", uid, ok)
	}
	if _, ok := matchTCPPeer(results, client, netip.MustParseAddrPort("127.0.0.1:3001")); ok {
		t.Fatal("peer matched a different server endpoint")
	}
	if _, ok := matchTCPPeer(results[:1], client, server); ok {
		t.Fatal("server socket matched as peer")
	}
}

func TestMatchTCPPeerIPv6(t *testing.T) {
	server := netip.MustParseAddrPort("[::1]:3000")
	client := netip.MustParseAddrPort("[::1]:45001")
	results := []SockDiagResult{{State: tcpStateEstablished, UID: 10124, Src: client, Dst: server}}
	uid, ok := matchTCPPeer(results, client, server)
	if !ok || uid != 10124 {
		t.Fatalf("ipv6 peer uid = %d, %v; want 10124, true", uid, ok)
	}
}

func TestWriteSockDiagRequestSeqAndZeroAllocs(t *testing.T) {
	src := netip.MustParseAddrPort("192.0.2.10:40000")
	var buf [nlmsgHdrLen + sockDiagReqLen]byte
	// Poison buffer to verify writeSockDiagRequest clears stale bytes.
	for i := range buf {
		buf[i] = 0xAA
	}
	writeSockDiagRequest(buf[:], ipProtoUDP, src, 42)
	if seq := binary.NativeEndian.Uint32(buf[8:]); seq != 42 {
		t.Fatalf("nlmsg_seq = %d, want 42", seq)
	}
	want := sockDiagRequest(ipProtoUDP, src)
	binary.NativeEndian.PutUint32(want[8:], 42)
	if string(buf[:]) != string(want) {
		t.Fatalf("writeSockDiagRequest output diverged from sockDiagRequest")
	}

	allocs := testing.AllocsPerRun(100, func() {
		writeSockDiagRequest(buf[:], ipProtoUDP, src, 7)
	})
	if allocs != 0 {
		t.Fatalf("writeSockDiagRequest allocs = %v, want 0", allocs)
	}
}

func TestParseSockDiagRespSeqMismatch(t *testing.T) {
	src := netip.MustParseAddrPort("192.168.1.7:40123")
	dst := netip.MustParseAddrPort("223.5.5.5:53")
	frame := nlmsg(sockDiagByFamily, diagMsg(src, dst, 10123, 0))
	doneFrame := nlmsg(nlmsgDone, nil)
	binary.NativeEndian.PutUint32(frame[8:], 9)
	binary.NativeEndian.PutUint32(doneFrame[8:], 9)
	dump := append(frame, doneFrame...)

	got, done, err := parseSockDiagRespSeq(dump, 9)
	if err != nil || !done || len(got) != 1 {
		t.Fatalf("matching seq: got=%d done=%v err=%v", len(got), done, err)
	}
	if _, _, err := parseSockDiagRespSeq(dump, 10); err == nil || !strings.Contains(err.Error(), "unexpected netlink seq") {
		t.Fatalf("mismatched seq err = %v, want unexpected netlink seq", err)
	}
}

func TestMatchAndLookupDualStackAndUnboundUDP(t *testing.T) {
	src4 := netip.MustParseAddrPort("192.168.1.5:41001")
	dst4 := netip.MustParseAddrPort("223.5.5.5:53")
	wild4 := netip.MustParseAddrPort("0.0.0.0:41001")
	src6, _ := dualStackAddrPort(src4)
	dst6, _ := dualStackAddrPort(dst4)
	wild6 := netip.MustParseAddrPort("[::]:41001")

	// 1. Unbound sendto() IPv4 UDP socket matches routed packet tuple.
	uid, _, ok := lookupClientUIDWithLookup(func(proto uint8, q netip.AddrPort) ([]SockDiagResult, error) {
		if proto == ipProtoUDP && q == wild4 {
			return []SockDiagResult{{
				Family: afInet, State: tcpStateClose, UID: 10201,
				Src: wild4, Dst: netip.MustParseAddrPort("0.0.0.0:0"),
			}}, nil
		}
		return nil, nil
	}, ipProtoUDP, src4, dst4)
	if !ok || uid != 10201 {
		t.Fatalf("unbound IPv4 UDP lookup = (%d, %v), want (10201, true)", uid, ok)
	}

	// 2. Bound/connected dual-stack AF_INET6 socket matches IPv4 DNS query.
	uid, _, ok = lookupClientUIDWithLookup(func(proto uint8, q netip.AddrPort) ([]SockDiagResult, error) {
		if proto == ipProtoUDP && q == src6 {
			return []SockDiagResult{{
				Family: afInet6, State: tcpStateEstablished, UID: 10202,
				Src: src6, Dst: dst6,
			}}, nil
		}
		return nil, nil
	}, ipProtoUDP, src4, dst4)
	if !ok || uid != 10202 {
		t.Fatalf("dual-stack bound lookup = (%d, %v), want (10202, true)", uid, ok)
	}

	// 3. Unbound dual-stack AF_INET6 sendto() UDP socket matches IPv4 packet.
	uid, _, ok = lookupClientUIDWithLookup(func(proto uint8, q netip.AddrPort) ([]SockDiagResult, error) {
		if proto == ipProtoUDP && q == wild6 {
			return []SockDiagResult{{
				Family: afInet6, State: tcpStateClose, UID: 10203,
				Src: wild6, Dst: netip.MustParseAddrPort("[::]:0"),
			}}, nil
		}
		return nil, nil
	}, ipProtoUDP, src4, dst4)
	if !ok || uid != 10203 {
		t.Fatalf("dual-stack unbound UDP lookup = (%d, %v), want (10203, true)", uid, ok)
	}

	// 4. LookupTCPPeerUID falls back to ::ffff:127.0.0.1 for AF_INET6 loopback clients.
	local4 := netip.MustParseAddrPort("127.0.0.1:3000")
	peer4 := netip.MustParseAddrPort("127.0.0.1:51234")
	local6, _ := dualStackAddrPort(local4)
	peer6, _ := dualStackAddrPort(peer4)
	peerUID, err := lookupTCPPeerUIDWithLookup(func(proto uint8, q netip.AddrPort) ([]SockDiagResult, error) {
		if proto == ipProtoTCP && q == peer6 {
			return []SockDiagResult{{
				Family: afInet6, State: tcpStateEstablished, UID: 10204,
				Src: peer6, Dst: local6,
			}}, nil
		}
		return nil, nil
	}, local4, peer4)
	if err != nil || peerUID != 10204 {
		t.Fatalf("dual-stack TCP peer lookup = (%d, %v), want (10204, nil)", peerUID, err)
	}
}
