//go:build !linux

package sni

// Stats holds packet counters reported by an Observer / Enforcer.
type Stats struct {
	Inspected   uint64
	BlockedTCP  uint64
	BlockedQUIC uint64
}

// Observer is a stub on platforms without NETLINK_NETFILTER. Start always
// fails with ErrUnsupported so the control API can report that SNI handling is
// unavailable, while the rest of abp-dns keeps building and running.
type Observer struct{}

// NewObserver returns a stopped, unsupported observer.
func NewObserver(onSNI func(domain string, uid int)) *Observer {
	return &Observer{}
}

// NewEnforcer returns a stopped, unsupported enforcer.
func NewEnforcer(decide func(domain string, uid int, proto Proto, ipv6 bool) bool, blockMark uint32) *Observer {
	return &Observer{}
}

// Start always fails with ErrUnsupported.
func (o *Observer) Start(queue uint16) error {
	return ErrUnsupported
}

// Stop is a no-op on unsupported platforms.
func (o *Observer) Stop() error { return nil }

// Running always reports false.
func (o *Observer) Running() bool { return false }

// Queue returns the default queue number.
func (o *Observer) Queue() uint16 { return DefaultQueueNum }

// Stats returns zero counters on unsupported platforms.
func (o *Observer) Stats() Stats { return Stats{} }
