package uk.co.aaronburt.satellite.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.discovery.EntityCatalog

/**
 * The "Report calls" switch. It only records the user's choice: asking Android for the call log permission
 * is the screen's job (it needs an activity), and it turns the switch on only once the answer is yes. Off by
 * default.
 */
@HiltViewModel
class CallLogViewModel @Inject constructor(private val settingsRepository: SettingsRepository) : ViewModel() {

    /** True while the user has call reporting switched on. */
    val enabled: StateFlow<Boolean> = settingsRepository.enabledControls
        .map { EntityCatalog.FEATURE_CALL_LOG in it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), false)

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setControlEnabled(EntityCatalog.FEATURE_CALL_LOG, enabled) }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
