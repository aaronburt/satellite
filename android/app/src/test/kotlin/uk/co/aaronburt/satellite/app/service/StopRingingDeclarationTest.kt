package uk.co.aaronburt.satellite.app.service

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uk.co.aaronburt.satellite.findphone.AndroidAlarmSound

/** The wiring between the ringing notification's Stop button and the receiver, which only the manifest holds. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StopRingingDeclarationTest {

    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun `the broadcast the Stop button sends is the one the receiver listens for, in this app only`() {
        val stop = Intent(AndroidAlarmSound.ACTION_STOP).setPackage(context.packageName)

        val receivers = context.packageManager.queryBroadcastReceivers(stop, 0)

        assertNotNull(receivers.singleOrNull { it.activityInfo.name == StopRingingReceiver::class.java.name })
    }

    @Test
    fun `no other app can send it, so none can silence the alarm or probe the phone`() {
        val info = context.packageManager.getReceiverInfo(ComponentName(context, StopRingingReceiver::class.java), 0)

        assertFalse(info.exported)
    }

    @Test
    fun `the app can ask for Do Not Disturb access, which the alarm needs to lift Do Not Disturb`() {
        val requested = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()

        assertTrue(Manifest.permission.ACCESS_NOTIFICATION_POLICY in requested)
    }

    @Test
    fun `the action is namespaced to this app`() {
        assertEquals("uk.co.aaronburt.satellite.action.STOP_RINGING", AndroidAlarmSound.ACTION_STOP)
    }
}
