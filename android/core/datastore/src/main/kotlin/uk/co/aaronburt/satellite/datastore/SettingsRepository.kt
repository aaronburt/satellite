package uk.co.aaronburt.satellite.datastore

import kotlinx.coroutines.flow.Flow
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
 * Persisted app configuration.
 */
interface SettingsRepository {

    /** Emits the saved broker settings, or `null` when none have been configured. */
    val brokerSettings: Flow<BrokerSettings?>

    suspend fun saveBrokerSettings(settings: BrokerSettings)

    /** True once any transport has been configured (broker, webhook or Home Assistant). */
    suspend fun isConfigured(): Boolean

    /** User-facing device name. Generated randomly on first use. */
    suspend fun deviceName(): String

    /** Device name as a stream, for screens that must react to edits. */
    val deviceNameFlow: Flow<String>

    suspend fun saveDeviceName(name: String)

    /** Selected colour scheme. */
    val themePreference: Flow<ThemePreference>

    suspend fun saveThemePreference(preference: ThemePreference)

    /** How state reaches Home Assistant (periodic vs event-driven). */
    val updateMode: Flow<UpdateMode>

    suspend fun saveUpdateMode(mode: UpdateMode)

    /** Base publish interval. */
    val updateInterval: Flow<UpdateInterval>

    suspend fun saveUpdateInterval(interval: UpdateInterval)

    /** Selected delivery transport. */
    val transport: Flow<Transport>

    suspend fun saveTransport(transport: Transport)

    /**
     * Master switch. When false the app stops publishing, marks itself offline in
     * Home Assistant and shuts the foreground service down — without the user
     * having to remove the app.
     */
    val reportingEnabled: Flow<Boolean>

    suspend fun saveReportingEnabled(enabled: Boolean)

    /**
     * Controllable entities the user has opted into exposing to Home Assistant,
     * by [uk.co.aaronburt.satellite.discovery.EntitySpec.key]. Empty by default:
     * commands are never accepted unless explicitly enabled.
     */
    val enabledControls: Flow<Set<String>>

    suspend fun setControlEnabled(key: String, enabled: Boolean)

    /** Webhook endpoint, when [Transport.WEBHOOK] is selected. */
    val webhookSettings: Flow<WebhookSettings?>

    suspend fun saveWebhookSettings(settings: WebhookSettings)

    /** Direct Home Assistant connection, when [Transport.HOME_ASSISTANT] is selected. */
    val homeAssistantSettings: Flow<HomeAssistantSettings?>

    suspend fun saveHomeAssistantSettings(settings: HomeAssistantSettings)

    /**
     * The mobile app registration made with [homeAssistantSettings], or `null` before the first
     * one (or after it was lost or removed). The reporter creates it, not the user.
     */
    val homeAssistantRegistration: Flow<HomeAssistantRegistration?>

    /** Saves [registration], or forgets it when `null`. */
    suspend fun saveHomeAssistantRegistration(registration: HomeAssistantRegistration?)

    /**
     * Mutual-TLS material (client certificate, extra CA) applied to every
     * encrypted connection. [TlsSettings.NONE] when nothing is configured.
     */
    val tlsSettings: Flow<TlsSettings>

    suspend fun saveTlsSettings(settings: TlsSettings)

    /**
     * Notification forwarding: the master switch (off by default) and the apps the user picked
     * (none by default).
     */
    val notificationSettings: Flow<NotificationSettings>

    suspend fun saveNotificationsEnabled(enabled: Boolean)

    /** Picks or un-picks one app, by application id. */
    suspend fun setNotificationAppSelected(packageName: String, selected: Boolean)

    /** Replaces the whole selection, e.g. for "select all" and "clear". */
    suspend fun saveNotificationApps(packages: Set<String>)

    /**
     * The id of the newest call log row that has been reported, or `null` while the call log is not
     * being watched. It is what keeps a call from being reported twice (or a whole history from being
     * reported when the user first switches the feature on).
     */
    val callLogCursor: Flow<Long?>

    /** Saves the newest reported call log row id, or forgets it when `null`. */
    suspend fun saveCallLogCursor(id: Long?)

    /** Stable identifier for this install, used in MQTT topics. Generated on first use. */
    suspend fun deviceId(): String
}
