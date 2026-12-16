//go:build linux

package api

import (
	"context"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/apksig"
)

const (
	androidPackagesListPath = "/data/system/packages.list"
	defaultAPKRoot          = "/data/app/"
	pmPathTimeout           = 5 * time.Second
	appVerificationCacheTTL = 30 * time.Second
	maxVerifierCacheEntries = 64
)

type appSignersStamp struct {
	modTime int64
	size    int64
}

type appVerifyCacheEntry struct {
	stamp   appSignersStamp
	expires time.Time
	err     error
}

type androidAppVerifier struct {
	packageName  string
	packagesList string
	signersFile  string
	apkRoot      string
	pmPath       func(userID int, pkg string) (string, error)
	certHash     func(apkPath string) (string, error)
	now          func() time.Time

	mu    sync.Mutex
	cache map[uint32]appVerifyCacheEntry
}

func newDefaultAppVerifier(signersFile string) appCallerVerifier {
	return &androidAppVerifier{
		packageName:  appPackageName,
		packagesList: androidPackagesListPath,
		signersFile:  signersFile,
		apkRoot:      defaultAPKRoot,
		pmPath:       lookupPMPath,
		certHash:     apksig.CertSHA256,
		now:          time.Now,
		cache:        make(map[uint32]appVerifyCacheEntry),
	}
}

// Verify checks the UID range, packages.list appId, APK path, signing
// certificate fingerprint and app-signers.conf allow-list. Successful and
// failed outcomes are cached briefly; the cache is keyed by the signers file
// mtime/size so editing app-signers.conf invalidates it immediately.
func (v *androidAppVerifier) Verify(uid uint32) error {
	appID, userID, err := normalizeAppUID(uid)
	if err != nil {
		return err
	}
	info, err := os.Stat(v.signersFile)
	if err != nil {
		return fmt.Errorf("app signers file unavailable: %w", err)
	}
	stamp := appSignersStamp{modTime: info.ModTime().UnixNano(), size: info.Size()}
	now := v.now()

	v.mu.Lock()
	if entry, ok := v.cache[uid]; ok && entry.stamp == stamp && now.Before(entry.expires) {
		cachedErr := entry.err
		v.mu.Unlock()
		return cachedErr
	}
	v.mu.Unlock()

	err = v.check(appID, userID, uid)

	v.mu.Lock()
	if len(v.cache) >= maxVerifierCacheEntries {
		v.cache = make(map[uint32]appVerifyCacheEntry)
	}
	v.cache[uid] = appVerifyCacheEntry{stamp: stamp, expires: now.Add(appVerificationCacheTTL), err: err}
	v.mu.Unlock()
	return err
}

func (v *androidAppVerifier) check(appID uint32, userID int, uid uint32) error {
	if err := v.verifyPackagesList(appID); err != nil {
		return err
	}
	apkPath, err := v.pmPath(userID, v.packageName)
	if err != nil {
		return fmt.Errorf("locate APK for uid %d: %w", uid, err)
	}
	validated, err := validateAPKPath(v.apkRoot, apkPath)
	if err != nil {
		return err
	}
	info, err := os.Lstat(validated)
	if err != nil {
		return fmt.Errorf("inspect APK %s: %w", validated, err)
	}
	if info.Mode()&os.ModeSymlink != 0 || !info.Mode().IsRegular() {
		return errors.New("APK path is not a regular file")
	}
	raw, err := v.certHash(validated)
	if err != nil {
		return fmt.Errorf("APK certificate fingerprint: %w", err)
	}
	fingerprint, err := normalizeSignerFingerprint(raw)
	if err != nil {
		return fmt.Errorf("APK certificate fingerprint: %w", err)
	}
	entries, err := loadAppSigners(v.signersFile)
	if err != nil {
		return err
	}
	if !matchAppFingerprint(fingerprint, entries) {
		return errors.New("APK signer is not in app-signers.conf")
	}
	return nil
}

func (v *androidAppVerifier) verifyPackagesList(appID uint32) error {
	raw, err := os.ReadFile(v.packagesList)
	if err != nil {
		return fmt.Errorf("read packages list: %w", err)
	}
	for _, line := range strings.Split(string(raw), "\n") {
		fields := strings.Fields(line)
		if len(fields) < 2 || fields[0] != v.packageName {
			continue
		}
		parsed, err := strconv.ParseUint(fields[1], 10, 32)
		if err != nil {
			return fmt.Errorf("invalid appId for %s in packages list", v.packageName)
		}
		if uint32(parsed) != appID {
			return fmt.Errorf("appId mismatch for %s", v.packageName)
		}
		return nil
	}
	return fmt.Errorf("package %s not found in packages list", v.packageName)
}

func validateAPKPath(root, path string) (string, error) {
	if path == "" || strings.ContainsAny(path, "\x00\r\n") {
		return "", errors.New("invalid APK path")
	}
	if !filepath.IsAbs(path) {
		return "", fmt.Errorf("APK path %q is not absolute", path)
	}
	if path != filepath.Clean(path) {
		return "", fmt.Errorf("APK path %q is not clean", path)
	}
	if !strings.HasSuffix(root, "/") {
		root += "/"
	}
	if !strings.HasPrefix(path, root) || len(path) == len(root) {
		return "", fmt.Errorf("APK path %q is outside %s", path, root)
	}
	return path, nil
}

func parsePMPathOutput(out []byte) (string, error) {
	var paths []string
	for _, line := range strings.Split(string(out), "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		if !strings.HasPrefix(line, "package:") {
			return "", fmt.Errorf("unexpected pm path output line %q", line)
		}
		p := strings.TrimPrefix(line, "package:")
		if p == "" || strings.ContainsAny(p, "\x00\r\n") {
			return "", errors.New("invalid APK path from pm")
		}
		paths = append(paths, p)
	}
	if len(paths) == 0 {
		return "", errors.New("pm path returned no packages")
	}
	for _, p := range paths {
		if strings.HasSuffix(p, "/base.apk") {
			return p, nil
		}
	}
	return paths[0], nil
}

func lookupPMPath(userID int, pkg string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), pmPathTimeout)
	defer cancel()
	pmBin := "pm"
	if _, err := exec.LookPath(pmBin); err != nil {
		if _, statErr := os.Stat("/system/bin/pm"); statErr == nil {
			pmBin = "/system/bin/pm"
		}
	}
	cmd := exec.CommandContext(ctx, pmBin, "path", "--user", strconv.Itoa(userID), pkg)
	out, err := cmd.Output()
	if err != nil {
		var exitErr *exec.ExitError
		if errors.As(err, &exitErr) {
			return "", fmt.Errorf("pm path failed: %w: %s", err, strings.TrimSpace(string(exitErr.Stderr)))
		}
		return "", fmt.Errorf("pm path failed: %w", err)
	}
	return parsePMPathOutput(out)
}
