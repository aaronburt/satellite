package uk.co.aaronburt.satellite.app.service

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uk.co.aaronburt.satellite.feature.settings.notifications.NotificationAccess

/** What Android reads from the manifest about the listener, which no amount of Kotlin testing would catch. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NotificationListenerDeclarationTest {

    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun `the settings screen names the class that exists`() {
        assertEquals(SatelliteNotificationListener::class.java.name, NotificationAccess.LISTENER_CLASS_NAME)
    }

    @Test
    fun `the listener is declared with the permission only the system holds`() {
        val info = context.packageManager.getServiceInfo(
            ComponentName(context, SatelliteNotificationListener::class.java),
            PackageManager.GET_META_DATA,
        )

        assertEquals("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", info.permission)
        assertTrue("the system must be able to bind it", info.exported)
    }

    @Test
    fun `the system can find it by the listener action`() {
        val services = context.packageManager.queryIntentServices(
            Intent("android.service.notification.NotificationListenerService").setPackage(context.packageName),
            0,
        )

        assertNotNull(services.singleOrNull { it.serviceInfo.name == SatelliteNotificationListener::class.java.name })
    }

    @Test
    fun `no broad package visibility is requested`() {
        val requested = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()

        assertTrue(
            "listing launchable apps uses <queries>, not QUERY_ALL_PACKAGES",
            "android.permission.QUERY_ALL_PACKAGES" !in requested,
        )
    }
}
