// Command abp-dns is the minimal runnable entry point of the abp-dns core.
package main

import (
	"context"
	"flag"
	"fmt"
	"log"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/server"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
)

const version = "0.1.0"

func main() {
	if err := run(os.Args[1:]); err != nil {
		log.Fatalf("abp-dns: %v", err)
	}
}

func run(args []string) error {
	fs := flag.NewFlagSet("abp-dns", flag.ContinueOnError)
	fs.SetOutput(os.Stderr)

	var (
		showVersion = fs.Bool("version", false, "print version and exit")
		listenUDP   = fs.String("listen", "127.0.0.1:5353", "UDP listen address")
		listenTCP   = fs.String("listen-tcp", "", "TCP listen address (default: same host and port as UDP)")
		servers     = fs.String("upstream", "223.5.5.5:53", "comma-separated upstreams (host, udp://, tcp://, tls://, https://)")
		fallback    = fs.String("fallback", "", "comma-separated fallback upstreams")
		mode        = fs.String("mode", "load_balance", "upstream mode: load_balance|parallel|fastest_addr")
		subRules    = fs.String("rules", "", "comma-separated subscription rule files")
		personal    = fs.String("personal-rules", "", "comma-separated personal rule files")
		cacheSize   = fs.Int("cache-size", 4096, "upstream response cache entries (0 disables)")
		blockMode   = fs.String("block-mode", "ip", "block response: ip|nxdomain")
	)
	if err := fs.Parse(args); err != nil {
		return err
	}
	if *showVersion {
		fmt.Printf("abp-dns %s\n", version)
		return nil
	}

	m, err := upstream.ParseMode(*mode)
	if err != nil {
		return err
	}

	engine := rules.New()
	loadRuleFiles(engine, *subRules, false)
	loadRuleFiles(engine, *personal, true)
	if engine.Len() > 0 {
		log.Printf("loaded %d rules", engine.Len())
	}

	cacheEntries := *cacheSize
	if cacheEntries <= 0 {
		cacheEntries = -1 // disable caching
	}
	client, err := upstream.New(upstream.Config{
		Mode:      m,
		Servers:   splitList(*servers),
		Fallback:  splitList(*fallback),
		CacheSize: cacheEntries,
	})
	if err != nil {
		return err
	}
	defer client.Close()

	bm := server.BlockModeIP
	switch strings.ToLower(strings.TrimSpace(*blockMode)) {
	case "ip", "":
	case "nxdomain":
		bm = server.BlockModeNXDOMAIN
	default:
		return fmt.Errorf("unknown block mode %q", *blockMode)
	}

	srv, err := server.New(server.Config{
		ListenUDP: *listenUDP,
		ListenTCP: *listenTCP,
		Upstream:  client,
		Engine:    engine,
		BlockMode: bm,
		OnQuery: func(ev server.QueryEvent) {
			if ev.Blocked {
				log.Printf("blocked qname=%s type=%s rule=%q list=%s cname=%s", ev.QName, typeName(ev.QType), ev.Rule, ev.ListID, ev.CNAME)
			}
		},
	})
	if err != nil {
		return err
	}
	if err := srv.Start(); err != nil {
		return err
	}
	log.Printf("abp-dns %s listening udp=%s tcp=%s mode=%s", version, srv.UDPAddr(), srv.TCPAddr(), m)

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	<-ctx.Done()

	log.Printf("shutting down")
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	return srv.Shutdown(shutdownCtx)
}

func loadRuleFiles(engine *rules.Engine, list string, personal bool) {
	for _, path := range splitList(list) {
		f, err := os.Open(path)
		if err != nil {
			log.Printf("rules: cannot open %s: %v", path, err)
			continue
		}
		stats, err := engine.LoadList(filepath.Base(path), personal, f)
		f.Close()
		if err != nil {
			log.Printf("rules: %s: %v", path, err)
			continue
		}
		log.Printf("rules: %s: lines=%d added=%d skipped=%d personal=%t", path, stats.Lines, stats.Added, stats.Skipped, personal)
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
