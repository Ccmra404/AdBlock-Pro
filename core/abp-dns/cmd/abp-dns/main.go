// Command abp-dns is the runnable entry point of the abp-dns core: it loads
// the JSON configuration, starts the filtering DNS server and exposes the
// local control API.
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"log"
	"net"
	"net/netip"
	"os"
	"os/signal"
	"path/filepath"
	"runtime/debug"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	// Android ships tzdata under /apex, not /usr/share/zoneinfo, so resolving
	// TZ (settings.conf sets Asia/Shanghai) fails and time falls back to UTC:
	// log lines looked eight hours old and the weekly counters rolled over at
	// 08:00 local. The embedded database makes the zone resolvable everywhere.
	_ "time/tzdata"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/api"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/apksig"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/server"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/sni"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/tproxy"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
)

const version = "0.1.0"

// logStatsSaveError reports a failed stats snapshot at most once an hour: the
// save runs every five minutes, so an unwritable path would otherwise spam the
// log forever while the counters silently never reach disk.
var statsSaveLogMu sync.Mutex
var statsSaveLoggedAt time.Time

func logStatsSaveError(err error) {
	statsSaveLogMu.Lock()
	defer statsSaveLogMu.Unlock()
	if time.Since(statsSaveLoggedAt) < time.Hour {
		return
	}
	statsSaveLoggedAt = time.Now()
	log.Printf("stats: cannot persist counters: %v (further failures are logged at most hourly)", err)
}

// warnUnresolvableTZ reports a TZ value the runtime cannot resolve. Without it
// Go silently falls back to UTC, which shifts log timestamps and the weekly
// statistics boundary without any hint in the log.
func warnUnresolvableTZ() {
	tz := os.Getenv("TZ")
	if tz == "" {
		return
	}
	loc, err := time.LoadLocation(tz)
	if err != nil {
		log.Printf("time: cannot resolve TZ=%q (%v); log timestamps and the weekly reset use %s", tz, err, time.Local)
		return
	}
	if loc.String() != tz {
		log.Printf("time: TZ=%q resolved to %q", tz, loc)
	}
}

func main() {
	warnUnresolvableTZ()
	if err := run(os.Args[1:]); err != nil {
		log.Fatalf("abp-dns: %v", err)
	}
}

type overrideFlags struct {
	listenUDP, listenTCP, listen6      string
	servers, fallback, mode, blockMode string
	cacheSize                          int
}

// applyOverrides persists the flags that belong to the stored configuration and
// returns the effective IPv6 listener. -listen6 is deliberately runtime-only:
// saving it would leave an IPv6 listener behind after the user disables IPv6
// DNS, even though abp-dns.json no longer enables it.
func applyOverrides(store *config.Store, o overrideFlags) (string, error) {
	if o.listenUDP != "" || o.listenTCP != "" || o.servers != "" || o.fallback != "" ||
		o.mode != "" || o.cacheSize >= 0 || o.blockMode != "" {
		if err := store.Update(func(c *config.Config) error {
			if o.listenUDP != "" {
				c.DNS.ListenUDP = o.listenUDP
			}
			if o.listenTCP != "" {
				c.DNS.ListenTCP = o.listenTCP
			}
			if o.servers != "" {
				c.DNS.Upstream = splitList(o.servers)
			}
			if o.fallback != "" {
				c.DNS.Fallback = splitList(o.fallback)
			}
			if o.mode != "" {
				c.DNS.UpstreamMode = o.mode
			}
			if o.cacheSize == 0 {
				c.DNS.CacheSize = -1 // disable caching
			} else if o.cacheSize > 0 {
				c.DNS.CacheSize = o.cacheSize
			}
			if o.blockMode != "" {
				c.DNS.BlockMode = o.blockMode
			}
			return nil
		}); err != nil {
			return "", fmt.Errorf("apply command line overrides: %w", err)
		}
	}
	listen6 := store.Snapshot().DNS.Listen6
	if o.listen6 != "" {
		listen6 = o.listen6
	}
	return listen6, nil
}

