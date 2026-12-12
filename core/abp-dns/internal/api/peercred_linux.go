//go:build linux

package api

import (
	"errors"
	"net"
	"os"
	"syscall"
)

var errNotUnixSocket = errors.New("api: control connection is not a unix socket")

// newPeerListener wraps ln so only root and the current process user may
// connect. The UID check runs before net/http parses anything.
func newPeerListener(ln net.Listener) net.Listener {
	return &peerListener{Listener: ln}
}

type peerListener struct {
	net.Listener
}

func (l *peerListener) Accept() (net.Conn, error) {
	for {
		conn, err := l.Listener.Accept()
		if err != nil {
			return nil, err
		}
		uid, err := peerUID(conn)
		if err != nil || (uid != 0 && int(uid) != os.Getuid()) {
			_ = conn.Close()
			continue
		}
		return conn, nil
	}
}

func peerUID(conn net.Conn) (uint32, error) {
	unixConn, ok := conn.(*net.UnixConn)
	if !ok {
		return 0, errNotUnixSocket
	}
	raw, err := unixConn.SyscallConn()
	if err != nil {
		return 0, err
	}
	var (
		cred  *syscall.Ucred
		errno error
	)
	if err := raw.Control(func(fd uintptr) {
		cred, errno = syscall.GetsockoptUcred(int(fd), syscall.SOL_SOCKET, syscall.SO_PEERCRED)
	}); err != nil {
		return 0, err
	}
	if errno != nil {
		return 0, errno
	}
	return cred.Uid, nil
}
