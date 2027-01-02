package sni

import (
	"bytes"
	"encoding/binary"
	"net/netip"
	"testing"
)

// buildClientHello builds one TLS record containing a ClientHello. The
// supported_versions extension is always present so the same builder covers
// TLS 1.2 and TLS 1.3 shapes.
func buildClientHello(host string, includeSNI bool, recordVersion uint16) []byte {
	var hello bytes.Buffer
	_ = binary.Write(&hello, binary.BigEndian, uint16(0x0303)) // legacy_version
	hello.Write(bytes.Repeat([]byte{0x42}, 32))                // random

	// Session id: 32 bytes to exercise the skip path.
	hello.WriteByte(32)
	hello.Write(bytes.Repeat([]byte{0x7f}, 32))

	// Cipher suites.
	hello.Write([]byte{0x00, 0x04, 0x13, 0x01, 0x13, 0x02})

	// Compression methods.
	hello.Write([]byte{0x01, 0x00})

	var extensions bytes.Buffer
	// supported_versions (TLS 1.3): list length 2, version 0x0304.
	extensions.Write([]byte{0x00, 0x2b, 0x00, 0x03, 0x02, 0x03, 0x04})
	if includeSNI {
		name := []byte(host)
		var list bytes.Buffer
		list.WriteByte(0x00) // host_name
		_ = binary.Write(&list, binary.BigEndian, uint16(len(name)))
		list.Write(name)
		var data bytes.Buffer
		_ = binary.Write(&data, binary.BigEndian, uint16(list.Len()))
		data.Write(list.Bytes())

		_ = binary.Write(&extensions, binary.BigEndian, uint16(0x0000))
		_ = binary.Write(&extensions, binary.BigEndian, uint16(data.Len()))
		extensions.Write(data.Bytes())
	}

	_ = binary.Write(&hello, binary.BigEndian, uint16(extensions.Len()))
	hello.Write(extensions.Bytes())

	body := hello.Bytes()
	handshake := []byte{0x01, byte(len(body) >> 16), byte(len(body) >> 8), byte(len(body))}
	handshake = append(handshake, body...)

	var record bytes.Buffer
	record.WriteByte(0x16)
	_ = binary.Write(&record, binary.BigEndian, recordVersion)
	_ = binary.Write(&record, binary.BigEndian, uint16(len(handshake)))
	record.Write(handshake)
	return record.Bytes()
}

// wrapTCP prepends a minimal 20-byte TCP header with no options.
func wrapTCP(payload []byte) []byte {
	tcp := make([]byte, 20)
	tcp[12] = 5 << 4 // data offset 20 bytes
	return append(tcp, payload...)
}

// buildIPv4Packet wraps tcp in a minimal IPv4 header.
func buildIPv4Packet(tcp []byte) []byte {
	pkt := make([]byte, 20)
	pkt[0] = 0x45
	binary.BigEndian.PutUint16(pkt[2:4], uint16(len(pkt)+len(tcp)))
	pkt[8] = 64
	pkt[9] = ipProtoTCP
	copy(pkt[12:16], []byte{10, 0, 0, 1})
	copy(pkt[16:20], []byte{93, 184, 216, 34})
	return append(pkt, tcp...)
}

// buildIPv6Packet wraps tcp in a minimal IPv6 header.
func buildIPv6Packet(tcp []byte) []byte {
	pkt := make([]byte, 40)
	pkt[0] = 0x60
	binary.BigEndian.PutUint16(pkt[4:6], uint16(len(tcp)))
	pkt[6] = ipProtoTCP
	pkt[7] = 64
	copy(pkt[8:24], bytes.Repeat([]byte{0x20}, 16))
	copy(pkt[24:40], bytes.Repeat([]byte{0x30}, 16))
	return append(pkt, tcp...)
}

func TestExtractSNIIPv4TLS12(t *testing.T) {
	packet := buildIPv4Packet(wrapTCP(buildClientHello("Example.COM", true, 0x0301)))
	if got, ok := ExtractSNIFromIPPacket(packet); !ok || got != "example.com" {
		t.Fatalf("ExtractSNI = %q, %v; want example.com, true", got, ok)
	}
}

