package uk.co.aaronburt.satellite.telemetry

import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class BootTimeTest {

    private val now = Instant.parse("2026-12-06T12:00:00.600Z")

    @Test
    fun `boot time is now minus the time since boot, to the second`() {
        val boot = BootTime.stable(null, now, Duration.ofHours(30).plusMillis(250))
        assertEquals(Instant.parse("2026-12-05T06:00:00Z"), boot)
    }

    @Test
    fun `small drift keeps the previous value so the sensor does not change`() {
        val previous = Instant.parse("2026-12-05T06:00:00Z")
        val later = now.plusSeconds(900)
        // Uptime grew by exactly the time that passed, give or take a couple of seconds of jitter.
        val elapsed = Duration.ofHours(30).plusSeconds(900).plusSeconds(2)

        assertEquals(previous, BootTime.stable(previous, later, elapsed))
    }

    @Test
    fun `a reboot or a large clock correction moves it`() {
        val previous = Instant.parse("2026-12-05T06:00:00Z")

        val rebooted = BootTime.stable(previous, now, Duration.ofMinutes(3))
        assertEquals(Instant.parse("2026-12-06T11:57:00Z"), rebooted)

        val corrected = BootTime.stable(previous, now, Duration.ofHours(30).plusSeconds(60))
        assertEquals(Instant.parse("2026-12-05T05:59:00Z"), corrected)
    }

    @Test
    fun `drift right at the tolerance is still unchanged and just past it is not`() {
        val previous = Instant.parse("2026-12-05T06:00:00Z")
        val elapsedAtBoundary = Duration.between(previous.minusSeconds(5), now)
        assertEquals(previous, BootTime.stable(previous, now, elapsedAtBoundary))

        val elapsedPast = Duration.between(previous.minusSeconds(6), now)
        assertEquals(previous.minusSeconds(6), BootTime.stable(previous, now, elapsedPast))
    }

    @Test
    fun `formats as timezone-aware ISO 8601`() {
        assertEquals("2026-12-05T06:00:00Z", BootTime.format(Instant.parse("2026-12-05T06:00:00Z")))
    }
}
