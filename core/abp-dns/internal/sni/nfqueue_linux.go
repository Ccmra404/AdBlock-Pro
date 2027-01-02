//go:build linux

package sni

// Observe-only NFQUEUE reader.
//
// The observer is not started with the resolver: the netlink socket is opened
// only when the control API enables it, and closed again on disable/shutdown.
// Every dequeued packet receives an NF_ACCEPT verdict before the payload is
// inspected, so a parser bug or a slow callback can never drop or reset user
// traffic.

import (
	"encoding/binary"
	"errors"
	"fmt"
	"net/netip"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/sockdiag"
)

const (
	nlmsgErrorType = 2
	// nfSetupTimeout bounds the queue configuration exchange.
	nfSetupTimeout = 2 * time.Second
)

// Stats holds lock-free counters reported by an Observer / Enforcer.
type Stats struct {
	Inspected   uint64
	BlockedTCP  uint64
	BlockedQUIC uint64
}

// Observer owns an NFQUEUE netlink socket. In default observe-only mode
// (decide == nil) every packet receives NF_ACCEPT before inspection. When
// created via NewEnforcer, matching blocked SNIs receive NF_ACCEPT + blockMark
// (or NF_DROP if blockMark == 0) while all other traffic stays NF_ACCEPT.
type Observer struct {
	onSNI     func(domain string, uid int)
	decide    func(domain string, uid int, proto Proto, ipv6 bool) bool
	blockMark uint32

	inspected   atomic.Uint64
	blockedTCP  atomic.Uint64
	blockedQUIC atomic.Uint64

	mu      sync.Mutex
	running bool
	queue   uint16
	fd      int
	epfd    int
	wakeR   int
	wakeW   int
	done    chan struct{}
}

// NewObserver creates a stopped observe-only observer. onSNI may be nil.
func NewObserver(onSNI func(domain string, uid int)) *Observer {
	return &Observer{onSNI: onSNI, fd: -1, epfd: -1, wakeR: -1, wakeW: -1}
}

// NewEnforcer creates a stopped fail-open SNI enforcement listener. When
// decide returns true for a parsed TCP TLS or UDP QUIC Initial SNI, the packet
// is marked with blockMark (when non-zero, triggering immediate kernel TCP RST
// / ICMP reject in filter/OUTPUT) or dropped directly when blockMark == 0.
func NewEnforcer(decide func(domain string, uid int, proto Proto, ipv6 bool) bool, blockMark uint32) *Observer {
	return &Observer{
		decide:    decide,
		blockMark: blockMark,
		fd:        -1,
		epfd:      -1,
		wakeR:     -1,
		wakeW:     -1,
	}
}

// Stats returns the cumulative packet counters for this queue instance.
func (o *Observer) Stats() Stats {
	if o == nil {
		return Stats{}
	}
	return Stats{
		Inspected:   o.inspected.Load(),
		BlockedTCP:  o.blockedTCP.Load(),
		BlockedQUIC: o.blockedQUIC.Load(),
	}
}

