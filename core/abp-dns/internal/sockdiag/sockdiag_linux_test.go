//go:build linux

package sockdiag

import (
	"net/netip"
	"testing"

	"golang.org/x/sys/unix"
)

func drainNetlinkPool() {
	for {
		select {
		case c := <-netlinkPool:
			_ = unix.Close(c.fd)
		default:
			return
		}
	}
}

func TestLookupReusesPooledNetlinkSocket(t *testing.T) {
	drainNetlinkPool()
	defer drainNetlinkPool()

	src := netip.MustParseAddrPort("127.0.0.1:65535")
	if _, err := Lookup(ipProtoUDP, src); err != nil {
		t.Skipf("netlink sock_diag unavailable in test sandbox: %v", err)
	}
	first, err := acquireNetlinkConn()
	if err != nil {
		t.Fatalf("acquireNetlinkConn after Lookup: %v", err)
	}
	firstFD := first.fd
	firstSeq := first.seq
	releaseNetlinkConn(first, true)

	if _, err := Lookup(ipProtoUDP, src); err != nil {
		t.Fatalf("second Lookup: %v", err)
	}
	second, err := acquireNetlinkConn()
	if err != nil {
		t.Fatalf("second acquireNetlinkConn: %v", err)
	}
	defer releaseNetlinkConn(second, true)
	if second.fd != firstFD {
		t.Fatalf("expected pooled netlink fd %d to be reused, got %d", firstFD, second.fd)
	}
	if second.seq != firstSeq+1 {
		t.Fatalf("expected nlmsg_seq to advance from %d to %d, got %d", firstSeq, firstSeq+1, second.seq)
	}
}

func TestReleaseNetlinkConnClosesUnhealthyFD(t *testing.T) {
	drainNetlinkPool()
	defer drainNetlinkPool()

	c, err := acquireNetlinkConn()
	if err != nil {
		t.Skipf("netlink sock_diag unavailable in test sandbox: %v", err)
	}
	fd := c.fd
	releaseNetlinkConn(c, false)
	if len(netlinkPool) != 0 {
		t.Fatalf("unhealthy conn returned to pool (len=%d)", len(netlinkPool))
	}
	if err := unix.Close(fd); err != unix.EBADF {
		t.Fatalf("expected unhealthy fd %d to be closed (EBADF), got %v", fd, err)
	}
}
