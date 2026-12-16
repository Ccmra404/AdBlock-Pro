package apksig

import (
	"bytes"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func lpLE(data []byte) []byte {
	out := make([]byte, 4+len(data))
	binary.LittleEndian.PutUint32(out[0:4], uint32(len(data)))
	copy(out[4:], data)
	return out
}

func u32LE(v uint32) []byte {
	out := make([]byte, 4)
	binary.LittleEndian.PutUint32(out, v)
	return out
}

func u64LE(v uint64) []byte {
	out := make([]byte, 8)
	binary.LittleEndian.PutUint64(out, v)
	return out
}

func join(parts ...[]byte) []byte {
	var out []byte
	for _, part := range parts {
		out = append(out, part...)
	}
	return out
}

func buildSigner(certs [][]byte, v3 bool) []byte {
	digestRecord := append(u32LE(0x0103), bytes.Repeat([]byte{0x42}, 32)...)
	digestSeq := lpLE(digestRecord)
	var certSeq []byte
	for _, cert := range certs {
		certSeq = append(certSeq, lpLE(cert)...)
	}
	var signedData []byte
	if v3 {
		signedData = join(
			lpLE(digestSeq),
			lpLE(certSeq),
			u32LE(21),
			u32LE(35),
			lpLE(nil), // additional attributes
		)
	} else {
		signedData = join(
			lpLE(digestSeq),
			lpLE(certSeq),
			lpLE(nil),
		)
	}
	signatureRecord := append(u32LE(0x0103), bytes.Repeat([]byte{0x24}, 64)...)
	signatureSeq := lpLE(signatureRecord)
	publicKey := []byte("test-public-key-bytes")
	if v3 {
		return join(lpLE(signedData), u32LE(21), u32LE(35), lpLE(signatureSeq), lpLE(publicKey))
	}
	return join(lpLE(signedData), lpLE(signatureSeq), lpLE(publicKey))
}

func buildSchemeBlock(certs [][]byte, v3 bool) []byte {
	var signers []byte
	for _, cert := range certs {
		signers = append(signers, lpLE(buildSigner([][]byte{cert}, v3))...)
	}
	return lpLE(signers)
}

func buildSchemeBlockMultiSigner(signerCerts [][][]byte, v3 bool) []byte {
	var signers []byte
	for _, certs := range signerCerts {
		// Each signer has its own certificate list.
		signers = append(signers, buildSignerWithCertSeq(certs, v3)...)
	}
	return lpLE(signers)
}

func buildSignerWithCertSeq(certs [][]byte, v3 bool) []byte {
	digestRecord := append(u32LE(0x0103), bytes.Repeat([]byte{0x42}, 32)...)
	digestSeq := lpLE(digestRecord)
	var certSeq []byte
	for _, cert := range certs {
		certSeq = append(certSeq, lpLE(cert)...)
	}
	var signedData []byte
	if v3 {
		signedData = join(lpLE(digestSeq), lpLE(certSeq), u32LE(21), u32LE(35), lpLE(nil))
	} else {
		signedData = join(lpLE(digestSeq), lpLE(certSeq), lpLE(nil))
	}
	signatureSeq := lpLE(append(u32LE(0x0103), bytes.Repeat([]byte{0x24}, 64)...))
	if v3 {
		return lpLE(join(lpLE(signedData), u32LE(21), u32LE(35), lpLE(signatureSeq), lpLE([]byte("pubkey"))))
	}
	return lpLE(join(lpLE(signedData), lpLE(signatureSeq), lpLE([]byte("pubkey"))))
}

type blockPair struct {
	id    uint32
	value []byte
}

func buildSigningBlock(pairs ...blockPair) []byte {
	var pairData []byte
	for _, pair := range pairs {
		body := join(u32LE(pair.id), pair.value)
		pairData = append(pairData, u64LE(uint64(len(body)))...)
		pairData = append(pairData, body...)
	}
	blockSize := uint64(len(pairData) + footerSize)
	return join(
		u64LE(blockSize),
		pairData,
		u64LE(blockSize),
		[]byte(apkSigBlockMagic),
	)
}

func wrapAPKWithBlock(block []byte, comment string) []byte {
	prefix := []byte("PK\x03\x04some local file header data")
	cd := []byte("PK\x01\x02synthetic central directory")
	cdOffset := len(prefix) + len(block)
	var buf bytes.Buffer
	buf.Write(prefix)
	buf.Write(block)
	buf.Write(cd)
	eocd := make([]byte, eocdMinSize)
	binary.LittleEndian.PutUint32(eocd[0:4], eocdSignature)
	binary.LittleEndian.PutUint16(eocd[8:10], 1)
	binary.LittleEndian.PutUint16(eocd[10:12], 1)
	binary.LittleEndian.PutUint32(eocd[12:16], uint32(len(cd)))
	binary.LittleEndian.PutUint32(eocd[16:20], uint32(cdOffset))
	binary.LittleEndian.PutUint16(eocd[20:22], uint16(len(comment)))
	buf.Write(eocd)
	buf.WriteString(comment)
	return buf.Bytes()
}

func buildAPK(certs [][]byte, v3 bool, schemeID uint32) []byte {
	block := buildSigningBlock(blockPair{id: schemeID, value: buildSchemeBlock(certs, v3)})
	return wrapAPKWithBlock(block, "")
}

func fingerprint(cert []byte) string {
	sum := sha256.Sum256(cert)
	return "sha256:" + hex.EncodeToString(sum[:])
}

func writeAndFingerprint(t *testing.T, data []byte) (string, error) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "app.apk")
	if err := os.WriteFile(path, data, 0o600); err != nil {
		t.Fatal(err)
	}
	return CertSHA256(path)
}

