package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
)

const (
	defaultPackagesListPath = "/data/system/packages.list"
	maxPackagesListBytes    = 4 * 1024 * 1024
	androidPerUserRange     = 100000
)

var errAppRulesRebindUsage = errors.New("usage: adblock-bootstrap app-rules-rebind --config <path> [--packages-list <path>] [--json]")

type appRulesRebindResult struct {
	Status  string `json:"status"`
	Rebound int    `json:"rebound"`
	Removed int    `json:"removed"`
}

func runAppRulesRebind(args []string, stdout io.Writer) error {
	var configPath string
	packagesPath := defaultPackagesListPath
	asJSON := false

	for i := 0; i < len(args); i++ {
		switch args[i] {
		case "--config":
			if i+1 >= len(args) {
				return errAppRulesRebindUsage
			}
			i++
			configPath = args[i]
		case "--packages-list":
			if i+1 >= len(args) {
				return errAppRulesRebindUsage
			}
			i++
			packagesPath = args[i]
		case "--json":
			asJSON = true
		default:
			return errAppRulesRebindUsage
		}
	}
	if strings.TrimSpace(configPath) == "" {
		return errAppRulesRebindUsage
	}

	res, err := rebindAppRulesFile(configPath, packagesPath)
	if err != nil {
		return err
	}
	if asJSON {
		enc, err := json.Marshal(res)
		if err != nil {
			return err
		}
		_, err = fmt.Fprintln(stdout, string(enc))
		return err
	}
	_, err = fmt.Fprintf(stdout, "status=%s rebound=%d removed=%d\n", res.Status, res.Rebound, res.Removed)
	return err
}

func rebindAppRulesFile(configPath, packagesPath string) (appRulesRebindResult, error) {
	rawConfig, err := os.ReadFile(configPath)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return appRulesRebindResult{Status: "missing_config"}, nil
		}
		return appRulesRebindResult{}, err
	}
	top, err := decodeJSONObject(bytes.NewReader(rawConfig))
	if err != nil {
		return appRulesRebindResult{}, err
	}

	rawPkgs, hasPkgs := top["app_rule_packages"]
	if !hasPkgs || len(rawPkgs) == 0 || string(bytes.TrimSpace(rawPkgs)) == "null" {
		return appRulesRebindResult{Status: "unchanged"}, nil
	}
	var boundPkgs map[string]string
	if err := json.Unmarshal(rawPkgs, &boundPkgs); err != nil {
		return appRulesRebindResult{}, errors.New("invalid app_rule_packages object")
	}
	if len(boundPkgs) == 0 {
		return appRulesRebindResult{Status: "unchanged"}, nil
	}

	var appRules map[string][]string
	if rawRules, ok := top["app_rules"]; ok && len(rawRules) > 0 && string(bytes.TrimSpace(rawRules)) != "null" {
		if err := json.Unmarshal(rawRules, &appRules); err != nil {
			return appRulesRebindResult{}, errors.New("invalid app_rules object")
		}
	}

	installed, err := loadInstalledAppIDs(packagesPath)
	if err != nil || len(installed) == 0 {
		// Fail-safe: never drop user rules when Package Manager state is not yet readable.
		return appRulesRebindResult{Status: "skipped_packages_unavailable"}, nil
	}

	nextRules, nextPkgs, rebound, removed := computeReboundAppRules(appRules, boundPkgs, installed)
	if rebound == 0 && removed == 0 {
		return appRulesRebindResult{Status: "unchanged"}, nil
	}

	if len(nextRules) == 0 {
		delete(top, "app_rules")
	} else {
		enc, err := json.Marshal(nextRules)
		if err != nil {
			return appRulesRebindResult{}, err
		}
		top["app_rules"] = enc
	}
	if len(nextPkgs) == 0 {
		delete(top, "app_rule_packages")
	} else {
		enc, err := json.Marshal(nextPkgs)
		if err != nil {
			return appRulesRebindResult{}, err
		}
		top["app_rule_packages"] = enc
	}

	var out bytes.Buffer
	if err := encodePrettyJSON(&out, top); err != nil {
		return appRulesRebindResult{}, err
	}
	if err := writePrivateAtomic(configPath, out.Bytes()); err != nil {
		return appRulesRebindResult{}, err
	}
	return appRulesRebindResult{
		Status:  "updated",
		Rebound: rebound,
		Removed: removed,
	}, nil
}

