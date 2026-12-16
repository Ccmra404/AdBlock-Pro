//go:build linux

package api

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestNormalizeAppUID(t *testing.T) {
	tests := []struct {
		uid    uint32
		appID  uint32
		userID int
		ok     bool
	}{
		{10123, 10123, 0, true},
		{10000, 10000, 0, true},
		{19999, 19999, 0, true},
		{110123, 10123, 1, true},
		{1010123, 10123, 10, true},
		{0, 0, 0, false},
		{1000, 1000, 0, false},
		{2000, 2000, 0, false},
		{9999, 9999, 0, false},
		{20000, 20000, 0, false},
		{99000, 99000, 0, false},
		{99001, 99001, 0, false},
		{0xffffffff, 0xffffffff % 100000, 42949, false},
	}
	for _, tc := range tests {
		appID, userID, err := normalizeAppUID(tc.uid)
		if tc.ok {
			if err != nil || appID != tc.appID || userID != tc.userID {
				t.Errorf("normalizeAppUID(%d) = %d, %d, %v; want %d, %d, nil",
					tc.uid, appID, userID, err, tc.appID, tc.userID)
			}
		} else if err == nil {
			t.Errorf("normalizeAppUID(%d) accepted a rejected UID (appID=%d userID=%d)", tc.uid, appID, userID)
		}
	}
}

func TestParseAppSigners(t *testing.T) {
	fp := "sha256:" + strings.Repeat("ab", 32)
	upper := "sha256:" + strings.ToUpper(strings.Repeat("cd", 32))
	entries, err := parseAppSigners([]byte("# comment\n\n  " + fp + " \r\n" + upper + "\n# trailing\n"))
	if err != nil {
		t.Fatalf("parseAppSigners: %v", err)
	}
	if len(entries) != 2 || entries[0] != fp || entries[1] != "sha256:"+strings.Repeat("cd", 32) {
		t.Fatalf("entries = %v", entries)
	}
	if !matchAppFingerprint(fp, entries) {
		t.Fatal("valid fingerprint did not match")
	}
	if matchAppFingerprint("sha256:"+strings.Repeat("ff", 32), entries) {
		t.Fatal("unknown fingerprint matched")
	}
	for _, bad := range []string{
		"deadbeef",
		"sha256:1234",
		"sha256:" + strings.Repeat("zz", 32),
		"sha1:" + strings.Repeat("ab", 32),
		"sha256:" + strings.Repeat("ab", 32) + " extra",
		"prefix sha256:" + strings.Repeat("ab", 32),
	} {
		if _, err := parseAppSigners([]byte(bad)); err == nil {
			t.Errorf("parseAppSigners accepted %q", bad)
		}
	}
	if entries, err := parseAppSigners([]byte("\n# only comments\n")); err != nil || len(entries) != 0 {
		t.Fatalf("empty signers parse = %v, %v", entries, err)
	}
}

func TestParsePMPathOutput(t *testing.T) {
	got, err := parsePMPathOutput([]byte("package:/data/app/~~abc/pkg-xyz/base.apk\npackage:/data/app/~~abc/pkg-xyz/split_config.arm64_v8a.apk\n"))
	if err != nil || got != "/data/app/~~abc/pkg-xyz/base.apk" {
		t.Fatalf("base path = %q, %v", got, err)
	}
	got, err = parsePMPathOutput([]byte("package:/data/app/~~abc/pkg-xyz/split_config.apk\n"))
	if err != nil || got != "/data/app/~~abc/pkg-xyz/split_config.apk" {
		t.Fatalf("single split path = %q, %v", got, err)
	}
	for _, bad := range []string{"", "\n", "not-a-package-line\n", "package:\n"} {
		if _, err := parsePMPathOutput([]byte(bad)); err == nil {
			t.Errorf("parsePMPathOutput(%q) accepted malformed output", bad)
		}
	}
}

func TestValidateAPKPath(t *testing.T) {
	if got, err := validateAPKPath("/data/app/", "/data/app/~~x/pkg/base.apk"); err != nil || got != "/data/app/~~x/pkg/base.apk" {
		t.Fatalf("valid path = %q, %v", got, err)
	}
	if got, err := validateAPKPath("/data/app", "/data/app/pkg/base.apk"); err != nil || got != "/data/app/pkg/base.apk" {
		t.Fatalf("valid path without trailing slash = %q, %v", got, err)
	}
	for _, bad := range []string{
		"",
		"relative/base.apk",
		"/data/app/../evil.apk",
		"/data/app/pkg/../../system/evil.apk",
		"/data/app/./pkg/base.apk",
		"/system/app/pkg/base.apk",
		"/data/application/pkg/base.apk",
		"/data/app/",
		"/data/app/pkg/base.apk\x00",
		"/data/app/pkg/base.apk\n",
	} {
		if _, err := validateAPKPath("/data/app/", bad); err == nil {
			t.Errorf("validateAPKPath accepted %q", bad)
		}
	}
}