func TestCertSHA256V2(t *testing.T) {
	cert := []byte("synthetic-v2-certificate-der")
	apk := buildAPK([][]byte{cert}, false, v2SchemeID)
	got, err := writeAndFingerprint(t, apk)
	if err != nil {
		t.Fatalf("CertSHA256: %v", err)
	}
	if want := fingerprint(cert); got != want {
		t.Fatalf("fingerprint = %q, want %q", got, want)
	}
	if len(got) != len("sha256:")+64 || strings.ToLower(got) != got {
		t.Fatalf("fingerprint format = %q", got)
	}
}

func TestCertSHA256V3(t *testing.T) {
	cert := []byte("synthetic-v3-certificate-der")
	apk := buildAPK([][]byte{cert}, true, v3SchemeID)
	got, err := writeAndFingerprint(t, apk)
	if err != nil {
		t.Fatalf("CertSHA256: %v", err)
	}
	if want := fingerprint(cert); got != want {
		t.Fatalf("fingerprint = %q, want %q", got, want)
	}
}

func TestCertSHA256V31(t *testing.T) {
	cert := []byte("synthetic-v31-certificate-der")
	apk := buildAPK([][]byte{cert}, true, v31SchemeID)
	got, err := writeAndFingerprint(t, apk)
	if err != nil {
		t.Fatalf("CertSHA256: %v", err)
	}
	if want := fingerprint(cert); got != want {
		t.Fatalf("fingerprint = %q, want %q", got, want)
	}
}

func TestCertSHA256SelectsFirstSignerAndPrimaryCert(t *testing.T) {
	primary := []byte("primary-certificate")
	secondary := []byte("secondary-certificate")
	block := buildSigningBlock(blockPair{
		id:    v2SchemeID,
		value: buildSchemeBlockMultiSigner([][][]byte{{primary, secondary}, {[]byte("other-signer")}}, false),
	})
	got, err := writeAndFingerprint(t, wrapAPKWithBlock(block, ""))
	if err != nil {
		t.Fatalf("CertSHA256: %v", err)
	}
	if want := fingerprint(primary); got != want {
		t.Fatalf("fingerprint = %q, want primary %q", got, want)
	}
}

