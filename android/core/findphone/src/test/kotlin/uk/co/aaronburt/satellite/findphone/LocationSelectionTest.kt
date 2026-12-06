package uk.co.aaronburt.satellite.findphone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocationFix

class LocationSelectionTest {

    private fun fix(accuracy: Float?, time: Long = 1_000, provider: String = "gps") =
        LocationFix(1.0, 2.0, accuracyMeters = accuracy, timeMillis = time, provider = provider)

    // --- LocationAccess ---

    private fun failure(
        precise: Boolean = true,
        approximate: Boolean = true,
        background: Boolean = true,
        enabled: Boolean = true
    ) = LocationAccess.failure(precise, approximate, background, enabled)

    @Test
    fun `nothing is in the way when everything is granted and switched on`() {
        assertNull(failure())
    }

    @Test
    fun `no location permission at all is permission denied, before anything else`() {
        assertEquals(
            LocateFailure.PERMISSION_DENIED,
            failure(precise = false, approximate = false, background = false, enabled = false),
        )
    }

    @Test
    fun `approximate location alone is enough to look`() {
        assertNull(failure(precise = false, approximate = true))
    }

    @Test
    fun `without all-the-time access a request from the background cannot be answered`() {
        assertEquals(LocateFailure.BACKGROUND_LOCATION_NEEDED, failure(background = false))
    }

    @Test
    fun `the device Location switch being off is reported last, once the permissions are right`() {
        assertEquals(LocateFailure.LOCATION_OFF, failure(enabled = false))
        assertEquals(LocateFailure.BACKGROUND_LOCATION_NEEDED, failure(background = false, enabled = false))
    }

    // --- FixSelection ---

    @Test
    fun `the more accurate fix wins`() {
        val best = FixSelection.best(listOf(fix(50f, provider = "network"), fix(8f, provider = "gps")))

        assertEquals("gps", best?.provider)
    }

    @Test
    fun `a fix with no accuracy is trusted least`() {
        val best = FixSelection.best(listOf(fix(null, provider = "unknown"), fix(900f, provider = "network")))

        assertEquals("network", best?.provider)
    }

    @Test
    fun `between equally accurate fixes the newer wins`() {
        val best = FixSelection.best(listOf(fix(10f, time = 1_000), fix(10f, time = 5_000)))

        assertEquals(5_000L, best?.timeMillis)
    }

    @Test
    fun `no fixes, no best`() {
        assertNull(FixSelection.best(emptyList()))
    }

    @Test
    fun `a fix is good enough at the threshold but not beyond it`() {
        assertTrue(FixSelection.isGoodEnough(fix(FixSelection.GOOD_ENOUGH_METERS)))
        assertFalse(FixSelection.isGoodEnough(fix(FixSelection.GOOD_ENOUGH_METERS + 1)))
        assertFalse(FixSelection.isGoodEnough(fix(null)))
    }

    @Test
    fun `a measured position is preferred over a remembered one even if the remembered one is more accurate`() {
        val now = 100_000L

        val chosen = FixSelection.choose(
            measured = listOf(fix(200f, time = now, provider = "network")),
            remembered = listOf(fix(5f, time = now - 1_000, provider = "gps")),
            nowMillis = now,
        )

        assertEquals("network", chosen?.provider)
    }

    @Test
    fun `with nothing measured a recent remembered position is used, keeping its own time`() {
        val now = 10_000_000L
        val remembered = fix(20f, time = now - 60_000)

        assertEquals(remembered, FixSelection.choose(emptyList(), listOf(remembered), now))
    }

    @Test
    fun `a remembered position older than the limit is not an answer`() {
        val now = 10_000_000L
        val stale = fix(5f, time = now - FixSelection.MAX_REMEMBERED_AGE_MILLIS - 1)

        assertNull(FixSelection.choose(emptyList(), listOf(stale), now))
    }

    @Test
    fun `a remembered position stamped in the future is not trusted`() {
        val now = 10_000_000L

        assertNull(FixSelection.choose(emptyList(), listOf(fix(5f, time = now + 60_000)), now))
    }

    @Test
    fun `the freshest of the recent remembered positions with the best accuracy is chosen`() {
        val now = 10_000_000L

        val chosen = FixSelection.choose(
            emptyList(),
            listOf(
                fix(100f, time = now - 1_000, provider = "network"),
                fix(10f, time = now - 600_000, provider = "gps")
            ),
            now,
        )

        assertEquals("gps", chosen?.provider)
    }
}
