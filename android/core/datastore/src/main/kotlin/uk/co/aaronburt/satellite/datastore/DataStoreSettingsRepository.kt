package uk.co.aaronburt.satellite.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import uk.co.aaronburt.satellite.model.BrokerSettings
import uk.co.aaronburt.satellite.model.ClientIdentity
import uk.co.aaronburt.satellite.model.HomeAssistantRegistration
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.NotificationSettings
import uk.co.aaronburt.satellite.model.SystemKeyRef
import uk.co.aaronburt.satellite.model.ThemePreference
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.model.UpdateInterval
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.model.WebhookSettings

private val Context.dataStore by preferencesDataStore(
    name = "satellite_settings",
    produceMigrations = { listOf(LegacySecretMigration(sharedCipher)) },
)

/** One Keystore-backed cipher for the process, shared by the migration and the repository. */
private val sharedCipher: SecretCipher by lazy { KeystoreSecretCipher() }

/**
 * Settings in Preferences DataStore. Non-secret values are stored as-is; the
 * broker password, webhook token, Home Assistant access token and client
 * certificate (with its password) are encrypted with [SecretCipher] (see
 * [KeystoreSecretCipher]). A secret that cannot be decrypted reads as absent
 * so the user can re-enter it; the rest of the settings are unaffected.
 */
class DataStoreSettingsRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val cipher: SecretCipher,
    private val randomHex: () -> String = { UUID.randomUUID().toString().replace("-", "") }
) : SettingsRepository {

    @Inject
    constructor(context: Context) : this(context.dataStore, sharedCipher)

    override val brokerSettings: Flow<BrokerSettings?> = dataStore.data.map { prefs ->
        val host = prefs[Keys.Host] ?: return@map null
        BrokerSettings(
            host = host,
            port = prefs[Keys.Port] ?: DEFAULT_PORT,
            username = prefs[Keys.Username]?.takeIf { it.isNotBlank() },
            password = readSecret(prefs, Keys.EncryptedPassword, Keys.LegacyPassword),
            useTls = prefs[Keys.UseTls] ?: true,
        )
    }

    override suspend fun saveBrokerSettings(settings: BrokerSettings) {
        // Encrypt before the transaction: if the Keystore fails, nothing is written.
        val password = encryptOrNull(settings.password)
        dataStore.edit { prefs ->
            prefs[Keys.Host] = settings.host
            prefs[Keys.Port] = settings.port
            prefs[Keys.Username] = settings.username.orEmpty()
            prefs.putSecret(Keys.EncryptedPassword, Keys.LegacyPassword, password)
            prefs[Keys.UseTls] = settings.useTls
        }
    }

    private fun encryptOrNull(secret: String?): String? = secret?.takeIf { it.isNotBlank() }?.let(cipher::encrypt)

    private fun MutablePreferences.putSecret(
        encrypted: Preferences.Key<String>,
        legacy: Preferences.Key<String>,
        ciphertext: String?
    ) {
        if (ciphertext == null) remove(encrypted) else this[encrypted] = ciphertext
        remove(legacy)
    }

    /**
     * Encrypted value first; the legacy plaintext only while a migration is
     * still pending (e.g. the Keystore was unavailable when it last ran).
     */
    private fun readSecret(
        prefs: Preferences,
        encrypted: Preferences.Key<String>,
        legacy: Preferences.Key<String>
    ): String? {
        val stored = prefs[encrypted]
        val value = if (stored != null) cipher.decrypt(stored) else prefs[legacy]
        return value?.takeIf { it.isNotBlank() }
    }

    override suspend fun deviceId(): String = getOrCreate(Keys.DeviceId) { randomHex().take(DEVICE_ID_LENGTH) }

    override suspend fun deviceName(): String =
        getOrCreate(Keys.DeviceName) { "Satellite-" + randomHex().take(4).uppercase() }

    /**
     * Returns the stored value, generating and saving one on first use. The
     * check runs inside the edit transaction, so callers racing on first launch
     * (the reporter and the connection manager both ask for the device id) all
     * get the same value instead of each saving their own.
     */
    private suspend fun getOrCreate(key: Preferences.Key<String>, generate: () -> String): String {
        dataStore.data.first()[key]?.let { return it }
        val saved = dataStore.edit { prefs ->
            if (prefs[key] == null) prefs[key] = generate()
        }
        return checkNotNull(saved[key])
    }

    override suspend fun saveDeviceName(name: String) {
        dataStore.edit { it[Keys.DeviceName] = name }
    }

    override val deviceNameFlow: Flow<String> = dataStore.data.map { prefs ->
        prefs[Keys.DeviceName] ?: deviceName()
    }

    override val themePreference: Flow<ThemePreference> = dataStore.data.map { prefs ->
        prefs[Keys.Theme]?.let { stored ->
            runCatching { ThemePreference.valueOf(stored) }.getOrNull()
        } ?: ThemePreference.SYSTEM
    }

    override suspend fun saveThemePreference(preference: ThemePreference) {
        dataStore.edit { it[Keys.Theme] = preference.name }
    }

    override val updateMode: Flow<UpdateMode> = dataStore.data.map { prefs ->
        prefs[Keys.UpdateMode]?.let { stored ->
            runCatching { UpdateMode.valueOf(stored) }.getOrNull()
        } ?: UpdateMode.PERIODIC
    }

    override suspend fun saveUpdateMode(mode: UpdateMode) {
        dataStore.edit { it[Keys.UpdateMode] = mode.name }
    }

    override val updateInterval: Flow<UpdateInterval> = dataStore.data.map { prefs ->
        prefs[Keys.UpdateInterval]?.let { stored ->
            runCatching { UpdateInterval.valueOf(stored) }.getOrNull()
        } ?: UpdateInterval.FIVE_MINUTES
    }

    override suspend fun saveUpdateInterval(interval: UpdateInterval) {
        dataStore.edit { it[Keys.UpdateInterval] = interval.name }
    }

    override val transport: Flow<Transport> = dataStore.data.map { prefs ->
        prefs[Keys.Transport]?.let { stored ->
            runCatching { Transport.valueOf(stored) }.getOrNull()
        } ?: Transport.MQTT
    }

    override suspend fun saveTransport(transport: Transport) {
        dataStore.edit { it[Keys.Transport] = transport.name }
    }

    override val reportingEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[Keys.ReportingEnabled] ?: true
    }

    override suspend fun saveReportingEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.ReportingEnabled] = enabled }
    }

    override val enabledControls: Flow<Set<String>> = dataStore.data.map { prefs ->
        prefs[Keys.EnabledControls].orEmpty()
    }

    override suspend fun setControlEnabled(key: String, enabled: Boolean) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.EnabledControls].orEmpty()
            prefs[Keys.EnabledControls] = if (enabled) current + key else current - key
        }
    }

    override val webhookSettings: Flow<WebhookSettings?> = dataStore.data.map { prefs ->
        val url = prefs[Keys.WebhookUrl] ?: return@map null
        WebhookSettings(
            url = url,
            bearerToken = readSecret(prefs, Keys.EncryptedWebhookToken, Keys.LegacyWebhookToken),
        )
    }

    override suspend fun saveWebhookSettings(settings: WebhookSettings) {
        val token = encryptOrNull(settings.bearerToken)
        dataStore.edit {
            it[Keys.WebhookUrl] = settings.url
            it.putSecret(Keys.EncryptedWebhookToken, Keys.LegacyWebhookToken, token)
        }
    }

    override val homeAssistantSettings: Flow<HomeAssistantSettings?> = dataStore.data.map { prefs ->
        val url = prefs[Keys.HomeAssistantUrl] ?: return@map null
        HomeAssistantSettings(
            url = url,
            accessToken = prefs[Keys.EncryptedHomeAssistantToken]?.let(cipher::decrypt).orEmpty(),
        )
    }

    override suspend fun saveHomeAssistantSettings(settings: HomeAssistantSettings) {
        val token = encryptOrNull(settings.accessToken)
        dataStore.edit { prefs ->
            prefs[Keys.HomeAssistantUrl] = settings.url
            if (token == null) {
                prefs.remove(Keys.EncryptedHomeAssistantToken)
            } else {
                prefs[Keys.EncryptedHomeAssistantToken] = token
            }
        }
    }

    /** The webhook id and cloudhook URL are secrets, so they are encrypted. Unreadable means register again. */
    override val homeAssistantRegistration: Flow<HomeAssistantRegistration?> = dataStore.data.map { prefs ->
        val url = prefs[Keys.HomeAssistantRegistrationUrl] ?: return@map null
        val webhookId = prefs[Keys.EncryptedHomeAssistantWebhookId]?.let(cipher::decrypt)?.takeIf { it.isNotBlank() }
            ?: return@map null
        HomeAssistantRegistration(
            url = url,
            webhookId = webhookId,
            cloudhookUrl = prefs[Keys.EncryptedHomeAssistantCloudhook]?.let(cipher::decrypt)?.takeIf {
                it.isNotBlank()
            },
        )
    }

    override suspend fun saveHomeAssistantRegistration(registration: HomeAssistantRegistration?) {
        val webhookId = registration?.let { cipher.encrypt(it.webhookId) }
        val cloudhook = registration?.cloudhookUrl?.let { cipher.encrypt(it) }
        dataStore.edit { prefs ->
            if (registration == null || webhookId == null) {
                prefs.remove(Keys.HomeAssistantRegistrationUrl)
                prefs.remove(Keys.EncryptedHomeAssistantWebhookId)
                prefs.remove(Keys.EncryptedHomeAssistantCloudhook)
            } else {
                prefs[Keys.HomeAssistantRegistrationUrl] = registration.url
                prefs[Keys.EncryptedHomeAssistantWebhookId] = webhookId
                if (cloudhook == null) {
                    prefs.remove(Keys.EncryptedHomeAssistantCloudhook)
                } else {
                    prefs[Keys.EncryptedHomeAssistantCloudhook] = cloudhook
                }
            }
        }
    }

    override val tlsSettings: Flow<TlsSettings> = dataStore.data.map { prefs ->
        TlsSettings(
            identity = readIdentity(prefs),
            caCertificatesPem = prefs[Keys.TlsCaPem]?.takeIf { it.isNotBlank() },
            caLabel = prefs[Keys.TlsCaLabel]?.takeIf { it.isNotBlank() },
            systemKey = prefs[Keys.TlsSystemAlias]?.takeIf { it.isNotBlank() }
                ?.let { SystemKeyRef(it, prefs[Keys.TlsSystemLabel].orEmpty()) },
        )
    }

    /**
     * The key material and its password are encrypted. If either cannot be
     * decrypted (Keystore key lost) the identity reads as absent and the user
     * imports it again; the CA, which is public, is unaffected.
     */
    private fun readIdentity(prefs: Preferences): ClientIdentity? {
        val encryptedP12 = prefs[Keys.EncryptedTlsIdentity] ?: return null
        val p12 = cipher.decrypt(encryptedP12)?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
            ?: return null
        val password = when (val encrypted = prefs[Keys.EncryptedTlsPassword]) {
            null -> ""
            else -> cipher.decrypt(encrypted) ?: return null
        }
        return ClientIdentity(p12, password, prefs[Keys.TlsIdentityLabel].orEmpty())
    }

    override suspend fun saveTlsSettings(settings: TlsSettings) {
        // Encrypt before the transaction: if the Keystore fails, nothing is written.
        val identity = settings.identity
        val p12 = identity?.let { cipher.encrypt(Base64.getEncoder().encodeToString(it.pkcs12)) }
        val password = identity?.let { encryptOrNull(it.password) }
        dataStore.edit { prefs ->
            if (identity == null || p12 == null) {
                prefs.remove(Keys.EncryptedTlsIdentity)
                prefs.remove(Keys.EncryptedTlsPassword)
                prefs.remove(Keys.TlsIdentityLabel)
            } else {
                prefs[Keys.EncryptedTlsIdentity] = p12
                if (password == null) {
                    prefs.remove(Keys.EncryptedTlsPassword)
                } else {
                    prefs[Keys.EncryptedTlsPassword] = password
                }
                prefs[Keys.TlsIdentityLabel] = identity.label
            }
            // Only a reference to a key in the system store is kept (never the key), and never alongside a file.
            val systemKey = settings.systemKey.takeIf { identity == null }
            if (systemKey == null) {
                prefs.remove(Keys.TlsSystemAlias)
                prefs.remove(Keys.TlsSystemLabel)
            } else {
                prefs[Keys.TlsSystemAlias] = systemKey.alias
                prefs[Keys.TlsSystemLabel] = systemKey.label
            }
            val ca = settings.caCertificatesPem
            if (ca == null) {
                prefs.remove(Keys.TlsCaPem)
                prefs.remove(Keys.TlsCaLabel)
            } else {
                prefs[Keys.TlsCaPem] = ca
                prefs[Keys.TlsCaLabel] = settings.caLabel.orEmpty()
            }
        }
    }

    override val notificationSettings: Flow<NotificationSettings> = dataStore.data.map { prefs ->
        NotificationSettings(
            enabled = prefs[Keys.NotificationsEnabled] ?: false,
            packages = prefs[Keys.NotificationPackages].orEmpty(),
        )
    }

    override suspend fun saveNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.NotificationsEnabled] = enabled }
    }

    override suspend fun setNotificationAppSelected(packageName: String, selected: Boolean) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.NotificationPackages].orEmpty()
            prefs[Keys.NotificationPackages] = if (selected) current + packageName else current - packageName
        }
    }

    override suspend fun saveNotificationApps(packages: Set<String>) {
        dataStore.edit { it[Keys.NotificationPackages] = packages }
    }

    override suspend fun isConfigured(): Boolean = dataStore.data.map { prefs ->
        prefs[Keys.Host] != null ||
            !prefs[Keys.WebhookUrl].isNullOrBlank() ||
            !prefs[Keys.HomeAssistantUrl].isNullOrBlank()
    }.first()

    override val callLogCursor: Flow<Long?> = dataStore.data.map { prefs -> prefs[Keys.CallLogCursor] }

    override suspend fun saveCallLogCursor(id: Long?) {
        dataStore.edit { prefs -> if (id == null) prefs.remove(Keys.CallLogCursor) else prefs[Keys.CallLogCursor] = id }
    }

    private object Keys {
        val Host = stringPreferencesKey("broker_host")
        val Port = intPreferencesKey("broker_port")
        val Username = stringPreferencesKey("broker_username")
        val LegacyPassword = LegacySecretMigration.LegacyPassword
        val EncryptedPassword = LegacySecretMigration.EncryptedPassword
        val UseTls = booleanPreferencesKey("broker_use_tls")
        val DeviceId = stringPreferencesKey("device_id")
        val DeviceName = stringPreferencesKey("device_name")
        val Theme = stringPreferencesKey("theme_preference")
        val UpdateMode = stringPreferencesKey("update_mode")
        val UpdateInterval = stringPreferencesKey("update_interval")
        val Transport = stringPreferencesKey("transport")
        val ReportingEnabled = booleanPreferencesKey("reporting_enabled")
        val EnabledControls = stringSetPreferencesKey("enabled_controls")
        val NotificationsEnabled = booleanPreferencesKey("notifications_enabled")
        val NotificationPackages = stringSetPreferencesKey("notifications_packages")
        val CallLogCursor = longPreferencesKey("call_log_cursor")
        val WebhookUrl = stringPreferencesKey("webhook_url")
        val LegacyWebhookToken = LegacySecretMigration.LegacyWebhookToken
        val EncryptedWebhookToken = LegacySecretMigration.EncryptedWebhookToken
        val HomeAssistantUrl = stringPreferencesKey("home_assistant_url")
        val EncryptedHomeAssistantToken = stringPreferencesKey("home_assistant_token_enc")
        val HomeAssistantRegistrationUrl = stringPreferencesKey("home_assistant_registration_url")
        val EncryptedHomeAssistantWebhookId = stringPreferencesKey("home_assistant_webhook_enc")
        val EncryptedHomeAssistantCloudhook = stringPreferencesKey("home_assistant_cloudhook_enc")
        val EncryptedTlsIdentity = stringPreferencesKey("tls_client_p12_enc")
        val EncryptedTlsPassword = stringPreferencesKey("tls_client_password_enc")
        val TlsIdentityLabel = stringPreferencesKey("tls_client_label")
        val TlsSystemAlias = stringPreferencesKey("tls_system_alias")
        val TlsSystemLabel = stringPreferencesKey("tls_system_label")
        val TlsCaPem = stringPreferencesKey("tls_ca_pem")
        val TlsCaLabel = stringPreferencesKey("tls_ca_label")
    }

    private companion object {
        const val DEFAULT_PORT = 8883
        const val DEVICE_ID_LENGTH = 8
    }
}
