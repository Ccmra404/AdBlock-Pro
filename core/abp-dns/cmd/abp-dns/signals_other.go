//go:build !unix

// Hosts without POSIX SIGHUP/SIGUSR1 (Windows and friends) keep the resolver
// fully functional; hot-reload and network reset remain available through the
// control API (POST /api/v1/reload and POST /api/v1/network-reset).

package main

import "os"

// notifyReloadSignals is a no-op on platforms that cannot deliver SIGHUP or
// SIGUSR1 to the process.
func notifyReloadSignals(chan<- os.Signal) {}

// reloadSignalKind never matches on platforms without these signals.
func reloadSignalKind(os.Signal) string { return "" }
