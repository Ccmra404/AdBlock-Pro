package main

import (
	"archive/tar"
	"compress/gzip"
	"errors"
	"io"
	"path"
	"strings"
)

// validateBackupArchive checks an untrusted archive without extracting it.
func validateBackupArchive(input io.Reader) error {
	return checkBackupArchive(input, false)
}

func checkBackupArchive(input io.Reader, requireComplete bool) error {
	gz, err := gzip.NewReader(input)
	if err != nil {
		return err
	}
	defer gz.Close()
	tr := tar.NewReader(gz)
	var total int64
	seen := make(map[string]bool)
	for count := 0; ; count++ {
		h, err := tr.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			return err
		}
		name := strings.TrimSuffix(h.Name, "/")
		if requireComplete && strings.HasPrefix(name, "module-state/") {
			rel := strings.TrimPrefix(name, "module-state/")
			base := path.Base(rel)
			if strings.HasSuffix(base, ".lock") || base == "runtime-request" {
				return errors.New("backup contains runtime lock or request")
			}
			first := strings.SplitN(rel, "/", 2)[0]
			switch first {
			case "webui-jobs", "update.lock", "runtime.lock", "root-family", "backups", ".state-layout.lock":
				return errors.New("backup contains runtime state")
			}
			if strings.HasPrefix(first, ".restore-") || strings.HasPrefix(first, ".config-backup-") || rel == "ai/worker.lock" || rel == "ai/jobs" || strings.HasPrefix(rel, "ai/jobs/") {
				return errors.New("backup contains runtime state")
			}
		}
		if count >= 10000 || name == "" || path.Clean(name) != name || strings.HasPrefix(name, "/") ||
			!(name == "module-state" || strings.HasPrefix(name, "module-state/") ||
				name == "dns-core" || strings.HasPrefix(name, "dns-core/") ||
				name == "adguard-home" || strings.HasPrefix(name, "adguard-home/")) ||
			(h.Typeflag != tar.TypeReg && h.Typeflag != tar.TypeRegA && h.Typeflag != tar.TypeDir) || seen[name] || h.Size < 0 {
			return errors.New("invalid backup archive entry")
		}
		seen[name] = true
		if h.Size > 256*1024*1024-total {
			return errors.New("backup archive exceeds size limit")
		}
		total += h.Size
		if _, err = io.Copy(io.Discard, tr); err != nil {
			return err
		}
	}
	if requireComplete {
		newLayout := seen["dns-core/admin.auth"] && seen["dns-core/settings.conf"] && seen["dns-core/abp-dns.json"] && seen["module-state"]
		legacyLayout := seen["adguard-home/admin.auth"] && seen["adguard-home/settings.conf"] && seen["adguard-home/bin/AdGuardHome.yaml"] && seen["module-state"]
		if !newLayout && !legacyLayout {
			return errors.New("backup archive is incomplete")
		}
	}
	remaining, err := io.Copy(io.Discard, io.LimitReader(gz, 1024*1024+1))
	if err != nil {
		return err
	}
	if remaining > 1024*1024 {
		return errors.New("backup archive has excess trailing data")
	}
	return nil
}
