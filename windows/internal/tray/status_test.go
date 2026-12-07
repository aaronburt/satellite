package tray

import "testing"

func TestStatusTitle(t *testing.T) {
	want := map[string]string{
		"connected":    "Reporting: Connected",
		"connecting":   "Reporting: Connecting",
		"disconnected": "Reporting: Disconnected",
		"none":         "Reporting: No output set up",
		"":             "Reporting: Disconnected",
	}
	for in, out := range want {
		if got := StatusTitle(in); got != out {
			t.Errorf("StatusTitle(%q) = %q, want %q", in, got, out)
		}
	}
}
