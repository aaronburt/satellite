//go:build windows

package tray

import (
	"slices"
	"testing"
)

func TestLeftClicks(t *testing.T) {
	const up, dbl, right, move = 0x0202, 0x0203, 0x0205, 0x0200
	for name, test := range map[string]struct {
		events []uintptr
		want   []string
	}{
		"one click":                    {[]uintptr{move, 0x0201, up}, []string{"single"}},
		"two slow clicks":              {[]uintptr{up, up}, []string{"single", "single"}},
		"double click":                 {[]uintptr{up, dbl, up}, []string{"single", "double"}},
		"a click after a double click": {[]uintptr{up, dbl, up, up}, []string{"single", "double", "single"}},
		"right click":                  {[]uintptr{right}, nil},
	} {
		var clicks leftClicks
		var got []string
		for _, event := range test.events {
			single, double, handled := clicks.handle(event)
			if handled != (event == up || event == dbl) {
				t.Errorf("%s: event %#x handled = %v", name, event, handled)
			}
			if single {
				got = append(got, "single")
			}
			if double {
				got = append(got, "double")
			}
		}
		if !slices.Equal(got, test.want) {
			t.Errorf("%s: got %v, want %v", name, got, test.want)
		}
	}
}
