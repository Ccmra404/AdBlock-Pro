package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

const (
	watchdogWindow          = 5 * time.Minute
	watchdogMaxFailures     = 3
	watchdogMaxStderr       = 512
	watchdogFailOpenTimeout = 20 * time.Second
)

var watchdogBackoffs = []time.Duration{
	2 * time.Second,
	5 * time.Second,
	15 * time.Second,
}

var errWatchdogUsage = errors.New("usage: adblock-bootstrap watchdog <status|reset|run> --state PATH [--json] [--fail-open-cmd CMD] [-- core-cmd...]")

type watchdogFuseState struct {
	Tripped   bool      `json:"tripped"`
	Reason    string    `json:"reason,omitempty"`
	ExitCode  int       `json:"exit_code,omitempty"`
	Stderr    string    `json:"stderr_tail,omitempty"`
	Failures  int       `json:"failures,omitempty"`
	TrippedAt time.Time `json:"tripped_at,omitempty"`
}

type failureTracker struct {
	window      time.Duration
	maxFailures int
	backoffs    []time.Duration
	history     []time.Time
}

func newFailureTracker() *failureTracker {
	return &failureTracker{
		window:      watchdogWindow,
		maxFailures: watchdogMaxFailures,
		backoffs:    watchdogBackoffs,
	}
}

func (ft *failureTracker) record(now time.Time) (count int, tripped bool, backoff time.Duration) {
	cutoff := now.Add(-ft.window)
	kept := ft.history[:0]
	for _, ts := range ft.history {
		if !ts.Before(cutoff) {
			kept = append(kept, ts)
		}
	}
	ft.history = append(kept, now)
	count = len(ft.history)
	if count >= ft.maxFailures {
		return count, true, 0
	}
	idx := count - 1
	if idx >= len(ft.backoffs) {
		idx = len(ft.backoffs) - 1
	}
	return count, false, ft.backoffs[idx]
}

type watchdogDeps struct {
	Now      func() time.Time
	Sleep    func(context.Context, time.Duration) error
	RunCore  func(context.Context) (exitCode int, stderrTail string)
	FailOpen func(context.Context) error
}

// runWatchdogLoop supervises the core process with a 5-minute / 3-failure
// sliding window and exponential backoff (2s -> 5s -> 15s). On the 3rd failure
// within the window it executes strict fail-open cleanup, persists the fuse
// state JSON, and exits without periodic auto-retry.
func runWatchdogLoop(ctx context.Context, statePath string, deps watchdogDeps) (watchdogFuseState, error) {
	if deps.Now == nil {
		deps.Now = time.Now
	}
	if deps.Sleep == nil {
		deps.Sleep = sleepWithContext
	}
	tracker := newFailureTracker()
	for {
		if ctx.Err() != nil {
			return watchdogFuseState{}, nil
		}
		exitCode, stderrTail := deps.RunCore(ctx)
		if ctx.Err() != nil {
			return watchdogFuseState{}, nil
		}
		count, tripped, backoff := tracker.record(deps.Now())
		if tripped {
			state := watchdogFuseState{
				Tripped:   true,
				Reason:    fmt.Sprintf("core exited %d times within %s", count, watchdogWindow),
				ExitCode:  exitCode,
				Stderr:    trimStderrTail(stderrTail),
				Failures:  count,
				TrippedAt: deps.Now().UTC(),
			}
			var failOpenErr error
			if deps.FailOpen != nil {
				rbCtx, cancel := context.WithTimeout(context.Background(), watchdogFailOpenTimeout)
				failOpenErr = deps.FailOpen(rbCtx)
				cancel()
			}
			if err := writeFuseState(statePath, state); err != nil {
				if failOpenErr != nil {
					return state, fmt.Errorf("fail-open failed (%v) and state write failed: %w", failOpenErr, err)
				}
				return state, err
			}
			if failOpenErr != nil {
				return state, fmt.Errorf("watchdog fuse tripped but fail-open failed: %w", failOpenErr)
			}
			return state, nil
		}
		if err := deps.Sleep(ctx, backoff); err != nil {
			return watchdogFuseState{}, nil
		}
	}
}