type androidVerifierEnv struct {
	t           *testing.T
	dir         string
	apkDir      string
	apkPath     string
	packages    string
	signers     string
	fingerprint string
	certCalls   atomic.Int32
	pmUser      atomic.Int32
	verify      *androidAppVerifier
}

func newAndroidVerifierEnv(t *testing.T) *androidVerifierEnv {
	t.Helper()
	dir := t.TempDir()
	apkDir := filepath.Join(dir, "apkroot")
	pkgDir := filepath.Join(apkDir, "pkg")
	if err := os.MkdirAll(pkgDir, 0o755); err != nil {
		t.Fatal(err)
	}
	apkPath := filepath.Join(pkgDir, "base.apk")
	if err := os.WriteFile(apkPath, []byte("fake APK bytes"), 0o600); err != nil {
		t.Fatal(err)
	}
	env := &androidVerifierEnv{
		t:           t,
		dir:         dir,
		apkDir:      apkDir,
		apkPath:     apkPath,
		packages:    filepath.Join(dir, "packages.list"),
		signers:     filepath.Join(dir, "app-signers.conf"),
		fingerprint: "sha256:" + strings.Repeat("ab", 32),
	}
	env.writePackages("com.ccmra.adblockpro 10123 0 /data/user/0/com.ccmra.adblockpro default:targetSdkVersion=35\n")
	env.writeSigners("# trusted signer\n" + env.fingerprint + "\n")
	env.pmUser.Store(-1)
	env.verify = &androidAppVerifier{
		packageName:  appPackageName,
		packagesList: env.packages,
		signersFile:  env.signers,
		apkRoot:      apkDir + "/",
		pmPath: func(userID int, pkg string) (string, error) {
			env.pmUser.Store(int32(userID))
			if pkg != appPackageName {
				return "", errors.New("unexpected package name")
			}
			return env.apkPath, nil
		},
		certHash: func(path string) (string, error) {
			env.certCalls.Add(1)
			if path != env.apkPath {
				return "", errors.New("unexpected APK path")
			}
			return env.fingerprint, nil
		},
		now:   time.Now,
		cache: make(map[uint32]appVerifyCacheEntry),
	}
	return env
}

func (e *androidVerifierEnv) writePackages(content string) {
	e.t.Helper()
	if err := os.WriteFile(e.packages, []byte(content), 0o600); err != nil {
		e.t.Fatal(err)
	}
}

func (e *androidVerifierEnv) writeSigners(content string) {
	e.t.Helper()
	if err := os.WriteFile(e.signers, []byte(content), 0o600); err != nil {
		e.t.Fatal(err)
	}
}

func (e *androidVerifierEnv) resetCache() {
	e.verify.mu.Lock()
	e.verify.cache = make(map[uint32]appVerifyCacheEntry)
	e.verify.mu.Unlock()
}

func TestAndroidAppVerifierAcceptsTrustedApp(t *testing.T) {
	env := newAndroidVerifierEnv(t)
	if err := env.verify.Verify(10123); err != nil {
		t.Fatalf("Verify(10123): %v", err)
	}
	if got := env.pmUser.Load(); got != 0 {
		t.Fatalf("pm user = %d, want 0", got)
	}
	if env.certCalls.Load() != 1 {
		t.Fatalf("certHash calls = %d, want 1", env.certCalls.Load())
	}
	// The short-lived cache must not re-hash the APK for an immediate repeat.
	if err := env.verify.Verify(10123); err != nil {
		t.Fatalf("second Verify(10123): %v", err)
	}
	if env.certCalls.Load() != 1 {
		t.Fatalf("certHash calls after cached verify = %d, want 1", env.certCalls.Load())
	}
	// Work profile UID: appId matches packages.list, userId 1 is passed to pm.
	if err := env.verify.Verify(110123); err != nil {
		t.Fatalf("Verify(110123): %v", err)
	}
	if got := env.pmUser.Load(); got != 1 {
		t.Fatalf("pm user for work profile = %d, want 1", got)
	}
}

