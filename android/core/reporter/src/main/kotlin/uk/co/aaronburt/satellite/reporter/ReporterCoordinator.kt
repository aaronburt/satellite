package uk.co.aaronburt.satellite.reporter

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import uk.co.aaronburt.satellite.common.coroutines.ApplicationScope
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.findphone.FindPhone
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.mqtt.MqttConnectionManager

/**
 * Starts the reporter that matches the selected [Transport] and stops the other,
 * so switching between MQTT, webhook and Home Assistant is immediate and leak-free.
 *
 * Also honours the master [SettingsRepository.reportingEnabled] switch: when it
 * is off everything is stopped and the MQTT connection is closed (which publishes
 * a retained `offline` to the availability topic).
 */
@Singleton
@Suppress("LongParameterList") // Hilt-injected collaborators
class ReporterCoordinator @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val mqttReporter: SatelliteReporter,
    private val webhookReporter: WebhookReporter,
    private val homeAssistantReporter: HomeAssistantReporter,
    private val connectionManager: MqttConnectionManager,
    private val status: ReporterStatus,
    private val findPhone: FindPhone,
    @ApplicationScope private val appScope: CoroutineScope
) {

    private var job: Job? = null
    private var ringGuardJob: Job? = null

    fun start() {
        if (job?.isActive == true) return

        // The alarm belongs to the "Find my phone" control: switching that off silences it, whichever
        // transport was ringing it.
        ringGuardJob = appScope.launch {
            settingsRepository.enabledControls
                .map { EntityCatalog.CONTROL_FIND_PHONE in it }
                .distinctUntilChanged()
                .collect { enabled -> if (!enabled) findPhone.stopRinging() }
        }

        job = appScope.launch {
            combine(
                settingsRepository.transport,
                settingsRepository.reportingEnabled,
            ) { transport, enabled -> transport to enabled }
                .collect { (transport, enabled) -> apply(transport, enabled) }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        ringGuardJob?.cancel()
        ringGuardJob = null
        stopAll()
    }

    /**
     * Fires one payload immediately using the active transport. Returns false if
     * it could not be delivered (not connected / bad URL / reporting disabled).
     */
    suspend fun testNow(): Boolean {
        if (!settingsRepository.reportingEnabled.first()) return false
        return when (settingsRepository.transport.first()) {
            Transport.MQTT -> mqttReporter.refresh()
            Transport.WEBHOOK -> webhookReporter.refresh()
            Transport.HOME_ASSISTANT -> homeAssistantReporter.refresh()
        }
    }

    private fun apply(transport: Transport, enabled: Boolean) {
        if (!enabled) {
            stopAll()
            return
        }

        when (transport) {
            Transport.MQTT -> {
                webhookReporter.stop()
                homeAssistantReporter.stop()
                connectionManager.start()
                mqttReporter.start()
            }
            Transport.WEBHOOK -> {
                mqttReporter.stop()
                connectionManager.stop()
                homeAssistantReporter.stop()
                webhookReporter.start()
            }
            Transport.HOME_ASSISTANT -> {
                mqttReporter.stop()
                connectionManager.stop()
                webhookReporter.stop()
                homeAssistantReporter.start()
            }
        }
    }

    private fun stopAll() {
        findPhone.stopRinging()
        mqttReporter.stop()
        webhookReporter.stop()
        homeAssistantReporter.stop()
        connectionManager.stop()
        status.reset()
    }
}