func run(args []string) error {
	// Android's lmkd kills the whole root namespace when the resolver grows
	// without bound. Cap the Go heap at 64 MiB unless the environment already
	// carries an explicit GOMEMLIMIT (for example during debugging).
	if os.Getenv("GOMEMLIMIT") == "" {
		debug.SetMemoryLimit(64 << 20)
		log.Printf("memory limit set to 64 MiB (GOMEMLIMIT unset)")
	}

	fs := flag.NewFlagSet("abp-dns", flag.ContinueOnError)
	fs.SetOutput(os.Stderr)

	var (
		showVersion = fs.Bool("version", false, "print version and exit")
		configPath  = fs.String("config", config.DefaultConfigPath, "JSON configuration file")
		controlAddr = fs.String("control-listen", "", "control API listen address (default from config or 127.0.0.1:3000)")
		controlUnix = fs.String("control-unix", "", "optional Unix domain socket for the control API (SO_PEERCRED, no Basic Auth; runtime only)")
		authFile    = fs.String("auth-file", api.DefaultAuthFile, "Basic Auth credentials file (user:password)")
		devNoAuth   = fs.Bool("dev-no-auth", false, "disable control API authentication (development only)")
		appListen   = fs.String("app-listen", "", "optional loopback listen address for the app control API (empty disables)")
		appSigners  = fs.String("app-signers", api.DefaultAppSignersFile, "trusted APK signer fingerprint allow-list for the app control API")
		apkFinger   = fs.String("apk-fingerprint", "", "print the signer certificate SHA-256 of an APK and exit")

		checkConfig  = fs.Bool("check-config", false, "validate the configuration and exit")
		migrateMode  = fs.Bool("migrate-legacy", false, "create the first configuration, migrating legacy AdGuard Home files")
		legacyYAML   = fs.String("legacy-yaml", "", "legacy AdGuardHome.yaml to migrate (optional)")
		legacyCache  = fs.String("legacy-cache", "", "directory holding legacy <id>.txt rule caches")
		seedDefaults = fs.Bool("seed-defaults", false, "register the bundled default filter lists")
		cacheDir     = fs.String("cache-dir", "", "override the rule cache directory")
		cacheOut     = fs.String("cache-out", "", "write migrated rule caches here instead of the configured cache directory")

		listenUDP = fs.String("listen", "", "override UDP listen address")
		listenTCP = fs.String("listen-tcp", "", "override TCP listen address")
		listen6   = fs.String("listen6", "", "optional IPv6 UDP/TCP listen address (e.g. [::1]:5591)")
		servers   = fs.String("upstream", "", "override comma-separated upstreams")
		fallback  = fs.String("fallback", "", "override comma-separated fallback upstreams")
		mode      = fs.String("mode", "", "override upstream mode: load_balance|parallel|fastest_addr")
		cacheSize = fs.Int("cache-size", -1, "override upstream response cache entries (0 disables)")
		blockMode = fs.String("block-mode", "", "override block response: ip|nxdomain|refused")
		perApp    = fs.Bool("per-app-tproxy", false, "recover the querying app UID via NETLINK_SOCK_DIAG (per-app TPROXY mode)")

		tproxyListen  = fs.String("tproxy-listen", "", "serve transparent UDP/TCP DNS on this address and install per-app TPROXY policy rules (Linux only)")
		tproxyExclude = fs.String("tproxy-exclude-uids", "", "comma-separated UIDs excluded from per-app TPROXY policy rules")
		tproxyTable   = fs.Uint("tproxy-table", tproxy.DefaultRouteTable, "policy routing table for per-app TPROXY")
		tproxyPref     = fs.Uint("tproxy-pref", tproxy.DefaultRulePriority, "policy routing rule priority for per-app TPROXY")
		tproxyMark     = fs.Uint("tproxy-mark", tproxy.DefaultBypassMark, "fwmark mask that keeps the resolver's own sockets out of per-app TPROXY")
		tproxyListen6  = fs.String("tproxy-listen6", "", "optional IPv6 transparent TPROXY listen address (e.g. [::1]:5592, or off)")

		probeNetlink  = fs.Bool("probe-netlink-rule", false, "add and immediately delete one dummy policy rule to test kernel FRA_DPORT_RANGE support, then exit")
		probeNetlink6 = fs.Bool("probe-netlink-rule6", false, "add and immediately delete one dummy IPv6 policy rule to test kernel FRA_DPORT_RANGE support, then exit")
	)
	if err := fs.Parse(args); err != nil {
		return err
	}
	if *showVersion {
		fmt.Printf("abp-dns %s\n", version)
		return nil
	}
	if *apkFinger != "" {
		fingerprint, err := apksig.CertSHA256(*apkFinger)
		if err != nil {
			return fmt.Errorf("apk fingerprint: %w", err)
		}
		fmt.Println(fingerprint)
		return nil
	}
	if *probeNetlink {
		// The probe needs neither a configuration file nor the control API:
		// scripts run it to decide whether TPROXY can be offered at all.
		if err := tproxy.ProbeRule(); err != nil {
			return fmt.Errorf("netlink policy rule probe: %w", err)
		}
		fmt.Println("netlink policy rule probe ok")
		return nil
	}
	if *probeNetlink6 {
		if err := tproxy.ProbeRule6(); err != nil {
			return fmt.Errorf("netlink ipv6 policy rule probe: %w", err)
		}
		fmt.Println("netlink ipv6 policy rule probe ok")
		return nil
	}
	if *checkConfig {
		return runCheckConfig(*configPath, *listenUDP)
	}
	if *migrateMode {
		return migrateLegacy(migrateOptions{
			configPath:   *configPath,
			cacheDir:     *cacheDir,
			cacheOut:     *cacheOut,
			listenUDP:    *listenUDP,
			controlAddr:  *controlAddr,
			legacyYAML:   *legacyYAML,
			legacyCache:  *legacyCache,
			seedDefaults: *seedDefaults,
		})
	}

	store, err := config.Open(*configPath, nil)
	if err != nil {
		return err
	}

	// Per-app TPROXY is active as soon as the transparent listener is
	// configured; -per-app-tproxy remains the UID-lookup-only switch.
	perAppMode := *perApp || *tproxyListen != ""
	// The resolver's own upstream sockets are marked so the FRA_FWMARK=0 /
	// FRA_FWMASK=bypass rule keeps them out of per-app intercept. The mark is
	// only meaningful when the transparent listener is active.
	bypassMark := 0
	if *tproxyListen != "" {
		bypassMark = int(*tproxyMark)
	}
	var ruleCfg tproxy.RuleConfig
	var ruleRanges []tproxy.UIDRange
	if *tproxyListen != "" {
		excluded, err := parseUIDList(*tproxyExclude)
		if err != nil {
			return err
		}
		ruleCfg = tproxy.RuleConfig{
			Priority:   uint32(*tproxyPref),
			Table:      uint32(*tproxyTable),
			BypassMark: uint32(*tproxyMark),
		}
		ruleRanges = tproxy.BuildUIDRanges(nil, false, tproxy.DefaultMinUID, tproxy.DefaultMaxUID,
			tproxyExemptRanges(excluded, os.Getuid()))
	}

	listen6Runtime, err := applyOverrides(store, overrideFlags{
		listenUDP: *listenUDP, listenTCP: *listenTCP, listen6: *listen6,
		servers: *servers, fallback: *fallback, mode: *mode,
		cacheSize: *cacheSize, blockMode: *blockMode,
	})
	if err != nil {
		return err
	}

	cfg := store.Snapshot()

	client, err := newUpstreamClient(cfg.DNS, bypassMark)
	if err != nil {
		return err
	}
	var clientPtr atomic.Pointer[upstream.Client]
	clientPtr.Store(client)
	cacheSnapshotPath := filepath.Join(filepath.Dir(*configPath), "warm-cache.bin")
	if n := client.LoadCache(cacheSnapshotPath); n > 0 {
		log.Printf("dns cache: restored %d warm entries from snapshot", n)
	}

	qlog := querylog.New(cfg.QueryLog.Size)
	qlog.Configure(querylog.Settings{
		Enabled:           cfg.QueryLog.Enabled,
		AnonymizeClientIP: cfg.QueryLog.AnonymizeClientIP,
		Ignored:           cfg.QueryLog.Ignored,
	})
	statsPath := filepath.Join(filepath.Dir(*configPath), "stats.json")
	_ = qlog.LoadStats(statsPath)
	var cacheSnapshotMu sync.Mutex
	saveCacheSnapshot := func() {
		cacheSnapshotMu.Lock()
		defer cacheSnapshotMu.Unlock()
		if cur := clientPtr.Load(); cur != nil {
			_ = cur.SaveCache(cacheSnapshotPath)
		}
	}
	removeCacheSnapshot := func() {
		cacheSnapshotMu.Lock()
		_ = os.Remove(cacheSnapshotPath)
		cacheSnapshotMu.Unlock()
	}

	statsDone := make(chan struct{})
	defer func() {
		close(statsDone)
		if err := qlog.SaveStats(statsPath); err != nil {
			logStatsSaveError(err)
		}
	}()
	go func() {
		ticker := time.NewTicker(5 * time.Minute)
		defer ticker.Stop()
		for {
			select {
			case <-statsDone:
				return
			case <-ticker.C:
				if err := qlog.SaveStats(statsPath); err != nil {
					logStatsSaveError(err)
				}
				saveCacheSnapshot()
			}
		}
	}()

	// The observe-only SNI sniffer stays idle until the control API enables it:
	// no NFQUEUE socket exists at startup and every observed packet is
	// accepted untouched.
	sniObserver := sni.NewObserver(func(domain string, uid int) {
		qlog.Add(querylog.Entry{
			Time:      time.Now(),
			QName:     domain,
			QType:     dns.TypeHTTPS,
			ClientUID: uid,
			Verdict:   querylog.VerdictAllowed,
			Source:    "sni",
		})
	})

	// Optional zero-MitM SNI/QUIC anti-bypass enforcer (default OFF, started
	// only via /api/v1/sni-block). Evaluates the live rule engine directly (zero
	// Config deep-clone per packet), honoring FilteringEnabled (Engine() == nil),
	// allowlists, $badfilter, $dnsrewrite overrides, and per-app UID rules.
	sniBlocker := sni.NewEnforcer(func(domain string, uid int, proto sni.Proto, ipv6 bool) bool {
		engine := store.Engine()
		if engine == nil {
			return false
		}
		var uid32 uint32
		if uid > 0 {
			uid32 = uint32(uid)
		}
		qtype := dns.TypeA
		if ipv6 {
			qtype = dns.TypeAAAA
		}
		res := engine.MatchForUID(uid32, domain, qtype)
		rw := engine.MatchRewriteForUID(uid32, domain, qtype)
		blocked := false
		var blockRule, blockListID string
		switch {
		case rw.Matched && (rw.Rcode != dns.RcodeSuccess || rw.NoData) && res.Verdict != rules.VerdictAllow:
			blocked = true
			blockRule = rw.Rule
			blockListID = rw.ListID
		case rw.Matched && rw.OverridesBlock(res):
			blocked = false
		case res.Verdict == rules.VerdictBlock:
			blocked = true
			blockRule = res.Rule
			blockListID = res.ListID
		}
		if !blocked {
			if sniObserver.Running() {
				qlog.Add(querylog.Entry{
					Time:      time.Now(),
					QName:     domain,
					QType:     dns.TypeHTTPS,
					ClientUID: int(uid32),
					Proto:     proto.String(),
					Verdict:   querylog.VerdictAllowed,
					Source:    "sni",
				})
			}
			return false
		}
		qlog.Add(querylog.Entry{
			Time:      time.Now(),
			QName:     domain,
			QType:     dns.TypeHTTPS,
			ClientUID: int(uid32),
			Proto:     proto.String(),
			Verdict:   querylog.VerdictBlocked,
			Rule:      blockRule,
			ListID:    blockListID,
			Source:    "sni_block",
		})
		log.Printf("sni blocked domain=%s proto=%s uid=%d rule=%q list=%s", domain, proto.String(), uid32, blockRule, blockListID)
		return true
	}, sni.DefaultBlockMark)

	bm, err := blockModeFrom(cfg.DNS.BlockMode)
	if err != nil {
		return err
	}
	aaaaPolicy, err := aaaaPolicyFrom(cfg.DNS.AAAAPolicy)
	if err != nil {
		return err
	}

	tproxy6Addr := strings.TrimSpace(*tproxyListen6)
	if tproxy6Addr == "off" || tproxy6Addr == "false" {
		tproxy6Addr = ""
	} else if tproxy6Addr == "" && *tproxyListen != "" {
		if _, port, splitErr := net.SplitHostPort(*tproxyListen); splitErr == nil && port != "" {
			tproxy6Addr = net.JoinHostPort("::1", port)
		}
	}

	srv, err := server.New(server.Config{
		ListenUDP:      cfg.DNS.ListenUDP,
		ListenTCP:      cfg.DNS.ListenTCP,
		Listen6:        listen6Runtime,
		TPROXYListen:   *tproxyListen,
		TPROXYListen6:  tproxy6Addr,
		BlockDoHCanary: cfg.DNS.BlockDoHCanary,
		Upstream:       client,
		Engine:         store.Engine(),
		BlockMode:      bm,
		AAAAPolicy:     aaaaPolicy,
		StormBlockTTL:  10,
		IsRetryStorm: func(uid uint32, domain string) bool {
			return qlog.IsRetryStorm(time.Now(), int(uid), domain)
		},
		PerAppMode:     perAppMode,
		ClientUID:      clientUIDLookup(perAppMode),
		OnQuery: func(ev server.QueryEvent) {
			verdict := querylog.VerdictAllowed
			if ev.Blocked {
				verdict = querylog.VerdictBlocked
			}
			qlog.Add(querylog.Entry{
				Time:       ev.Time,
				QName:      ev.QName,
				QType:      ev.QType,
				ClientIP:   ev.ClientIP,
				ClientUID:  clientUIDInt(ev.ClientUID),
				Proto:      ev.Proto,
				Verdict:    verdict,
				Rule:       ev.Rule,
				ListID:     ev.ListID,
				CNAME:      ev.CNAME,
				RCode:      ev.RCode,
				DurationMS: ev.Duration.Milliseconds(),
				Upstream:   ev.Upstream,
			})
			if ev.Blocked {
				log.Printf("blocked qname=%s type=%s rule=%q list=%s cname=%s", ev.QName, typeName(ev.QType), ev.Rule, ev.ListID, ev.CNAME)
			}
		},
	})
	if err != nil {
		client.Close()
		return err
	}
	if err := srv.Start(); err != nil {
		client.Close()
		return err
	}
	// Any later configuration change now hot-swaps the engine atomically.
	store.SetEngineSink(srv.SetEngine)

	// reloadRules re-reads abp-dns.json and the filter files from disk, swaps
	// the compiled engine atomically and drops stale cached answers. On a
	// compile failure the previous engine keeps serving.
	reloadRules := func() (int, error) {
		count, err := store.Reload()
		if err != nil {
			return 0, err
		}
		if c := clientPtr.Load(); c != nil {
			c.ClearCache()
		}
		removeCacheSnapshot()
		return count, nil
	}
	networkReset := func() {
		if c := clientPtr.Load(); c != nil {
			c.ResetNetwork()
		}
		removeCacheSnapshot()
	}

	listen := *controlAddr
	if listen == "" {
		listen = cfg.ControlListen
	}
	allowNoAuth := *devNoAuth
	if allowNoAuth {
		log.Printf("warning: control API authentication disabled (-dev-no-auth)")
	} else if *authFile == "" {
		_ = srv.Shutdown(context.Background())
		client.Close()
		return errors.New("control API requires -auth-file (or explicit -dev-no-auth for development)")
	} else if _, err := os.Stat(*authFile); err != nil {
		_ = srv.Shutdown(context.Background())
		client.Close()
		return fmt.Errorf("read auth file: %w", err)
	}

	var ruleMu sync.Mutex
	rulesInstalled := false
	rules6Installed := false
	var updateTPROXYExcludeUIDs func([]uint32) error
	if *tproxyListen != "" {
		updateTPROXYExcludeUIDs = func(uids []uint32) error {
			nextRanges := tproxy.BuildUIDRanges(nil, false, tproxy.DefaultMinUID, tproxy.DefaultMaxUID,
				tproxyExemptRanges(uids, os.Getuid()))
			ruleMu.Lock()
			defer ruleMu.Unlock()
			if !rulesInstalled {
				if err := tproxy.CleanupPriority(ruleCfg.Priority); err != nil {
					log.Printf("per-app tproxy: stale policy rule cleanup failed: %v", err)
				}
				if err := tproxy.InstallRules(ruleCfg, nextRanges); err != nil {
					_ = tproxy.RemoveRules(ruleCfg, nextRanges)
					return err
				}
				if srv.TPROXY6Active() && !rules6Installed {
					_ = tproxy.CleanupPriority6(ruleCfg.Priority)
					if err := tproxy.InstallRules6(ruleCfg, nextRanges); err != nil {
						log.Printf("per-app tproxy ipv6 unavailable: %v", err)
						_ = tproxy.RemoveRules6(ruleCfg, nextRanges)
					} else {
						rules6Installed = true
					}
				}
				ruleRanges = nextRanges
				rulesInstalled = true
				log.Printf("per-app tproxy: installed %d UID range(s) (excluded=%d) via pref=%d table=%d",
					len(nextRanges), len(uids), ruleCfg.Priority, ruleCfg.Table)
				return nil
			}
			toAdd, toDel := diffUIDRanges(nextRanges, ruleRanges)
			if len(toAdd) > 0 {
				if err := tproxy.InstallRules(ruleCfg, toAdd); err != nil {
					_ = tproxy.RemoveRules(ruleCfg, toAdd)
					return err
				}
			}
			if len(toDel) > 0 {
				if err := tproxy.RemoveRules(ruleCfg, toDel); err != nil {
					_ = tproxy.InstallRules(ruleCfg, toDel)
					_ = tproxy.RemoveRules(ruleCfg, toAdd)
					return err
				}
			}
			if rules6Installed {
				if len(toAdd) > 0 {
					_ = tproxy.InstallRules6(ruleCfg, toAdd)
				}
				if len(toDel) > 0 {
					_ = tproxy.RemoveRules6(ruleCfg, toDel)
				}
			}
			ruleRanges = nextRanges
			log.Printf("per-app tproxy: updated %d UID range(s) (excluded=%d, +%d/-%d) via pref=%d table=%d",
				len(nextRanges), len(uids), len(toAdd), len(toDel), ruleCfg.Priority, ruleCfg.Table)
			return nil
		}
	}

	control, err := api.New(api.Options{
		Listen:         listen,
		UnixSocket:     *controlUnix,
		AuthFile:       *authFile,
		AllowNoAuth:    allowNoAuth,
		AppListen:      *appListen,
		AppSignersFile: *appSigners,
		Store:          store,
		QueryLog:       qlog,
		Version:        version,
		ApplyDNS: func(d config.DNS) error {
			next, err := newUpstreamClient(d, bypassMark)
			if err != nil {
				return err
			}
			old := clientPtr.Swap(next)
			srv.SetUpstream(next)
			removeCacheSnapshot()
			if old != nil {
				old.ClearCache()
				time.AfterFunc(30*time.Second, func() { _ = old.Close() })
			}
			return nil
		},
		CacheLen: func() int {
			if c := clientPtr.Load(); c != nil {
				return c.CacheLen()
			}
			return 0
		},
		ClearCache: func() {
			if c := clientPtr.Load(); c != nil {
				c.ClearCache()
			}
			removeCacheSnapshot()
		},
		UpstreamHealth: func() []upstream.EndpointHealth {
			if c := clientPtr.Load(); c != nil {
				return c.Health()
			}
			return nil
		},
		Reload:       reloadRules,
		NetworkReset: networkReset,
		StatsReset: func() error {
			return qlog.ResetStats(statsPath)
		},
		SNIStart: func(queue int) error {
			if err := sniObserver.Start(uint16(queue)); err != nil {
				return err
			}
			log.Printf("sni observe: watching NFQUEUE %d (observe-only)", queue)
			return nil
		},
		SNIStop: func() error {
			if err := sniObserver.Stop(); err != nil {
				return err
			}
			log.Printf("sni observe: stopped")
			return nil
		},
		SNIStatus: func() (bool, int) {
			return sniObserver.Running(), int(sniObserver.Queue())
		},
		SNIBlockStart: func(queue int) error {
			if err := sniBlocker.Start(uint16(queue)); err != nil {
				return err
			}
			log.Printf("sni block: enforcing TCP/QUIC SNI on NFQUEUE %d (mark=%#x)", queue, sni.DefaultBlockMark)
			return nil
		},
		SNIBlockStop: func() error {
			if err := sniBlocker.Stop(); err != nil {
				return err
			}
			log.Printf("sni block: stopped")
			return nil
		},
		SNIBlockStatus: func() (bool, int, api.SNIBlockStats) {
			st := sniBlocker.Stats()
			return sniBlocker.Running(), int(sniBlocker.Queue()), api.SNIBlockStats{
				Inspected:   st.Inspected,
				BlockedTCP:  st.BlockedTCP,
				BlockedQUIC: st.BlockedQUIC,
			}
		},
		UpdateTPROXYExcludeUIDs: updateTPROXYExcludeUIDs,
		TestTimeout:             3 * time.Second,
	})
	if err != nil {
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		_ = srv.Shutdown(shutdownCtx)
		cancel()
		client.Close()
		return err
	}
	if err := control.Start(); err != nil {
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		_ = srv.Shutdown(shutdownCtx)
		cancel()
		client.Close()
		return err
	}

	log.Printf("abp-dns %s listening udp=%s tcp=%s mode=%s rules=%d", version, srv.UDPAddr(), srv.TCPAddr(), cfg.DNS.UpstreamMode, store.RuleCount())
	if udp6, tcp6 := srv.IPv6Addrs(); udp6 != nil {
		log.Printf("abp-dns ipv6 listener udp=%s tcp=%s", udp6, tcp6)
	}
	log.Printf("control API listening on %s", control.Addr())
	if *controlUnix != "" {
		log.Printf("control API unix socket %s", *controlUnix)
	}
	if appAddr := control.AppAddr(); appAddr != nil {
		log.Printf("app control API listening on %s", appAddr)
	}

	// Install the policy rules only after the resolver is fully listening.
	// A failure is not fatal: without rules the kernel falls through to the
	// system table, so DNS keeps working (fail-open) until a later restart.
	if *tproxyListen != "" {
		ruleMu.Lock()
		if err := tproxy.CleanupPriority(ruleCfg.Priority); err != nil {
			log.Printf("per-app tproxy: stale policy rule cleanup failed: %v", err)
		}
		if err := tproxy.InstallRules(ruleCfg, ruleRanges); err != nil {
			log.Printf("per-app tproxy: policy rules unavailable, DNS stays on the system table: %v", err)
			_ = tproxy.RemoveRules(ruleCfg, ruleRanges)
		} else {
			rulesInstalled = true
			log.Printf("per-app tproxy: %d UID range(s) routed via pref=%d table=%d bypass-mark=%#x listen=%s",
				len(ruleRanges), ruleCfg.Priority, ruleCfg.Table, ruleCfg.BypassMark, *tproxyListen)
		}
		if srv.TPROXY6Active() {
			_ = tproxy.CleanupPriority6(ruleCfg.Priority)
			if err := tproxy.InstallRules6(ruleCfg, ruleRanges); err != nil {
				log.Printf("per-app tproxy ipv6 unavailable: %v", err)
				_ = tproxy.RemoveRules6(ruleCfg, ruleRanges)
			} else {
				rules6Installed = true
				log.Printf("per-app tproxy ipv6: %d UID range(s) routed via pref=%d table=%d listen=%s",
					len(ruleRanges), ruleCfg.Priority, ruleCfg.Table, tproxy6Addr)
			}
		}
		ruleMu.Unlock()
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	// SIGHUP reloads rules from disk, SIGUSR1 re-arms the upstream client after
	// a network switch. Both run off the query path so the resolver keeps
	// answering while they work. The platform helper is a no-op on hosts that
	// cannot deliver these signals (for example Windows).
	reloadCh := make(chan os.Signal, 1)
	notifyReloadSignals(reloadCh)
	defer signal.Stop(reloadCh)
	go func() {
		for {
			select {
			case <-ctx.Done():
				return
			case sig := <-reloadCh:
				switch reloadSignalKind(sig) {
				case "reload":
					start := time.Now()
					count, err := reloadRules()
					if err != nil {
						log.Printf("SIGHUP reload failed, keeping previous rules: %v", err)
					} else {
						log.Printf("SIGHUP reload completed rules=%d duration=%s", count, time.Since(start))
					}
				case "network-reset":
					networkReset()
					log.Printf("SIGUSR1 network reset: upstream pools and cache generation refreshed")
				}
			}
		}
	}()

	<-ctx.Done()

	log.Printf("shutting down")
	apiCtx, cancelAPI := context.WithTimeout(context.Background(), 3*time.Second)
	apiErr := control.Shutdown(apiCtx)
	cancelAPI()
	sniErr := sniObserver.Stop()
	sniBlockErr := sniBlocker.Stop()
	dnsCtx, cancelDNS := context.WithTimeout(context.Background(), 2*time.Second)
	dnsErr := srv.Shutdown(dnsCtx)
	cancelDNS()
	if cur := clientPtr.Load(); cur != nil {
		saveCacheSnapshot()
		_ = cur.Close()
	}
	// Remove per-app policy rules on shutdown; table 236 routes to lo, so no
	// dummy TUN interface needs to be allocated or torn down.
	if *tproxyListen != "" {
		ruleMu.Lock()
		var ruleErr error
		if rulesInstalled {
			ruleErr = tproxy.RemoveRules(ruleCfg, ruleRanges)
		}
		if rules6Installed {
			if err6 := tproxy.RemoveRules6(ruleCfg, ruleRanges); err6 != nil && ruleErr == nil {
				ruleErr = err6
			}
		}
		ruleMu.Unlock()
		// A sweeper pass catches rules a killed previous run left behind.
		if err := tproxy.CleanupPriority(ruleCfg.Priority); err != nil && ruleErr == nil {
			ruleErr = err
		}
		if srv.TPROXY6Active() || rules6Installed {
			if err := tproxy.CleanupPriority6(ruleCfg.Priority); err != nil && ruleErr == nil {
				ruleErr = err
			}
		}
		if ruleErr != nil {
			log.Printf("per-app tproxy: policy rule removal failed: %v", ruleErr)
		}
	}
	return errors.Join(apiErr, dnsErr, sniErr, sniBlockErr)
}

func newUpstreamClient(d config.DNS, socketMark int) (*upstream.Client, error) {
	mode, err := upstream.ParseMode(d.UpstreamMode)
	if err != nil {
		return nil, err
	}
	cache := d.CacheSize
	if cache == 0 {
		cache = 4096
	}
	return upstream.New(upstream.Config{
		Mode:            mode,
		Servers:         d.Upstream,
		Fallback:        d.Fallback,
		Bootstrap:       d.Bootstrap,
		CacheSize:       cache,
		OptimisticCache: d.OptimisticCache,
		SocketMark:      socketMark,
	})
}

func blockModeFrom(raw string) (server.BlockMode, error) {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "", "ip":
		return server.BlockModeIP, nil
	case "nxdomain":
		return server.BlockModeNXDOMAIN, nil
	case "refused":
		return server.BlockModeRefused, nil
	default:
		return "", fmt.Errorf("unknown block mode %q", raw)
	}
}

