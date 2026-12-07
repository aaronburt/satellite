package uk.co.aaronburt.satellite.feature.settings

import android.content.Intent
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.model.BrokerSettings
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.ThemePreference
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.model.UpdateInterval
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.model.WebhookSettings
import uk.co.aaronburt.satellite.mqtt.MqttConnectionManager
import uk.co.aaronburt.satellite.reporter.CommandRouter
import uk.co.aaronburt.satellite.reporter.HomeAssistantReporter
import uk.co.aaronburt.satellite.reporter.ReporterCoordinator
import uk.co.aaronburt.satellite.reporter.ReporterStatus
import uk.co.aaronburt.satellite.reporter.SatelliteReporter
import uk.co.aaronburt.satellite.reporter.WebhookReporter
import uk.co.aaronburt.satellite.telemetry.AudioControls
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
import uk.co.aaronburt.satellite.testing.FakeDeviceAdmin
import uk.co.aaronburt.satellite.testing.FakeFindPhone
import uk.co.aaronburt.satellite.testing.FakeMqttClient
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.FakeSystemKeys
import uk.co.aaronburt.satellite.testing.MainDispatcherRule
import uk.co.aaronburt.satellite.testing.TestDispatchers
import uk.co.aaronburt.satellite.testing.TlsFixtures
import uk.co.aaronburt.satellite.tls.TlsImport
import uk.co.aaronburt.satellite.update.ApkDownloader
import uk.co.aaronburt.satellite.update.ApkInstaller
import uk.co.aaronburt.satellite.update.ApkVerifier
import uk.co.aaronburt.satellite.update.GitHubRelease
import uk.co.aaronburt.satellite.update.InstalledVersion
import uk.co.aaronburt.satellite.update.ReleaseAsset
import uk.co.aaronburt.satellite.update.ReleaseSource
import uk.co.aaronburt.satellite.update.UpdateManager
import uk.co.aaronburt.satellite.update.UpdateState

