// Package server implements the local UDP and TCP DNS listeners used by
// abp-dns. Queries are filtered by the rule engine and forwarded to the
// configured upstream. Responses whose CNAME chain resolves to a blocked
// domain are blocked as well.
package server

import (
	"context"
	"errors"
	"fmt"
	"net"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/miekg/dns"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/rules"
	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/upstream"
)

// BlockMode selects the response used for blocked queries.
type BlockMode string

const (
	// BlockModeIP answers A with 0.0.0.0 and AAAA with ::.
	BlockModeIP BlockMode = "ip"
	// BlockModeNXDOMAIN answers with NXDOMAIN.
	BlockModeNXDOMAIN BlockMode = "nxdomain"
)

// QueryEvent is passed to Config.OnQuery after a query has been handled.
type QueryEvent struct {
	Time     time.Time
	QName    string
	QType    uint16
	ClientIP string
	// Proto is the transport the query arrived on ("udp" or "tcp").
	Proto    string
	Verdict  rules.Verdict
	Blocked  bool
	Rule     string
	ListID   string
	CNAME    string
	RCode    int
	Duration time.Duration
	// Upstream describes the configured upstream that handled the query
	// (empty for blocked queries answered locally).
	Upstream string
}

// Config configures a Server.
type Config struct {
	// ListenUDP is the UDP listen address (default 127.0.0.1:53).
	ListenUDP string
	// ListenTCP is the TCP listen address. When empty the same host and port
	// as the UDP listener are used.
	ListenTCP string
	// Upstream handles forwarded queries. When nil, non-blocked queries get
	// SERVFAIL (useful for rule-only tests).
	Upstream *upstream.Client
	// Engine is the initial rule engine (may be nil).
	Engine *rules.Engine
	// BlockMode defaults to BlockModeIP.
	BlockMode BlockMode
	// BlockIPv4 is returned for blocked A queries (default 0.0.0.0).
	BlockIPv4 net.IP
	// BlockIPv6 is returned for blocked AAAA queries (default ::).
	BlockIPv6 net.IP
	// Timeout bounds one upstream lookup. Defaults to 5s.
	Timeout time.Duration
	// OnQuery is an optional logging hook. It is called synchronously before
	// the response is written so that every handled query is observed.
	OnQuery func(QueryEvent)
}

// Server is a DNS filtering server listening on UDP and TCP.
type Server struct {
	cfg      Config
	engine   atomic.Pointer[rules.Engine]
	upstream atomic.Pointer[upstream.Client]

	udpServer *dns.Server
	tcpServer *dns.Server
	udpConn   net.PacketConn
	tcpLn     net.Listener

	started      atomic.Bool
	done         chan struct{}
	shutdownOnce sync.Once
	wg           sync.WaitGroup
	errCh        chan error
}

// New validates cfg and returns a server. Call Start or ListenAndServe to
// bind the sockets.
func New(cfg Config) (*Server, error) {
	if cfg.ListenUDP == "" {
		cfg.ListenUDP = "127.0.0.1:53"
	}
	if cfg.BlockMode == "" {
		cfg.BlockMode = BlockModeIP
	}
	switch cfg.BlockMode {
	case BlockModeIP, BlockModeNXDOMAIN:
	default:
		return nil, fmt.Errorf("server: unknown block mode %q", cfg.BlockMode)
	}
	if cfg.BlockIPv4 == nil {
		cfg.BlockIPv4 = net.IPv4zero
	}
	if cfg.BlockIPv6 == nil {
		cfg.BlockIPv6 = net.IPv6zero
	}
	if cfg.Timeout <= 0 {
		cfg.Timeout = 5 * time.Second
	}

	s := &Server{cfg: cfg, done: make(chan struct{}), errCh: make(chan error, 2)}
	if cfg.Engine != nil {
		s.engine.Store(cfg.Engine)
	}
	if cfg.Upstream != nil {
		s.upstream.Store(cfg.Upstream)
	}
	return s, nil
}

// SetEngine atomically swaps the rule engine used for new queries.
func (s *Server) SetEngine(e *rules.Engine) {
	s.engine.Store(e)
}

// SetUpstream atomically swaps the upstream client used for new queries.
// In-flight lookups keep using the previous client.
func (s *Server) SetUpstream(c *upstream.Client) {
	s.upstream.Store(c)
}

func (s *Server) upstreamClient() *upstream.Client {
	if c := s.upstream.Load(); c != nil {
		return c
	}
	return s.cfg.Upstream
}

// Engine returns the currently installed rule engine (may be nil).
func (s *Server) Engine() *rules.Engine {
	return s.engine.Load()
}

