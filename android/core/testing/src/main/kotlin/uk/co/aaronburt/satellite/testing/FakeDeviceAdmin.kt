package uk.co.aaronburt.satellite.testing

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uk.co.aaronburt.satellite.deviceadmin.DeviceAdmin
import uk.co.aaronburt.satellite.model.LockResult

/**
 * A [DeviceAdmin] that locks nothing and records what it was asked. [granted] is what the system would
 * say, and changes silently, as when the user switches admin in Settings: [active] only follows it
 * on [refresh], as the real one does.
 */
class FakeDeviceAdmin(var granted: Boolean = true) : DeviceAdmin {

    private val activeState = MutableStateFlow(granted)
    override val active: StateFlow<Boolean> = activeState

    var lockCount = 0
        private set
    var disableCount = 0
        private set
    var failedAttemptsRead = 0

    override fun refresh() {
        activeState.value = granted
    }

    override fun enableIntent(explanation: String): Intent =
        Intent("fake.ADD_DEVICE_ADMIN").putExtra("why", explanation)

    override fun disable() {
        disableCount++
        granted = false
        refresh()
    }

    override fun lockNow(): LockResult {
        lockCount++
        return if (granted) LockResult.LOCKED else LockResult.NOT_ADMIN
    }

    override fun failedAttempts(): Int = failedAttemptsRead
}
