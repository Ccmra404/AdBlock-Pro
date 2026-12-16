// Package apksig extracts the first signer certificate from an APK Signing
// Block (APK Signature Scheme v2/v3/v3.1) using only the Go standard library.
//
// Only the certificate DER bytes are parsed out; signature verification is the
// Android package manager's responsibility. The parser is deliberately strict
// and fail-closed: every length field is bounds-checked before use and any
// malformed, truncated or oversized structure returns an error.
package apksig

import (
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
)

const (
	apkSigBlockMagic = "APK Sig Block 42"

	v2SchemeID  uint32 = 0x7109871a
	v3SchemeID  uint32 = 0xf05368c0
	v31SchemeID uint32 = 0x1b93ad61

	eocdSignature = 0x06054b50
	eocdMinSize   = 22
	maxZipComment = 65535

	// footerSize is the 8-byte block size field plus the 16-byte magic.
	footerSize = 24
	// minSigningBlockSize is the 8-byte header size field plus footerSize.
	minSigningBlockSize = footerSize + 8
	// maxSigningBlockSize bounds every allocation made from untrusted length
	// fields. Real APKs use a few KiB here; 32 MiB is orders of magnitude more.
	maxSigningBlockSize = 32 << 20

	minCertificateSize = 1
)

type signatureScheme struct {
	id   uint32
	name string
}

// Newer schemes are preferred when more than one block is present.
var supportedSchemes = []signatureScheme{
	{v31SchemeID, "v3.1"},
	{v3SchemeID, "v3"},
	{v2SchemeID, "v2"},
}