func aaaaPolicyFrom(raw string) (server.AAAAPolicy, error) {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "", "off":
		return server.AAAAPolicyOff, nil
	case "ipv4_preferred":
		return server.AAAAPolicyIPv4Preferred, nil
	case "nodata_all":
		return server.AAAAPolicyNoDataAll, nil
	default:
		return "", fmt.Errorf("unknown aaaa policy %q", raw)
	}
}

// clientUIDLookup returns a query hook that recovers the real sending UID
// through NETLINK_SOCK_DIAG when per-app TPROXY is active. The lookup is a
// local kernel dump, never a network request.
func clientUIDLookup(enabled bool) func(client, local net.Addr) (uint32, bool) {
	if !enabled {
		return nil
	}
	return func(client, local net.Addr) (uint32, bool) {
		if client == nil || local == nil {
			return 0, false
		}
		src, err := netip.ParseAddrPort(client.String())
		if err != nil {
			return 0, false
		}
		dst, err := netip.ParseAddrPort(local.String())
		if err != nil {
			return 0, false
		}
		if src.Addr().Zone() != "" {
			src = netip.AddrPortFrom(src.Addr().WithZone(""), src.Port())
		}
		if dst.Addr().Zone() != "" {
			dst = netip.AddrPortFrom(dst.Addr().WithZone(""), dst.Port())
		}
		proto := "udp"
		if strings.HasPrefix(client.Network(), "tcp") {
			proto = "tcp"
		}
		uid, _, ok := tproxy.ClientUID(proto, src, dst)
		return uid, ok
	}
}

