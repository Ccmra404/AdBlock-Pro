//go:build linux

package tproxy

import (
	"context"
	"fmt"
	"net"
	"syscall"

	"golang.org/x/sys/unix"
)

// ListenUDP binds a transparent UDP socket. IP_TRANSPARENT allows accepting
// TPROXY-redirected packets, IP_RECVORIGDSTADDR exposes their original
// destination as a control message.
func ListenUDP(addr string) (*UDPConn, error) {
	pc, err := listenPacket(context.Background(), "udp", addr, func(fd uintptr) error {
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

// ListenTCP binds a transparent TCP listener; an accepted connection's
// LocalAddr is the original destination.
func ListenTCP(addr string) (net.Listener, error) {
	lc := net.ListenConfig{Control: rawControl(func(fd uintptr) error {
		return unix.SetsockoptInt(int(fd), unix.SOL_IP, unix.IP_TRANSPARENT, 1)
	})}
	return lc.Listen(context.Background(), "tcp", addr)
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
