//go:build linux

package sni

import (
	"encoding/binary"
	"net/netip"
	"testing"
)

func TestResolvePacketUIDFallbackAndDualStack(t *testing.T) {
	orig := lookupSocketUID
	t.Cleanup(func() { lookupSocketUID = orig })

	tcp := wrapTCP(buildClientHello("app.example", true, 0x0303))
	binary.BigEndian.PutUint16(tcp[0:2], 54321)
	binary.BigEndian.PutUint16(tcp[2:4], 443)
	payload := buildIPv4Packet(tcp)

	// 1. Direct NFQA_UID > 0 takes precedence without hitting sockdiag.
	lookupSocketUID = func(string, netip.AddrPort, netip.AddrPort) (uint32, uint32, bool) {
		t.Fatal("unexpected sockdiag call when HasUID && UID > 0")
		return 0, 0, false
	}
	if got := resolvePacketUID(nfPacket{UID: 10201, HasUID: true, Payload: payload}); got != 10201 {
		t.Fatalf("direct uid = %d, want 10201", got)
	}

	// 2. When NFQA_UID is omitted, resolve via sockdiag IPv4.
	lookupSocketUID = func(proto string, src, dst netip.AddrPort) (uint32, uint32, bool) {
		if proto == "tcp" && src == netip.MustParseAddrPort("10.0.0.1:54321") && dst == netip.MustParseAddrPort("93.184.216.34:443") {
			return 10389, 0, true
		}
		return 0, 0, false
	}
	if got := resolvePacketUID(nfPacket{Payload: payload}); got != 10389 {
		t.Fatalf("sockdiag v4 uid = %d, want 10389", got)
	}

	// 3. When IPv4 misses, retry dual-stack IPv4-mapped IPv6 socket lookup.
	var seen []netip.AddrPort
	lookupSocketUID = func(proto string, src, dst netip.AddrPort) (uint32, uint32, bool) {
		seen = append(seen, src)
		if proto == "tcp" && src == netip.MustParseAddrPort("[::ffff:10.0.0.1]:54321") && dst == netip.MustParseAddrPort("[::ffff:93.184.216.34]:443") {
			return 10411, 0, true
		}
		return 0, 0, false
	}
	if got := resolvePacketUID(nfPacket{Payload: payload}); got != 10411 {
		t.Fatalf("sockdiag dual-stack uid = %d, want 10411", got)
	}
	if len(seen) != 2 {
		t.Fatalf("expected 2 lookup attempts (v4 then ::ffff:), got %d (%v)", len(seen), seen)
	}
}
