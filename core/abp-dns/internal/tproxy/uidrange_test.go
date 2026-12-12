package tproxy

import (
	"reflect"
	"testing"
)

func TestDefaultUIDBounds(t *testing.T) {
	if DefaultMinUID != 10000 {
		t.Fatalf("DefaultMinUID = %d, want 10000 (system UIDs 0-9999 must stay excluded)", DefaultMinUID)
	}
	if DefaultMaxUID != 0xFFFFFFFE {
		t.Fatalf("DefaultMaxUID = %#x, want 0xFFFFFFFE", DefaultMaxUID)
	}
	got := BuildUIDRanges(nil, false, DefaultMinUID, DefaultMaxUID, nil)
	want := []UIDRange{{Start: DefaultMinUID, End: DefaultMaxUID}}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("default ranges = %v, want %v", got, want)
	}
}

func TestBuildUIDRanges(t *testing.T) {
	const maxUID = 4294967294
	tests := []struct {
		name      string
		uids      []uint32
		whitelist bool
		min, max  uint32
		exempt    []UIDRange
		want      []UIDRange
	}{
		{
			name: "blacklist without exclusions intercepts everything",
			min:  0, max: 100,
			want: []UIDRange{{Start: 0, End: 100}},
		},
		{
			name:      "whitelist without entries intercepts nothing",
			whitelist: true, min: 0, max: 100,
			want: nil,
		},
		{
			name: "blacklist merges adjacent excluded uids",
			uids: []uint32{10, 11, 12}, min: 0, max: 100,
			want: []UIDRange{{Start: 0, End: 9}, {Start: 13, End: 100}},
		},
		{
			name: "blacklist handles first and last uid",
			uids: []uint32{0, 100}, min: 0, max: 100,
			want: []UIDRange{{Start: 1, End: 99}},
		},
		{
			name: "blacklist drops duplicates and accepts unsorted input",
			uids: []uint32{50, 10, 50, 11}, min: 0, max: 100,
			want: []UIDRange{{Start: 0, End: 9}, {Start: 12, End: 49}, {Start: 51, End: 100}},
		},
		{
			name: "blacklist ignores uids outside the bounds",
			uids: []uint32{5, 200}, min: 0, max: 100,
			want: []UIDRange{{Start: 0, End: 4}, {Start: 6, End: 100}},
		},
		{
			name: "blacklist skips the resolver uid",
			min:  0, max: 100, exempt: []UIDRange{{Start: 0, End: 0}},
			want: []UIDRange{{Start: 1, End: 100}},
		},
		{
			name: "blacklist cuts a system range out of the middle",
			min:  0, max: 20, exempt: []UIDRange{{Start: 5, End: 10}},
			want: []UIDRange{{Start: 0, End: 4}, {Start: 11, End: 20}},
		},
		{
			name: "whitelist merges adjacent app uids",
			uids: []uint32{30, 31, 20}, whitelist: true, min: 0, max: 100,
			want: []UIDRange{{Start: 20, End: 20}, {Start: 30, End: 31}},
		},
		{
			name: "whitelist removes the system range",
			uids: []uint32{1000, 10123, 20000}, whitelist: true, min: 0, max: maxUID,
			exempt: []UIDRange{{Start: 0, End: 9999}},
			want:   []UIDRange{{Start: 10123, End: 10123}, {Start: 20000, End: 20000}},
		},
		{
			name: "whitelist clips entries to the bounds",
			uids: []uint32{5, 50, 200}, whitelist: true, min: 10, max: 100,
			want: []UIDRange{{Start: 50, End: 50}},
		},
		{
			name: "invalid bounds yield no ranges",
			min:  10, max: 5,
			want: nil,
		},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			got := BuildUIDRanges(tc.uids, tc.whitelist, tc.min, tc.max, tc.exempt)
			if !reflect.DeepEqual(got, tc.want) {
				t.Fatalf("BuildUIDRanges(%v, %v, %d, %d, %v) = %v, want %v",
					tc.uids, tc.whitelist, tc.min, tc.max, tc.exempt, got, tc.want)
			}
		})
	}
}
