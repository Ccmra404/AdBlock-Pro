package socketmark

import "testing"

func TestDefaultBypassMark(t *testing.T) {
	// The mark must sit outside the low 20 fwmark bits Android uses.
	if DefaultBypassMark != 0x20000000 {
		t.Fatalf("DefaultBypassMark = %#x, want 0x20000000", DefaultBypassMark)
	}
}

func TestControlDisabled(t *testing.T) {
	for _, mark := range []int{0, -1} {
		if Control(mark) != nil {
			t.Fatalf("Control(%d) returned a hook, want nil", mark)
		}
	}
}

func TestControlEnabled(t *testing.T) {
	if Control(1) == nil {
		t.Fatal("Control(1) returned nil, want an SO_MARK hook")
	}
}
