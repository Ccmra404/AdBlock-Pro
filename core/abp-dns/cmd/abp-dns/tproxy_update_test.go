package main

import (
	"reflect"
	"testing"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/tproxy"
)

func TestDiffUIDRanges(t *testing.T) {
	base := tproxy.BuildUIDRanges(nil, false, tproxy.DefaultMinUID, tproxy.DefaultMaxUID, tproxyExemptRanges(nil, 0))
	withOne := tproxy.BuildUIDRanges(nil, false, tproxy.DefaultMinUID, tproxy.DefaultMaxUID, tproxyExemptRanges([]uint32{10200}, 0))
	withTwo := tproxy.BuildUIDRanges(nil, false, tproxy.DefaultMinUID, tproxy.DefaultMaxUID, tproxyExemptRanges([]uint32{10200, 10300}, 0))

	toAdd, toDel := diffUIDRanges(withOne, base)
	if len(toAdd) != 2 || len(toDel) != 1 {
		t.Fatalf("add=%v del=%v, want 2 added and 1 deleted", toAdd, toDel)
	}
	if !reflect.DeepEqual(toDel, base) {
		t.Fatalf("del=%v, want %v", toDel, base)
	}

	// Adding a second UID keeps the untouched lower range [10000, 10199] out of both sets.
	toAdd2, toDel2 := diffUIDRanges(withTwo, withOne)
	if len(toAdd2) != 2 || len(toDel2) != 1 {
		t.Fatalf("second split add=%v del=%v, want 2 added and 1 deleted", toAdd2, toDel2)
	}
	for _, r := range append(toAdd2, toDel2...) {
		if r.Start == 10000 && r.End == 10199 {
			t.Fatalf("unchanged lower range %v should not be churned", r)
		}
	}
}
