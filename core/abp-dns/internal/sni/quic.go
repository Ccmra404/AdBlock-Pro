package sni

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/binary"
)

const (
	quicVersion1 uint32 = 0x00000001
	quicVersion2 uint32 = 0x6b3343cf

	quicMaxCryptoBuf = 4096
)

var (
	// RFC 9001 Section 5.2 (QUIC v1 initial salt).
	quicV1Salt = []byte{
		0x38, 0x76, 0x2c, 0xf7, 0xf5, 0x59, 0x34, 0xb3,
		0x4d, 0x17, 0x9a, 0xe6, 0xa4, 0xc8, 0x0c, 0xad,
		0xcc, 0xbb, 0x7f, 0x0a,
	}
	// RFC 9369 Section 3.3.1 (QUIC v2 initial salt).
	quicV2Salt = []byte{
		0x0d, 0xed, 0xe3, 0xde, 0xf7, 0x00, 0xa6, 0xdb,
		0x81, 0x93, 0x81, 0xbe, 0x6e, 0x26, 0x9d, 0xcb,
		0xf9, 0xbd, 0x2e, 0xd9,
	}
)

// udpPayload returns the UDP payload of a non-fragmented IPv4 or IPv6 packet.
func udpPayload(pkt []byte) ([]byte, bool) {
	if len(pkt) < 1 {
		return nil, false
	}
	var udp []byte
	switch pkt[0] >> 4 {
	case 4:
		if len(pkt) < ipv4MinHeaderLen {
			return nil, false
		}
		ihl := int(pkt[0]&0x0f) * 4
		if ihl < ipv4MinHeaderLen || ihl > len(pkt) {
			return nil, false
		}
		if pkt[9] != ipProtoUDP {
			return nil, false
		}
		if binary.BigEndian.Uint16(pkt[6:8])&0x1fff != 0 {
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
		udp = pkt[ihl:]
	case 6:
		if len(pkt) < ipv6HeaderLen {
			return nil, false
		}
		if pkt[6] != ipProtoUDP {
			return nil, false
		}
		payloadLen := int(binary.BigEndian.Uint16(pkt[4:6]))
		end := ipv6HeaderLen + payloadLen
		if payloadLen == 0 || end > len(pkt) {
			end = len(pkt)
		}
		if end < ipv6HeaderLen {
			return nil, false
		}
		udp = pkt[ipv6HeaderLen:end]
	default:
		return nil, false
	}

	if len(udp) < udpHeaderLen {
		return nil, false
	}
	udpLen := int(binary.BigEndian.Uint16(udp[4:6]))
	if udpLen >= udpHeaderLen && udpLen < len(udp) {
		udp = udp[:udpLen]
	}
	return udp[udpHeaderLen:], true
}

// extractQUICInitialSNI decrypts a QUIC v1 (RFC 9001) or QUIC v2 (RFC 9369)
// client Initial packet using its public DCID-derived initial keys and
// extracts the TLS ClientHello SNI from its CRYPTO frame(s).
func extractQUICInitialSNI(p []byte) (string, bool) {
	// Long header (0x80) + Fixed bit (0x40).
	if len(p) < 64 || (p[0]&0xc0) != 0xc0 {
		return "", false
	}
	ver := binary.BigEndian.Uint32(p[1:5])
	pktType := (p[0] & 0x30) >> 4

	var salt []byte
	var keyLabel, ivLabel, hpLabel string
	switch ver {
	case quicVersion1:
		if pktType != 0x00 {
			return "", false
		}
		salt = quicV1Salt
		keyLabel, ivLabel, hpLabel = "quic key", "quic iv", "quic hp"
	case quicVersion2:
		if pktType != 0x01 {
			return "", false
		}
		salt = quicV2Salt
		keyLabel, ivLabel, hpLabel = "quicv2 key", "quicv2 iv", "quicv2 hp"
	default:
		return "", false
	}

	dcidLen := int(p[5])
	if dcidLen == 0 || dcidLen > 20 || 6+dcidLen >= len(p) {
		return "", false
	}
	dcid := p[6 : 6+dcidLen]
	pos := 6 + dcidLen

	scidLen := int(p[pos])
	pos++
	if scidLen > 20 || pos+scidLen >= len(p) {
		return "", false
	}
	pos += scidLen

	tokenLen, n, ok := readQUICVarInt(p[pos:])
	if !ok || tokenLen > uint64(len(p)-pos-n) {
		return "", false
	}
	pos += n + int(tokenLen)

	pktLen, n, ok := readQUICVarInt(p[pos:])
	if !ok || pktLen < 20 || pktLen > uint64(len(p)-pos-n) {
		return "", false
	}
	pos += n
	pnOffset := pos
	pktEnd := pnOffset + int(pktLen)

	// RFC 9001 Section 5.4.2: header protection sample starts 4 bytes after pnOffset.
	sampleOffset := pnOffset + 4
	if sampleOffset+16 > pktEnd {
		return "", false
	}
	sample := p[sampleOffset : sampleOffset+16]

	key, iv, hpKey := deriveQUICClientInitialKeys(salt, dcid, keyLabel, ivLabel, hpLabel)

	hpBlock, err := aes.NewCipher(hpKey[:])
	if err != nil {
		return "", false
	}
	var mask [16]byte
	hpBlock.Encrypt(mask[:], sample)

	var stackHdr [64]byte
	var hdr []byte
	if pnOffset+4 <= len(stackHdr) {
		hdr = stackHdr[:pnOffset+4]
	} else {
		hdr = make([]byte, pnOffset+4)
	}
	copy(hdr, p[:pnOffset+4])
	hdr[0] ^= mask[0] & 0x0f
	pnLen := int(hdr[0]&0x03) + 1
	if pnOffset+pnLen+16 > pktEnd {
		return "", false
	}
	var pn uint64
	for i := 0; i < pnLen; i++ {
		hdr[pnOffset+i] ^= mask[1+i]
		pn = (pn << 8) | uint64(hdr[pnOffset+i])
	}

	var nonce [12]byte
	copy(nonce[:], iv[:])
	for i := 0; i < 8; i++ {
		nonce[4+i] ^= byte(pn >> uint(56-8*i))
	}

	aeadBlock, err := aes.NewCipher(key[:])
	if err != nil {
		return "", false
	}
	gcm, err := cipher.NewGCM(aeadBlock)
	if err != nil {
		return "", false
	}
	ct := p[pnOffset+pnLen : pktEnd]
	var stackPlain [1536]byte
	var dst []byte
	if len(ct) <= len(stackPlain) {
		dst = stackPlain[:0]
	}
	plaintext, err := gcm.Open(dst, nonce[:], ct, hdr[:pnOffset+pnLen])
	if err != nil {
		return "", false
	}
	cryptoData, ok := extractQUICCryptoFrames(plaintext)
	if !ok {
		return "", false
	}
	return extractSNIFromHandshake(cryptoData)
}

func deriveQUICClientInitialKeys(salt, dcid []byte, keyLabel, ivLabel, hpLabel string) (key [16]byte, iv [12]byte, hp [16]byte) {
	var initialSecret, clientSecret, digest [32]byte
	hkdfExtractSHA256(salt, dcid, initialSecret[:])
	hkdfExpandLabelSHA256(initialSecret[:], "client in", 32, clientSecret[:])
	hkdfExpandLabelSHA256(clientSecret[:], keyLabel, 16, digest[:])
	copy(key[:], digest[:16])
	hkdfExpandLabelSHA256(clientSecret[:], ivLabel, 12, digest[:])
	copy(iv[:], digest[:12])
	hkdfExpandLabelSHA256(clientSecret[:], hpLabel, 16, digest[:])
	copy(hp[:], digest[:16])
	return key, iv, hp
}

func hkdfExtractSHA256(salt, ikm, out []byte) {
	mac := hmac.New(sha256.New, salt)
	mac.Write(ikm)
	mac.Sum(out[:0])
}

// hkdfExpandLabelSHA256 implements TLS 1.3 / RFC 9001 HKDF-Expand-Label for
// outputs <= 32 bytes (single SHA-256 HMAC block).
func hkdfExpandLabelSHA256(secret []byte, label string, length int, out []byte) []byte {
	var info [64]byte
	binary.BigEndian.PutUint16(info[0:2], uint16(length))
	info[2] = byte(6 + len(label))
	copy(info[3:], "tls13 ")
	n := 9 + copy(info[9:], label)
	info[n] = 0 // empty context
	n++
	info[n] = 1 // HKDF-Expand counter = 0x01
	n++

	mac := hmac.New(sha256.New, secret)
	mac.Write(info[:n])
	return mac.Sum(out[:0])[:length]
}

// readQUICVarInt decodes an RFC 9000 Section 16 variable-length integer.
func readQUICVarInt(b []byte) (val uint64, consumed int, ok bool) {
	if len(b) == 0 {
		return 0, 0, false
	}
	prefix := b[0] >> 6
	length := 1 << prefix
	if len(b) < length {
		return 0, 0, false
	}
	v := uint64(b[0] & 0x3f)
	for i := 1; i < length; i++ {
		v = (v << 8) | uint64(b[i])
	}
	return v, length, true
}

// extractQUICCryptoFrames scans decrypted QUIC Initial frames and reassembles
// contiguous CRYPTO bytes starting at offset 0 (up to quicMaxCryptoBuf).
func extractQUICCryptoFrames(frames []byte) ([]byte, bool) {
	type frag struct {
		off  int
		data []byte
	}
	var frags []frag
	pos := 0
	for pos < len(frames) {
		ft := frames[pos]
		pos++
		switch ft {
		case 0x00, 0x01: // PADDING, PING
			continue
		case 0x06: // CRYPTO
			off, n1, ok1 := readQUICVarInt(frames[pos:])
			if !ok1 {
				return nil, false
			}
			pos += n1
			length, n2, ok2 := readQUICVarInt(frames[pos:])
			if !ok2 || length > uint64(len(frames)-pos-n2) {
				return nil, false
			}
			pos += n2
			data := frames[pos : pos+int(length)]
			pos += int(length)
			if off == 0 && len(frags) == 0 && len(data) >= tlsHandshakeHdrLen {
				// Fast path: single CRYPTO frame starting at offset 0.
				frags = append(frags, frag{off: 0, data: data})
			} else if off < quicMaxCryptoBuf {
				frags = append(frags, frag{off: int(off), data: data})
			}
		default:
			// Stop on unexpected/unsupported frame types; parse whatever CRYPTO
			// bytes were already collected.
			pos = len(frames)
		}
	}
	if len(frags) == 0 {
		return nil, false
	}
	if len(frags) == 1 && frags[0].off == 0 {
		return frags[0].data, true
	}

	// Reassemble split/out-of-order CRYPTO fragments into a contiguous buffer.
	maxEnd := 0
	for _, f := range frags {
		end := f.off + len(f.data)
		if end > quicMaxCryptoBuf {
			end = quicMaxCryptoBuf
		}
		if end > maxEnd {
			maxEnd = end
		}
	}
	if maxEnd == 0 {
		return nil, false
	}
	buf := make([]byte, maxEnd)
	covered := make([]bool, maxEnd)
	for _, f := range frags {
		limit := len(f.data)
		if f.off+limit > maxEnd {
			limit = maxEnd - f.off
		}
		copy(buf[f.off:f.off+limit], f.data[:limit])
		for i := 0; i < limit; i++ {
			covered[f.off+i] = true
		}
	}
	contig := 0
	for contig < maxEnd && covered[contig] {
		contig++
	}
	if contig < tlsHandshakeHdrLen {
		return nil, false
	}
	return buf[:contig], true
}
