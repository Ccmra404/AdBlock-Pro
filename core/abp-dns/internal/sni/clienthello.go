// Package sni implements zero-MitM TLS ClientHello and RFC 9001/9369 QUIC
// Initial SNI extraction and NFQUEUE handling for abp-dns.
//
// The parser is deliberately portable and dependency free: it walks raw
// IPv4/IPv6/TCP/UDP/TLS/QUIC byte slices with explicit bounds checks so that
// malformed or truncated packets captured by NFQUEUE can never panic.
package sni

import (
	"encoding/binary"
	"net/netip"
	"strings"
)

// Proto identifies the transport carrying a parsed ClientHello SNI.
type Proto uint8

const (
	ProtoUnknown Proto = iota
	ProtoTCP
	ProtoQUIC
)

func (p Proto) String() string {
	switch p {
	case ProtoTCP:
		return "tcp"
	case ProtoQUIC:
		return "quic"
	default:
		return ""
	}
}

const (
	ipProtoTCP = 6
	ipProtoUDP = 17

	tlsRecordHandshake   = 0x16
	tlsHandshakeHello    = 0x01
	tlsExtServerName     = 0x0000
	tlsServerNameHost    = 0x00
	tlsVersionMajor      = 0x03
	maxHostnameLen       = 253
	ipv4MinHeaderLen     = 20
	ipv6HeaderLen        = 40
	tcpMinHeaderLen      = 20
	udpHeaderLen         = 8
	tlsRecordHeaderLen   = 5
	tlsHandshakeHdrLen   = 4
	clientHelloFixedSkip = 2 + 32 // legacy_version + random
)

// ExtractSNIFromIPPacket extracts the SNI hostname from a raw IPv4 or IPv6
// packet carrying either a TCP TLS ClientHello or a UDP QUIC v1/v2 Initial
// ClientHello. The returned hostname is lower-cased.
func ExtractSNIFromIPPacket(pkt []byte) (sni string, ok bool) {
	host, _, ok := ExtractClientHelloFromIPPacket(pkt)
	return host, ok
}

// ExtractClientHelloFromIPPacket extracts the SNI hostname and transport
// protocol (ProtoTCP or ProtoQUIC) from a raw IPv4 or IPv6 packet.
func ExtractClientHelloFromIPPacket(pkt []byte) (sni string, proto Proto, ok bool) {
	sni, proto, _, ok = ExtractClientHelloDetail(pkt)
	return sni, proto, ok
}

// ExtractClientHelloDetail extracts SNI hostname, transport protocol, and
// whether the outer IP header is IPv6 from a raw IPv4 or IPv6 packet.
func ExtractClientHelloDetail(pkt []byte) (sni string, proto Proto, ipv6 bool, ok bool) {
	if len(pkt) >= 1 && pkt[0]>>4 == 6 {
		ipv6 = true
	}
	if payload, hit := tcpPayload(pkt); hit {
		if host, found := extractSNI(payload); found {
			return host, ProtoTCP, ipv6, true
		}
		return "", ProtoUnknown, ipv6, false
	}
	if payload, hit := udpPayload(pkt); hit {
		if host, found := extractQUICInitialSNI(payload); found {
			return host, ProtoQUIC, ipv6, true
		}
	}
	return "", ProtoUnknown, ipv6, false
}

