package main

import (
	"bytes"
	"context"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestFailureTrackerWindowAndBackoff(t *testing.T) {
	ft := newFailureTracker()
	base := time.Date(2026, 12, 19, 23, 0, 0, 0, time.UTC)

	c1, trip1, b1 := ft.record(base)
	if c1 != 1 || trip1 || b1 != 2*time.Second {
		t.Fatalf("first = (%d,%v,%v), want (1,false,2s)", c1, trip1, b1)
	}
	c2, trip2, b2 := ft.record(base.Add(30 * time.Second))
	if c2 != 2 || trip2 || b2 != 5*time.Second {
		t.Fatalf("second = (%d,%v,%v), want (2,false,5s)", c2, trip2, b2)
	}
	// After more than 5 minutes, old failures age out of the sliding window.
	c3, trip3, b3 := ft.record(base.Add(6 * time.Minute))
	if c3 != 1 || trip3 || b3 != 2*time.Second {
		t.Fatalf("after window = (%d,%v,%v), want (1,false,2s)", c3, trip3, b3)
	}
	// Two more within the new window trip the fuse on the 3rd failure.
	ft.record(base.Add(7 * time.Minute))
	c5, trip5, _ := ft.record(base.Add(8 * time.Minute))
	if c5 != 3 || !trip5 {
		t.Fatalf("third in window = (%d,%v), want (3,true)", c5, trip5)
	}
}

func TestTailBufferBoundsMemoryAndUTF8(t *testing.T) {
	tb := newTailBuffer(8)
	_, _ = tb.Write([]byte("hello世界"))
	got := tb.String()
	if len(got) > 8 {
		t.Fatalf("tail len = %d, want <= 8 (%q)", len(got), got)
	}
	if !strings.HasSuffix(got, "界") {
		t.Fatalf("tail = %q, want suffix 界", got)
	}
}

func TestWatchdogLoopTripsFailOpenAndPersistsState(t *testing.T) {
	dir := t.TempDir()
	statePath := filepath.Join(dir, "watchdog-fuse.json")
	now := time.Date(2026, 12, 19, 23, 0, 0, 0, time.UTC)
	var sleeps []time.Duration
	var runs int
	var failOpenCalled bool

	state, err := runWatchdogLoop(context.Background(), statePath, watchdogDeps{
		Now: func() time.Time {
			now = now.Add(10 * time.Second)
			return now
		},
		Sleep: func(_ context.Context, d time.Duration) error {
			sleeps = append(sleeps, d)
			return nil
		},
		RunCore: func(_ context.Context) (int, string) {
			runs++
			return 137, "boom\n" + strings.Repeat("x", 600)
		},
		FailOpen: func(_ context.Context) error {
			failOpenCalled = true
			return nil
		},
	})
	if err != nil {
		t.Fatalf("runWatchdogLoop: %v", err)
	}
	if runs != 3 || !failOpenCalled || !state.Tripped {
		t.Fatalf("unexpected result: runs=%d failOpen=%v state=%+v", runs, failOpenCalled, state)
	}
	if len(sleeps) != 2 || sleeps[0] != 2*time.Second || sleeps[1] != 5*time.Second {
		t.Fatalf("sleeps = %v, want [2s 5s]", sleeps)
	}
	if len(state.Stderr) > watchdogMaxStderr {
		t.Fatalf("stderr tail not truncated: len=%d", len(state.Stderr))
	}

	got, err := readFuseState(statePath)
	if err != nil || !got.Tripped || got.ExitCode != 137 || got.Failures != 3 {
		t.Fatalf("persisted state = (%+v, %v)", got, err)
	}

	// Relaunching `watchdog run` while tripped must refuse without executing core.
	var runBuf bytes.Buffer
	if err := runWatchdog([]string{"run", "--state", statePath, "--json", "--", "false"}, &runBuf); err == nil {
		t.Fatal("expected run to refuse when fuse is already tripped")
	}
	if !strings.Contains(runBuf.String(), `"tripped":true`) {
		t.Fatalf("expected tripped JSON on stdout, got %q", runBuf.String())
	}

	var buf bytes.Buffer
	if err := runWatchdog([]string{"status", "--state", statePath, "--json"}, &buf); err != nil {
		t.Fatalf("status: %v", err)
	}
	if !strings.Contains(buf.String(), `"tripped":true`) {
		t.Fatalf("status JSON = %s", buf.String())
	}
	buf.Reset()
	if err := runWatchdog([]string{"reset", "--state", statePath}, &buf); err != nil {
		t.Fatalf("reset: %v", err)
	}
	cleared, err := readFuseState(statePath)
	if err != nil || cleared.Tripped {
		t.Fatalf("expected cleared state, got (%+v, %v)", cleared, err)
	}
}
