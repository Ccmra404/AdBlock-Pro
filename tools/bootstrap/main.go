package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"

	"github.com/Ccmra404/AdBlock-Pro/tools/bootstrap/internal/ai"
	"golang.org/x/crypto/bcrypt"
)

const initialConfig = `# Created on this device by AdBlock Pro. Do not upload this file.
# Start at schema 34; AdGuard Home v1.0.0 migrates it to schema 35.
schema_version: 34
http:
  address: 127.0.0.1:3000
users:
  - name: admin
    password: %s
dns:
  bind_hosts:
    - 127.0.0.1
  port: 5591
  protection_enabled: true
  upstream_dns:
    - 223.5.5.5
    - 119.29.29.29
  # Standalone Android installs have no default private PTR resolver on port 53.
  use_private_ptr_resolvers: false
  local_ptr_upstreams: []
filtering:
  protection_enabled: true
  filtering_enabled: true
  safe_fs_patterns:
    - /data/adb/adblockpro/bin/userfilters/*
filters:
  - enabled: true
    url: https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/lingeringsound/10007_auto/master/reward
    name: 10007 基础广告规则
    id: 10007
  - enabled: true
    url: https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt
    name: 秋风 AdGuard 全规则
    id: 1791638912
  - enabled: true
    url: /data/adb/adblockpro/bin/userfilters/adblock-pro-shared-app-rules.txt
    name: AdBlock Pro Shared App Rules
    id: 1791638914
  - enabled: true
    url: /data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt
    name: AdBlock Pro Personal Rules
    id: 1791638913
clients:
  runtime_sources:
    rdns: false
querylog:
  enabled: false
  file_enabled: false
  size_memory: 1000
  interval: 2160h
statistics:
  enabled: true
  interval: 24h
`