@RunWith(RobolectricTestRunner::class)
class SettingsViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val context = RuntimeEnvironment.getApplication()
    private val client = FakeMqttClient()
    private var vm: SettingsViewModel? = null

    private val installer = object : ApkInstaller {
        var allowed = false
        var result: Result<Unit> = Result.success(Unit)
        override fun canInstall() = allowed
        override fun unknownSourcesIntent() = Intent("unknown-sources")
        override fun install(apk: File) = result
    }

    private val release = GitHubRelease(
        tag = "v9.0.0",
        versionCode = 90000,
        versionName = "9.0.0",
        title = "v9.0.0",
        notes = "Notes",
        htmlUrl = "https://github.com/aaronburt/satellite/releases/tag/v9.0.0",
        apk = ReleaseAsset("satellite.apk", "https://example/satellite.apk", 1, null),
    )

    private val updateManager = UpdateManager(
        installed = object : InstalledVersion {
            override val name = "0.5.1"
            override val code = 501L
        },
        checker = object : ReleaseSource {
            override suspend fun latestRelease() = release
        },
        downloader = object : ApkDownloader {
            override suspend fun download(asset: ReleaseAsset, onProgress: (Int) -> Unit): File =
                File.createTempFile("update", ".apk")
        },
        verifier = object : ApkVerifier {
            override fun verifySha256(file: File, expected: String?) = true
            override fun signatureMatchesInstalledApp(apk: File) = true
        },
        installer = installer,
    )

    private val systemKeys = FakeSystemKeys().install("vpn", TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD)

    @After
    fun tearDown() {
        vm?.viewModelScope?.cancel()
    }

    private fun TestScope.viewModel(settings: SettingsRepository): SettingsViewModel {
        val audio = AudioControls(context)
        val telemetry = DeviceStateReader(context, audio)
        val status = ReporterStatus()
        val coordinator = ReporterCoordinator(
            settingsRepository = settings,
            mqttReporter = SatelliteReporter(
                client,
                settings,
                telemetry,
                CommandRouter(settings, audio, FakeFindPhone(), FakeDeviceAdmin()),
                audio,
                status,
                context,
                backgroundScope,
            ),
            webhookReporter = WebhookReporter(
                settings,
                telemetry,
                status,
                TestDispatchers(main.dispatcher),
                context,
                backgroundScope,
            ),
            homeAssistantReporter = HomeAssistantReporter(
                settings,
                telemetry,
                status,
                TestDispatchers(main.dispatcher),
                CommandRouter(settings, audio, FakeFindPhone(), FakeDeviceAdmin()),
                context,
                backgroundScope,
            ),
            connectionManager = MqttConnectionManager(client, settings, backgroundScope),
            status = status,
            findPhone = FakeFindPhone(),
            appScope = backgroundScope,
        )
        return SettingsViewModel(
            settings,
            coordinator,
            updateManager,
            systemKeys,
            TestDispatchers(main.dispatcher),
            context
        ).also {
            vm = it
            runCurrent()
        }
    }

    @Test
    fun `loads the saved settings`() = runTest {
        val settings = FakeSettingsRepository(
            broker = BrokerSettings("broker.local", 1884, "user", "pw", useTls = false),
            webhook = WebhookSettings("https://ha.local/hook", "tok"),
            transport = Transport.WEBHOOK,
            reportingEnabled = false,
            updateMode = UpdateMode.EVENT_DRIVEN,
            updateInterval = UpdateInterval.ONE_MINUTE,
            theme = ThemePreference.DARK,
            deviceName = "Hall tablet",
        )

        val state = viewModel(settings).uiState.value

        assertEquals("Hall tablet", state.deviceName)
        assertEquals(ThemePreference.DARK, state.themePreference)
        assertFalse(state.reportingEnabled)
        assertEquals(UpdateMode.EVENT_DRIVEN, state.updateMode)
        assertEquals(UpdateInterval.ONE_MINUTE, state.updateInterval)
        assertEquals(Transport.WEBHOOK, state.transport)
        assertEquals("https://ha.local/hook", state.webhookUrl)
        assertEquals("tok", state.bearerToken)
        assertEquals("broker.local", state.host)
        assertEquals("1884", state.port)
        assertEquals("user", state.username)
        assertEquals("pw", state.password)
        assertFalse(state.useTls)
        assertTrue(state.appVersion.isNotBlank())
        assertFalse(state.saved)
    }

    @Test
    fun `nothing saved yet shows the defaults`() = runTest {
        val state = viewModel(FakeSettingsRepository()).uiState.value

        assertEquals(SettingsUiState.DEFAULT_HOST, state.host)
        assertEquals(SettingsUiState.DEFAULT_PORT, state.port)
        assertEquals(SettingsUiState.DEFAULT_WEBHOOK_URL, state.webhookUrl)
        assertEquals("", state.username)
        assertTrue(state.useTls)
    }

    @Test
    fun `editing a field updates the form and clears the saved mark`() = runTest {
        val vm = viewModel(FakeSettingsRepository())
        vm.save()
        runCurrent()
        assertTrue(vm.uiState.value.saved)

        vm.onHostChange("new.host")
        assertEquals("new.host", vm.uiState.value.host)
        assertFalse(vm.uiState.value.saved)

        vm.onPortChange("1")
        vm.onUsernameChange("u")
        vm.onPasswordChange("p")
        vm.onUseTlsChange(false)
        vm.onDeviceNameChange("n")
        vm.onWebhookUrlChange("w")
        vm.onBearerTokenChange("b")
        val state = vm.uiState.value
        assertEquals(
            listOf("1", "u", "p", "n", "w", "b"),
            listOf(state.port, state.username, state.password, state.deviceName, state.webhookUrl, state.bearerToken)
        )
        assertFalse(state.useTls)
    }

    @Test
    fun `typing does not save until Save is pressed`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)

        vm.onHostChange("typed.host")
        runCurrent()

        assertNull(settings.brokerState.value)
    }

    @Test
    fun `save stores trimmed values`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)

        vm.onDeviceNameChange("  Kitchen  ")
        vm.onHostChange(" broker.local ")
        vm.onPortChange(" 1883 ")
        vm.onUsernameChange(" user ")
        vm.onPasswordChange(" pass with spaces ")
        vm.onUseTlsChange(false)
        vm.onWebhookUrlChange(" https://ha.local/hook ")
        vm.onBearerTokenChange(" tok ")
        vm.save()
        runCurrent()

        assertEquals("Kitchen", settings.deviceNameState.value)
        assertEquals(
            BrokerSettings("broker.local", 1883, "user", " pass with spaces ", useTls = false),
            settings.brokerState.value,
        )
        assertNull("hidden webhook fields are not saved", settings.webhookState.value)
        assertTrue(vm.uiState.value.saved)
    }

    @Test
    fun `blank optional fields are saved as absent`() = runTest {
        val settings = FakeSettingsRepository(deviceName = "Original")
        val vm = viewModel(settings)

        vm.onUsernameChange("  ")
        vm.onPasswordChange("")
        vm.onWebhookUrlChange("  ")
        vm.save()
        runCurrent()

        assertEquals("a blank name keeps the old one", "Original", settings.deviceNameState.value)
        assertNull(settings.brokerState.value!!.username)
        assertNull(settings.brokerState.value!!.password)
        assertNull("a blank webhook URL is not saved", settings.webhookState.value)
    }

    @Test
    fun `an invalid port preserves the saved configuration`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)

        vm.onPortChange("eighty")
        vm.save()
        runCurrent()

        assertNull(settings.brokerState.value)
        assertEquals(R.string.error_port, vm.uiState.value.errors["port"])
        assertFalse(vm.uiState.value.saved)
    }

    @Test
    fun `preferences save immediately but transport waits for validation`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)

        vm.onThemeChange(ThemePreference.LIGHT)
        vm.onReportingChange(false)
        vm.onUpdateModeChange(UpdateMode.EVENT_DRIVEN)
        vm.onUpdateIntervalChange(UpdateInterval.FIFTEEN_MINUTES)
        vm.onTransportChange(Transport.WEBHOOK)
        runCurrent()

        assertEquals(ThemePreference.LIGHT, settings.themeState.value)
        assertFalse(settings.reportingState.value)
        assertEquals(UpdateMode.EVENT_DRIVEN, settings.updateModeState.value)
        assertEquals(UpdateInterval.FIFTEEN_MINUTES, settings.updateIntervalState.value)
        assertEquals(Transport.MQTT, settings.transportState.value)
        val state = vm.uiState.value
        assertEquals(ThemePreference.LIGHT, state.themePreference)
        assertEquals(Transport.WEBHOOK, state.transport)
    }

    @Test
    fun `test saves the form first, then reports the result`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)
        vm.onHostChange("broker.local")

        vm.onTest()
        runCurrent()

        assertEquals("broker.local", settings.brokerState.value?.host)
        assertEquals(R.string.test_failed, vm.uiState.value.testStatus)

        client.setConnected()
        vm.onTest()
        runCurrent()
        assertEquals(R.string.test_sent, vm.uiState.value.testStatus)
    }

    @Test
    fun `invalid save and test leave every saved value intact`() = runTest {
        val broker = BrokerSettings("working.local", 8883, null, null, true)
        val webhook = WebhookSettings("https://ha.local/hook", "secret")
        val settings = FakeSettingsRepository(broker = broker, webhook = webhook, deviceName = "Original")
        val vm = viewModel(settings)
        vm.onDeviceNameChange("Changed")
        vm.onHostChange("mqtt://bad/host")
        vm.onPortChange("0")
        vm.save()
        vm.onTest()
        runCurrent()

        assertEquals(broker, settings.brokerState.value)
        assertEquals(webhook, settings.webhookState.value)
        assertEquals("Original", settings.deviceNameState.value)
        assertEquals(setOf("host", "port"), vm.uiState.value.errors.keys)
        assertNull(vm.uiState.value.testStatus)
        assertFalse(vm.uiState.value.busy)
        assertFalse(vm.uiState.value.saved)
    }

    @Test
    fun `invalid webhook cannot activate a different transport`() = runTest {
        val settings = FakeSettingsRepository(broker = BrokerSettings("working.local", 8883, null, null, true))
        val vm = viewModel(settings)
        vm.onTransportChange(Transport.WEBHOOK)
        vm.onWebhookUrlChange("http://public.example/hook")
        vm.save()
        runCurrent()
        assertEquals(Transport.MQTT, settings.transportState.value)
        assertNull(settings.webhookState.value)
        assertEquals(R.string.error_webhook_https, vm.uiState.value.errors["webhookUrl"])

        vm.onWebhookUrlChange(" https://ha.local/hook ")
        vm.onBearerTokenChange(" token ")
        vm.save()
        runCurrent()
        assertEquals(Transport.WEBHOOK, settings.transportState.value)
        assertEquals(WebhookSettings("https://ha.local/hook", "token"), settings.webhookState.value)
        assertTrue(vm.uiState.value.saved)
        assertTrue(vm.uiState.value.errors.isEmpty())
    }

    @Test
    fun `save failures are visible and duplicate submissions are ignored`() = runTest {
        val backing = FakeSettingsRepository()
        var writes = 0
        val failing = object : SettingsRepository by backing {
            override suspend fun saveDeviceName(name: String) {
                writes++
                throw IOException("Storage unavailable")
            }
        }
        val vm = viewModel(failing)
        vm.save()
        assertTrue(vm.uiState.value.busy)
        vm.save()
        vm.onTest()
        runCurrent()
        assertEquals(1, writes)
        assertEquals(R.string.save_failed, vm.uiState.value.feedback)
        assertFalse(vm.uiState.value.saved)
        assertFalse(vm.uiState.value.busy)
        assertNull(backing.brokerState.value)
    }

    @Test
    fun `test while reporting is disabled does not write settings`() = runTest {
        val settings = FakeSettingsRepository(reportingEnabled = false)
        val vm = viewModel(settings)
        vm.onTest()
        runCurrent()
        assertNull(settings.brokerState.value)
        assertNull(vm.uiState.value.testStatus)
    }

    @Test
    fun `update checks flow through to the screen`() = runTest {
        val vm = viewModel(FakeSettingsRepository())
        assertEquals(UpdateState.Idle, vm.uiState.value.update)

        installer.allowed = true
        vm.onCheckForUpdates()
        runCurrent()

        assertTrue(vm.uiState.value.canInstallUpdates)
        assertEquals(
            UpdateState.Ready("9.0.0", 90000, "Notes", "https://github.com/aaronburt/satellite/releases/tag/v9.0.0"),
            vm.uiState.value.update,
        )
    }

    @Test
    fun `install permission is refreshed on request`() = runTest {
        val vm = viewModel(FakeSettingsRepository())
        assertFalse(vm.uiState.value.canInstallUpdates)

        installer.allowed = true
        vm.refreshUpdateCapabilities()

        assertTrue(vm.uiState.value.canInstallUpdates)
        assertEquals("unknown-sources", vm.unknownSourcesIntent().action)
    }

    @Test
    fun `a failed install is shown`() = runTest {
        val vm = viewModel(FakeSettingsRepository())
        vm.onCheckForUpdates()
        runCurrent()
        installer.result = Result.failure(IllegalStateException("Installer unavailable"))

        vm.onInstallUpdate()

        assertEquals(UpdateState.Failed("Installer unavailable"), vm.uiState.value.update)
    }

    @Test
    fun `installing before anything is downloaded is shown as a failure`() = runTest {
        val vm = viewModel(FakeSettingsRepository())

        vm.onInstallUpdate()

        assertEquals(UpdateState.Failed("No update has been downloaded yet"), vm.uiState.value.update)
    }

    // --- Home Assistant transport ---

    @Test
    fun `loads the saved Home Assistant connection`() = runTest {
        val settings = FakeSettingsRepository(
            homeAssistant = HomeAssistantSettings("https://ha.example", "llat"),
            transport = Transport.HOME_ASSISTANT,
        )

        val state = viewModel(settings).uiState.value

        assertEquals(Transport.HOME_ASSISTANT, state.transport)
        assertEquals("https://ha.example", state.homeAssistantUrl)
        assertEquals("llat", state.homeAssistantToken)
    }

    @Test
    fun `saving with the Home Assistant transport stores the trimmed URL and token`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)

        vm.onTransportChange(Transport.HOME_ASSISTANT)
        vm.onHomeAssistantUrlChange(" https://ha.example:8123 ")
        vm.onHomeAssistantTokenChange(" llat ")
        vm.save()
        runCurrent()

        assertEquals(HomeAssistantSettings("https://ha.example:8123", "llat"), settings.homeAssistantState.value)
        assertEquals(Transport.HOME_ASSISTANT, settings.transportState.value)
        assertNull("the hidden broker is not saved", settings.brokerState.value)
        assertNull("the hidden webhook is not saved", settings.webhookState.value)
        assertTrue(vm.uiState.value.saved)
    }

    @Test
    fun `a missing Home Assistant token blocks the save`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)

        vm.onTransportChange(Transport.HOME_ASSISTANT)
        vm.save()
        runCurrent()

        assertEquals(R.string.error_ha_token, vm.uiState.value.errors["homeAssistantToken"])
        assertNull(settings.homeAssistantState.value)
        assertFalse(vm.uiState.value.saved)
    }

    // --- mutual TLS ---

    @Test
    fun `loads the saved certificates by name, never the secrets`() = runTest {
        val identity = TlsImport
            .parseIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD).getOrThrow()
        val settings = FakeSettingsRepository(tls = TlsSettings(identity, TlsFixtures.CA_PEM, "Home CA"))

        val state = viewModel(settings).uiState.value

        assertEquals(identity.label, state.clientCertificateName)
        assertEquals("Home CA", state.caCertificateName)
        assertEquals("", state.clientCertificatePassword)
        assertFalse(state.clientCertificatePending)
    }

    @Test
    fun `a client certificate with a password is checked on save and then stored`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)

        vm.onClientCertificateFile(TlsFixtures.CLIENT_P12)
        assertTrue(vm.uiState.value.clientCertificatePending)
        assertNull("a locked file has no name until it is opened", vm.uiState.value.clientCertificateName)
        assertNull("nothing is stored before Save", settings.tlsState.value.identity)

        vm.onClientCertificatePasswordChange(TlsFixtures.PASSWORD)
        vm.save()
        runCurrent()

        val saved = settings.tlsState.value.identity!!
        assertEquals(TlsFixtures.PASSWORD, saved.password)
        assertTrue(saved.pkcs12.contentEquals(TlsFixtures.CLIENT_P12))
        val state = vm.uiState.value
        assertTrue(state.saved)
        assertFalse(state.clientCertificatePending)
        assertEquals(saved.label, state.clientCertificateName)
        assertEquals("the password is not kept in the form", "", state.clientCertificatePassword)
    }

    @Test
    fun `a wrong certificate password blocks the save and nothing is written`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)

        vm.onClientCertificateFile(TlsFixtures.CLIENT_P12)
        vm.onClientCertificatePasswordChange("wrong")
        vm.save()
        runCurrent()

        assertEquals(R.string.error_cert_password, vm.uiState.value.errors["clientCertificatePassword"])
        assertNull(settings.brokerState.value)
        assertEquals(TlsSettings.NONE, settings.tlsState.value)
        assertFalse(vm.uiState.value.saved)

        vm.onClientCertificatePasswordChange(TlsFixtures.PASSWORD)
        vm.save()
        runCurrent()
        assertNotNull("the same file works once the password is right", settings.tlsState.value.identity)
    }

    @Test
    fun `a file that is not a certificate is rejected immediately`() = runTest {
        val vm = viewModel(FakeSettingsRepository())

        vm.onClientCertificateFile("plain text".toByteArray())

        assertEquals(R.string.error_cert_not_pkcs12, vm.uiState.value.errors["clientCertificate"])
        assertFalse(vm.uiState.value.clientCertificatePending)
    }

    @Test
    fun `an unreadable file is reported`() = runTest {
        val vm = viewModel(FakeSettingsRepository())

        vm.onClientCertificateFile(null)
        assertEquals(R.string.error_cert_read, vm.uiState.value.errors["clientCertificate"])

        vm.onCaCertificateFile(null)
        assertEquals(R.string.error_cert_read, vm.uiState.value.errors["caCertificate"])
    }

    @Test
    fun `a certificate archive without a private key is rejected`() = runTest {
        val vm = viewModel(FakeSettingsRepository())

        vm.onClientCertificateFile(TlsFixtures.NO_KEY_P12)
        vm.onClientCertificatePasswordChange(TlsFixtures.PASSWORD)
        vm.save()
        runCurrent()

        assertEquals(R.string.error_cert_no_key, vm.uiState.value.errors["clientCertificate"])
    }

    @Test
    fun `a CA certificate is validated when picked and saved with Save`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)

        vm.onCaCertificateFile(TlsFixtures.CA_PEM.toByteArray())
        assertEquals("Satellite Test CA", vm.uiState.value.caCertificateName)
        assertNull("nothing is stored before Save", settings.tlsState.value.caCertificatesPem)

        vm.save()
        runCurrent()

        assertEquals("Satellite Test CA", settings.tlsState.value.caLabel)
        assertTrue(settings.tlsState.value.caCertificatesPem!!.contains("BEGIN CERTIFICATE"))
    }

    @Test
    fun `a file that is not a CA certificate is rejected`() = runTest {
        val vm = viewModel(FakeSettingsRepository())

        vm.onCaCertificateFile("nope".toByteArray())

        assertEquals(R.string.error_ca_invalid, vm.uiState.value.errors["caCertificate"])
        assertNull(vm.uiState.value.caCertificateName)
    }

    @Test
    fun `choosing a certificate from the device store saves only a reference to it`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)

        vm.onSystemCertificateChosen("vpn")
        runCurrent()

        val state = vm.uiState.value
        assertTrue(state.clientCertificateInSystemStore)
        assertTrue(state.clientCertificateName!!.startsWith(TlsFixtures.CLIENT_COMMON_NAME))
        assertFalse(state.clientCertificatePending)
        assertTrue("nothing is stored before Save", settings.tlsState.value.isEmpty)

        vm.save()
        runCurrent()

        val saved = settings.tlsState.value
        assertEquals("vpn", saved.systemKey?.alias)
        assertNull("the key must never be copied out of the system store", saved.identity)
    }

    @Test
    fun `cancelling the system chooser changes nothing`() = runTest {
        val vm = viewModel(FakeSettingsRepository())
        val before = vm.uiState.value

        vm.onSystemCertificateChosen(null)
        runCurrent()

        assertEquals(before, vm.uiState.value)
    }

    @Test
    fun `a chosen certificate that is not usable is reported and not kept`() = runTest {
        val vm = viewModel(FakeSettingsRepository())

        vm.onSystemCertificateChosen("gone")
        runCurrent()

        assertEquals(R.string.error_cert_system_unavailable, vm.uiState.value.errors["clientCertificate"])
        assertNull(vm.uiState.value.clientCertificateName)
        assertFalse(vm.uiState.value.clientCertificateInSystemStore)
    }

    @Test
    fun `picking an imported file replaces a system certificate and the reverse`() = runTest {
        val settings = FakeSettingsRepository()
        val vm = viewModel(settings)
        vm.onSystemCertificateChosen("vpn")
        runCurrent()

        vm.onClientCertificateFile(TlsFixtures.CLIENT_P12)
        assertFalse(vm.uiState.value.clientCertificateInSystemStore)
        vm.onClientCertificatePasswordChange(TlsFixtures.PASSWORD)
        vm.save()
        runCurrent()
        assertNull(settings.tlsState.value.systemKey)
        assertNotNull(settings.tlsState.value.identity)

        vm.onSystemCertificateChosen("vpn")
        runCurrent()
        vm.save()
        runCurrent()
        assertEquals("vpn", settings.tlsState.value.systemKey?.alias)
        assertNull(settings.tlsState.value.identity)
    }

    @Test
    fun `a saved system certificate is shown as such`() = runTest {
        val ref = TlsImport.describeSystemKey("vpn", systemKeys).getOrThrow()
        val vm = viewModel(FakeSettingsRepository(tls = TlsSettings(systemKey = ref)))
        runCurrent()

        val state = vm.uiState.value
        assertEquals(ref.label, state.clientCertificateName)
        assertTrue(state.clientCertificateInSystemStore)
        assertFalse(state.clientCertificateUnavailable)
    }

    @Test
    fun `a saved system certificate that was removed is flagged so it can be replaced`() = runTest {
        val ref = TlsImport.describeSystemKey("vpn", systemKeys).getOrThrow()
        systemKeys.remove("vpn")
        val vm = viewModel(FakeSettingsRepository(tls = TlsSettings(systemKey = ref)))
        runCurrent()

        assertTrue(vm.uiState.value.clientCertificateUnavailable)
        assertEquals(
            "the saved choice stays until the user changes it",
            ref.label,
            vm.uiState.value.clientCertificateName
        )

        vm.onClearClientCertificate()
        assertFalse(vm.uiState.value.clientCertificateUnavailable)
    }

    @Test
    fun `removing a system certificate and saving clears the reference`() = runTest {
        val ref = TlsImport.describeSystemKey("vpn", systemKeys).getOrThrow()
        val settings = FakeSettingsRepository(tls = TlsSettings(systemKey = ref))
        val vm = viewModel(settings)

        vm.onClearClientCertificate()
        vm.save()
        runCurrent()

        assertEquals(TlsSettings.NONE, settings.tlsState.value)
    }

    @Test
    fun `removing certificates and saving clears them`() = runTest {
        val identity = TlsImport
            .parseIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD).getOrThrow()
        val settings = FakeSettingsRepository(tls = TlsSettings(identity, TlsFixtures.CA_PEM, "Home CA"))
        val vm = viewModel(settings)

        vm.onClearClientCertificate()
        vm.onClearCaCertificate()
        assertNull(vm.uiState.value.clientCertificateName)
        assertNull(vm.uiState.value.caCertificateName)
        assertFalse("removal is not saved until Save", settings.tlsState.value.isEmpty)

        vm.save()
        runCurrent()

        assertEquals(TlsSettings.NONE, settings.tlsState.value)
    }

    @Test
    fun `certificates apply to every transport and are saved with any of them`() = runTest {
        for (transport in Transport.entries) {
            val settings = FakeSettingsRepository()
            val vm = viewModel(settings)
            vm.onTransportChange(transport)
            vm.onHomeAssistantTokenChange("llat")
            vm.onCaCertificateFile(TlsFixtures.CA_PEM.toByteArray())
            vm.save()
            runCurrent()

            assertNotNull(transport.name, settings.tlsState.value.caCertificatesPem)
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `replacing a saved certificate keeps the old one until the new file validates`() = runTest {
        val old = TlsImport
            .parseIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD).getOrThrow()
        val settings = FakeSettingsRepository(tls = TlsSettings(old))
        val vm = viewModel(settings)

        vm.onClientCertificateFile(TlsFixtures.ROGUE_P12)
        vm.onClientCertificatePasswordChange("wrong")
        vm.save()
        runCurrent()

        assertEquals(old, settings.tlsState.value.identity)
    }
}
