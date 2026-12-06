package uk.co.aaronburt.satellite.feature.settings

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.co.aaronburt.satellite.common.coroutines.DispatchersProvider
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.model.BrokerSettings
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.ThemePreference
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.model.UpdateInterval
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.model.WebhookSettings
import uk.co.aaronburt.satellite.reporter.ReporterCoordinator
import uk.co.aaronburt.satellite.tls.CaBundle
import uk.co.aaronburt.satellite.tls.SystemKeys
import uk.co.aaronburt.satellite.tls.TlsImport
import uk.co.aaronburt.satellite.tls.TlsImportError
import uk.co.aaronburt.satellite.tls.TlsImportException
import uk.co.aaronburt.satellite.update.UpdateManager
import uk.co.aaronburt.satellite.update.UpdateState

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val coordinator: ReporterCoordinator,
    private val updateManager: UpdateManager,
    private val systemKeys: SystemKeys,
    private val dispatchers: DispatchersProvider,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    /**
     * The mutual-TLS settings as edited so far. Nothing is stored until Save, and a newly
     * picked PKCS#12 file joins it only once it validates there.
     */
    private var draftTls = TlsSettings.NONE

    /** A selected, not yet validated, PKCS#12 file. Kept out of the UI state: it is key material. */
    private var pendingCertificate: ByteArray? = null

    init {
        viewModelScope.launch {
            updateManager.state.collect { update ->
                _uiState.update {
                    it.copy(update = update, canInstallUpdates = updateManager.canInstall())
                }
            }
        }

        viewModelScope.launch {
            val deviceName = settingsRepository.deviceName()
            val themePreference = settingsRepository.themePreference.first()
            val reportingEnabled = settingsRepository.reportingEnabled.first()
            val updateMode = settingsRepository.updateMode.first()
            val updateInterval = settingsRepository.updateInterval.first()
            val transport = settingsRepository.transport.first()
            val webhook = settingsRepository.webhookSettings.first()
            val homeAssistant = settingsRepository.homeAssistantSettings.first()
            val existing = settingsRepository.brokerSettings.first()
            draftTls = settingsRepository.tlsSettings.first()
            _uiState.update { state ->
                state.copy(
                    deviceName = deviceName,
                    themePreference = themePreference,
                    reportingEnabled = reportingEnabled,
                    updateMode = updateMode,
                    updateInterval = updateInterval,
                    transport = transport,
                    webhookUrl = webhook?.url ?: state.webhookUrl,
                    bearerToken = webhook?.bearerToken.orEmpty(),
                    homeAssistantUrl = homeAssistant?.url ?: state.homeAssistantUrl,
                    homeAssistantToken = homeAssistant?.accessToken.orEmpty(),
                    clientCertificateName = draftTls.identity?.label ?: draftTls.systemKey?.label,
                    clientCertificateInSystemStore = draftTls.identity == null && draftTls.systemKey != null,
                    caCertificateName = draftTls.caLabel ?: draftTls.caCertificatesPem?.let { "CA" },
                    host = existing?.host ?: state.host,
                    port = existing?.port?.toString() ?: state.port,
                    username = existing?.username.orEmpty(),
                    password = existing?.password.orEmpty(),
                    useTls = existing?.useTls ?: state.useTls,
                    appVersion = appVersion(),
                )
            }
            checkSystemCertificate()
        }
    }

    /** Flags a saved system-store certificate that has since been removed or revoked, so it can be replaced. */
    private suspend fun checkSystemCertificate() {
        val ref = draftTls.systemKey?.takeIf { draftTls.identity == null } ?: return
        val usable = withContext(dispatchers.io) { TlsImport.describeSystemKey(ref.alias, systemKeys).isSuccess }
        _uiState.update { it.copy(clientCertificateUnavailable = !usable) }
    }

    fun onDeviceNameChange(value: String) = _uiState.update {
        it.copy(deviceName = value, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
    }

    fun onThemeChange(preference: ThemePreference) {
        _uiState.update { it.copy(themePreference = preference) }
        viewModelScope.launch { settingsRepository.saveThemePreference(preference) }
    }

    fun onReportingChange(enabled: Boolean) {
        _uiState.update { it.copy(reportingEnabled = enabled) }
        viewModelScope.launch { settingsRepository.saveReportingEnabled(enabled) }
    }

    fun onUpdateModeChange(mode: UpdateMode) {
        _uiState.update { it.copy(updateMode = mode) }
        viewModelScope.launch { settingsRepository.saveUpdateMode(mode) }
    }

    fun onUpdateIntervalChange(interval: UpdateInterval) {
        _uiState.update { it.copy(updateInterval = interval) }
        viewModelScope.launch { settingsRepository.saveUpdateInterval(interval) }
    }

    fun onTransportChange(transport: Transport) {
        _uiState.update {
            it.copy(transport = transport, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
        }
    }

    fun onWebhookUrlChange(value: String) = _uiState.update {
        it.copy(webhookUrl = value, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
    }

    fun onBearerTokenChange(value: String) = _uiState.update {
        it.copy(bearerToken = value, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
    }

    fun onHomeAssistantUrlChange(value: String) = _uiState.update {
        it.copy(homeAssistantUrl = value, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
    }

    fun onHomeAssistantTokenChange(value: String) = _uiState.update {
        it.copy(homeAssistantToken = value, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
    }

    /**
     * A PKCS#12 file was chosen ([bytes] is `null` if it could not be read). It is
     * checked right away when it needs no password, otherwise when saving.
     */
    fun onClientCertificateFile(bytes: ByteArray?) {
        if (bytes == null) {
            _uiState.update { it.copy(errors = mapOf(CLIENT_CERT_KEY to R.string.error_cert_read)) }
            return
        }
        val unlocked = TlsImport.parseIdentity(bytes, password = "")
        val error = (unlocked.exceptionOrNull() as? TlsImportException)?.error
        if (error != null && error != TlsImportError.WRONG_PASSWORD) {
            _uiState.update { it.copy(errors = mapOf(CLIENT_CERT_KEY to error.message()), saved = false) }
            return
        }
        pendingCertificate = bytes
        draftTls = draftTls.copy(systemKey = null)
        _uiState.update {
            it.copy(
                clientCertificateName = unlocked.getOrNull()?.label,
                clientCertificateInSystemStore = false,
                clientCertificateUnavailable = false,
                clientCertificatePending = true,
                clientCertificatePassword = "",
                errors = emptyMap(),
                saved = false,
                feedback = null,
                testStatus = null,
            )
        }
    }

    fun onClientCertificatePasswordChange(value: String) = _uiState.update {
        it.copy(clientCertificatePassword = value, saved = false, errors = emptyMap(), feedback = null)
    }

    fun onClearClientCertificate() {
        pendingCertificate = null
        draftTls = draftTls.copy(identity = null, systemKey = null)
        _uiState.update {
            it.copy(
                clientCertificateName = null,
                clientCertificateInSystemStore = false,
                clientCertificateUnavailable = false,
                clientCertificatePending = false,
                clientCertificatePassword = "",
                errors = emptyMap(),
                saved = false,
                feedback = null,
            )
        }
    }

    /**
     * The user picked a client certificate in the system chooser ([alias] is `null` if they
     * cancelled). Only a reference is kept; the private key stays in the system store.
     */
    fun onSystemCertificateChosen(alias: String?) {
        if (alias == null) return
        viewModelScope.launch {
            val ref = withContext(dispatchers.io) { TlsImport.describeSystemKey(alias, systemKeys) }
            val failure = ref.exceptionOrNull()
            if (failure != null) {
                val error = (failure as? TlsImportException)?.error ?: TlsImportError.SYSTEM_KEY_UNAVAILABLE
                _uiState.update { it.copy(errors = mapOf(CLIENT_CERT_KEY to error.message()), saved = false) }
                return@launch
            }
            pendingCertificate = null
            draftTls = draftTls.copy(identity = null, systemKey = ref.getOrThrow())
            _uiState.update {
                it.copy(
                    clientCertificateName = ref.getOrThrow().label,
                    clientCertificateInSystemStore = true,
                    clientCertificateUnavailable = false,
                    clientCertificatePending = false,
                    clientCertificatePassword = "",
                    errors = emptyMap(),
                    saved = false,
                    feedback = null,
                    testStatus = null,
                )
            }
        }
    }

    /** A CA certificate file was chosen ([bytes] is `null` if it could not be read). */
    fun onCaCertificateFile(bytes: ByteArray?) {
        val bundle: CaBundle = bytes?.let { TlsImport.parseCaBundle(it).getOrNull() } ?: run {
            val key = if (bytes == null) R.string.error_cert_read else R.string.error_ca_invalid
            _uiState.update { it.copy(errors = mapOf(CA_CERT_KEY to key)) }
            return
        }
        draftTls = draftTls.copy(caCertificatesPem = bundle.pem, caLabel = bundle.label)
        _uiState.update {
            it.copy(caCertificateName = bundle.label, errors = emptyMap(), saved = false, feedback = null)
        }
    }

    fun onClearCaCertificate() {
        draftTls = draftTls.copy(caCertificatesPem = null, caLabel = null)
        _uiState.update { it.copy(caCertificateName = null, errors = emptyMap(), saved = false, feedback = null) }
    }

    fun onHostChange(value: String) = _uiState.update {
        it.copy(host = value, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
    }

    fun onPortChange(value: String) = _uiState.update {
        it.copy(port = value, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
    }

    fun onUsernameChange(value: String) = _uiState.update {
        it.copy(username = value, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
    }

    fun onPasswordChange(value: String) = _uiState.update {
        it.copy(password = value, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
    }

    fun onUseTlsChange(value: Boolean) = _uiState.update {
        it.copy(useTls = value, saved = false, errors = emptyMap(), feedback = null, testStatus = null)
    }

    fun save() = submit(test = false)

    fun onTest() = submit(test = true)

    private fun submit(test: Boolean) {
        val snapshot = _uiState.value
        if (snapshot.busy || (test && !snapshot.reportingEnabled)) return
        val errors = snapshot.validationErrors()
        val tls = resolveTls(snapshot)
        if (errors.isEmpty() && tls.isFailure) {
            _uiState.update {
                it.copy(
                    errors = tls.exceptionOrNull().certificateErrors(),
                    saved = false,
                    feedback = R.string.error_correct_fields,
                    testStatus = null,
                )
            }
            return
        }
        if (errors.isNotEmpty()) {
            _uiState.update {
                it.copy(errors = errors, saved = false, feedback = R.string.error_correct_fields, testStatus = null)
            }
            return
        }
        _uiState.update {
            it.copy(busy = true, saved = false, feedback = R.string.saving, testStatus = null)
        }
        viewModelScope.launch {
            try {
                persist(snapshot, tls.getOrThrow())
                _uiState.update { it.copy(saved = true, feedback = R.string.saved) }
                if (test) {
                    _uiState.update { it.copy(testStatus = R.string.test_sending) }
                    val ok = coordinator.testNow()
                    _uiState.update {
                        it.copy(testStatus = if (ok) R.string.test_sent else R.string.test_failed)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        feedback = if (it.saved) R.string.saved else R.string.save_failed,
                        testStatus = if (test) R.string.test_failed else null,
                    )
                }
            } finally {
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    fun refreshUpdateCapabilities() {
        _uiState.update { it.copy(canInstallUpdates = updateManager.canInstall()) }
    }

    fun onCheckForUpdates() {
        refreshUpdateCapabilities()
        viewModelScope.launch { updateManager.checkAndDownload() }
    }

    fun onInstallUpdate() {
        updateManager.install().onFailure { error ->
            _uiState.update {
                it.copy(update = UpdateState.Failed(error.message ?: context.getString(R.string.install_failed)))
            }
        }
    }

    fun unknownSourcesIntent(): Intent = updateManager.unknownSourcesIntent()

    /**
     * The TLS settings to save: the draft, with a newly picked certificate file opened
     * using the typed password. Fails with a [TlsImportException] if it does not open.
     */
    private fun resolveTls(state: SettingsUiState): Result<TlsSettings> {
        val file = pendingCertificate ?: return Result.success(draftTls)
        return TlsImport.parseIdentity(file, state.clientCertificatePassword)
            .map { identity -> draftTls.copy(identity = identity, systemKey = null) }
    }

    private fun Throwable?.certificateErrors(): Map<String, Int> {
        val error = (this as? TlsImportException)?.error ?: return mapOf(CLIENT_CERT_KEY to R.string.error_cert_read)
        val key = if (error == TlsImportError.WRONG_PASSWORD) CLIENT_CERT_PASSWORD_KEY else CLIENT_CERT_KEY
        return mapOf(key to error.message())
    }

    private fun TlsImportError.message(): Int = when (this) {
        TlsImportError.NOT_PKCS12, TlsImportError.NOT_A_CERTIFICATE -> R.string.error_cert_not_pkcs12
        TlsImportError.WRONG_PASSWORD -> R.string.error_cert_password
        TlsImportError.NO_PRIVATE_KEY -> R.string.error_cert_no_key
        TlsImportError.CERTIFICATE_EXPIRED -> R.string.error_cert_expired
        TlsImportError.SYSTEM_KEY_UNAVAILABLE -> R.string.error_cert_system_unavailable
    }

    private suspend fun persist(state: SettingsUiState, tls: TlsSettings) {
        settingsRepository.saveDeviceName(state.deviceName.trim())
        // Certificates first: a reporter reacting to the new endpoint must already see them.
        settingsRepository.saveTlsSettings(tls)
        draftTls = tls
        pendingCertificate = null
        _uiState.update {
            it.copy(
                clientCertificateName = tls.identity?.label ?: tls.systemKey?.label,
                clientCertificateInSystemStore = tls.identity == null && tls.systemKey != null,
                clientCertificatePending = false,
                clientCertificatePassword = "",
            )
        }
        when (state.transport) {
            Transport.MQTT -> settingsRepository.saveBrokerSettings(
                BrokerSettings(
                    host = state.host.trim(),
                    port = state.port.trim().toInt(),
                    username = state.username.trim().ifBlank { null },
                    password = state.password.ifBlank { null },
                    useTls = state.useTls,
                ),
            )
            Transport.WEBHOOK -> settingsRepository.saveWebhookSettings(
                WebhookSettings(
                    url = state.webhookUrl.trim(),
                    bearerToken = state.bearerToken.trim().ifBlank { null },
                ),
            )
            Transport.HOME_ASSISTANT -> settingsRepository.saveHomeAssistantSettings(
                HomeAssistantSettings(
                    url = state.homeAssistantUrl.trim(),
                    accessToken = state.homeAssistantToken.trim(),
                ),
            )
        }
        settingsRepository.saveTransport(state.transport)
    }

    private companion object {
        const val CLIENT_CERT_KEY = "clientCertificate"
        const val CLIENT_CERT_PASSWORD_KEY = "clientCertificatePassword"
        const val CA_CERT_KEY = "caCertificate"
    }

    private fun appVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: context.getString(R.string.version_unknown)
}
