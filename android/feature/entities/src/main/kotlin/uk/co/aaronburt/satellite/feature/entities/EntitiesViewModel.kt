package uk.co.aaronburt.satellite.feature.entities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.co.aaronburt.satellite.common.coroutines.DispatchersProvider
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.discovery.EntitySpec
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.reporter.ControlButtonsInstaller
import uk.co.aaronburt.satellite.telemetry.AudioControls
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader

/**
 * Renders the entity catalog with live values. Sensor values mirror exactly what
 * is published to Home Assistant; controls show their current state and whether
 * they are exposed, which is off by default.
 */
@HiltViewModel
class EntitiesViewModel @Inject constructor(
    private val telemetry: DeviceStateReader,
    private val audio: AudioControls,
    private val settingsRepository: SettingsRepository,
    private val dispatchers: DispatchersProvider,
    private val controlButtons: ControlButtonsInstaller
) : ViewModel() {

    private data class Readings(val states: Map<String, String>, val volumePercent: Int?, val microphoneMuted: Boolean?)

    private val readings = flow {
        while (true) {
            emit(
                Readings(
                    states = runCatching { telemetry.read() }.getOrDefault(emptyMap()),
                    volumePercent = audio.mediaVolumePercent(),
                    microphoneMuted = audio.isMicrophoneMuted(),
                ),
            )
            delay(REFRESH_MILLIS)
        }
    }

    /** The buttons card's last state; whether it is shown at all follows the transport and the controls. */
    private val buttonsCard = MutableStateFlow(ButtonsCard())

    val uiState: StateFlow<EntitiesUiState> = combine(
        readings,
        settingsRepository.enabledControls,
        audio.microphoneMuteSupported,
        settingsRepository.transport,
        buttonsCard,
    ) { snapshot, enabled, microphoneMuteSupported, transport, card ->
        EntitiesUiState(
            sensors = EntityCatalog.entities.mapNotNull { it.toRow(snapshot.states) },
            controls = EntityCatalog.controlEntities.map { spec ->
                ControlRow(
                    key = spec.key,
                    label = spec.name,
                    value = EntityFormatter.controlValue(
                        spec.key,
                        snapshot.volumePercent,
                        snapshot.microphoneMuted,
                    ),
                    enabled = spec.key in enabled,
                    available = spec.key != EntityCatalog.CONTROL_MIC_MUTE ||
                        microphoneMuteSupported != false,
                )
            },
            buttons = card.takeIf { transport == Transport.HOME_ASSISTANT && enabled.any { it in BUTTON_CONTROLS } },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = EntitiesUiState(),
    )

    fun onControlToggled(key: String, enabled: Boolean) {
        viewModelScope.launch {
            if (enabled && key == EntityCatalog.CONTROL_MIC_MUTE) {
                val supported = withContext(dispatchers.io) { audio.probeMicrophoneMute() }
                if (!supported) return@launch
            }
            settingsRepository.setControlEnabled(key, enabled)
        }
    }

    /** Creates the Ring / Stop ringing / Locate buttons in Home Assistant, once at a time. */
    fun onAddButtons() {
        if (buttonsCard.value.busy) return
        buttonsCard.value = ButtonsCard(busy = true)
        viewModelScope.launch {
            val result = controlButtons.add()
            buttonsCard.value = ButtonsCard(
                message = ControlButtonsMessages.message(result),
                failed = ControlButtonsMessages.failed(result),
            )
        }
    }

    private fun EntitySpec.toRow(values: Map<String, String>): EntityRow? {
        val raw = values[key] ?: return null
        return EntityRow(key = key, label = name, value = EntityFormatter.format(key, raw))
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val REFRESH_MILLIS = 15_000L

        /** The controls that have a button in Home Assistant. */
        val BUTTON_CONTROLS = setOf(EntityCatalog.CONTROL_FIND_PHONE, EntityCatalog.CONTROL_LOCATE)
    }
}
