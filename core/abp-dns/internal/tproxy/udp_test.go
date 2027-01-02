package tproxy

import (
	"encoding/binary"
	"net"
	"net/netip"
	"testing"
)

// cmsgOOB builds a control buffer holding one IP_ORIGDSTADDR sockaddr_in.
// The layout matches a 64-bit little-endian kernel; the parser supports no
// other target, so the test needs nothing else.
func cmsgOOB(level, typ int32, ip string, port uint16) []byte {
	const headerLen = 16
	oob := make([]byte, headerLen+cmsgSockaddrInSize)
	binary.LittleEndian.PutUint64(oob[0:], uint64(len(oob)))
	binary.LittleEndian.PutUint32(oob[8:], uint32(level))
	binary.LittleEndian.PutUint32(oob[12:], uint32(typ))
	binary.LittleEndian.PutUint16(oob[headerLen:], sockaddrInFamily)
	binary.BigEndian.PutUint16(oob[headerLen+2:], port)
	copy(oob[headerLen+4:], net.ParseIP(ip).To4())
	return oob
}

func TestParseOrigDstAddr(t *testing.T) {
	got, err := parseOrigDstAddr(cmsgOOB(cmsgLevelIP, cmsgTypeOrigDst, "223.5.5.5", 53))
	if err != nil {
		t.Fatalf("parse: %v", err)
	}
	if want := netip.MustParseAddrPort("223.5.5.5:53"); got != want {
		t.Fatalf("orig dst = %s, want %s", got, want)
	}
}

func TestParseOrigDstAddrSkipsOtherControlMessages(t *testing.T) {
	// An unrelated cmsg precedes the original-destination one.
	oob := append(cmsgOOB(1, 1, "1.2.3.4", 9), cmsgOOB(cmsgLevelIP, cmsgTypeOrigDst, "8.8.8.8", 5353)...)
	got, err := parseOrigDstAddr(oob)
	if err != nil {
		t.Fatalf("parse: %v", err)
	}
	if want := netip.MustParseAddrPort("8.8.8.8:5353"); got != want {
		t.Fatalf("orig dst = %s, want %s", got, want)
	}
}

func TestParseOrigDstAddrErrors(t *testing.T) {
	if _, err := parseOrigDstAddr(nil); err == nil {
		t.Fatal("empty control buffer parsed without error")
	}
	if _, err := parseOrigDstAddr(cmsgOOB(cmsgLevelIP, 99, "1.1.1.1", 53)); err == nil {
		t.Fatal("missing IP_ORIGDSTADDR parsed without error")
	}
	short := cmsgOOB(cmsgLevelIP, cmsgTypeOrigDst, "1.1.1.1", 53)[:20]
	if _, err := parseOrigDstAddr(short); err == nil {
		t.Fatal("truncated sockaddr_in parsed without error")
	}
	family := cmsgOOB(cmsgLevelIP, cmsgTypeOrigDst, "1.1.1.1", 53)
	binary.LittleEndian.PutUint16(family[16:], 10) // AF_INET6 in a sockaddr_in
	if _, err := parseOrigDstAddr(family); err == nil {
		t.Fatal("unexpected address family parsed without error")
	}
	// Trailing non-IP_ORIGDSTADDR cmsg with unaligned cmsg_len == len(oob) must not panic.
	unaligned := make([]byte, 19)
	binary.LittleEndian.PutUint64(unaligned[0:], 19)
	binary.LittleEndian.PutUint32(unaligned[8:], uint32(cmsgLevelIP))
	binary.LittleEndian.PutUint32(unaligned[12:], 99)
	if _, err := parseOrigDstAddr(unaligned); err == nil {
		t.Fatal("unaligned trailing non-origdst cmsg parsed without error")
	}
}

func TestParseOrigDstAddrIPv6(t *testing.T) {
	const headerLen = 16
	oob := make([]byte, headerLen+cmsgSockaddrIn6Size)
	binary.LittleEndian.PutUint64(oob[0:], uint64(len(oob)))
	binary.LittleEndian.PutUint32(oob[8:], uint32(cmsgLevelIPv6))
	binary.LittleEndian.PutUint32(oob[12:], uint32(cmsgTypeOrigDst6))
	binary.LittleEndian.PutUint16(oob[headerLen:], sockaddrIn6Family)
	binary.BigEndian.PutUint16(oob[headerLen+2:], 53)
	copy(oob[headerLen+8:headerLen+24], net.ParseIP("2400:3200::1").To16())
	got, err := parseOrigDstAddr(oob)
	if err != nil {
		t.Fatalf("parse IPv6 origdst: %v", err)
	}
	if want := netip.MustParseAddrPort("[2400:3200::1]:53"); got != want {
		t.Fatalf("orig dst = %s, want %s", got, want)
	}
}
