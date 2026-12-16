//go:build !linux

package api

import "errors"

type unsupportedAppVerifier struct{}

func (unsupportedAppVerifier) Verify(uint32) error {
	return errors.New("api: app caller verification is only supported on Linux")
}

func newDefaultAppVerifier(string) appCallerVerifier {
	return unsupportedAppVerifier{}
}
