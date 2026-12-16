package api

import (
	"crypto/subtle"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"strings"
)

const (
	// DefaultAppSignersFile is the default allow-list of APK signer
	// certificate fingerprints for the loopback app control API.
	DefaultAppSignersFile = "/data/adb/adblockpro/app-signers.conf"
	appPackageName        = "com.ccmra.adblockpro"
	appUIDModulus         = 100000
	appIDMin              = 10000
	appIDMax              = 19999
)

// appCallerVerifier checks whether uid belongs to the signed companion app.
type appCallerVerifier interface {
	Verify(uid uint32) error
}

type appVerifierFunc func(uid uint32) error

func (f appVerifierFunc) Verify(uid uint32) error { return f(uid) }

// normalizeAppUID splits an Android UID into its appId and userId and rejects
// system/root UIDs as well as isolated-app UIDs (99000+).
func normalizeAppUID(uid uint32) (appID uint32, userID int, err error) {
	appID = uid % appUIDModulus
	if appID < appIDMin || appID > appIDMax {
		return 0, 0, fmt.Errorf("app uid %d is outside the application UID range", uid)
	}
	return appID, int(uid / appUIDModulus), nil
}

// parseAppSigners parses an app-signers.conf file. Blank lines and lines
// starting with '#' are ignored; every other line must be exactly
// "sha256:<64 hex>". Fingerprints are normalized to lowercase.
func parseAppSigners(raw []byte) ([]string, error) {
	var entries []string
	for _, line := range strings.Split(string(raw), "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		fp, err := normalizeSignerFingerprint(line)
		if err != nil {
			return nil, err
		}
		entries = append(entries, fp)
	}
	return entries, nil
}

func normalizeSignerFingerprint(raw string) (string, error) {
	line := strings.TrimSpace(raw)
	if !strings.HasPrefix(line, "sha256:") {
		return "", fmt.Errorf("invalid signer fingerprint %q", raw)
	}
	hexPart := line[len("sha256:"):]
	if len(hexPart) != 64 {
		return "", fmt.Errorf("invalid signer fingerprint length for %q", raw)
	}
	if _, err := hex.DecodeString(hexPart); err != nil {
		return "", fmt.Errorf("invalid signer fingerprint hex: %w", err)
	}
	return "sha256:" + strings.ToLower(hexPart), nil
}

func loadAppSigners(path string) ([]string, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, fmt.Errorf("read app signers: %w", err)
	}
	entries, err := parseAppSigners(raw)
	if err != nil {
		return nil, err
	}
	if len(entries) == 0 {
		return nil, errors.New("app signers file is empty")
	}
	return entries, nil
}

func matchAppFingerprint(candidate string, entries []string) bool {
	matched := 0
	for _, entry := range entries {
		matched |= subtle.ConstantTimeCompare([]byte(candidate), []byte(entry))
	}
	return matched == 1
}
