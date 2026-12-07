package uk.co.aaronburt.satellite.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.model.BrokerSettings
import uk.co.aaronburt.satellite.model.HomeAssistantRegistration
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.NotificationSettings
import uk.co.aaronburt.satellite.model.ThemePreference
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.model.UpdateInterval
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.model.WebhookSettings

/**
 * In-memory [SettingsRepository]. Every setting is a [MutableStateFlow] that
 * tests can read or drive directly, and the save functions write through to it,
 * so code under test sees its own writes exactly like it would with DataStore.
 */
class FakeSettingsRepository(
    broker: BrokerSettings? = null,
    webhook: WebhookSettings? = null,
    homeAssistant: HomeAssistantSettings? = null,
    tls: TlsSettings = TlsSettings.NONE,
    transport: Transport = Transport.MQTT,
    reportingEnabled: Boolean = true,
    enabledControls: Set<String> = emptySet(),
    notifications: NotificationSettings = NotificationSettings(),
    updateMode: UpdateMode = UpdateMode.PERIODIC,
    updateInterval: UpdateInterval = UpdateInterval.FIVE_MINUTES,
    theme: ThemePreference = ThemePreference.SYSTEM,
    var deviceIdValue: String = DEVICE_ID,
    deviceName: String = DEVICE_NAME
) : SettingsRepository {

    val brokerState = MutableStateFlow(broker)
    val webhookState = MutableStateFlow(webhook)
    val homeAssistantState = MutableStateFlow(homeAssistant)
    val homeAssistantRegistrationState = MutableStateFlow<HomeAssistantRegistration?>(null)
    val tlsState = MutableStateFlow(tls)
    val transportState = MutableStateFlow(transport)
    val reportingState = MutableStateFlow(reportingEnabled)
    val controlsState = MutableStateFlow(enabledControls)
    val notificationsState = MutableStateFlow(notifications)
    val callLogCursorState = MutableStateFlow<Long?>(null)
    val updateModeState = MutableStateFlow(updateMode)
    val updateIntervalState = MutableStateFlow(updateInterval)
    val themeState = MutableStateFlow(theme)
    val deviceNameState = MutableStateFlow(deviceName)

    override val brokerSettings: Flow<BrokerSettings?> = brokerState
    override val webhookSettings: Flow<WebhookSettings?> = webhookState
    override val homeAssistantSettings: Flow<HomeAssistantSettings?> = homeAssistantState
    override val homeAssistantRegistration: Flow<HomeAssistantRegistration?> = homeAssistantRegistrationState
    override val tlsSettings: Flow<TlsSettings> = tlsState
    override val transport: Flow<Transport> = transportState
    override val reportingEnabled: Flow<Boolean> = reportingState
    override val enabledControls: Flow<Set<String>> = controlsState
    override val notificationSettings: Flow<NotificationSettings> = notificationsState
    override val callLogCursor: Flow<Long?> = callLogCursorState
    override val updateMode: Flow<UpdateMode> = updateModeState
    override val updateInterval: Flow<UpdateInterval> = updateIntervalState
    override val themePreference: Flow<ThemePreference> = themeState
    override val deviceNameFlow: Flow<String> = deviceNameState

    override suspend fun saveBrokerSettings(settings: BrokerSettings) {
        brokerState.value = settings
    }

    override suspend fun saveWebhookSettings(settings: WebhookSettings) {
        webhookState.value = settings
    }

    override suspend fun saveHomeAssistantSettings(settings: HomeAssistantSettings) {
        homeAssistantState.value = settings
    }

    override suspend fun saveHomeAssistantRegistration(registration: HomeAssistantRegistration?) {
        homeAssistantRegistrationState.value = registration
    }

    override suspend fun saveTlsSettings(settings: TlsSettings) {
        tlsState.value = settings
    }

    override suspend fun saveTransport(transport: Transport) {
        transportState.value = transport
    }

    override suspend fun saveReportingEnabled(enabled: Boolean) {
        reportingState.value = enabled
    }

    override suspend fun setControlEnabled(key: String, enabled: Boolean) {
        controlsState.update { if (enabled) it + key else it - key }
    }

    override suspend fun saveNotificationsEnabled(enabled: Boolean) {
        notificationsState.update { it.copy(enabled = enabled) }
    }

    override suspend fun setNotificationAppSelected(packageName: String, selected: Boolean) {
        notificationsState.update {
            it.copy(packages = if (selected) it.packages + packageName else it.packages - packageName)
        }
    }

    override suspend fun saveNotificationApps(packages: Set<String>) {
        notificationsState.update { it.copy(packages = packages) }
    }

    override suspend fun saveCallLogCursor(id: Long?) {
        callLogCursorState.value = id
    }

    override suspend fun saveUpdateMode(mode: UpdateMode) {
        updateModeState.value = mode
    }

    override suspend fun saveUpdateInterval(interval: UpdateInterval) {
        updateIntervalState.value = interval
    }

    override suspend fun saveThemePreference(preference: ThemePreference) {
        themeState.value = preference
    }

    override suspend fun saveDeviceName(name: String) {
        deviceNameState.value = name
    }

    override suspend fun deviceName(): String = deviceNameState.value

    override suspend fun deviceId(): String = deviceIdValue

    override suspend fun isConfigured(): Boolean = brokerState.value != null ||
        !webhookState.value?.url.isNullOrBlank() ||
        !homeAssistantState.value?.url.isNullOrBlank()

    companion object {
        const val DEVICE_ID = "a1b2c3d4"
        const val DEVICE_NAME = "Test Phone"

        val BROKER = BrokerSettings(
            host = "broker.local",
            port = 1883,
            username = "user",
            password = "secret",
            useTls = false,
        )
    }
}
