package tproxy

import (
	"encoding/binary"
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
	dst := netip.MustParseAddrPort("1.1.1.1:53")
	req := buildSockDiagRequest(ipProtoUDP, dst)
	if len(req) != sockDiagReqLen {
		t.Fatalf("request length = %d, want %d", len(req), sockDiagReqLen)
	}
	if req[0] != afInet || req[1] != ipProtoUDP {
		t.Fatalf("family/protocol = %d/%d, want %d/%d", req[0], req[1], afInet, ipProtoUDP)
	}
	if got := binary.BigEndian.Uint16(req[10:]); got != 53 {
		t.Fatalf("dport = %d, want 53", got)
	}
	if got, _ := netip.AddrFromSlice(req[28:32]); got != dst.Addr() {
		t.Fatalf("dst = %s, want %s", got, dst.Addr())
	}

	msg := sockDiagRequest(ipProtoTCP, dst)
	if len(msg) != nlmsgHdrLen+sockDiagReqLen {
		t.Fatalf("netlink message length = %d", len(msg))
	}
	if typ := binary.NativeEndian.Uint16(msg[4:]); typ != sockDiagByFamily {
		t.Fatalf("netlink type = %d, want %d", typ, sockDiagByFamily)
	}
	if flags := binary.NativeEndian.Uint16(msg[6:]); flags != 0x301 {
		t.Fatalf("netlink flags = %#x, want NLM_F_REQUEST|NLM_F_DUMP", flags)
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
	binary.NativeEndian.PutUint32(badLen, 12) // shorter than a netlink header
	if _, _, err := parseSockDiagResp(badLen); err == nil {
		t.Fatal("bad netlink message length parsed without error")
	}
	if _, _, err := parseSockDiagResp(nlmsg(sockDiagByFamily, []byte{0, 1})); err != nil {
		t.Fatalf("short socket entry must be skipped, got %v", err)
	}
}