func TestCertSHA256PrefersNewerScheme(t *testing.T) {
	v2Cert := []byte("legacy-v2-cert")
	v3Cert := []byte("current-v3-cert")
	block := buildSigningBlock(
		blockPair{id: v2SchemeID, value: buildSchemeBlock([][]byte{v2Cert}, false)},
		blockPair{id: v3SchemeID, value: buildSchemeBlock([][]byte{v3Cert}, true)},
	)
	got, err := writeAndFingerprint(t, wrapAPKWithBlock(block, ""))
	if err != nil {
		t.Fatalf("CertSHA256: %v", err)
	}
	if want := fingerprint(v3Cert); got != want {
		t.Fatalf("fingerprint = %q, want v3 %q", got, want)
	}
}

func TestCertSHA256WithEOCDComment(t *testing.T) {
	cert := []byte("cert-with-comment")
	block := buildSigningBlock(blockPair{id: v2SchemeID, value: buildSchemeBlock([][]byte{cert}, false)})
	got, err := writeAndFingerprint(t, wrapAPKWithBlock(block, "signed comment"))
	if err != nil {
		t.Fatalf("CertSHA256: %v", err)
	}
	if want := fingerprint(cert); got != want {
		t.Fatalf("fingerprint = %q, want %q", got, want)
	}
}

func TestCertSHA256RejectsCorruptMagic(t *testing.T) {
	apk := buildAPK([][]byte{[]byte("cert")}, false, v2SchemeID)
	idx := bytes.LastIndex(apk, []byte(apkSigBlockMagic))
	if idx < 0 {
		t.Fatal("test APK lacks magic")
	}
	apk[idx] ^= 0xff
	if _, err := writeAndFingerprint(t, apk); err == nil {
		t.Fatal("corrupt magic accepted")
	}
}

func TestCertSHA256RejectsMissingSigningBlock(t *testing.T) {
	prefix := []byte("PK\x03\x04local headers")
	cd := []byte("PK\x01\x02central directory")
	var buf bytes.Buffer
	buf.Write(prefix)
	buf.Write(cd)
	eocd := make([]byte, eocdMinSize)
	binary.LittleEndian.PutUint32(eocd[0:4], eocdSignature)
	binary.LittleEndian.PutUint32(eocd[12:16], uint32(len(cd)))
	binary.LittleEndian.PutUint32(eocd[16:20], uint32(len(prefix)))
	buf.Write(eocd)
	if _, err := writeAndFingerprint(t, buf.Bytes()); err == nil {
		t.Fatal("ZIP without APK Signing Block accepted")
	}

	// A block carrying only unsupported pair IDs must also fail.
	block := buildSigningBlock(blockPair{id: 0x12345678, value: []byte("unknown")})
	if _, err := writeAndFingerprint(t, wrapAPKWithBlock(block, "")); err == nil {
		t.Fatal("APK without a supported scheme accepted")
	}
}

func TestCertSHA256RejectsTruncatedFile(t *testing.T) {
	apk := buildAPK([][]byte{[]byte("cert")}, false, v2SchemeID)
	for _, data := range [][]byte{
		apk[:len(apk)-1],
		apk[:len(apk)/2],
		apk[:10],
		nil,
	} {
		if _, err := writeAndFingerprint(t, data); err == nil {
			t.Fatalf("truncated/file size %d accepted", len(data))
		}
	}
	if _, err := CertSHA256(filepath.Join(t.TempDir(), "missing.apk")); err == nil {
		t.Fatal("missing file accepted")
	}
}

func TestCertSHA256RejectsOversizedBlockSize(t *testing.T) {
	apk := buildAPK([][]byte{[]byte("cert")}, false, v2SchemeID)
	magicIdx := bytes.LastIndex(apk, []byte(apkSigBlockMagic))
	footerStart := magicIdx - 8
	binary.LittleEndian.PutUint64(apk[footerStart:footerStart+8], 1<<60)
	// Also replace the EOCD/CD offset? Not needed: the footer size is read
	// first and must be rejected before any allocation.
	if _, err := writeAndFingerprint(t, apk); err == nil {
		t.Fatal("oversized signing block size accepted")
	}
}

