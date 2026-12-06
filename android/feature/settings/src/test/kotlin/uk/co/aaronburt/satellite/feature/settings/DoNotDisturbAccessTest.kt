package uk.co.aaronburt.satellite.feature.settings

import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class DoNotDisturbAccessTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @Test
    fun `is off until the user grants it`() {
        shadowOf(notifications).setNotificationPolicyAccessGranted(false)

        assertFalse(DoNotDisturbAccess.isGranted(context))
    }

    @Test
    fun `is on once the user grants it`() {
        shadowOf(notifications).setNotificationPolicyAccessGranted(true)

        assertTrue(DoNotDisturbAccess.isGranted(context))
    }

    @Test
    fun `opens the system screen where it is switched on`() {
        assertTrue(DoNotDisturbAccess.openSettings(context))

        val started = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertEquals(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, started.action)
    }
}