// extractPacketTuple returns the L4 protocol name ("tcp" or "udp") and 4-tuple
// endpoints from a non-fragmented IPv4 or IPv6 packet for sockdiag fallback.
func extractPacketTuple(pkt []byte) (proto string, src, dst netip.AddrPort, ok bool) {
	if len(pkt) < 1 {
		return "", netip.AddrPort{}, netip.AddrPort{}, false
	}
	var ipProto byte
	var l4 []byte
	var srcIP, dstIP netip.Addr
	switch pkt[0] >> 4 {
	case 4:
		if len(pkt) < ipv4MinHeaderLen {
			return "", netip.AddrPort{}, netip.AddrPort{}, false
		}
		ihl := int(pkt[0]&0x0f) * 4
		if ihl < ipv4MinHeaderLen || len(pkt) < ihl+4 {
			return "", netip.AddrPort{}, netip.AddrPort{}, false
		}
		if binary.BigEndian.Uint16(pkt[6:8])&0x1fff != 0 {
			return "", netip.AddrPort{}, netip.AddrPort{}, false
		}
		ipProto = pkt[9]
		srcIP = netip.AddrFrom4([4]byte(pkt[12:16]))
		dstIP = netip.AddrFrom4([4]byte(pkt[16:20]))
		l4 = pkt[ihl:]
	case 6:
		if len(pkt) < ipv6HeaderLen+4 {
			return "", netip.AddrPort{}, netip.AddrPort{}, false
		}
		ipProto = pkt[6]
		srcIP = netip.AddrFrom16([16]byte(pkt[8:24]))
		dstIP = netip.AddrFrom16([16]byte(pkt[24:40]))
		l4 = pkt[ipv6HeaderLen:]
	default:
		return "", netip.AddrPort{}, netip.AddrPort{}, false
	}
	switch ipProto {
	case ipProtoTCP:
		proto = "tcp"
	case ipProtoUDP:
		proto = "udp"
	default:
		return "", netip.AddrPort{}, netip.AddrPort{}, false
	}
	src = netip.AddrPortFrom(srcIP, binary.BigEndian.Uint16(l4[0:2]))
	dst = netip.AddrPortFrom(dstIP, binary.BigEndian.Uint16(l4[2:4]))
	return proto, src, dst, true
}

// tcpPayload returns the TCP payload of an IPv4 or IPv6 packet. The packet may
// be truncated by the NFQUEUE copy range; only complete headers are required.
func tcpPayload(pkt []byte) ([]byte, bool) {
	if len(pkt) < 1 {
		return nil, false
	}
	switch pkt[0] >> 4 {
	case 4:
		if len(pkt) < ipv4MinHeaderLen {
			return nil, false
		}
		ihl := int(pkt[0]&0x0f) * 4
		if ihl < ipv4MinHeaderLen || ihl > len(pkt) {
			return nil, false
		}
		if pkt[9] != ipProtoTCP {
			return nil, false
		}
		totalLen := int(binary.BigEndian.Uint16(pkt[2:4]))
		if totalLen != 0 {
			if totalLen < ihl {
				return nil, false
			}
			if totalLen < len(pkt) {
				pkt = pkt[:totalLen]
			}
		}
		// Only the first fragment carries the TCP header. A non-zero
		// fragment offset means the bytes after the IP header are not TCP.
		if binary.BigEndian.Uint16(pkt[6:8])&0x1fff != 0 {
			return nil, false
		}
		return tcpSegmentPayload(pkt[ihl:])
	case 6:
		if len(pkt) < ipv6HeaderLen {
			return nil, false
		}
		// Extension headers are not followed: a ClientHello always starts
		// directly after the fixed header for the traffic we observe.
		if pkt[6] != ipProtoTCP {
			return nil, false
		}
		payloadLen := int(binary.BigEndian.Uint16(pkt[4:6]))
		end := ipv6HeaderLen + payloadLen
		if payloadLen == 0 || end > len(pkt) {
			// Zero is only valid for a jumbogram; in both cases use what was
			// captured and let the TCP bounds checks decide.
			end = len(pkt)
		}
		if end < ipv6HeaderLen {
			return nil, false
		}
		return tcpSegmentPayload(pkt[ipv6HeaderLen:end])
	default:
		return nil, false
	}
}

// tcpSegmentPayload slices the payload after the TCP header and options.
func tcpSegmentPayload(tcp []byte) ([]byte, bool) {
	if len(tcp) < tcpMinHeaderLen {
		return nil, false
	}
	dataOffset := int(tcp[12]>>4) * 4
	if dataOffset < tcpMinHeaderLen || dataOffset > len(tcp) {
		return nil, false
	}
	return tcp[dataOffset:], true
}

// extractSNI walks one TLS record containing a ClientHello handshake.
func extractSNI(record []byte) (string, bool) {
	if len(record) < tlsRecordHeaderLen {
		return "", false
	}
	if record[0] != tlsRecordHandshake {
		return "", false
	}
	// TLS 1.0 through 1.3 all use a 0x03xx record version. 1.3 keeps the
	// record version at 0x0301/0x0303 and negotiates in supported_versions.
	if record[1] != tlsVersionMajor || record[2] > 0x04 {
		return "", false
	}
	recordLen := int(binary.BigEndian.Uint16(record[3:5]))
	body := record[tlsRecordHeaderLen:]
	if recordLen < len(body) {
		body = body[:recordLen]
	}
	return extractSNIFromHandshake(body)
}

