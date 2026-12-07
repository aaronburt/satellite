package uk.co.aaronburt.satellite.app.service

import android.app.Application
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uk.co.aaronburt.satellite.model.UnlockFailure
import uk.co.aaronburt.satellite.reporter.UnlockAlerts
import uk.co.aaronburt.satellite.testing.FakeDeviceAdmin

/** What the receiver does with what Android tells it. Hilt's injection is replaced by plain fields. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SatelliteDeviceAdminReceiverTest {

    private val context = RuntimeEnvironment.getApplication()
    private val admin = FakeDeviceAdmin(granted = false)
    private val reported = mutableListOf<UnlockFailure>()

    private val receiver = SatelliteDeviceAdminReceiver().also {
        it.deviceAdmin = admin
        it.unlockAlerts = UnlockAlerts { failure -> reported += failure }
        it.clock = { NOW }
    }

    @Test
    fun `a wrong unlock attempt is reported with the count and the time`() {
        admin.failedAttemptsRead = 3

        receiver.onPasswordFailed(context, Intent())

        assertEquals(listOf(UnlockFailure(failedAttempts = 3, timestampMillis = NOW)), reported)
    }

    @Test
    fun `every wrong attempt is its own report`() {
        admin.failedAttemptsRead = 1
        receiver.onPasswordFailed(context, Intent())
        admin.failedAttemptsRead = 2
        receiver.onPasswordFailed(context, Intent())

        assertEquals(listOf(1, 2), reported.map { it.failedAttempts })
    }

    @Test
    fun `the app learns at once when the user switches admin on or off`() {
        admin.granted = true
        assertFalse("not told yet", admin.active.value)
        receiver.onEnabled(context, Intent())
        assertTrue(admin.active.value)

        admin.granted = false
        receiver.onDisabled(context, Intent())
        assertFalse(admin.active.value)
    }

    @Test
    fun `switching it off warns what is lost`() {
        val warning = receiver.onDisableRequested(context, Intent()).toString()

        assertTrue(warning, "uninstalled" in warning)
    }

    private companion object {
        const val NOW = 1_792_800_000_000L
    }
}
