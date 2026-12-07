package uk.co.aaronburt.satellite.deviceadmin

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidAdminPolicyTest {

    private val context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(DevicePolicyManager::class.java)
    private val component = ComponentName(context, "uk.co.aaronburt.satellite.app.service.SatelliteDeviceAdminReceiver")
    private val policy = AndroidAdminPolicy(context, AdminComponent(component))

    @Test
    fun `is not active until the user adds the admin`() {
        assertFalse(policy.isActive())
    }

    @Test
    fun `is active once the system lists this receiver as an admin`() {
        shadowOf(manager).setActiveAdmin(component)

        assertTrue(policy.isActive())
    }

    @Test
    fun `another app's admin is not this one`() {
        shadowOf(manager).setActiveAdmin(ComponentName("com.example", "com.example.Other"))

        assertFalse(policy.isActive())
    }

    @Test
    fun `removing it hands uninstall protection back`() {
        shadowOf(manager).setActiveAdmin(component)

        policy.remove()

        assertFalse(policy.isActive())
    }
}