func TestExtractSNIIPv6TLS13(t *testing.T) {
	packet := buildIPv6Packet(wrapTCP(buildClientHello("www.example.org", true, 0x0303)))
	if got, ok := ExtractSNIFromIPPacket(packet); !ok || got != "www.example.org" {
		t.Fatalf("ExtractSNI = %q, %v; want www.example.org, true", got, ok)
	}
}

func TestExtractSNINonTLS(t *testing.T) {
	cases := map[string][]byte{
		"http":    buildIPv4Packet(wrapTCP([]byte("GET / HTTP/1.1\r\nHost: example.com\r\n\r\n"))),
		"garbage": buildIPv6Packet(wrapTCP(bytes.Repeat([]byte{0xaa}, 200))),
		"empty":   nil,
		"short":   []byte{0x45},
	}
	for name, packet := range cases {
		if got, ok := ExtractSNIFromIPPacket(packet); ok || got != "" {
			t.Errorf("%s: ExtractSNI = %q, %v; want empty, false", name, got, ok)
		}
	}
}

func TestExtractSNIMissingOrInvalid(t *testing.T) {
	cases := map[string][]byte{
		"no extension": buildIPv4Packet(wrapTCP(buildClientHello("", false, 0x0301))),
		"empty name":   buildIPv4Packet(wrapTCP(buildClientHello("", true, 0x0301))),
		"non ascii":    buildIPv4Packet(wrapTCP(buildClientHello(string([]byte{0xff, 0xfe}), true, 0x0301))),
		"trailing dot": buildIPv4Packet(wrapTCP(buildClientHello("example.com.", true, 0x0301))),
	}
	for name, packet := range cases {
		if got, ok := ExtractSNIFromIPPacket(packet); ok || got != "" {
			t.Errorf("%s: ExtractSNI = %q, %v; want empty, false", name, got, ok)
		}
	}
}

func TestExtractSNITruncatedAtEveryOffset(t *testing.T) {
	packet := buildIPv4Packet(wrapTCP(buildClientHello("example.com", true, 0x0301)))
	for i := 0; i <= len(packet); i++ {
		func() {
			defer func() {
				if r := recover(); r != nil {
					t.Fatalf("panic at truncation offset %d: %v", i, r)
				}
			}()
			_, _ = ExtractSNIFromIPPacket(packet[:i])
		}()
	}
	if got, ok := ExtractSNIFromIPPacket(packet); !ok || got != "example.com" {
		t.Fatalf("full packet = %q, %v", got, ok)
	}
}

func TestExtractSNIOversizedLengths(t *testing.T) {
	packets := [][]byte{
		// TLS record claims 0xffff bytes.
		buildIPv4Packet(wrapTCP([]byte{0x16, 0x03, 0x03, 0xff, 0xff, 0x01, 0x00, 0x00, 0x10})),
		// Handshake claims 0xffffff bytes.
		buildIPv4Packet(wrapTCP([]byte{0x16, 0x03, 0x01, 0x00, 0x08, 0x01, 0xff, 0xff, 0xff})),
		// Session id claims 255 bytes but the body ends.
		buildIPv4Packet(wrapTCP([]byte{0x16, 0x03, 0x01, 0x00, 0x28, 0x01, 0x00, 0x00, 0x24,
			0x03, 0x03, // legacy version
			0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
			0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
			0xff, // session id length 255 with no data
		})),
	}
	for i, packet := range packets {
		if got, ok := ExtractSNIFromIPPacket(packet); ok || got != "" {
			t.Errorf("packet %d: ExtractSNI = %q, %v; want empty, false", i, got, ok)
		}
	}
}