// Start opens the NFQUEUE socket for queue (0 selects DefaultQueueNum), binds
// it and launches the read loop. Starting an already running observer with the
// same queue is a no-op; a different queue restarts it.
func (o *Observer) Start(queue uint16) error {
	if o == nil {
		return errors.New("sni: nil observer")
	}
	if queue == 0 {
		queue = DefaultQueueNum
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	if o.running {
		if o.queue == queue {
			return nil
		}
		if err := o.stopLocked(); err != nil {
			return err
		}
	}

	fd, err := openNFQueue(queue, o.handleDatagram)
	if err != nil {
		return err
	}
	epfd, err := syscall.EpollCreate1(syscall.EPOLL_CLOEXEC)
	if err != nil {
		_ = syscall.Close(fd)
		return fmt.Errorf("sni: epoll create: %w", err)
	}
	var wake [2]int
	if err := syscall.Pipe2(wake[:], syscall.O_CLOEXEC|syscall.O_NONBLOCK); err != nil {
		_ = syscall.Close(epfd)
		_ = syscall.Close(fd)
		return fmt.Errorf("sni: wake pipe: %w", err)
	}
	cleanup := func() {
		_ = syscall.Close(wake[0])
		_ = syscall.Close(wake[1])
		_ = syscall.Close(epfd)
		_ = syscall.Close(fd)
	}
	if err := syscall.EpollCtl(epfd, syscall.EPOLL_CTL_ADD, fd, &syscall.EpollEvent{
		Events: syscall.EPOLLIN,
		Fd:     int32(fd),
	}); err != nil {
		cleanup()
		return fmt.Errorf("sni: epoll add netlink: %w", err)
	}
	if err := syscall.EpollCtl(epfd, syscall.EPOLL_CTL_ADD, wake[0], &syscall.EpollEvent{
		Events: syscall.EPOLLIN,
		Fd:     int32(wake[0]),
	}); err != nil {
		cleanup()
		return fmt.Errorf("sni: epoll add wake pipe: %w", err)
	}
	if err := syscall.SetNonblock(fd, true); err != nil {
		cleanup()
		return fmt.Errorf("sni: set netlink nonblocking: %w", err)
	}

	o.fd, o.epfd, o.wakeR, o.wakeW = fd, epfd, wake[0], wake[1]
	o.queue = queue
	o.running = true
	o.done = make(chan struct{})
	go o.loop(fd, epfd, wake[0], o.done, queue)
	return nil
}

// Stop closes the socket and waits for the read loop to exit. It is idempotent.
func (o *Observer) Stop() error {
	if o == nil {
		return nil
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	return o.stopLocked()
}

// Running reports whether the observer currently owns a queue.
func (o *Observer) Running() bool {
	if o == nil {
		return false
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	return o.running
}

// Queue reports the queue number of the active observer (or the last one).
func (o *Observer) Queue() uint16 {
	if o == nil {
		return 0
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	return o.queue
}

func (o *Observer) stopLocked() error {
	if !o.running {
		return nil
	}
	o.running = false
	// Wake the epoll loop, then wait for it to stop using the fds.
	_, _ = syscall.Write(o.wakeW, []byte{0})
	<-o.done
	o.done = nil

	var errs []error
	for _, fd := range []int{o.fd, o.epfd, o.wakeR, o.wakeW} {
		if fd >= 0 {
			if err := syscall.Close(fd); err != nil && !errors.Is(err, syscall.EBADF) {
				errs = append(errs, err)
			}
		}
	}
	o.fd, o.epfd, o.wakeR, o.wakeW = -1, -1, -1, -1
	return errors.Join(errs...)
}

// openNFQueue creates the netlink socket, configures the queue and waits for
// the kernel to acknowledge every configuration command.
func openNFQueue(queue uint16, handle func(fd int, data []byte, queue uint16)) (int, error) {
	fd, err := syscall.Socket(syscall.AF_NETLINK, syscall.SOCK_RAW|syscall.SOCK_CLOEXEC, syscall.NETLINK_NETFILTER)
	if err != nil {
		return -1, fmt.Errorf("sni: netlink socket: %w", err)
	}
	if err := syscall.Bind(fd, &syscall.SockaddrNetlink{Family: syscall.AF_NETLINK}); err != nil {
		_ = syscall.Close(fd)
		return -1, fmt.Errorf("sni: bind netlink: %w", err)
	}
	timeout := syscall.NsecToTimeval(int64(nfSetupTimeout))
	if err := syscall.SetsockoptTimeval(fd, syscall.SOL_SOCKET, syscall.SO_RCVTIMEO, &timeout); err != nil {
		_ = syscall.Close(fd)
		return -1, fmt.Errorf("sni: set receive timeout: %w", err)
	}

	requests := nfQueueConfigRequests(queue)
	pending := make(map[uint32]*nfRequest, len(requests))
	for i := range requests {
		req := &requests[i]
		seq := binary.NativeEndian.Uint32(req.msg[8:12])
		if err := syscall.Sendto(fd, req.msg, 0, &syscall.SockaddrNetlink{Family: syscall.AF_NETLINK}); err != nil {
			_ = syscall.Close(fd)
			return -1, fmt.Errorf("sni: send queue config: %w", err)
		}
		pending[seq] = req
	}

	buf := make([]byte, 8192)
	deadline := time.Now().Add(nfSetupTimeout)
	for len(pending) > 0 {
		if time.Now().After(deadline) {
			_ = syscall.Close(fd)
			return -1, errors.New("sni: timeout waiting for NFQUEUE acknowledgements")
		}
		n, _, err := syscall.Recvfrom(fd, buf, 0)
		if err != nil {
			if errors.Is(err, syscall.EINTR) || errors.Is(err, syscall.EAGAIN) {
				continue
			}
			_ = syscall.Close(fd)
			return -1, fmt.Errorf("sni: read queue acknowledgement: %w", err)
		}
		if err := collectNFAcks(buf[:n], pending); err != nil {
			_ = syscall.Close(fd)
			return -1, err
		}
		// Traffic may arrive while the queue is being configured; accept it
		// immediately instead of leaving it queued.
		handle(fd, buf[:n], queue)
	}

	var cleared syscall.Timeval
	_ = syscall.SetsockoptTimeval(fd, syscall.SOL_SOCKET, syscall.SO_RCVTIMEO, &cleared)
	return fd, nil
}

// nfRequest is one configuration message and the errors it may tolerate.
type nfRequest struct {
	name     string
	msg      []byte
	tolerate []syscall.Errno
}

// collectNFAcks consumes NLMSG_ERROR replies and removes acknowledged requests
// from pending. A negative errno is fatal unless the request tolerates it.
func collectNFAcks(data []byte, pending map[uint32]*nfRequest) error {
	for len(data) >= nlmsgHdrLen {
		length := int(binary.NativeEndian.Uint32(data[0:4]))
		if length < nlmsgHdrLen || length > len(data) {
			return fmt.Errorf("sni: bad netlink message length %d", length)
		}
		msg := data[:length]
		typ := binary.NativeEndian.Uint16(msg[4:6])
		seq := binary.NativeEndian.Uint32(msg[8:12])
		if typ == nlmsgErrorType {
			body := msg[nlmsgHdrLen:]
			if len(body) < 4 {
				return errors.New("sni: short netlink acknowledgement")
			}
			code := int32(binary.NativeEndian.Uint32(body[0:4]))
			if req, ok := pending[seq]; ok {
				if code != 0 {
					errno := syscall.Errno(-code)
					if !nfTolerates(req.tolerate, errno) {
						return fmt.Errorf("sni: queue setup (%s) rejected: %w", req.name, errno)
					}
				}
				delete(pending, seq)
			}
		}
		pad := (length + 3) &^ 3
		if pad > len(data) {
			break
		}
		data = data[pad:]
	}
	return nil
}

func nfTolerates(errors []syscall.Errno, errno syscall.Errno) bool {
	for _, tolerated := range errors {
		if tolerated == errno {
			return true
		}
	}
	return false
}

// nfQueueConfigRequests separates fail-open from UID/GID reporting so older
// kernels that reject NFQA_CFG_F_UID_GID with EOPNOTSUPP still apply FAIL_OPEN.
func nfQueueConfigRequests(queue uint16) []nfRequest {
	return []nfRequest{
		{name: "pf_bind_v4", msg: nfQueueConfigCommand(queue, nfAFInet, nfqnlCfgCmdPfBind), tolerate: []syscall.Errno{
			syscall.EOPNOTSUPP,
		}},
		{name: "pf_bind_v6", msg: nfQueueConfigCommand(queue, nfAFInet6, nfqnlCfgCmdPfBind), tolerate: []syscall.Errno{
			syscall.EAFNOSUPPORT, syscall.EPROTONOSUPPORT, syscall.ENOENT, syscall.EOPNOTSUPP,
		}},
		{name: "bind", msg: nfQueueConfigCommand(queue, nfAFUnspec, nfqnlCfgCmdBind)},
		{name: "copy_params", msg: nfQueueConfigParams(queue, nfCopyRange, nfqnlCopyPacket)},
		{name: "flags_fail_open", msg: nfQueueConfigFlags(queue, nfqaCfgFFailOpen, nfqaCfgFFailOpen), tolerate: []syscall.Errno{
			syscall.EOPNOTSUPP,
		}},
		{name: "flags_uid_gid", msg: nfQueueConfigFlags(queue, nfqaCfgFUIDGID, nfqaCfgFUIDGID), tolerate: []syscall.Errno{
			syscall.EOPNOTSUPP,
		}},
	}
}

// handleDatagram handles queued packets in either observe-only mode (accept
// first, inspect second) or fail-open enforce mode (inspect ClientHello SNI,
// mark/drop only on explicit block match, accept everything else untouched).
func (o *Observer) handleDatagram(fd int, data []byte, queue uint16) {
	for len(data) >= nlmsgHdrLen {
		length := int(binary.NativeEndian.Uint32(data[0:4]))
		if length < nlmsgHdrLen || length > len(data) {
			return
		}
		msg := data[:length]
		if binary.NativeEndian.Uint16(msg[4:6]) == nfMessageType(nfqnlMsgPacket) {
			if pkt, ok := parseNFQueuePacket(msg); ok {
				o.handlePacket(fd, queue, pkt)
			}
		}
		pad := (length + 3) &^ 3
		if pad > len(data) {
			return
		}
		data = data[pad:]
	}
}

// lookupSocketUID resolves owning socket UID via INET_DIAG when NFQUEUE
// omits NFQA_UID (observed on Android GKI 6.12 kernels). Hooked in tests.
var lookupSocketUID = sockdiag.ClientUID

func resolvePacketUID(pkt nfPacket) int {
	if pkt.HasUID && pkt.UID > 0 {
		return int(pkt.UID)
	}
	proto, src, dst, ok := extractPacketTuple(pkt.Payload)
	if !ok {
		return int(pkt.UID)
	}
	if uid, _, found := lookupSocketUID(proto, src, dst); found && uid > 0 {
		return int(uid)
	}
	// Android apps commonly send IPv4 traffic over dual-stack AF_INET6 sockets.
	if src.Addr().Is4() && dst.Addr().Is4() {
		src6 := netip.AddrPortFrom(netip.AddrFrom16(src.Addr().As16()), src.Port())
		dst6 := netip.AddrPortFrom(netip.AddrFrom16(dst.Addr().As16()), dst.Port())
		if uid, _, found := lookupSocketUID(proto, src6, dst6); found && uid > 0 {
			return int(uid)
		}
	}
	return int(pkt.UID)
}

func (o *Observer) handlePacket(fd int, queue uint16, pkt nfPacket) {
	if o.decide == nil {
		// Observe-only invariant: accept first, inspect second.
		_ = sendNFVerdict(fd, queue, pkt.ID, nfAccept)
		if domain, found := ExtractSNIFromIPPacket(pkt.Payload); found && o.onSNI != nil {
			o.onSNI(domain, resolvePacketUID(pkt))
		}
		return
	}

	domain, proto, isIPv6, found := ExtractClientHelloDetail(pkt.Payload)
	if !found {
		_ = sendNFVerdict(fd, queue, pkt.ID, nfAccept)
		return
	}
	o.inspected.Add(1)
	if o.decide(domain, resolvePacketUID(pkt), proto, isIPv6) {
		if proto == ProtoQUIC {
			o.blockedQUIC.Add(1)
		} else {
			o.blockedTCP.Add(1)
		}
		if o.blockMark != 0 {
			// Preserve existing skb->mark bits (e.g., Android netd routing
			// fwmark in the low 20 bits) while setting only our high block bit.
			_ = sendNFVerdictMark(fd, queue, pkt.ID, nfAccept, pkt.Mark|o.blockMark)
		} else {
			_ = sendNFVerdict(fd, queue, pkt.ID, nfDrop)
		}
		return
	}
	_ = sendNFVerdict(fd, queue, pkt.ID, nfAccept)
}

var netlinkKernelAddr = &syscall.SockaddrNetlink{Family: syscall.AF_NETLINK}

func sendNFVerdict(fd int, queue uint16, packetID uint32, verdict uint32) error {
	var buf [nfVerdictPlainLen]byte
	n := encodeNFVerdict(buf[:], queue, packetID, verdict, 0, false)
	return syscall.Sendto(fd, buf[:n], 0, netlinkKernelAddr)
}

func sendNFVerdictMark(fd int, queue uint16, packetID uint32, verdict uint32, mark uint32) error {
	var buf [nfVerdictMarkLen]byte
	n := encodeNFVerdict(buf[:], queue, packetID, verdict, mark, true)
	return syscall.Sendto(fd, buf[:n], 0, netlinkKernelAddr)
}

// loop drains the queue until the wake pipe is signalled by Stop.
func (o *Observer) loop(fd, epfd, wakeR int, done chan struct{}, queue uint16) {
	defer close(done)
	events := make([]syscall.EpollEvent, 4)
	buf := make([]byte, 1<<16)
	for {
		n, err := syscall.EpollWait(epfd, events, -1)
		if err != nil {
			if errors.Is(err, syscall.EINTR) {
				continue
			}
			return
		}
		for i := 0; i < n; i++ {
			eventFD := int(events[i].Fd)
			if eventFD == wakeR {
				return
			}
			if eventFD != fd {
				continue
			}
			for {
				rn, _, err := syscall.Recvfrom(fd, buf, syscall.MSG_DONTWAIT)
				if err != nil {
					if errors.Is(err, syscall.EINTR) {
						continue
					}
					break
				}
				if rn <= 0 {
					break
				}
				o.handleDatagram(fd, buf[:rn], queue)
			}
		}
	}
}