func trimStderrTail(raw string) string {
	s := strings.TrimSpace(strings.ReplaceAll(raw, "\r\n", "\n"))
	if len(s) > watchdogMaxStderr {
		s = s[len(s)-watchdogMaxStderr:]
	}
	return s
}

func writeFuseState(path string, state watchdogFuseState) error {
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		return err
	}
	data, err := json.Marshal(state)
	if err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, 0600); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}

func readFuseState(path string) (watchdogFuseState, error) {
	data, err := os.ReadFile(path)
	if os.IsNotExist(err) {
		return watchdogFuseState{Tripped: false}, nil
	}
	if err != nil {
		return watchdogFuseState{}, err
	}
	var state watchdogFuseState
	if err := json.Unmarshal(data, &state); err != nil {
		return watchdogFuseState{}, fmt.Errorf("corrupt fuse state: %w", err)
	}
	return state, nil
}

func clearFuseState(path string) error {
	err := os.Remove(path)
	if os.IsNotExist(err) {
		return nil
	}
	return err
}

func sleepWithContext(ctx context.Context, d time.Duration) error {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}

func runWatchdog(args []string, stdout io.Writer) error {
	if len(args) < 1 {
		return errWatchdogUsage
	}
	action := args[0]
	var statePath string
	var asJSON bool
	var failOpenCmd string
	var coreArgs []string
	for i := 1; i < len(args); i++ {
		if args[i] == "--" {
			coreArgs = args[i+1:]
			break
		}
		needVal := func() (string, error) {
			if i+1 >= len(args) {
				return "", fmt.Errorf("%w: missing value for %s", errWatchdogUsage, args[i])
			}
			i++
			return args[i], nil
		}
		switch args[i] {
		case "--state":
			v, err := needVal()
			if err != nil {
				return err
			}
			statePath = v
		case "--fail-open-cmd":
			v, err := needVal()
			if err != nil {
				return err
			}
			failOpenCmd = v
		case "--json":
			asJSON = true
		default:
			return fmt.Errorf("%w: unexpected arg %q", errWatchdogUsage, args[i])
		}
	}
	if statePath == "" {
		return fmt.Errorf("%w: --state is required", errWatchdogUsage)
	}
	switch action {
	case "status":
		state, err := readFuseState(statePath)
		if err != nil {
			return err
		}
		if asJSON {
			enc, err := json.Marshal(state)
			if err != nil {
				return err
			}
			_, err = fmt.Fprintln(stdout, string(enc))
			return err
		}
		if state.Tripped {
			_, err = fmt.Fprintf(stdout, "tripped (%s)\n", state.Reason)
			return err
		}
		_, err = fmt.Fprintln(stdout, "ok")
		return err
	case "reset":
		if err := clearFuseState(statePath); err != nil {
			return err
		}
		if asJSON {
			_, err := fmt.Fprintln(stdout, `{"ok":true}`)
			return err
		}
		_, err := fmt.Fprintln(stdout, "watchdog fuse cleared")
		return err
	case "run":
		if len(coreArgs) == 0 {
			return fmt.Errorf("%w: core command required after --", errWatchdogUsage)
		}
		state, err := runWatchdogLoop(context.Background(), statePath, watchdogDeps{
			RunCore: func(ctx context.Context) (int, string) {
				cmd := exec.CommandContext(ctx, coreArgs[0], coreArgs[1:]...)
				var stderr bytes.Buffer
				cmd.Stderr = &stderr
				runErr := cmd.Run()
				code := 0
				if runErr != nil {
					var exitErr *exec.ExitError
					if errors.As(runErr, &exitErr) {
						code = exitErr.ExitCode()
					} else {
						code = 1
					}
				}
				return code, stderr.String()
			},
			FailOpen: func(ctx context.Context) error {
				if failOpenCmd == "" {
					return nil
				}
				cmd := exec.CommandContext(ctx, "sh", "-c", failOpenCmd)
				return cmd.Run()
			},
		})
		if err != nil {
			return err
		}
		if state.Tripped && asJSON {
			enc, err := json.Marshal(state)
			if err != nil {
				return err
			}
			_, err = fmt.Fprintln(stdout, string(enc))
			return err
		}
		if state.Tripped {
			return fmt.Errorf("watchdog fuse tripped: %s", state.Reason)
		}
		return nil
	default:
		return errWatchdogUsage
	}
}
