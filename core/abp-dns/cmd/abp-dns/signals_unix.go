//go:build unix

// Platform-specific signal wiring for SIGHUP (rule hot-reload) and SIGUSR1
// (network-reset self-healing). Unix hosts deliver both; other targets use the
// no-op implementation in signals_other.go.

package main

import (
	"os"
	"os/signal"
	"syscall"
)

// notifyReloadSignals subscribes ch to the reload and network-reset signals.
func notifyReloadSignals(ch chan<- os.Signal) {
	signal.Notify(ch, syscall.SIGHUP, syscall.SIGUSR1)
}

// reloadSignalKind maps a received signal to the action it triggers.
func reloadSignalKind(sig os.Signal) string {
	switch sig {
	case syscall.SIGHUP:
		return "reload"
	case syscall.SIGUSR1:
		return "network-reset"
	default:
		return ""
	}
}