// extractSNIFromHandshake parses a raw TLS Handshake message (starting with
// HandshakeType = 0x01 ClientHello) as carried inside either a TLS record or
// a decrypted QUIC CRYPTO frame.
func extractSNIFromHandshake(body []byte) (string, bool) {
	if len(body) < tlsHandshakeHdrLen {
		return "", false
	}
	if body[0] != tlsHandshakeHello {
		return "", false
	}
	hsLen := int(body[1])<<16 | int(body[2])<<8 | int(body[3])
	hello := body[tlsHandshakeHdrLen:]
	if hsLen < len(hello) {
		hello = hello[:hsLen]
	}
	if len(hello) < clientHelloFixedSkip+1 {
		return "", false
	}

	pos := clientHelloFixedSkip
	sessionIDLen := int(hello[pos])
	pos++
	if pos+sessionIDLen > len(hello) {
		return "", false
	}
	pos += sessionIDLen

	if pos+2 > len(hello) {
		return "", false
	}
	cipherSuitesLen := int(binary.BigEndian.Uint16(hello[pos : pos+2]))
	pos += 2
	if pos+cipherSuitesLen > len(hello) {
		return "", false
	}
	pos += cipherSuitesLen

	if pos+1 > len(hello) {
		return "", false
	}
	compressionLen := int(hello[pos])
	pos++
	if pos+compressionLen > len(hello) {
		return "", false
	}
	pos += compressionLen

	// A ClientHello without extensions has no SNI.
	if pos == len(hello) {
		return "", false
	}
	if pos+2 > len(hello) {
		return "", false
	}
	extensionsLen := int(binary.BigEndian.Uint16(hello[pos : pos+2]))
	pos += 2
	if pos > len(hello) {
		return "", false
	}
	if extensionsLen > len(hello)-pos {
		extensionsLen = len(hello) - pos
	}
	extensions := hello[pos : pos+extensionsLen]

	for len(extensions) >= 4 {
		extType := binary.BigEndian.Uint16(extensions[0:2])
		extLen := int(binary.BigEndian.Uint16(extensions[2:4]))
		extensions = extensions[4:]
		if extLen > len(extensions) {
			return "", false
		}
		data := extensions[:extLen]
		extensions = extensions[extLen:]
		if extType == tlsExtServerName {
			return parseServerNameExtension(data)
		}
	}
	return "", false
}

// parseServerNameExtension decodes the server_name extension and returns the
// first valid host_name entry.
func parseServerNameExtension(data []byte) (string, bool) {
	if len(data) < 2 {
		return "", false
	}
	listLen := int(binary.BigEndian.Uint16(data[0:2]))
	list := data[2:]
	if listLen < len(list) {
		list = list[:listLen]
	}
	for len(list) >= 3 {
		nameType := list[0]
		nameLen := int(binary.BigEndian.Uint16(list[1:3]))
		list = list[3:]
		if nameLen > len(list) {
			return "", false
		}
		name := list[:nameLen]
		list = list[nameLen:]
		if nameType != tlsServerNameHost {
			continue
		}
		if host, ok := validHostname(name); ok {
			return strings.ToLower(host), true
		}
	}
	return "", false
}

// validHostname accepts the ASCII characters seen in real DNS names. It
// deliberately rejects empty names, names longer than 253 bytes, control
// bytes and leading/trailing dots.
func validHostname(name []byte) (string, bool) {
	if len(name) == 0 || len(name) > maxHostnameLen {
		return "", false
	}
	if name[0] == '.' || name[len(name)-1] == '.' {
		return "", false
	}
	for _, c := range name {
		switch {
		case c >= 'a' && c <= 'z':
		case c >= 'A' && c <= 'Z':
		case c >= '0' && c <= '9':
		case c == '-', c == '.', c == '_':
		default:
			return "", false
		}
	}
	return string(name), true
}
