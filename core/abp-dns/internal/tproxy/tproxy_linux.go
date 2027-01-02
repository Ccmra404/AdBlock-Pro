//go:build linux

package tproxy

import (
	"context"
	"fmt"
	"net"
	"net/netip"
	"strconv"
	"syscall"

	"golang.org/x/sys/unix"
)

func isIPv6ListenAddr(addr string) bool {
	host, _, err := net.SplitHostPort(addr)
	if err != nil || host == "" {
		return false
	}
	ip, err := netip.ParseAddr(host)
	return err == nil && ip.Is6()
}

// ListenUDP binds a transparent UDP socket (IPv4 or IPv6 depending on addr).
// IP_TRANSPARENT / IPV6_TRANSPARENT allows accepting TPROXY packets, and
// IP_RECVORIGDSTADDR / IPV6_RECVORIGDSTADDR exposes their original destination.
func ListenUDP(addr string) (*UDPConn, error) {
	v6 := isIPv6ListenAddr(addr)
	network := "udp"
	if v6 {
		network = "udp6"
	}
	pc, err := listenPacket(context.Background(), network, addr, func(fd uintptr) error {
		if v6 {
			if err := unix.SetsockoptInt(int(fd), unix.SOL_IPV6, unix.IPV6_TRANSPARENT, 1); err != nil {
				return err
			}
			return unix.SetsockoptInt(int(fd), unix.SOL_IPV6, unix.IPV6_RECVORIGDSTADDR, 1)
		}
		if err := unix.SetsockoptInt(int(fd), unix.SOL_IP, unix.IP_TRANSPARENT, 1); err != nil {
			return err
		}
		return unix.SetsockoptInt(int(fd), unix.SOL_IP, unix.IP_RECVORIGDSTADDR, 1)
	})
	if err != nil {
		return nil, err
	}
	conn, ok := pc.(*net.UDPConn)
	if !ok {
		pc.Close()
		return nil, fmt.Errorf("tproxy: unexpected packet connection %T", pc)
	}
	return &UDPConn{conn: conn}, nil
}

// ListenTCP binds a transparent TCP listener (IPv4 or IPv6 depending on addr);
// an accepted connection's LocalAddr is the original destination.
func ListenTCP(addr string) (net.Listener, error) {
	v6 := isIPv6ListenAddr(addr)
	network := "tcp"
	level := unix.SOL_IP
	opt := unix.IP_TRANSPARENT
	if v6 {
		network = "tcp6"
		level = unix.SOL_IPV6
		opt = unix.IPV6_TRANSPARENT
	}
	lc := net.ListenConfig{Control: rawControl(func(fd uintptr) error {
		return unix.SetsockoptInt(int(fd), level, opt, 1)
	})}
	return lc.Listen(context.Background(), network, addr)
}

func listenPacket(ctx context.Context, network, addr string, opts func(uintptr) error) (net.PacketConn, error) {
	lc := net.ListenConfig{Control: rawControl(opts)}
	return lc.ListenPacket(ctx, network, addr)
}

func rawControl(opts func(uintptr) error) func(string, string, syscall.RawConn) error {
	return func(_, _ string, c syscall.RawConn) error {
		var sockErr error
		if err := c.Control(func(fd uintptr) { sockErr = opts(fd) }); err != nil {
			return err
		}
		return sockErr
	}
}

// Reply sends b to src as if it came from dst. A TPROXY client receives the
// response on a socket connected to the original destination, so the reply
// source must equal dst: an IP_TRANSPARENT socket bound to dst provides it.
// The socket is short-lived: DNS traffic is bursty and a cached socket per
// destination would need revalidation the kernel does not offer.
func (c *UDPConn) Reply(src, dst netip.AddrPort, b []byte) error {
	if src.Addr().Is4() && dst.Addr().Is4() {
		fd, err := unix.Socket(unix.AF_INET, unix.SOCK_DGRAM|unix.SOCK_CLOEXEC, unix.IPPROTO_UDP)
		if err != nil {
			return fmt.Errorf("tproxy: reply socket: %w", err)
		}
		defer unix.Close(fd)
		if err := unix.SetsockoptInt(fd, unix.SOL_SOCKET, unix.SO_REUSEADDR, 1); err != nil {
			return fmt.Errorf("tproxy: reply SO_REUSEADDR: %w", err)
		}
		if err := unix.SetsockoptInt(fd, unix.SOL_IP, unix.IP_TRANSPARENT, 1); err != nil {
			return fmt.Errorf("tproxy: reply IP_TRANSPARENT: %w", err)
		}
		if err := unix.Bind(fd, &unix.SockaddrInet4{Port: int(dst.Port()), Addr: dst.Addr().As4()}); err != nil {
			return fmt.Errorf("tproxy: reply bind %s: %w", dst, err)
		}
		if err := unix.Sendto(fd, b, 0, &unix.SockaddrInet4{Port: int(src.Port()), Addr: src.Addr().As4()}); err != nil {
			return fmt.Errorf("tproxy: reply send %s: %w", src, err)
		}
		return nil
	}
	if src.Addr().Is6() && dst.Addr().Is6() {
		fd, err := unix.Socket(unix.AF_INET6, unix.SOCK_DGRAM|unix.SOCK_CLOEXEC, unix.IPPROTO_UDP)
		if err != nil {
			return fmt.Errorf("tproxy: reply6 socket: %w", err)
		}
		defer unix.Close(fd)
		if err := unix.SetsockoptInt(fd, unix.SOL_SOCKET, unix.SO_REUSEADDR, 1); err != nil {
			return fmt.Errorf("tproxy: reply6 SO_REUSEADDR: %w", err)
		}
		if err := unix.SetsockoptInt(fd, unix.SOL_IPV6, unix.IPV6_TRANSPARENT, 1); err != nil {
			return fmt.Errorf("tproxy: reply6 IPV6_TRANSPARENT: %w", err)
		}
		dstZone := resolveZoneID(dst.Addr().Zone())
		srcZone := resolveZoneID(src.Addr().Zone())
		if err := unix.Bind(fd, &unix.SockaddrInet6{Port: int(dst.Port()), ZoneId: dstZone, Addr: dst.Addr().As16()}); err != nil {
			return fmt.Errorf("tproxy: reply6 bind %s: %w", dst, err)
		}
		if err := unix.Sendto(fd, b, 0, &unix.SockaddrInet6{Port: int(src.Port()), ZoneId: srcZone, Addr: src.Addr().As16()}); err != nil {
			return fmt.Errorf("tproxy: reply6 send %s: %w", src, err)
		}
		return nil
	}
	return fmt.Errorf("tproxy: reply requires matching address families (%s -> %s)", src.Addr(), dst.Addr())
}

func resolveZoneID(z string) uint32 {
	if z == "" {
		return 0
	}
	if n, err := strconv.ParseUint(z, 10, 32); err == nil {
		return uint32(n)
	}
	if ifi, err := net.InterfaceByName(z); err == nil && ifi.Index > 0 {
		return uint32(ifi.Index)
	}
	return 0
}