func TestCertSHA256RejectsHeaderFooterMismatch(t *testing.T) {
	cert := []byte("cert")
	block := buildSigningBlock(blockPair{id: v2SchemeID, value: buildSchemeBlock([][]byte{cert}, false)})
	// Change the header size field while keeping footer intact.
	block[0] ^= 0x01
	if _, err := writeAndFingerprint(t, wrapAPKWithBlock(block, "")); err == nil {
		t.Fatal("mismatched header/footer sizes accepted")
	}
}

func TestCertSHA256RejectsBadPairLength(t *testing.T) {
	// Pair length larger than remaining pairs region.
	pairBody := join(u32LE(v2SchemeID), []byte("short"))
	pairs := join(u64LE(uint64(len(pairBody)+100)), pairBody)
	blockSize := uint64(len(pairs) + footerSize)
	block := join(u64LE(blockSize), pairs, u64LE(blockSize), []byte(apkSigBlockMagic))
	if _, err := writeAndFingerprint(t, wrapAPKWithBlock(block, "")); err == nil {
		t.Fatal("oversized pair length accepted")
	}

	// Pair length smaller than the 4-byte ID.
	pairs = join(u64LE(3), []byte{1, 2, 3, 4})
	blockSize = uint64(len(pairs) + footerSize)
	block = join(u64LE(blockSize), pairs, u64LE(blockSize), []byte(apkSigBlockMagic))
	if _, err := writeAndFingerprint(t, wrapAPKWithBlock(block, "")); err == nil {
		t.Fatal("too-small pair length accepted")
	}
}

func TestCertSHA256RejectsMalformedSignerBlock(t *testing.T) {
	cases := map[string][]byte{
		"empty value":       nil,
		"truncated signers": {1, 2, 3},
		"empty signers":     lpLE(nil),
		"truncated signer":  lpLE([]byte{1, 2, 3, 4}),
		"length past end":   lpLE(join(lpLE([]byte{0xff, 0xff, 0xff, 0xff}), []byte("x"))),
	}
	for name, value := range cases {
		block := buildSigningBlock(blockPair{id: v2SchemeID, value: value})
		if _, err := writeAndFingerprint(t, wrapAPKWithBlock(block, "")); err == nil {
			t.Errorf("%s: malformed signer block accepted", name)
		}
	}
}

func TestCertSHA256RejectsEmptyCertificate(t *testing.T) {
	block := buildSigningBlock(blockPair{id: v2SchemeID, value: buildSchemeBlock([][]byte{{}}, false)})
	if _, err := writeAndFingerprint(t, wrapAPKWithBlock(block, "")); err == nil {
		t.Fatal("empty certificate accepted")
	}

	// Certificate length prefix declares 0xffffffff bytes.
	var certSeq []byte
	certSeq = append(certSeq, u32LE(0xffffffff)...)
	signedData := join(lpLE(lpLE([]byte("digest"))), lpLE(certSeq), lpLE(nil))
	signer := join(lpLE(signedData), lpLE(lpLE([]byte("sig"))), lpLE([]byte("pubkey")))
	value := lpLE(lpLE(signer))
	block = buildSigningBlock(blockPair{id: v2SchemeID, value: value})
	if _, err := writeAndFingerprint(t, wrapAPKWithBlock(block, "")); err == nil {
		t.Fatal("huge certificate length accepted")
	}
}

func TestCertSHA256RejectsMalformedV3SignedData(t *testing.T) {
	cert := []byte("cert")
	// Use the v2 signed data layout but label it as v3, which lacks the two
	// SDK version fields.
	v2Value := buildSchemeBlock([][]byte{cert}, false)
	block := buildSigningBlock(blockPair{id: v3SchemeID, value: v2Value})
	if _, err := writeAndFingerprint(t, wrapAPKWithBlock(block, "")); err == nil {
		t.Fatal("v2 layout accepted under v3 scheme ID")
	}
}