func loadInstalledAppIDs(path string) (map[string]uint32, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()

	pkgs := make(map[string]uint32, 256)
	lr := &io.LimitedReader{R: f, N: maxPackagesListBytes + 1}
	scanner := bufio.NewScanner(lr)
	for scanner.Scan() {
		fields := strings.Fields(scanner.Text())
		if len(fields) < 2 {
			continue
		}
		pkg := fields[0]
		appID, err := strconv.ParseUint(fields[1], 10, 32)
		if err != nil || appID == 0 || appID >= androidPerUserRange {
			continue
		}
		pkgs[pkg] = uint32(appID)
	}
	if err := scanner.Err(); err != nil {
		return nil, err
	}
	if lr.N == 0 {
		return nil, fmt.Errorf("packages list exceeds %d bytes", maxPackagesListBytes)
	}
	return pkgs, nil
}

func resolveBoundUID(binding string, installed map[string]uint32) (uint32, bool) {
	userID := uint32(0)
	pkg := strings.TrimSpace(binding)
	if idx := strings.IndexByte(pkg, ':'); idx >= 0 {
		parsed, err := strconv.ParseUint(pkg[:idx], 10, 32)
		if err != nil || parsed > 21473 {
			return 0, false
		}
		userID = uint32(parsed)
		pkg = pkg[idx+1:]
	}
	appID, ok := installed[pkg]
	if !ok {
		return 0, false
	}
	return userID*androidPerUserRange + appID, true
}

func computeReboundAppRules(
	appRules map[string][]string,
	boundPkgs map[string]string,
	installed map[string]uint32,
) (map[string][]string, map[string]string, int, int) {
	nextRules := make(map[string][]string, len(appRules))
	nextPkgs := make(map[string]string, len(boundPkgs))
	rebound := 0
	removed := 0

	// Pass 1: keep unbound legacy rules and already-matching bound rules in place.
	for uidStr, lines := range appRules {
		pkgKey, isBound := boundPkgs[uidStr]
		if !isBound {
			nextRules[uidStr] = append([]string(nil), lines...)
			continue
		}
		newUID, ok := resolveBoundUID(pkgKey, installed)
		if ok && strconv.FormatUint(uint64(newUID), 10) == uidStr {
			nextRules[uidStr] = append([]string(nil), lines...)
			nextPkgs[uidStr] = pkgKey
		}
	}

	// Pass 2: deterministically migrate drifted UIDs and prune uninstalled/orphaned bindings.
	oldKeys := make([]string, 0, len(boundPkgs))
	for uidStr := range boundPkgs {
		oldKeys = append(oldKeys, uidStr)
	}
	sort.Strings(oldKeys)

	for _, uidStr := range oldKeys {
		pkgKey := boundPkgs[uidStr]
		lines, hasRules := appRules[uidStr]
		if !hasRules || len(lines) == 0 {
			// Prune dangling package binding with no matching app_rules entry.
			removed++
			continue
		}
		newUID, ok := resolveBoundUID(pkgKey, installed)
		if !ok {
			removed++
			continue
		}
		newKey := strconv.FormatUint(uint64(newUID), 10)
		if newKey == uidStr {
			continue
		}
		if _, occupied := nextRules[newKey]; occupied {
			// Target UID already has active rules (e.g., user recreated rules after reinstall).
			removed++
			continue
		}
		nextRules[newKey] = append([]string(nil), lines...)
		nextPkgs[newKey] = pkgKey
		rebound++
	}

	return nextRules, nextPkgs, rebound, removed
}

func writePrivateAtomic(path string, data []byte) error {
	dir := filepath.Dir(path)
	tmp, err := os.CreateTemp(dir, ".abp-rebind-*")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	defer os.Remove(tmpName)
	if err := tmp.Chmod(0o600); err != nil {
		tmp.Close()
		return err
	}
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmpName, path)
}
