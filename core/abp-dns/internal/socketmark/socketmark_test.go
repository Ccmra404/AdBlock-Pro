package socketmark

import "testing"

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
