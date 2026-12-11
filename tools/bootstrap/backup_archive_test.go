package main

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"testing"
)

func TestBackupArchiveValidation(t *testing.T) {
	for _, tc := range []struct {
		name  string
		typ   byte
		valid bool
	}{
		{"module-state/whitelist.txt", tar.TypeReg, true},
		{"adguard-home/bin/AdGuardHome.yaml", tar.TypeReg, true},
		{"module-state/../../escape", tar.TypeReg, false},
		{"/etc/passwd", tar.TypeReg, false},
		{"module-state/link", tar.TypeSymlink, false},
		{"other/file", tar.TypeReg, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var b bytes.Buffer
			gz := gzip.NewWriter(&b)
			tw := tar.NewWriter(gz)
			if err := tw.WriteHeader(&tar.Header{Name: tc.name, Typeflag: tc.typ, Mode: 0600}); err != nil {
				t.Fatal(err)
			}
			if err := tw.Close(); err != nil {
				t.Fatal(err)
			}
			if err := gz.Close(); err != nil {
				t.Fatal(err)
			}
			err := validateBackupArchive(bytes.NewReader(b.Bytes()))
			if (err == nil) != tc.valid {
				t.Fatalf("valid=%v err=%v", tc.valid, err)
			}
		})
	}
}

func TestBackupArchiveRequiresCompleteContents(t *testing.T) {
	var b bytes.Buffer
	gz := gzip.NewWriter(&b)
	tw := tar.NewWriter(gz)
	if err := tw.WriteHeader(&tar.Header{Name: "module-state/whitelist.txt", Mode: 0600}); err != nil {
		t.Fatal(err)
	}
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	if err := checkBackupArchive(bytes.NewReader(b.Bytes()), true); err == nil {
		t.Fatal("incomplete archive accepted")
	}
}

func TestBackupArchiveRejectsRuntimeLock(t *testing.T) {
	var b bytes.Buffer
	gz := gzip.NewWriter(&b)
	tw := tar.NewWriter(gz)
	for _, name := range []string{"module-state", "adguard-home/admin.auth", "adguard-home/settings.conf", "adguard-home/bin/AdGuardHome.yaml", "module-state/ai/worker.lock"} {
		if err := tw.WriteHeader(&tar.Header{Name: name, Mode: 0600}); err != nil {
			t.Fatal(err)
		}
	}
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	if err := checkBackupArchive(bytes.NewReader(b.Bytes()), true); err == nil {
		t.Fatal("runtime lock accepted")
	}
}

func TestBackupArchiveAcceptsCompleteSnapshot(t *testing.T) {
	var b bytes.Buffer
	gz := gzip.NewWriter(&b)
	tw := tar.NewWriter(gz)
	for _, name := range []string{"module-state/", "module-state/whitelist.txt", "adguard-home/admin.auth", "adguard-home/settings.conf", "adguard-home/bin/AdGuardHome.yaml"} {
		typ := byte(tar.TypeReg)
		if name == "module-state/" {
			typ = tar.TypeDir
		}
		if err := tw.WriteHeader(&tar.Header{Name: name, Typeflag: typ, Mode: 0600}); err != nil {
			t.Fatal(err)
		}
	}
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	if err := checkBackupArchive(bytes.NewReader(b.Bytes()), true); err != nil {
		t.Fatal(err)
	}
}

func TestBackupArchiveAcceptsDNSConfigSnapshot(t *testing.T) {
	var b bytes.Buffer
	gz := gzip.NewWriter(&b)
	tw := tar.NewWriter(gz)
	for _, name := range []string{"module-state/", "dns-core/admin.auth", "dns-core/settings.conf", "dns-core/abp-dns.json"} {
		typ := byte(tar.TypeReg)
		if name == "module-state/" {
			typ = tar.TypeDir
		}
		if err := tw.WriteHeader(&tar.Header{Name: name, Typeflag: typ, Mode: 0600}); err != nil {
			t.Fatal(err)
		}
	}
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	if err := checkBackupArchive(bytes.NewReader(b.Bytes()), true); err != nil {
		t.Fatal(err)
	}
}
