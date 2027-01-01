package sni

import (
	"crypto/aes"
	"crypto/cipher"
	"encoding/binary"
	"encoding/hex"
	"testing"
)

// TestQUICRFC9001KeyDerivationVectors verifies our pure-stdlib HKDF key
// schedule against the official RFC 9001 Appendix A.1 test vector.
func TestQUICRFC9001KeyDerivationVectors(t *testing.T) {
	dcid, _ := hex.DecodeString("8394c8f03e515708")
	key, iv, hp := deriveQUICClientInitialKeys(quicV1Salt, dcid, "quic key", "quic iv", "quic hp")

	wantKey := "1f369613dd76d5467730efcbe3b1a22d"
	wantIV := "fa044b2f42a3fd3b46fb255c"
	wantHP := "9f50449e04a0e810283a1e9933adedd2"
	if got := hex.EncodeToString(key[:]); got != wantKey {
		t.Fatalf("quic key = %s, want %s", got, wantKey)
	}
	if got := hex.EncodeToString(iv[:]); got != wantIV {
		t.Fatalf("quic iv = %s, want %s", got, wantIV)
	}
	if got := hex.EncodeToString(hp[:]); got != wantHP {
		t.Fatalf("quic hp = %s, want %s", got, wantHP)
	}
}

// buildQUICInitialPacket constructs a valid encrypted QUIC v1 or v2 client
// Initial packet carrying one or more CRYPTO frames with a TLS ClientHello.
func buildQUICInitialPacket(t *testing.T, ver uint32, dcid []byte, pn uint32, cryptoFrames [][]byte, token []byte) []byte {
	t.Helper()
	var salt []byte
	var keyLabel, ivLabel, hpLabel string
	var firstByte byte
	switch ver {
	case quicVersion1:
		salt = quicV1Salt
		keyLabel, ivLabel, hpLabel = "quic key", "quic iv", "quic hp"
		firstByte = 0xc3 // Long(1) | Fixed(1) | Type Initial(00) | Reserved(00) | PNLen=4(11)
	case quicVersion2:
		salt = quicV2Salt
		keyLabel, ivLabel, hpLabel = "quicv2 key", "quicv2 iv", "quicv2 hp"
		firstByte = 0xd3 // Long(1) | Fixed(1) | Type Initial(01) | Reserved(00) | PNLen=4(11)
	default:
		t.Fatalf("unsupported QUIC version %#x", ver)
	}

	var plain []byte
	plain = append(plain, 0x00, 0x00) // leading PADDING
	offset := 0
	for _, chunk := range cryptoFrames {
		plain = append(plain, 0x06) // CRYPTO frame
		plain = appendQUICVarInt(plain, uint64(offset))
		plain = appendQUICVarInt(plain, uint64(len(chunk)))
		plain = append(plain, chunk...)
		offset += len(chunk)
	}
	for len(plain) < 64 {
		plain = append(plain, 0x00)
	}

	var hdr []byte
	hdr = append(hdr, firstByte)
	hdr = binary.BigEndian.AppendUint32(hdr, ver)
	hdr = append(hdr, byte(len(dcid)))
	hdr = append(hdr, dcid...)
	hdr = append(hdr, 0) // SCID len = 0
	hdr = appendQUICVarInt(hdr, uint64(len(token)))
	hdr = append(hdr, token...)
	// Length = 4-byte PN + len(plain) + 16-byte GCM tag.
	hdr = appendQUICVarInt(hdr, uint64(4+len(plain)+16))
	pnOffset := len(hdr)
	hdr = binary.BigEndian.AppendUint32(hdr, pn)

	key, iv, hpKey := deriveQUICClientInitialKeys(salt, dcid, keyLabel, ivLabel, hpLabel)
	var nonce [12]byte
	copy(nonce[:], iv[:])
	for i := 0; i < 8; i++ {
		nonce[4+i] ^= byte(uint64(pn) >> uint(56-8*i))
	}

	aeadBlock, err := aes.NewCipher(key[:])
	if err != nil {
		t.Fatal(err)
	}
	gcm, err := cipher.NewGCM(aeadBlock)
	if err != nil {
		t.Fatal(err)
	}
	ciphertext := gcm.Seal(nil, nonce[:], plain, hdr)

	pkt := append(append([]byte(nil), hdr...), ciphertext...)

	// Apply RFC 9001 header protection.
	hpBlock, err := aes.NewCipher(hpKey[:])
	if err != nil {
		t.Fatal(err)
	}
	var mask [16]byte
	hpBlock.Encrypt(mask[:], pkt[pnOffset+4:pnOffset+20])
	pkt[0] ^= mask[0] & 0x0f
	for i := 0; i < 4; i++ {
		pkt[pnOffset+i] ^= mask[1+i]
	}
	return pkt
}

