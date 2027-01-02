//go:build linux

package sni

import (
	"encoding/binary"
	"testing"
)

func TestNFQueueConfigRequestsSplitFailOpenAndUIDGID(t *testing.T) {
	reqs := nfQueueConfigRequests(5595)
	var flagReqs []nfRequest
	for _, r := range reqs {
		if r.name == "flags_fail_open" || r.name == "flags_uid_gid" {
			flagReqs = append(flagReqs, r)
		}
	}
	if len(flagReqs) != 2 {
		t.Fatalf("expected 2 split flags requests, got %d", len(flagReqs))
	}
	if flagReqs[0].name != "flags_fail_open" || flagReqs[1].name != "flags_uid_gid" {
		t.Fatalf("unexpected flags order: %v, %v", flagReqs[0].name, flagReqs[1].name)
	}
	wantMasks := []uint32{nfqaCfgFFailOpen, nfqaCfgFUIDGID}
	for i, r := range flagReqs {
		attrs := splitNFAttrs(t, r.msg)
		rawMask, ok := findNFAttr(attrs, nfqaCfgMask)
		if !ok || len(rawMask) != 4 {
			t.Fatalf("%s missing nfqaCfgMask", r.name)
		}
		if got := binary.BigEndian.Uint32(rawMask); got != wantMasks[i] {
			t.Fatalf("%s mask = %#x, want %#x", r.name, got, wantMasks[i])
		}
	}
}