func TestAndroidAppVerifierRejectsBadInputs(t *testing.T) {
	env := newAndroidVerifierEnv(t)
	for _, uid := range []uint32{0, 1000, 2000, 99000, 99999} {
		if err := env.verify.Verify(uid); err == nil {
			t.Errorf("Verify(%d) accepted a non-app UID", uid)
		}
	}

	// packages.list must contain the exact appId.
	env.writePackages("com.ccmra.adblockpro 10200 0 /data/user/0/com.ccmra.adblockpro default\n")
	env.resetCache()
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("appId mismatch accepted")
	}
	env.writePackages("com.example.other 10123 0 /data/user/0/com.example.other default\n")
	env.resetCache()
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("missing package accepted")
	}
	env.writePackages("com.ccmra.adblockpro not-a-number 0 /data\n")
	env.resetCache()
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("malformed packages.list line accepted")
	}
	if err := os.Remove(env.packages); err != nil {
		t.Fatal(err)
	}
	env.resetCache()
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("missing packages.list accepted")
	}
	env.writePackages("com.ccmra.adblockpro 10123 0 /data/user/0/com.ccmra.adblockpro default\n")

	// Unsigned / malformed signer files are fail-closed.
	env.writeSigners("\n# no signers yet\n")
	env.resetCache()
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("empty signers file accepted")
	}
	env.writeSigners("garbage line\n")
	env.resetCache()
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("malformed signers line accepted")
	}
	env.writeSigners("sha256:" + strings.Repeat("cd", 32) + "\n")
	env.resetCache()
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("untrusted fingerprint accepted")
	}
	if err := os.Remove(env.signers); err != nil {
		t.Fatal(err)
	}
	env.resetCache()
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("missing signers file accepted")
	}
	env.writeSigners(env.fingerprint + "\n")
}

func TestAndroidAppVerifierRejectsBadPathsAndHashes(t *testing.T) {
	env := newAndroidVerifierEnv(t)

	// Path traversal or paths outside /data/app are rejected.
	for _, badPath := range []string{
		"/data/app/pkg/../../etc/passwd",
		"/system/app/pkg/base.apk",
		env.dir + "/base.apk",
	} {
		env.resetCache()
		env.verify.pmPath = func(int, string) (string, error) { return badPath, nil }
		if err := env.verify.Verify(10123); err == nil {
			t.Errorf("Verify accepted APK path %q", badPath)
		}
	}
	// A symlinked APK path is rejected even inside the allowed root.
	link := filepath.Join(env.apkDir, "link.apk")
	if err := os.Symlink(env.apkPath, link); err != nil {
		t.Fatal(err)
	}
	env.resetCache()
	env.verify.pmPath = func(int, string) (string, error) { return link, nil }
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("symlink APK path accepted")
	}
	// PM failure is rejected.
	env.resetCache()
	env.verify.pmPath = func(int, string) (string, error) { return "", errors.New("pm failed") }
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("pm failure accepted")
	}
	// Restore valid path, then test certHash failures/invalid output.
	env.resetCache()
	env.verify.pmPath = func(int, string) (string, error) { return env.apkPath, nil }
	env.verify.certHash = func(string) (string, error) { return "", errors.New("hash failed") }
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("certHash failure accepted")
	}
	env.resetCache()
	env.verify.certHash = func(string) (string, error) { return "not-a-fingerprint", nil }
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("invalid certHash output accepted")
	}
	env.resetCache()
	env.verify.certHash = func(string) (string, error) { return env.fingerprint, nil }
	if err := env.verify.Verify(10123); err != nil {
		t.Fatalf("valid verify after resetting failures: %v", err)
	}
}

func TestAndroidAppVerifierCacheInvalidatesOnSignersChange(t *testing.T) {
	env := newAndroidVerifierEnv(t)
	if err := env.verify.Verify(10123); err != nil {
		t.Fatalf("initial Verify: %v", err)
	}

	// Change the allow-list to a different fingerprint; the mtime change must
	// invalidate the cached acceptance immediately.
	env.writeSigners("sha256:" + strings.Repeat("ef", 32) + "\n")
	future := time.Now().Add(2 * time.Second)
	if err := os.Chtimes(env.signers, future, future); err != nil {
		t.Fatal(err)
	}
	if err := env.verify.Verify(10123); err == nil {
		t.Fatal("cache survived app-signers.conf modification")
	}
	if env.certCalls.Load() < 2 {
		t.Fatalf("certHash calls = %d, want at least 2 after invalidation", env.certCalls.Load())
	}

	// Restoring the trusted signer works again.
	env.writeSigners(env.fingerprint + "\n")
	later := future.Add(2 * time.Second)
	if err := os.Chtimes(env.signers, later, later); err != nil {
		t.Fatal(err)
	}
	if err := env.verify.Verify(10123); err != nil {
		t.Fatalf("Verify after restoring signer: %v", err)
	}
}

func TestDefaultAppVerifierConstruction(t *testing.T) {
	v, ok := newDefaultAppVerifier("/tmp/signers.conf").(*androidAppVerifier)
	if !ok {
		t.Fatal("default verifier has unexpected type")
	}
	if v.packageName != appPackageName || v.packagesList != androidPackagesListPath ||
		v.signersFile != "/tmp/signers.conf" || v.apkRoot != defaultAPKRoot || v.certHash == nil || v.pmPath == nil {
		t.Fatalf("unexpected default verifier fields: %+v", v)
	}
}