// clientUIDInt converts the optional owner UID into the integer stored in the
// query log. Android UIDs are non-negative and fit easily in an int; an unknown
// UID stays 0 so the JSON field is omitted.
func clientUIDInt(uid *uint32) int {
	if uid == nil {
		return 0
	}
	return int(*uid)
}

func splitList(s string) []string {
	if strings.TrimSpace(s) == "" {
		return nil
	}
	parts := strings.Split(s, ",")
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

// parseUIDList validates the -tproxy-exclude-uids value.
func parseUIDList(raw string) ([]uint32, error) {
	parts := splitList(raw)
	uids := make([]uint32, 0, len(parts))
	for _, part := range parts {
		value, err := strconv.ParseUint(part, 10, 32)
		if err != nil {
			return nil, fmt.Errorf("invalid UID %q in -tproxy-exclude-uids: %w", part, err)
		}
		if value == 0xFFFFFFFF {
			return nil, fmt.Errorf("invalid UID %q in -tproxy-exclude-uids: reserved for unowned sockets", part)
		}
		uids = append(uids, uint32(value))
	}
	return uids, nil
}

// diffUIDRanges computes the ranges to install and remove when transitioning
// from current to next without hitting EEXIST on unchanged ranges.
func diffUIDRanges(next, current []tproxy.UIDRange) (toAdd, toDel []tproxy.UIDRange) {
	curSet := make(map[tproxy.UIDRange]struct{}, len(current))
	for _, r := range current {
		curSet[r] = struct{}{}
	}
	nextSet := make(map[tproxy.UIDRange]struct{}, len(next))
	for _, r := range next {
		nextSet[r] = struct{}{}
		if _, ok := curSet[r]; !ok {
			toAdd = append(toAdd, r)
		}
	}
	for _, r := range current {
		if _, ok := nextSet[r]; !ok {
			toDel = append(toDel, r)
		}
	}
	return toAdd, toDel
}

// tproxyExemptRanges removes the resolver's own UID and every excluded UID
// from the intercepted range. own is -1 on platforms without POSIX UIDs.
func tproxyExemptRanges(uids []uint32, own int) []tproxy.UIDRange {
	exempt := make([]tproxy.UIDRange, 0, len(uids)+1)
	if own >= 0 {
		exempt = append(exempt, tproxy.UIDRange{Start: uint32(own), End: uint32(own)})
	}
	for _, uid := range uids {
		exempt = append(exempt, tproxy.UIDRange{Start: uid, End: uid})
	}
	return exempt
}

func typeName(t uint16) string {
	if name, ok := dns.TypeToString[t]; ok {
		return name
	}
	return fmt.Sprintf("TYPE%d", t)
}
