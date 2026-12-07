package uk.co.aaronburt.satellite.app.service

import android.app.Application
import android.app.admin.DeviceAdminInfo
import android.app.admin.DeviceAdminReceiver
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
import org.xmlpull.v1.XmlPullParser
import uk.co.aaronburt.satellite.app.R

/**
 * What the manifest and res/xml/device_admin.xml promise the system, which is what Android shows the user
 * on its "Activate device admin" screen. The promise is that the app asks for the two things it uses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DeviceAdminDeclarationTest {

    private val context = RuntimeEnvironment.getApplication()
    private val component = ComponentName(context, SatelliteDeviceAdminReceiver::class.java)

    private fun adminInfo(): DeviceAdminInfo {
        val resolved = context.packageManager.queryBroadcastReceivers(
            Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED).setPackage(context.packageName),
            PackageManager.GET_META_DATA,
        ).single { it.activityInfo.name == SatelliteDeviceAdminReceiver::class.java.name }
        return DeviceAdminInfo(context, resolved)
    }

    @Test
    fun `the system finds the receiver as a device admin`() {
        assertEquals(component, adminInfo().component)
    }

    @Test
    fun `only the system can bind to it`() {
        val info = context.packageManager.getReceiverInfo(component, 0)

        assertEquals("android.permission.BIND_DEVICE_ADMIN", info.permission)
        assertTrue(info.exported)
    }

    @Test
    fun `it asks to lock the screen and to watch unlock attempts`() {
        val info = adminInfo()

        assertTrue(info.usesPolicy(DeviceAdminInfo.USES_POLICY_FORCE_LOCK))
        assertTrue(info.usesPolicy(DeviceAdminInfo.USES_POLICY_WATCH_LOGIN))
    }

    @Test
    fun `it asks for nothing else, above all not to wipe the phone or change its password`() {
        val info = adminInfo()

        listOf(
            DeviceAdminInfo.USES_POLICY_WIPE_DATA,
            DeviceAdminInfo.USES_POLICY_RESET_PASSWORD,
            DeviceAdminInfo.USES_POLICY_LIMIT_PASSWORD,
            DeviceAdminInfo.USES_POLICY_EXPIRE_PASSWORD,
            DeviceAdminInfo.USES_POLICY_DISABLE_CAMERA,
            DeviceAdminInfo.USES_POLICY_DISABLE_KEYGUARD_FEATURES,
            DeviceAdminInfo.USES_ENCRYPTED_STORAGE,
        ).forEach { assertFalse("policy $it must not be requested", info.usesPolicy(it)) }
    }

    @Test
    fun `the policy file lists exactly two policies`() {
        val parser = context.resources.getXml(R.xml.device_admin)
        val policies = mutableListOf<String>()
        var event = parser.next()
        var inPolicies = false
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                if (parser.name == "uses-policies") {
                    inPolicies = true
                } else if (inPolicies) {
                    policies += parser.name
                }
            }
            event = parser.next()
        }

        assertEquals(listOf("force-lock", "watch-login"), policies)
    }

    @Test
    fun `the warning shown when switching it off is there`() {
        assertNotNull(context.getString(R.string.device_admin_disable_warning))
    }
}
