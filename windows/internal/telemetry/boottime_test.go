package telemetry

import (
	"testing"
	"time"

	"satellite/internal/config"
)

func TestStableBootTimeFirstReadingIsNowMinusUptime(t *testing.T) {
	now := time.Date(2026, 12, 7, 12, 0, 30, 700_000_000, time.FixedZone("x", 3600))
	got := StableBootTime(time.Time{}, now, 90*time.Minute+12*time.Second)
	want := time.Date(2026, 12, 7, 9, 30, 18, 0, time.UTC) // truncated to the second, in UTC
	if !got.Equal(want) || got.Location() != time.UTC {
		t.Errorf("got %v, want %v", got, want)
	}
}

func TestStableBootTimeIgnoresJitter(t *testing.T) {
	boot := time.Date(2026, 12, 7, 8, 0, 0, 0, time.UTC)
	now := boot.Add(time.Hour)
	first := StableBootTime(time.Time{}, now, time.Hour)
	for _, jitter := range []time.Duration{-5 * time.Second, -2 * time.Second, time.Second, 5 * time.Second} {
		got := StableBootTime(first, now.Add(time.Minute), time.Hour+time.Minute+jitter)
		if !got.Equal(first) {
			t.Errorf("jitter %v moved the boot time to %v", jitter, got)
		}
	}
}

func TestStableBootTimeMovesAfterReboot(t *testing.T) {
	previous := time.Date(2026, 12, 7, 8, 0, 0, 0, time.UTC)
	now := time.Date(2026, 12, 7, 10, 0, 0, 0, time.UTC)
	got := StableBootTime(previous, now, 30*time.Second)
	if want := now.Add(-30 * time.Second); !got.Equal(want) {
		t.Errorf("got %v, want %v", got, want)
	}
}

func TestStableBootTimeMovesOnLargeClockCorrection(t *testing.T) {
	previous := time.Date(2026, 12, 7, 8, 0, 0, 0, time.UTC)
	now := time.Date(2026, 12, 7, 10, 0, 6, 0, time.UTC)
	got := StableBootTime(previous, now, 2*time.Hour) // 6 s later than before
	if got.Equal(previous) {
		t.Error("a 6 s step is more than the tolerance and should move the boot time")
	}
}

func TestWifiNameNeverUsesReservedStates(t *testing.T) {
	cases := map[string]string{
		"":          "disconnected",
		"   ":       "disconnected",
		"Home WiFi": "Home WiFi",
		" Cafe ":    "Cafe",
	}
	for in, want := range cases {
		got := WifiName(in)
		if got != want {
			t.Errorf("WifiName(%q) = %q, want %q", in, got, want)
		}
		if got == "unavailable" || got == "unknown" {
			t.Errorf("WifiName(%q) returned a state reserved by Home Assistant", in)
		}
	}
}

func TestHasSignificantDeltaForBootAndFreeSpace(t *testing.T) {
	base := Snapshot{LastBoot: "2026-12-07T08:00:00Z", Drives: []DiskInfo{{Mount: "C:", FreeGB: 100, UsedPercent: 50}}}

	same := base
	if HasSignificantDelta(base, same) {
		t.Error("identical snapshots must not be a delta")
	}

	rebooted := base
	rebooted.LastBoot = "2026-12-07T10:00:00Z"
	if !HasSignificantDelta(base, rebooted) {
		t.Error("a new boot time should be reported")
	}

	smaller := base
	smaller.Drives = []DiskInfo{{Mount: "C:", FreeGB: 98.5, UsedPercent: 50.2}}
	if !HasSignificantDelta(base, smaller) {
		t.Error("1 GB less free space should be reported")
	}

	tiny := base
	tiny.Drives = []DiskInfo{{Mount: "C:", FreeGB: 99.8, UsedPercent: 50.1}}
	if HasSignificantDelta(base, tiny) {
		t.Error("0.2 GB of change is below the threshold")
	}
}

func TestCollectorLastBootStaysSteadyBetweenReports(t *testing.T) {
	exp := config.ExposeConfig{Uptime: true}
	c := NewCollector()
	first := c.Collect(exp)
	if GetSystemUptimeSeconds() <= 0 {
		t.Skip("uptime is not available on this system")
	}
	if first.LastBoot == "" {
		t.Fatal("LastBoot should be set when uptime is exposed")
	}
	if _, err := time.Parse(time.RFC3339, first.LastBoot); err != nil {
		t.Fatalf("LastBoot %q is not RFC 3339: %v", first.LastBoot, err)
	}
	second := c.Collect(exp)
	if second.LastBoot != first.LastBoot {
		t.Errorf("LastBoot moved between two reports: %q then %q", first.LastBoot, second.LastBoot)
	}
	if off := c.Collect(config.ExposeConfig{}); off.LastBoot != "" {
		t.Errorf("LastBoot must be empty when uptime is not exposed, got %q", off.LastBoot)
	}
}
