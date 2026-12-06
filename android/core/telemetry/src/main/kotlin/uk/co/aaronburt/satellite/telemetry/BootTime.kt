package uk.co.aaronburt.satellite.telemetry

import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * When the phone last booted, as the timestamp Home Assistant's `timestamp` device class expects.
 *
 * It is the wall clock minus the time since boot (which counts deep sleep), so two reads a few
 * seconds apart differ by clock rounding and small NTP corrections. Left alone, the sensor would
 * change state on nearly every report; [stable] keeps the previous value while the new one is
 * within [TOLERANCE], so it only moves after a real reboot or a real clock correction.
 */
object BootTime {

    /** Drift below which the boot time is considered unchanged. */
    val TOLERANCE: Duration = Duration.ofSeconds(5)

    /**
     * The boot time for [now] and [elapsedSinceBoot], to the second, or [previous] if that is still
     * within [TOLERANCE] of it.
     */
    fun stable(previous: Instant?, now: Instant, elapsedSinceBoot: Duration): Instant {
        val current = now.minus(elapsedSinceBoot).truncatedTo(ChronoUnit.SECONDS)
        return previous?.takeIf { Duration.between(it, current).abs() <= TOLERANCE } ?: current
    }

    /** ISO 8601 in UTC with a `Z` offset ("2026-12-04T08:12:31Z"): timezone-aware, as Home Assistant requires. */
    fun format(boot: Instant): String = boot.toString()
}
