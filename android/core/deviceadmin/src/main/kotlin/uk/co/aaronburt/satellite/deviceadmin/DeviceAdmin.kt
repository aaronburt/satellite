package uk.co.aaronburt.satellite.deviceadmin

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uk.co.aaronburt.satellite.model.LockResult

/**
 * The app's device admin: an opt-in that Android itself enforces. While it is active the system refuses
 * to uninstall the app (the admin has to be switched off first, in Settings), the app can lock the
 * screen, and it hears about wrong unlock attempts.
 *
 * It is deliberately the light kind of admin. It asks for only the `force-lock` and `watch-login`
 * policies, never for wiping the phone, resetting its password or anything else, and it is not a device
 * owner.
 */
interface DeviceAdmin {

    /** True while the user has device admin switched on for this app. */
    val active: StateFlow<Boolean>

    /** Reads the system's answer again, after the user came back from the screen where it is changed. */
    fun refresh()

    /**
     * The intent for the system screen that asks the user to switch device admin on. [explanation] is
     * shown on that screen. Only the user can say yes, and only there.
     */
    fun enableIntent(explanation: String): Intent

    /** Switches device admin off. The app can be uninstalled again afterwards. */
    fun disable()

    /** Locks the screen now. Needs the user's PIN, pattern or password (or biometrics) to open again. */
    fun lockNow(): LockResult

    /** How many wrong unlock attempts there have been since the last good one; 0 if it cannot be read. */
    fun failedAttempts(): Int
}

/** Where the system finds this app's admin receiver, which lives in the app module. */
data class AdminComponent(val name: ComponentName)

/** The slice of [DevicePolicyManager] this app uses, so the rest can be tested without a phone. */
interface AdminPolicy {
    fun isActive(): Boolean

    /** @throws SecurityException if the admin is not active (the user switched it off a moment ago). */
    fun lockNow()

    /** @throws SecurityException if the admin is not active. */
    fun failedAttempts(): Int

    fun remove()
}

@Singleton
class DefaultDeviceAdmin @Inject constructor(private val policy: AdminPolicy, private val component: AdminComponent) :
    DeviceAdmin {

    private val _active = MutableStateFlow(policy.isActive())
    override val active: StateFlow<Boolean> = _active.asStateFlow()

    override fun refresh() {
        _active.value = policy.isActive()
    }

    override fun enableIntent(explanation: String): Intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component.name)
        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, explanation)

    override fun disable() {
        policy.remove()
        refresh()
    }

    override fun lockNow(): LockResult {
        refresh()
        if (!_active.value) return LockResult.NOT_ADMIN
        return try {
            policy.lockNow()
            LockResult.LOCKED
        } catch (_: SecurityException) {
            // Switched off between the check and the call.
            refresh()
            LockResult.NOT_ADMIN
        }
    }

    override fun failedAttempts(): Int = try {
        policy.failedAttempts()
    } catch (_: SecurityException) {
        0
    }
}
