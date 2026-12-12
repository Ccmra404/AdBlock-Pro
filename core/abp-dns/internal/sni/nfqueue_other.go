//go:build !linux

package sni

// Observer is a stub on platforms without NETLINK_NETFILTER. Start always
// fails with ErrUnsupported so the control API can report that observation is
// unavailable, while the rest of abp-dns keeps building and running.
type Observer struct{}

// NewObserver returns a stopped, unsupported observer.
func NewObserver(onSNI func(domain string, uid int)) *Observer {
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
