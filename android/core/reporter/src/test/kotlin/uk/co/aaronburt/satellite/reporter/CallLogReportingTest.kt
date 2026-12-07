package uk.co.aaronburt.satellite.reporter

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import uk.co.aaronburt.satellite.calllog.CallLogStateStore
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.discovery.Topics
import uk.co.aaronburt.satellite.model.CallLogSummary
import uk.co.aaronburt.satellite.model.CallType
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.WebhookSettings
import uk.co.aaronburt.satellite.telemetry.AudioControls
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
import uk.co.aaronburt.satellite.testing.FakeDeviceAdmin
import uk.co.aaronburt.satellite.testing.FakeFindPhone
import uk.co.aaronburt.satellite.testing.FakeHomeAssistant
import uk.co.aaronburt.satellite.testing.FakeMqttClient
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository.Companion.DEVICE_ID
import uk.co.aaronburt.satellite.testing.TestDispatchers
import uk.co.aaronburt.satellite.testing.setBattery
import uk.co.aaronburt.satellite.testing.settle

/**
 * The missed-call count and last-call sensors on each transport: absent until the user switches call
 * reporting on, present with it, and kept current as calls come in.
 */
@RunWith(RobolectricTestRunner::class)
class CallLogReportingTest {

    private val context = RuntimeEnvironment.getApplication()
    private val audio = AudioControls(context)
    private val states = CallLogStateStore()
    private val server = MockWebServer()
    private val home = FakeHomeAssistant()
    private val topics = Topics(DEVICE_ID)

