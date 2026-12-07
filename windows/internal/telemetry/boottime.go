package telemetry

import "time"

// bootTolerance is the drift below which the boot time is considered unchanged.
const bootTolerance = 5 * time.Second

// StableBootTime is when the system booted, to the second: now minus the time
// since boot. Two reads a few seconds apart differ by clock rounding and small
// clock corrections, which would change the value on nearly every report, so the
// previous value is kept while the new one is within bootTolerance of it. It only
// moves after a real reboot or a real clock correction.
func StableBootTime(previous, now time.Time, uptime time.Duration) time.Time {
	current := now.Add(-uptime).UTC().Truncate(time.Second)
	if !previous.IsZero() {
		drift := current.Sub(previous)
		if drift < 0 {
			drift = -drift
		}
		if drift <= bootTolerance {
			return previous
		}
	}
	return current
}