// Start binds the UDP and TCP sockets and starts serving in the background.
func (s *Server) Start() error {
	if !s.started.CompareAndSwap(false, true) {
		return errors.New("server: already started")
	}
	// When the TCP address is derived from an ephemeral UDP port, the chosen
	// port may already be taken by an unrelated TCP listener. Retry with a
	// fresh ephemeral port in that case.
	autoPort := s.cfg.ListenTCP == "" && portIsZero(s.cfg.ListenUDP)
	var udpConn net.PacketConn
	var tcpLn net.Listener
	for attempt := 0; ; attempt++ {
		var err error
		udpConn, err = net.ListenPacket("udp", s.cfg.ListenUDP)
		if err != nil {
			s.started.Store(false)
			return fmt.Errorf("server: listen udp %s: %w", s.cfg.ListenUDP, err)
		}
		tcpAddr := s.cfg.ListenTCP
		if tcpAddr == "" {
			host, port, splitErr := net.SplitHostPort(udpConn.LocalAddr().String())
			if splitErr != nil {
				host, port = "127.0.0.1", "53"
			}
			tcpAddr = net.JoinHostPort(host, port)
		}
		tcpLn, err = net.Listen("tcp", tcpAddr)
		if err == nil {
			break
		}
		udpConn.Close()
		if autoPort && attempt < 8 {
			continue
		}
		s.started.Store(false)
		return fmt.Errorf("server: listen tcp %s: %w", tcpAddr, err)
	}

	s.udpConn = udpConn
	s.tcpLn = tcpLn
	s.udpServer = &dns.Server{PacketConn: udpConn, Net: "udp", Handler: s}
	s.tcpServer = &dns.Server{Listener: tcpLn, Net: "tcp", Handler: s}

	s.wg.Add(2)
	go func() {
		defer s.wg.Done()
		if err := s.udpServer.ActivateAndServe(); err != nil && !isClosedError(err) {
			s.reportError(fmt.Errorf("server: udp serve: %w", err))
		}
	}()
	go func() {
		defer s.wg.Done()
		if err := s.tcpServer.ActivateAndServe(); err != nil && !isClosedError(err) {
			s.reportError(fmt.Errorf("server: tcp serve: %w", err))
		}
	}()
	return nil
}

// ListenAndServe starts the server and blocks until Shutdown is called.
func (s *Server) ListenAndServe() error {
	if err := s.Start(); err != nil {
		return err
	}
	<-s.done
	s.wg.Wait()
	return nil
}

// Shutdown stops both listeners and waits for in-flight handlers.
func (s *Server) Shutdown(ctx context.Context) error {
	if s == nil || !s.started.Load() {
		return nil
	}
	var errs []error
	s.shutdownOnce.Do(func() {
		close(s.done)
		var mu sync.Mutex
		var wg sync.WaitGroup
		for _, srv := range []*dns.Server{s.udpServer, s.tcpServer} {
			if srv == nil {
				continue
			}
			wg.Add(1)
			go func(srv *dns.Server) {
				defer wg.Done()
				if err := srv.ShutdownContext(ctx); err != nil && !isNotStartedError(err) {
					mu.Lock()
					errs = append(errs, err)
					mu.Unlock()
				}
			}(srv)
		}
		wg.Wait()
		// ShutdownContext refuses to act when ActivateAndServe has not marked
		// the server as started yet. Close the sockets ourselves so that a
		// Shutdown immediately after Start cannot leave a listener behind.
		if s.udpConn != nil {
			_ = s.udpConn.Close()
		}
		if s.tcpLn != nil {
			_ = s.tcpLn.Close()
		}
		s.wg.Wait()
	})
	return errors.Join(errs...)
}

// UDPAddr returns the bound UDP address (nil before Start).
func (s *Server) UDPAddr() net.Addr {
	if s.udpConn == nil {
		return nil
	}
	return s.udpConn.LocalAddr()
}

// TCPAddr returns the bound TCP address (nil before Start).
func (s *Server) TCPAddr() net.Addr {
	if s.tcpLn == nil {
		return nil
	}
	return s.tcpLn.Addr()
}

// Errors reports asynchronous serve errors.
func (s *Server) Errors() <-chan error {
	return s.errCh
}

func (s *Server) reportError(err error) {
	select {
	case s.errCh <- err:
	default:
	}
}

