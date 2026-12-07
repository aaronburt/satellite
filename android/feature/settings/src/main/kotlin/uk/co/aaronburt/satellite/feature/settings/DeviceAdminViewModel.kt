package uk.co.aaronburt.satellite.feature.settings

import android.content.Intent
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import uk.co.aaronburt.satellite.deviceadmin.DeviceAdmin

/**
 * The device admin toggle. Switching it on is only a request: Android shows its own "Activate device
 * admin" screen and the user decides there, so [active] follows what the system says, not what was
 * tapped. Switching it off takes effect at once.
 */
@HiltViewModel
class DeviceAdminViewModel @Inject constructor(private val deviceAdmin: DeviceAdmin) : ViewModel() {

    /** True while device admin is on for this app. */
    val active: StateFlow<Boolean> = deviceAdmin.active

    /** Re-reads the system's answer, after the user comes back from the screen where it is changed. */
    fun refresh() = deviceAdmin.refresh()

    /** The system screen that asks the user to switch it on; [explanation] is shown on it. */
    fun enableIntent(explanation: String): Intent = deviceAdmin.enableIntent(explanation)

    fun disable() = deviceAdmin.disable()
}
