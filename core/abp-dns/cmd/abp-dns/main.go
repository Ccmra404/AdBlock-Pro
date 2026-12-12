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
	"runtime/debug"
	"strings"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/api"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/config"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/querylog"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/server"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/tproxy"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
)

const version = "0.1.0"

func main() {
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
	)
	if err := fs.Parse(args); err != nil {
		return err
	}
	if *showVersion {
		fmt.Printf("abp-dns %s\n", version)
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

	listen6Runtime, err := applyOverrides(store, overrideFlags{
		listenUDP: *listenUDP, listenTCP: *listenTCP, listen6: *listen6,
		servers: *servers, fallback: *fallback, mode: *mode,
		cacheSize: *cacheSize, blockMode: *blockMode,
	})
	if err != nil {
		return err
	}

	cfg := store.Snapshot()

	// Per-app mode holds an unread TUN device for fail-open: when this process
	// exits the kernel removes the interface (and any route through it), so a
	// crashed resolver cannot keep policy-routed DNS pointed at a dead socket.
	var tun *tproxy.TUN
	if *perApp {
		tun, err = tproxy.OpenTUN("")
		if err != nil {
			log.Printf("per-app mode: empty TUN unavailable: %v", err)
		} else {
			log.Printf("per-app mode: empty TUN %q held for fail-open", tun.Name())
		}
	}

	client, err := newUpstreamClient(cfg.DNS)
	if err != nil {
		return err
	}
	var clientPtr atomic.Pointer[upstream.Client]
	clientPtr.Store(client)

	qlog := querylog.New(cfg.QueryLog.Size)
	qlog.Configure(querylog.Settings{
		Enabled:           cfg.QueryLog.Enabled,
		AnonymizeClientIP: cfg.QueryLog.AnonymizeClientIP,
		Ignored:           cfg.QueryLog.Ignored,
	})

	bm, err := blockModeFrom(cfg.DNS.BlockMode)
	if err != nil {
		return err
	}

	srv, err := server.New(server.Config{
		ListenUDP:      cfg.DNS.ListenUDP,
		ListenTCP:      cfg.DNS.ListenTCP,
		Listen6:        listen6Runtime,
		BlockDoHCanary: cfg.DNS.BlockDoHCanary,
		Upstream:       client,
		Engine:         store.Engine(),
		BlockMode:      bm,
		PerAppMode:     *perApp,
		ClientUID:      clientUIDLookup(*perApp),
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

	control, err := api.New(api.Options{
		Listen:      listen,
		UnixSocket:  *controlUnix,
		AuthFile:    *authFile,
		AllowNoAuth: allowNoAuth,
		Store:       store,
		QueryLog:    qlog,
		Version:     version,
		ApplyDNS: func(d config.DNS) error {
			next, err := newUpstreamClient(d)
			if err != nil {
				return err
			}
			old := clientPtr.Swap(next)
			srv.SetUpstream(next)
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
		},
		TestTimeout: 3 * time.Second,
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

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	<-ctx.Done()

	log.Printf("shutting down")
	apiCtx, cancelAPI := context.WithTimeout(context.Background(), 3*time.Second)
	apiErr := control.Shutdown(apiCtx)
	cancelAPI()
	dnsCtx, cancelDNS := context.WithTimeout(context.Background(), 2*time.Second)
	dnsErr := srv.Shutdown(dnsCtx)
	cancelDNS()
	client.Close()
	if tun != nil {
		_ = tun.Close()
	}
	return errors.Join(apiErr, dnsErr)
}

func newUpstreamClient(d config.DNS) (*upstream.Client, error) {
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
		proto := "udp"
		if strings.HasPrefix(client.Network(), "tcp") {
			proto = "tcp"
		}
		uid, _, ok := tproxy.ClientUID(proto, src, dst)
		return uid, ok
	}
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

func typeName(t uint16) string {
	if name, ok := dns.TypeToString[t]; ok {
		return name
	}
	return fmt.Sprintf("TYPE%d", t)
}
