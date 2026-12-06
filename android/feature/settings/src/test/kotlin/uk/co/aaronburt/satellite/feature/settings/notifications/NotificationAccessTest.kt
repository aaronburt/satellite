package uk.co.aaronburt.satellite.feature.settings.notifications

import android.content.ComponentName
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class NotificationAccessTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    private fun grant(vararg components: ComponentName) {
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            components.joinToString(":") { it.flattenToString() },
        )
    }

    @Test
    fun `is off until the user switches it on`() {
        assertFalse(NotificationAccess.isGranted(context))
    }

    @Test
    fun `is on when this app's listener is enabled`() {
        grant(ComponentName(context.packageName, NotificationAccess.LISTENER_CLASS_NAME))

        assertTrue(NotificationAccess.isGranted(context))
    }

    @Test
    fun `another app's access is not ours`() {
        grant(ComponentName("com.other.app", "com.other.app.Listener"))

        assertFalse(NotificationAccess.isGranted(context))
    }

    @Test
    fun `ours counts even among others`() {
        grant(
            ComponentName("com.other.app", "com.other.app.Listener"),
            ComponentName(context.packageName, NotificationAccess.LISTENER_CLASS_NAME),
        )

        assertTrue(NotificationAccess.isGranted(context))
    }

    @Test
    @Config(sdk = [30])
    fun `from Android 11 it opens this app's own entry first, then the list`() {
        val intents = NotificationAccess.settingsIntents(context)

        assertEquals(2, intents.size)
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, intents[0].action)
        assertEquals(
            ComponentName(context.packageName, NotificationAccess.LISTENER_CLASS_NAME).flattenToString(),
            intents[0].getStringExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME),
        )
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, intents[1].action)
    }

    @Test
    @Config(sdk = [28])
    fun `before Android 11 it opens the list`() {
        val intents = NotificationAccess.settingsIntents(context)

        assertEquals(listOf(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), intents.map { it.action })
    }

    @Test
    fun `opening starts the first screen the phone has`() {
        assertTrue(NotificationAccess.openSettings(context))

        val started = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, started.action)
    }

    @Test
    fun `opening says so when the phone has no such screen`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).checkActivities(true) // starting an activity nothing handles now throws

        assertFalse(NotificationAccess.openSettings(context))
    }
}