// ServeDNS implements dns.Handler.
func (s *Server) ServeDNS(w dns.ResponseWriter, req *dns.Msg) {
	if req == nil || len(req.Question) == 0 {
		return
	}
	start := time.Now()
	q := req.Question[0]
	event := QueryEvent{
		Time:  start,
		QName: strings.TrimSuffix(q.Name, "."),
		QType: q.Qtype,
	}
	if addr := w.RemoteAddr(); addr != nil {
		if host, _, err := net.SplitHostPort(addr.String()); err == nil {
			event.ClientIP = host
		} else {
			event.ClientIP = addr.String()
		}
	}
	if local := w.LocalAddr(); local != nil {
		event.Proto = local.Network()
	}

	name := strings.ToLower(event.QName)
	engine := s.engine.Load()
	var match rules.Result
	if engine != nil {
		match = engine.Match(name, q.Qtype)
	}
	event.Verdict = match.Verdict
	event.Rule = match.Rule
	event.ListID = match.ListID

	upstreamClient := s.upstreamClient()
	var resp *dns.Msg
	switch {
	case match.Verdict == rules.VerdictBlock:
		event.Blocked = true
		resp = s.blockedResponse(req, q)
	case upstreamClient == nil:
		resp = new(dns.Msg)
		resp.SetRcode(req, dns.RcodeServerFailure)
	default:
		event.Upstream = upstreamClient.Describe()
		ctx, cancel := context.WithTimeout(context.Background(), s.cfg.Timeout)
		upstreamResp, err := upstreamClient.Exchange(ctx, req)
		cancel()
		switch {
		case err != nil || upstreamResp == nil:
			resp = new(dns.Msg)
			resp.SetRcode(req, dns.RcodeServerFailure)
		default:
			// An explicit allow rule for the question name bypasses filtering
			// of the whole response, including CNAME targets.
			if match.Verdict == rules.VerdictAllow {
				resp = upstreamResp
				break
			}
			if target := blockedCNAME(engine, upstreamResp, q); target != "" {
				event.Blocked = true
				event.CNAME = target
				resp = s.blockedResponse(req, q)
			} else {
				resp = upstreamResp
			}
		}
	}

	if resp != nil {
		event.RCode = resp.Rcode
	}
	event.Duration = time.Since(start)
	// Report before writing so that observers see every handled query even if
	// the client disconnects while reading the response.
	if s.cfg.OnQuery != nil {
		s.cfg.OnQuery(event)
	}
	if resp != nil {
		_ = w.WriteMsg(resp)
	}
}

func (s *Server) blockedResponse(req *dns.Msg, q dns.Question) *dns.Msg {
	m := new(dns.Msg)
	m.SetReply(req)
	m.Authoritative = true
	if s.cfg.BlockMode == BlockModeNXDOMAIN {
		m.Rcode = dns.RcodeNameError
		return m
	}
	const ttl = 60
	switch q.Qtype {
	case dns.TypeA:
		if ip := s.cfg.BlockIPv4.To4(); ip != nil {
			m.Answer = append(m.Answer, &dns.A{
				Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: ttl},
				A:   ip,
			})
		}
	case dns.TypeAAAA:
		if ip := s.cfg.BlockIPv6.To16(); ip != nil {
			m.Answer = append(m.Answer, &dns.AAAA{
				Hdr:  dns.RR_Header{Name: q.Name, Rrtype: dns.TypeAAAA, Class: dns.ClassINET, Ttl: ttl},
				AAAA: ip,
			})
		}
	}
	return m
}

// blockedCNAME walks the CNAME chain in resp starting at the query name and
// returns the first blocked target, if any.
func blockedCNAME(engine *rules.Engine, resp *dns.Msg, q dns.Question) string {
	if engine == nil || resp == nil {
		return ""
	}
	chain := make(map[string]string)
	for _, rr := range resp.Answer {
		cname, ok := rr.(*dns.CNAME)
		if !ok {
			continue
		}
		from := strings.ToLower(strings.TrimSuffix(cname.Hdr.Name, "."))
		to := strings.ToLower(strings.TrimSuffix(cname.Target, "."))
		if from != "" && to != "" {
			chain[from] = to
		}
	}
	if len(chain) == 0 {
		return ""
	}

	seen := make(map[string]struct{})
	current := strings.ToLower(strings.TrimSuffix(q.Name, "."))
	for {
		next, ok := chain[current]
		if !ok {
			return ""
		}
		if _, dup := seen[next]; dup {
			return ""
		}
		seen[next] = struct{}{}
		if res := engine.Match(next, q.Qtype); res.Verdict == rules.VerdictBlock {
			return next
		}
		current = next
	}
}

func portIsZero(addr string) bool {
	_, port, err := net.SplitHostPort(addr)
	return err == nil && port == "0"
}

func isClosedError(err error) bool {
	return errors.Is(err, net.ErrClosed)
}

func isNotStartedError(err error) bool {
	return err != nil && strings.Contains(err.Error(), "server not started")
}
