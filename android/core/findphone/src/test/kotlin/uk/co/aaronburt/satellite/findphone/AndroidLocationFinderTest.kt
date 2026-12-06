package uk.co.aaronburt.satellite.findphone

import android.Manifest
import android.location.Location
import android.location.LocationManager
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocateResult

@RunWith(RobolectricTestRunner::class)
class AndroidLocationFinderTest {

    private val context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(LocationManager::class.java)
    private val finder = AndroidLocationFinder(context)

    private fun grantAll() = shadowOf(context).grantPermissions(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.ACCESS_BACKGROUND_LOCATION,
    )

    private fun failure(result: LocateResult) = (result as LocateResult.Failed).reason

    @Test
    fun `without any location permission it says so and reads nothing`() = runTest {
        assertEquals(LocateFailure.PERMISSION_DENIED, failure(finder.locate()))
    }

    @Test
    fun `precise location without all-the-time access is reported as needing it`() = runTest {
        shadowOf(context).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )

        assertEquals(LocateFailure.BACKGROUND_LOCATION_NEEDED, failure(finder.locate()))
    }

    @Test
    fun `with the device Location switch off it says so`() = runTest {
        grantAll()
        shadowOf(manager).setLocationEnabled(false)

        assertEquals(LocateFailure.LOCATION_OFF, failure(finder.locate()))
    }

    @Test
    fun `with every provider off and nothing remembered it times out`() = runTest {
        grantAll()
        shadowOf(manager).setLocationEnabled(true)
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).forEach {
            shadowOf(manager).setProviderEnabled(it, false)
        }

        assertEquals(LocateFailure.TIMED_OUT, failure(finder.locate()))
    }

    @Test
    fun `reports the fix a provider delivers, with what it knows about it`() = runTest {
        grantAll()
        shadowOf(manager).setLocationEnabled(true)
        shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowOf(manager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)

        val result = async { finder.locate() }
        runCurrent()
        shadowOf(manager).simulateLocation(
            Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 51.5007
                longitude = -0.1246
                accuracy = 6f
                time = System.currentTimeMillis()
            },
        )

        val found = result.await() as LocateResult.Found
        assertEquals(51.5007, found.fix.latitude, 0.0)
        assertEquals(-0.1246, found.fix.longitude, 0.0)
        assertEquals(6f, found.fix.accuracyMeters)
        assertEquals(LocationManager.GPS_PROVIDER, found.fix.provider)
    }

    @Test
    fun `a Location converts to a fix, leaving out readings the provider did not supply`() {
        val fix = Location("network").apply {
            latitude = 1.0
            longitude = 2.0
            time = 77
        }.toFix()

        assertEquals(null, fix.accuracyMeters)
        assertEquals(null, fix.altitudeMeters)
        assertEquals(null, fix.speedMetersPerSecond)
        assertEquals(null, fix.bearingDegrees)
        assertEquals(77L, fix.timeMillis)
        assertTrue(fix.provider == "network")
    }
}