func TestExtractSNIMalformedHeaders(t *testing.T) {
	valid := buildIPv4Packet(wrapTCP(buildClientHello("example.com", true, 0x0301)))

	notTCP := append([]byte(nil), valid...)
	notTCP[9] = 17 // UDP

	badIHL := append([]byte(nil), valid...)
	badIHL[0] = 0x4f // IHL 60 bytes, longer than the header

	fragment := append([]byte(nil), valid...)
	binary.BigEndian.PutUint16(fragment[6:8], 0x2001) // non-zero fragment offset

	shortTotal := append([]byte(nil), valid...)
	binary.BigEndian.PutUint16(shortTotal[2:4], 10) // total length below IHL

	badTCPOffset := append([]byte(nil), valid...)
	badTCPOffset[20+12] = 0x10 // data offset 16 bytes

	badRecordVersion := buildIPv4Packet(wrapTCP([]byte{0x16, 0x02, 0x01, 0x00, 0x00}))
	serverHello := buildIPv4Packet(wrapTCP([]byte{0x16, 0x03, 0x01, 0x00, 0x04, 0x02, 0x00, 0x00, 0x00}))

	ipv6UDP := buildIPv6Packet(wrapTCP(buildClientHello("example.com", true, 0x0301)))
	ipv6UDP[6] = 44 // fragment extension header

	cases := map[string][]byte{
		"not tcp":             notTCP,
		"bad ihl":             badIHL,
		"fragment":            fragment,
		"short total length":  shortTotal,
		"bad tcp data offset": badTCPOffset,
		"bad record version":  badRecordVersion,
		"server hello":        serverHello,
		"ipv6 extension":      ipv6UDP,
	}
	for name, packet := range cases {
		if got, ok := ExtractSNIFromIPPacket(packet); ok || got != "" {
			t.Errorf("%s: ExtractSNI = %q, %v; want empty, false", name, got, ok)
		}
	}
}

func TestExtractSNIIPv4Options(t *testing.T) {
	// Rebuild with a 4-byte option block so IHL is 24.
	packet := buildIPv4Packet(wrapTCP(buildClientHello("opts.example", true, 0x0301)))
	options := []byte{0x01, 0x01, 0x00, 0x00} // NOP, NOP, EOL
	packet[0] = 0x46
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)+len(options)))
	rest := append([]byte(nil), packet[20:]...)
	packet = append(packet[:20], append(options, rest...)...)
	if got, ok := ExtractSNIFromIPPacket(packet); !ok || got != "opts.example" {
		t.Fatalf("ExtractSNI = %q, %v; want opts.example, true", got, ok)
	}
}

func TestExtractSNITruncatedTCPPayload(t *testing.T) {
	// A packet whose total length field covers more than the captured bytes
	// must still parse the ClientHello when it is fully captured.
	packet := buildIPv4Packet(wrapTCP(buildClientHello("cut.example", true, 0x0301)))
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)+100))
	if got, ok := ExtractSNIFromIPPacket(packet); !ok || got != "cut.example" {
		t.Fatalf("ExtractSNI = %q, %v; want cut.example, true", got, ok)
	}
}

func TestExtractPacketTuple(t *testing.T) {
	tcp := wrapTCP(buildClientHello("tuple.example", true, 0x0303))
	binary.BigEndian.PutUint16(tcp[0:2], 51234)
	binary.BigEndian.PutUint16(tcp[2:4], 443)

	v4 := buildIPv4Packet(tcp)
	proto, src, dst, ok := extractPacketTuple(v4)
	if !ok || proto != "tcp" || src != netip.MustParseAddrPort("10.0.0.1:51234") || dst != netip.MustParseAddrPort("93.184.216.34:443") {
		t.Fatalf("v4 tuple = (%q, %v, %v, %v)", proto, src, dst, ok)
	}

	v6 := buildIPv6Packet(tcp)
	v6[6] = ipProtoUDP
	proto, src, dst, ok = extractPacketTuple(v6)
	if !ok || proto != "udp" || src.Port() != 51234 || dst.Port() != 443 || !src.Addr().Is6() {
		t.Fatalf("v6 tuple = (%q, %v, %v, %v)", proto, src, dst, ok)
	}

	// Non-zero IPv4 fragment offset must not expose transport ports.
	frag := append([]byte(nil), v4...)
	binary.BigEndian.PutUint16(frag[6:8], 1)
	if _, _, _, ok := extractPacketTuple(frag); ok {
		t.Fatal("accepted fragmented IPv4 packet")
	}
}