    @Before
    fun setUp() {
        context.setBattery(level = 73)
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun switchOn(settings: FakeSettingsRepository) {
        settings.controlsState.value = setOf(EntityCatalog.FEATURE_CALL_LOG)
    }

    // --- MQTT ---

    private val client = FakeMqttClient()
    private val mqttSettings = FakeSettingsRepository()

    private fun TestScope.mqttReporter() = SatelliteReporter(
        client = client,
        settingsRepository = mqttSettings,
        telemetry = DeviceStateReader(context, audio),
        commandRouter = CommandRouter(mqttSettings, audio, FakeFindPhone(), FakeDeviceAdmin()),
        audioControls = audio,
        status = ReporterStatus(),
        context = context,
        appScope = backgroundScope,
        callStates = states,
    ).also {
        it.start()
        client.setConnected()
        settle()
    }

    private fun mqttState(key: String) = client.lastPayload(topics.state(key))

    @Test
    fun `MQTT announces and publishes the call sensors once the switch is on`() = runTest {
        switchOn(mqttSettings)
        states.set(CallLogSummary(2, CallType.MISSED))

        mqttReporter()

        val components = JSONObject(client.lastPayload(topics.discovery)!!).getJSONObject("components")
        assertTrue(components.has("missed_calls"))
        assertTrue(components.has("last_call"))
        assertEquals("2", mqttState("missed_calls"))
        assertEquals("missed", mqttState("last_call"))
    }

    @Test
    fun `MQTT shows no call sensors while the switch is off, even if something is waiting to be shown`() = runTest {
        states.set(CallLogSummary(2, CallType.MISSED))

        mqttReporter()

        val components = JSONObject(client.lastPayload(topics.discovery)!!).getJSONObject("components")
        assertFalse(components.has("missed_calls"))
        assertFalse(components.has("last_call"))
        client.published.filter { it.topic in listOf(topics.state("missed_calls"), topics.state("last_call")) }
            .forEach { assertEquals("only ever cleared, never a value", "", it.payload) }
    }

    @Test
    fun `MQTT republishes at once when a call changes the sensors`() = runTest {
        switchOn(mqttSettings)
        states.set(CallLogSummary(0, CallType.INCOMING))
        mqttReporter()
        assertEquals("0", mqttState("missed_calls"))

        states.set(CallLogSummary(1, CallType.MISSED))
        settle()

        assertEquals("1", mqttState("missed_calls"))
        assertEquals("missed", mqttState("last_call"))
    }

    @Test
    fun `MQTT clears the call sensors when the switch goes off`() = runTest {
        switchOn(mqttSettings)
        states.set(CallLogSummary(1, CallType.MISSED))
        mqttReporter()

        mqttSettings.controlsState.value = emptySet()
        settle()

        assertEquals("", mqttState("missed_calls"))
        assertEquals("", mqttState("last_call"))
        val components = JSONObject(client.lastPayload(topics.discovery)!!).getJSONObject("components")
        assertFalse(components.has("missed_calls"))
    }

    @Test
    fun `MQTT does not publish call changes while disconnected`() = runTest {
        switchOn(mqttSettings)
        mqttReporter()
        client.dropConnection()
        settle()
        client.clearRecords()

        states.set(CallLogSummary(1, CallType.MISSED))
        settle()

        assertTrue(client.published.isEmpty())
    }

    // --- webhook ---

    private val webhookSettings by lazy {
        FakeSettingsRepository(webhook = WebhookSettings(server.url("/hook").toString()))
    }

    private fun TestScope.webhookReporter() = WebhookReporter(
        settingsRepository = webhookSettings,
        telemetry = DeviceStateReader(context, audio),
        status = ReporterStatus(),
        dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
        context = context,
        appScope = backgroundScope,
        callStates = states,
    )

    private fun lastWebhookState(): JSONObject {
        var last: JSONObject? = null
        while (true) {
            val request = server.takeRequest(100, TimeUnit.MILLISECONDS) ?: break
            last = JSONObject(request.body!!.utf8())
        }
        return last!!.getJSONObject("state")
    }

    @Test
    fun `the webhook snapshot carries the call sensors with the switch on, and not without it`() = runTest {
        server.start()
        repeat(2) { server.enqueue(MockResponse.Builder().code(200).build()) }
        states.set(CallLogSummary(3, CallType.MISSED))

        webhookReporter().refresh()
        assertFalse(lastWebhookState().has("missed_calls"))

        switchOn(webhookSettings)
        webhookReporter().refresh()
        val state = lastWebhookState()
        assertEquals("3", state.getString("missed_calls"))
        assertEquals("missed", state.getString("last_call"))
    }

    @Test
    fun `the webhook sends a new snapshot when a call changes the sensors`() = runTest {
        server.start()
        repeat(10) { server.enqueue(MockResponse.Builder().code(200).build()) }
        switchOn(webhookSettings)
        webhookReporter().start()
        settle()
        val before = server.requestCount

        states.set(CallLogSummary(1, CallType.MISSED))
        settle()

        assertEquals(before + 1, server.requestCount)
    }

    // --- Home Assistant ---

    private val haSettings by lazy {
        FakeSettingsRepository(homeAssistant = HomeAssistantSettings(server.url("/").toString(), accessToken = "llat"))
    }

    private fun TestScope.haReporter() = HomeAssistantReporter(
        settingsRepository = haSettings,
        telemetry = DeviceStateReader(context, audio),
        status = ReporterStatus(),
        dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
        commandRouter = CommandRouter(haSettings, audio, FakeFindPhone(), FakeDeviceAdmin()),
        context = context,
        appScope = backgroundScope,
        callStates = states,
    )

    @Test
    fun `Home Assistant gets the call sensors as sensors of the phone, only with the switch on`() = runTest {
        server.dispatcher = FakeHomeAssistantDispatcher(home)
        server.start()
        states.set(CallLogSummary(3, CallType.MISSED))

        assertTrue(haReporter().refresh())
        assertFalse(home.devices.values.single().sensors.containsKey("missed_calls"))

        switchOn(haSettings)
        assertTrue(haReporter().refresh())
        val device = home.devices.values.single()
        assertEquals("3", device.states["missed_calls"].toString())
        assertEquals("missed", device.states["last_call"])
    }
}
