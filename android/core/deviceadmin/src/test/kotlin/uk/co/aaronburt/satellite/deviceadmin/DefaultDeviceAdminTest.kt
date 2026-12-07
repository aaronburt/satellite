package uk.co.aaronburt.satellite.deviceadmin

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import uk.co.aaronburt.satellite.model.LockResult

@RunWith(RobolectricTestRunner::class)
class DefaultDeviceAdminTest {

    private class FakePolicy(var active: Boolean = false) : AdminPolicy {
        var locks = 0
        var removals = 0
        var failedAttemptsRead = 3

        /** When set, the system revokes the admin during the next call, as when the user switches it off. */
        var revokeOnNextCall = false

        override fun isActive() = active

        override fun lockNow() {
            guard()
            locks++
        }

        override fun failedAttempts(): Int {
            guard()
            return failedAttemptsRead
        }

        override fun remove() {
            removals++
            active = false
        }

        private fun guard() {
            if (revokeOnNextCall) active = false
            if (!active) throw SecurityException("not an active admin")
        }
    }

    private val component = AdminComponent(ComponentName("uk.co.aaronburt.satellite", "x.Receiver"))
    private val policy = FakePolicy()
    private val admin = DefaultDeviceAdmin(policy, component)

    @Test
    fun `starts with whatever the system says`() {
        assertFalse(admin.active.value)
        assertTrue(DefaultDeviceAdmin(FakePolicy(active = true), component).active.value)
    }

    @Test
    fun `refresh follows the system when the user switches it on or off elsewhere`() {
        policy.active = true
        assertFalse("not read until asked", admin.active.value)

        admin.refresh()
        assertTrue(admin.active.value)

        policy.active = false
        admin.refresh()
        assertFalse(admin.active.value)
    }

    @Test
    fun `locks the screen when active`() {
        policy.active = true

        assertEquals(LockResult.LOCKED, admin.lockNow())

        assertEquals(1, policy.locks)
    }

    @Test
    fun `does not try to lock without admin, and says so`() {
        assertEquals(LockResult.NOT_ADMIN, admin.lockNow())

        assertEquals(0, policy.locks)
    }

    @Test
    fun `notices the user switched admin off since the app last looked`() {
        policy.active = true
        admin.refresh()
        policy.active = false

        assertEquals(LockResult.NOT_ADMIN, admin.lockNow())

        assertFalse(admin.active.value)
    }

    @Test
    fun `admin revoked between the check and the lock is reported, not thrown`() {
        policy.active = true
        policy.revokeOnNextCall = true

        assertEquals(LockResult.NOT_ADMIN, admin.lockNow())

        assertFalse(admin.active.value)
    }

    @Test
    fun `disabling removes the admin and updates the state`() {
        policy.active = true
        admin.refresh()

        admin.disable()

        assertEquals(1, policy.removals)
        assertFalse(admin.active.value)
    }

    @Test
    fun `reads the failed attempts while active`() {
        policy.active = true
        policy.failedAttemptsRead = 7

        assertEquals(7, admin.failedAttempts())
    }

    @Test
    fun `failed attempts read as zero rather than crashing when the admin is gone`() {
        assertEquals(0, admin.failedAttempts())
    }

    @Test
    fun `the enable intent opens the system's activate screen for this app's receiver`() {
        val intent = admin.enableIntent("because")

        assertEquals(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN, intent.action)
        val target = intent.getParcelableExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, ComponentName::class.java)
        assertEquals(component.name, target)
        assertEquals("because", intent.getStringExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION))
    }
}