func main() {
	if len(os.Args) == 3 && os.Args[1] == "netproxy-status" {
		status, err := probeNetProxyStatus(os.Args[2])
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		fmt.Println(status)
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "net-reconcile" {
		if err := runNetReconcile(os.Args[2:], os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			if errors.Is(err, errReconcileUsage) {
				os.Exit(2)
			}
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "watchdog" {
		if err := runWatchdog(os.Args[2:], os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			if errors.Is(err, errWatchdogUsage) {
				os.Exit(2)
			}
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "vpn-probe" {
		if err := runVPNProbe(os.Args[2:], os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			if errors.Is(err, errVPNProbeUsage) {
				os.Exit(2)
			}
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "proxy-conflict" {
		if len(os.Args) > 3 || (len(os.Args) == 3 && os.Args[2] != "--json") {
			fmt.Fprintln(os.Stderr, "usage: adblock-bootstrap proxy-conflict [--json]")
			os.Exit(2)
		}
		res := probeProxyConflict()
		if len(os.Args) == 3 {
			enc, err := json.Marshal(res)
			if err != nil {
				fmt.Fprintln(os.Stderr, err)
				os.Exit(1)
			}
			fmt.Println(string(enc))
		} else {
			fmt.Println(res.Kind)
		}
		return
	}
	if len(os.Args) > 1 && os.Args[1] == "ai" {
		ai.Run(os.Args[2:])
		return
	}
	if len(os.Args) == 3 && os.Args[1] == "backup-check" {
		f, err := os.Open(os.Args[2])
		if err == nil {
			err = checkBackupArchive(f, true)
			f.Close()
		}
		if err != nil {
			fmt.Fprintln(os.Stderr, "invalid backup:", err)
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "querylog-update-body" {
		if err := writeQueryLogUpdate(os.Args[2:], os.Stdin, os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		return
	}
	if len(os.Args) == 2 && os.Args[1] == "dns-policy-read" {
		if err := readDNSPolicy(os.Stdin, os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "dns-policy-patch" {
		if err := patchDNSPolicy(os.Args[2:], os.Stdin, os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "querylog-config-patch" {
		if err := patchQueryLogConfig(os.Args[2:], os.Stdin, os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "app-rules-rebind" {
		if err := runAppRulesRebind(os.Args[2:], os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			if errors.Is(err, errAppRulesRebindUsage) {
				os.Exit(2)
			}
			os.Exit(1)
		}
		return
	}
	if len(os.Args) == 2 && os.Args[1] == "migrate-state" {
		if err := migrateProductionState(); err != nil {
			fmt.Fprintln(os.Stderr, "state migration failed:", err)
			os.Exit(1)
		}
		fmt.Fprintln(os.Stdout, "State directory migration complete.")
		return
	}
	if len(os.Args) == 2 && os.Args[1] == "prepare-downgrade" {
		if err := prepareProductionDowngrade(); err != nil {
			fmt.Fprintln(os.Stderr, "downgrade preparation failed:", err)
			os.Exit(1)
		}
		fmt.Fprintln(os.Stdout, "State directory is ready for downgrade.")
		return
	}
	if len(os.Args) == 2 && os.Args[1] == "filtering-check-status" {
		if _, err := readFilteringStatus(os.Stdin, "block"); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		return
	}
	if len(os.Args) == 2 && os.Args[1] == "filtering-enabled-count" {
		count, err := countEnabledFilteringEntries(os.Stdin)
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		fmt.Fprintln(os.Stdout, count)
		return
	}
	if len(os.Args) == 4 && os.Args[1] == "filtering-is-enabled" {
		if err := writeFilteringEnabled(os.Args[2:], os.Stdin, os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			if errors.Is(err, errFilterNotFound) {
				os.Exit(3)
			}
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "filtering-set-body" {
		if err := writeFilteringSetBody(os.Args[2:], os.Stdin, os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			if errors.Is(err, errFilterNotFound) {
				os.Exit(3)
			}
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "filtering-copy-body" {
		if err := writeFilteringCopyBody(os.Args[2:], os.Stdin, os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			if errors.Is(err, errFilterNotFound) {
				os.Exit(3)
			}
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "filtering-add-body" {
		if err := writeFilteringAddBody(os.Args[2:], os.Stdin, os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			if errors.Is(err, errFilterNotFound) {
				os.Exit(3)
			}
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "filtering-new-body" {
		if err := writeFilteringNewBody(os.Args[2:], os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "filtering-remove-body" {
		if err := writeFilteringRemoveBody(os.Args[2:], os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		return
	}
	if len(os.Args) >= 2 && os.Args[1] == "catalog-validate" {
		if err := runCatalogValidate(os.Stdin, os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		return
	}
	if len(os.Args) == 3 && os.Args[1] == "dns" {
		if err := runDNS(os.Args[2], os.Stdin, os.Stdout); err != nil {
			fmt.Fprintln(os.Stderr, err)
			if errors.Is(err, errDNSRollback) {
				os.Exit(3)
			}
			os.Exit(1)
		}
		return
	}
	if len(os.Args) != 3 {
		fmt.Fprintln(os.Stderr, "usage: adblock-bootstrap CONFIG_PATH AUTH_PATH")
		os.Exit(2)
	}
	if err := createConfig(os.Args[1], os.Args[2]); err != nil {
		fmt.Fprintln(os.Stderr, "initial configuration failed:", err)
		os.Exit(1)
	}
	fmt.Println("Local AdGuard Home configuration created on this device.")
}

func createConfig(configFile, authFile string) error {
	if _, err := os.Stat(configFile); err == nil {
		return errors.New("existing DNS configuration must not be overwritten")
	} else if !os.IsNotExist(err) {
		return err
	}
	if _, err := os.Stat(authFile); err == nil {
		return errors.New("existing API credentials must not be overwritten")
	} else if !os.IsNotExist(err) {
		return err
	}

	password, err := generatePassword()
	if err != nil {
		return err
	}
	hash, err := bcrypt.GenerateFromPassword([]byte(password), bcrypt.DefaultCost)
	if err != nil {
		return err
	}
	for _, dir := range []string{filepath.Dir(configFile), filepath.Dir(authFile)} {
		if err := os.MkdirAll(dir, 0700); err != nil {
			return err
		}
	}
	// Write both files with private permissions. Nothing secret is printed.
	if err := writeExclusive(configFile, []byte(fmt.Sprintf(initialConfig, string(hash)))); err != nil {
		return err
	}
	if err := writeExclusive(authFile, []byte("admin:"+password+"\n")); err != nil {
		_ = os.Remove(configFile)
		return err
	}
	return nil
}

// generatePassword returns 48 hex characters (24 bytes of entropy) so a fresh
// install never ships a guessable default credential.
func generatePassword() (string, error) {
	buf := make([]byte, 24)
	if _, err := rand.Read(buf); err != nil {
		return "", err
	}
	return hex.EncodeToString(buf), nil
}

func writeExclusive(path string, value []byte) error {
	file, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if err != nil {
		return err
	}
	if _, err := file.Write(value); err != nil {
		_ = file.Close()
		_ = os.Remove(path)
		return err
	}
	if err := file.Close(); err != nil {
		_ = os.Remove(path)
		return err
	}
	return nil
}