// CertSHA256 returns the SHA-256 fingerprint of the primary signer
// certificate of the APK at apkPath in the form "sha256:<64 lowercase hex>".
func CertSHA256(apkPath string) (string, error) {
	f, err := os.Open(apkPath)
	if err != nil {
		return "", fmt.Errorf("apksig: open APK: %w", err)
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil {
		return "", fmt.Errorf("apksig: stat APK: %w", err)
	}
	if !info.Mode().IsRegular() {
		return "", errors.New("apksig: APK is not a regular file")
	}
	cert, err := extractFirstSignerCert(f, info.Size())
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256(cert)
	return "sha256:" + hex.EncodeToString(sum[:]), nil
}

// extractFirstSignerCert reads the ZIP EOCD, locates the APK Signing Block
// immediately before the Central Directory and returns the first certificate
// DER from the preferred supported signature scheme.
func extractFirstSignerCert(r io.ReaderAt, size int64) ([]byte, error) {
	if size < eocdMinSize {
		return nil, errors.New("apksig: file too small for ZIP EOCD")
	}

	tailLen := int64(maxZipComment + eocdMinSize)
	if size < tailLen {
		tailLen = size
	}
	tail := make([]byte, int(tailLen))
	if err := readAtFull(r, tail, size-tailLen); err != nil {
		return nil, fmt.Errorf("apksig: read ZIP tail: %w", err)
	}
	eocdIdx := -1
	for i := len(tail) - eocdMinSize; i >= 0; i-- {
		if tail[i] != 0x50 || tail[i+1] != 0x4b || tail[i+2] != 0x05 || tail[i+3] != 0x06 {
			continue
		}
		commentLen := int(binary.LittleEndian.Uint16(tail[i+20 : i+22]))
		if i+eocdMinSize+commentLen == len(tail) {
			eocdIdx = i
			break
		}
	}
	if eocdIdx < 0 {
		return nil, errors.New("apksig: ZIP EOCD not found")
	}
	eocd := tail[eocdIdx : eocdIdx+eocdMinSize]
	if binary.LittleEndian.Uint16(eocd[4:6]) != 0 || binary.LittleEndian.Uint16(eocd[6:8]) != 0 {
		return nil, errors.New("apksig: multi-disk ZIP archives are not supported")
	}
	cdSize := uint64(binary.LittleEndian.Uint32(eocd[12:16]))
	cdOffset := uint64(binary.LittleEndian.Uint32(eocd[16:20]))
	if cdOffset == 0xffffffff || cdSize == 0xffffffff {
		return nil, errors.New("apksig: ZIP64 archives are not supported")
	}
	eocdAbs := uint64(size) - uint64(len(tail)) + uint64(eocdIdx)
	if cdOffset > eocdAbs || cdSize > eocdAbs-cdOffset {
		return nil, errors.New("apksig: central directory is out of bounds")
	}
	if cdOffset < minSigningBlockSize {
		return nil, errors.New("apksig: APK Signing Block not found")
	}

	var footer [footerSize]byte
	if err := readAtFull(r, footer[:], int64(cdOffset)-footerSize); err != nil {
		return nil, fmt.Errorf("apksig: read APK Signing Block footer: %w", err)
	}
	if string(footer[8:]) != apkSigBlockMagic {
		return nil, errors.New("apksig: APK Signing Block magic not found")
	}
	blockSize := binary.LittleEndian.Uint64(footer[0:8])
	if blockSize < footerSize {
		return nil, fmt.Errorf("apksig: invalid APK Signing Block size %d", blockSize)
	}
	if blockSize > maxSigningBlockSize {
		return nil, fmt.Errorf("apksig: APK Signing Block size %d exceeds limit", blockSize)
	}
	if blockSize > cdOffset-8 {
		return nil, errors.New("apksig: APK Signing Block extends past start of file")
	}
	totalSize := blockSize + 8
	blockStart := cdOffset - totalSize
	block := make([]byte, int(totalSize))
	if err := readAtFull(r, block, int64(blockStart)); err != nil {
		return nil, fmt.Errorf("apksig: read APK Signing Block: %w", err)
	}
	if headerSize := binary.LittleEndian.Uint64(block[0:8]); headerSize != blockSize {
		return nil, errors.New("apksig: APK Signing Block header and footer sizes differ")
	}

	pairs := block[8 : len(block)-footerSize]
	values, err := parseSigningBlockPairs(pairs)
	if err != nil {
		return nil, err
	}
	for _, scheme := range supportedSchemes {
		value, ok := values[scheme.id]
		if !ok {
			continue
		}
		return firstSignerCertificate(scheme.id, value)
	}
	return nil, errors.New("apksig: no supported APK signature scheme block found")
}

func readAtFull(r io.ReaderAt, buf []byte, off int64) error {
	if off < 0 {
		return errors.New("negative offset")
	}
	n, err := r.ReadAt(buf, off)
	if err != nil {
		if errors.Is(err, io.EOF) && n == len(buf) {
			return nil
		}
		return err
	}
	if n != len(buf) {
		return io.ErrUnexpectedEOF
	}
	return nil
}

func parseSigningBlockPairs(pairs []byte) (map[uint32][]byte, error) {
	values := make(map[uint32][]byte)
	seen := make(map[uint32]bool)
	for off := 0; off < len(pairs); {
		if len(pairs)-off < 8 {
			return nil, errors.New("apksig: truncated APK Signing Block pair length")
		}
		pairLen := binary.LittleEndian.Uint64(pairs[off : off+8])
		if pairLen < 4 {
			return nil, fmt.Errorf("apksig: invalid APK Signing Block pair length %d", pairLen)
		}
		remaining := uint64(len(pairs) - off - 8)
		if pairLen > remaining {
			return nil, errors.New("apksig: APK Signing Block pair exceeds block bounds")
		}
		pairEnd := off + 8 + int(pairLen)
		id := binary.LittleEndian.Uint32(pairs[off+8 : off+12])
		if seen[id] {
			return nil, fmt.Errorf("apksig: duplicate APK Signing Block pair ID %#x", id)
		}
		seen[id] = true
		if isSupportedScheme(id) {
			values[id] = pairs[off+12 : pairEnd]
		}
		off = pairEnd
	}
	if len(values) == 0 {
		return nil, errors.New("apksig: no supported APK signature scheme block found")
	}
	return values, nil
}

func isSupportedScheme(id uint32) bool {
	for _, scheme := range supportedSchemes {
		if scheme.id == id {
			return true
		}
	}
	return false
}

func readLengthPrefixed(data []byte) (value, rest []byte, err error) {
	if len(data) < 4 {
		return nil, nil, errors.New("truncated length prefix")
	}
	n := binary.LittleEndian.Uint32(data[0:4])
	remaining := len(data) - 4
	if uint64(n) > uint64(remaining) {
		return nil, nil, fmt.Errorf("length %d exceeds remaining %d bytes", n, remaining)
	}
	end := 4 + int(n)
	return data[4:end], data[end:], nil
}

func firstSignerCertificate(schemeID uint32, value []byte) ([]byte, error) {
	signers, rest, err := readLengthPrefixed(value)
	if err != nil {
		return nil, fmt.Errorf("apksig: signers sequence: %w", err)
	}
	if len(rest) != 0 {
		return nil, errors.New("apksig: trailing bytes after signers sequence")
	}
	if len(signers) == 0 {
		return nil, errors.New("apksig: empty signers sequence")
	}
	signer, restSigners, err := readLengthPrefixed(signers)
	if err != nil {
		return nil, fmt.Errorf("apksig: first signer: %w", err)
	}
	// Make sure any trailing signer entries are at least well-formed length
	// prefixes, even though only the first signer supplies the fingerprint.
	for len(restSigners) > 0 {
		if _, next, err := readLengthPrefixed(restSigners); err != nil {
			return nil, fmt.Errorf("apksig: additional signer: %w", err)
		} else {
			restSigners = next
		}
	}

	signedData, rest, err := readLengthPrefixed(signer)
	if err != nil {
		return nil, fmt.Errorf("apksig: signed data: %w", err)
	}
	var signerMinSDK, signerMaxSDK uint32
	if schemeID != v2SchemeID {
		// v3/v3.1 signer block inserts minSDK and maxSDK between signed data
		// and signatures (per AOSP ApkSignatureSchemeV3Verifier).
		if len(rest) < 8 {
			return nil, errors.New("apksig: truncated v3 signer SDK version range")
		}
		signerMinSDK = binary.LittleEndian.Uint32(rest[0:4])
		signerMaxSDK = binary.LittleEndian.Uint32(rest[4:8])
		rest = rest[8:]
	}
	signatures, rest, err := readLengthPrefixed(rest)
	if err != nil {
		return nil, fmt.Errorf("apksig: signatures: %w", err)
	}
	publicKey, rest, err := readLengthPrefixed(rest)
	if err != nil {
		return nil, fmt.Errorf("apksig: public key: %w", err)
	}
	if len(rest) != 0 {
		return nil, errors.New("apksig: trailing bytes in signer block")
	}
	if len(publicKey) == 0 {
		return nil, errors.New("apksig: empty public key")
	}
	if err := validateLPSequence(signatures); err != nil {
		return nil, fmt.Errorf("apksig: signatures sequence: %w", err)
	}

	digests, rest, err := readLengthPrefixed(signedData)
	if err != nil {
		return nil, fmt.Errorf("apksig: digests: %w", err)
	}
	if err := validateLPSequence(digests); err != nil {
		return nil, fmt.Errorf("apksig: digests sequence: %w", err)
	}
	certificates, rest, err := readLengthPrefixed(rest)
	if err != nil {
		return nil, fmt.Errorf("apksig: certificates: %w", err)
	}
	if schemeID != v2SchemeID {
		// v3/v3.1 signed data inserts minSDK and maxSDK before additional
		// attributes; they must match the outer signer SDK bounds.
		if len(rest) < 8 {
			return nil, errors.New("apksig: truncated v3 SDK version range")
		}
		signedMinSDK := binary.LittleEndian.Uint32(rest[0:4])
		signedMaxSDK := binary.LittleEndian.Uint32(rest[4:8])
		if signedMinSDK != signerMinSDK || signedMaxSDK != signerMaxSDK {
			return nil, errors.New("apksig: v3 signer and signed data SDK version ranges differ")
		}
		rest = rest[8:]
	}
	additionalAttributes, rest, err := readLengthPrefixed(rest)
	if err != nil {
		return nil, fmt.Errorf("apksig: additional attributes: %w", err)
	}
	_ = additionalAttributes
	if len(rest) != 0 {
		return nil, errors.New("apksig: trailing bytes in signed data")
	}

	var cert []byte
	for {
		entry, next, err := readLengthPrefixed(certificates)
		if err != nil {
			return nil, fmt.Errorf("apksig: certificate: %w", err)
		}
		if len(entry) == 0 {
			return nil, errors.New("apksig: empty certificate")
		}
		if cert == nil {
			cert = entry
		}
		certificates = next
		if len(certificates) == 0 {
			break
		}
	}
	if len(cert) < minCertificateSize {
		return nil, errors.New("apksig: empty certificate sequence")
	}
	return cert, nil
}

func validateLPSequence(seq []byte) error {
	if len(seq) == 0 {
		return errors.New("empty sequence")
	}
	for len(seq) > 0 {
		entry, rest, err := readLengthPrefixed(seq)
		if err != nil {
			return err
		}
		if len(entry) == 0 {
			return errors.New("empty entry")
		}
		seq = rest
	}
	return nil
}