func appendQUICVarInt(b []byte, v uint64) []byte {
	switch {
	case v < 64:
		return append(b, byte(v))
	case v < 16384:
		return append(b, byte(0x40|(v>>8)), byte(v))
	default:
		return binary.BigEndian.AppendUint32(b, 0x80000000|uint32(v))
	}
}

func wrapUDP(payload []byte) []byte {
	hdr := make([]byte, 8)
	binary.BigEndian.PutUint16(hdr[0:2], 51234)
	binary.BigEndian.PutUint16(hdr[2:4], 443)
	binary.BigEndian.PutUint16(hdr[4:6], uint16(8+len(payload)))
	return append(hdr, payload...)
}

func buildIPv4UDPPacket(udp []byte) []byte {
	hdr := make([]byte, 20)
	hdr[0] = 0x45
	binary.BigEndian.PutUint16(hdr[2:4], uint16(20+len(udp)))
	hdr[9] = ipProtoUDP
	return append(hdr, udp...)
}

func buildIPv6UDPPacket(udp []byte) []byte {
	hdr := make([]byte, 40)
	hdr[0] = 0x60
	binary.BigEndian.PutUint16(hdr[4:6], uint16(len(udp)))
	hdr[6] = ipProtoUDP
	return append(hdr, udp...)
}

func TestExtractQUICInitialSNIv1v2SplitCryptoAndMalformed(t *testing.T) {
	// Strip the 5-byte TLS record header from buildClientHello so we get the raw
	// TLS Handshake ClientHello message carried inside QUIC CRYPTO frames.
	tlsRec := buildClientHello("API-Access.Pangolin-SDK-Toutiao.com", true, 0x0303)
	handshake := tlsRec[tlsRecordHeaderLen:]
	dcid := []byte{0x83, 0x94, 0xc8, 0xf0, 0x3e, 0x51, 0x57, 0x08}

	// 1. QUIC v1 over IPv4.
	q1 := buildQUICInitialPacket(t, quicVersion1, dcid, 2, [][]byte{handshake}, nil)
	got, proto, ok := ExtractClientHelloFromIPPacket(buildIPv4UDPPacket(wrapUDP(q1)))
	if !ok || proto != ProtoQUIC || got != "api-access.pangolin-sdk-toutiao.com" {
		t.Fatalf("QUIC v1 IPv4 = (%q, %v, %v)", got, proto, ok)
	}

	// 2. QUIC v2 over IPv6 with token + split CRYPTO frames.
	split := len(handshake) / 2
	q2 := buildQUICInitialPacket(t, quicVersion2, dcid, 7, [][]byte{handshake[:split], handshake[split:]}, []byte{0xaa, 0xbb, 0xcc})
	got2, proto2, ok2 := ExtractClientHelloFromIPPacket(buildIPv6UDPPacket(wrapUDP(q2)))
	if !ok2 || proto2 != ProtoQUIC || got2 != "api-access.pangolin-sdk-toutiao.com" {
		t.Fatalf("QUIC v2 IPv6 split = (%q, %v, %v)", got2, proto2, ok2)
	}

	// 3. Corrupted ciphertext fails closed (returns ok=false, never panics).
	corrupt := append([]byte(nil), q1...)
	corrupt[len(corrupt)-1] ^= 0xff
	if h, _, ok := ExtractClientHelloFromIPPacket(buildIPv4UDPPacket(wrapUDP(corrupt))); ok || h != "" {
		t.Fatalf("corrupted QUIC packet unexpectedly returned (%q, %v)", h, ok)
	}

	// 4. Short/garbage UDP packets never panic.
	for _, junk := range [][]byte{nil, {0x45}, buildIPv4UDPPacket(wrapUDP([]byte{0xc0, 0, 0, 0, 1})), buildIPv4UDPPacket(wrapUDP(make([]byte, 120)))} {
		if h, _, ok := ExtractClientHelloFromIPPacket(junk); ok || h != "" {
			t.Fatalf("junk packet unexpectedly returned (%q, %v)", h, ok)
		}
	}
}
