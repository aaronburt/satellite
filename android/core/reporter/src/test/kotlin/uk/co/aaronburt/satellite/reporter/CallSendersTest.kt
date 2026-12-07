package uk.co.aaronburt.satellite.reporter

import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import uk.co.aaronburt.satellite.discovery.Topics
import uk.co.aaronburt.satellite.model.CallEvent
import uk.co.aaronburt.satellite.model.CallType
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.WebhookSettings
import uk.co.aaronburt.satellite.testing.FakeHomeAssistant
import uk.co.aaronburt.satellite.testing.FakeMqttClient
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository.Companion.DEVICE_ID
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository.Companion.DEVICE_NAME
import uk.co.aaronburt.satellite.testing.TestDispatchers

/** Each destination for a call, against what it talks to. */
@RunWith(RobolectricTestRunner::class)
class CallSendersTest {

    private val context = RuntimeEnvironment.getApplication()
    private val dispatchers = TestDispatchers(Dispatchers.IO)
    private val server = MockWebServer()
    private val home = FakeHomeAssistant()
    private lateinit var settings: FakeSettingsRepository

    private val call = CallEvent(
        id = 42,
        type = CallType.MISSED,
        number = "+441234567890",
        name = "Mum",
        durationSeconds = 0,
        timestampMillis = 1_792_800_000_000L,
    )

    @Before
    fun setUp() {
        server.start()
        settings = FakeSettingsRepository()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun url(path: String = "/hook") = server.url(path).toString()

    private fun reply(code: Int, retryAfter: String? = null) = server.enqueue(
        MockResponse.Builder().code(code).apply { retryAfter?.let { addHeader("Retry-After", it) } }.build(),
    )

    // --- MQTT ---

    @Test
    fun `MQTT publishes the call, not retained, to its own topic under the device`() = runBlocking {
        val client = FakeMqttClient().apply { setConnected() }

        val result = MqttCallSender(client, settings).send(call)

        assertEquals(Delivery.Sent, result)
        val publish = client.published.single()
        assertEquals(Topics(DEVICE_ID).callEvent, publish.topic)
        assertEquals(1, publish.qos)
        assertFalse("a call is an event: a late subscriber must not get it", publish.retain)
        val json = JSONObject(publish.payload)
        assertEquals("missed", json.getString("type"))
        assertEquals("+441234567890", json.getString("number"))
        assertEquals("Mum", json.getString("name"))
        assertEquals(1_792_800_000_000L, json.getLong("timestamp"))
    }

    @Test
    fun `MQTT asks to retry while the broker is unreachable, and sends nothing`() = runBlocking {
        val client = FakeMqttClient()

        assertEquals(Delivery.Retry(), MqttCallSender(client, settings).send(call))
        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `MQTT asks to retry when the broker rejects the publish`() = runBlocking {
        val client = FakeMqttClient().apply {
            setConnected()
            failingTopics = { true }
        }

        assertEquals(Delivery.Retry(), MqttCallSender(client, settings).send(call))
    }

    // --- webhook ---

    private fun webhookSender() = WebhookCallSender(
        settings,
        JsonPoster(dispatchers),
        DeviceInfoProvider(settings, context),
    )

    @Test
    fun `the webhook gets the telemetry envelope marked as a call event, with the bearer token`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url(), bearerToken = "t0ken")
        reply(200)

        assertEquals(Delivery.Sent, webhookSender().send(call))

        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("Bearer t0ken", request.headers["Authorization"])
        val json = JSONObject(request.body!!.utf8())
        assertEquals(DEVICE_ID, json.getString("device_id"))
        assertEquals(DEVICE_NAME, json.getString("device_name"))
        assertEquals("call", json.getString("event"))
        assertEquals("missed", json.getString("type"))
        assertEquals("Mum", json.getString("name"))
        assertEquals(1_792_800_000_000L, json.getLong("timestamp"))
        assertFalse(json.has("state"))
    }

    @Test
    fun `the webhook sends no Authorization header without a token`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url(), bearerToken = null)
        reply(204)

        assertEquals(Delivery.Sent, webhookSender().send(call))
        assertNull(server.takeRequest(1, TimeUnit.SECONDS)!!.headers["Authorization"])
    }

    @Test
    fun `the webhook retries transient failures and honours Retry-After`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url())

        reply(503)
        assertEquals(Delivery.Retry(), webhookSender().send(call))
        reply(429, retryAfter = "30")
        assertEquals(Delivery.Retry(30_000), webhookSender().send(call))
    }

    @Test
    fun `the webhook gives up on a refusal`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url())

        reply(401)
        assertEquals(Delivery.Dropped, webhookSender().send(call))
    }

    @Test
    fun `an unreachable webhook is retried`() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        settings.webhookState.value = WebhookSettings("http://localhost:$closedPort/hook")

        assertEquals(Delivery.Retry(), webhookSender().send(call))
    }

    @Test
    fun `without a webhook URL nothing is sent`() = runBlocking {
        settings.webhookState.value = null
        assertEquals(Delivery.Dropped, webhookSender().send(call))

        settings.webhookState.value = WebhookSettings("  ")
        assertEquals(Delivery.Dropped, webhookSender().send(call))
        assertEquals(0, server.requestCount)
    }

    // --- Home Assistant ---

    private fun homeAssistantSender(token: String = "llat"): HomeAssistantCallSender {
        server.dispatcher = FakeHomeAssistantDispatcher(home)
        settings.homeAssistantState.value = HomeAssistantSettings(url("/"), token)
        val session = MobileAppSession(settings, MobileAppClient(JsonPoster(dispatchers)), context)
        return HomeAssistantCallSender(settings, session)
    }

    @Test
    fun `Home Assistant gets a satellite_call event with the call`() = runBlocking {
        assertEquals(Delivery.Sent, homeAssistantSender().send(call))

        assertEquals("the phone registered as one device", 1, home.registrationCount)
        val event = home.devices.values.single().events.single()
        assertEquals("satellite_call", event.getString("event_type"))
        val data = event.getJSONObject("event_data")
        assertEquals("missed", data.getString("type"))
        assertEquals("+441234567890", data.getString("number"))
        assertEquals("Mum", data.getString("name"))
        assertEquals(1_792_800_000_000L, data.getLong("timestamp"))
        assertEquals(DEVICE_ID, data.getString("device_id"))
    }

    @Test
    fun `each call is its own event`() = runBlocking {
        val sender = homeAssistantSender()

        sender.send(call)
        sender.send(call.copy(id = 43, type = CallType.INCOMING, durationSeconds = 90))

        assertEquals(
            listOf("missed", "incoming"),
            home.devices.values.single().events.map { it.getJSONObject("event_data").getString("type") },
        )
    }

    @Test
    fun `a registration removed in Home Assistant is made again`() = runBlocking {
        val sender = homeAssistantSender()
        sender.send(call)
        home.removeAllRegistrations()

        assertEquals(Delivery.Sent, sender.send(call.copy(id = 43)))

        assertEquals(2, home.registrationCount)
        assertEquals(1, home.devices.values.single().events.size)
    }

    @Test
    fun `a wrong token is final`() = runBlocking {
        assertEquals(Delivery.Dropped, homeAssistantSender(token = "wrong").send(call))
        assertTrue(home.devices.isEmpty())
    }

    @Test
    fun `without Home Assistant settings nothing is sent`() = runBlocking {
        val sender = homeAssistantSender()
        settings.homeAssistantState.value = HomeAssistantSettings("https://ha.local", accessToken = "")

        assertEquals(Delivery.Dropped, sender.send(call))
        settings.homeAssistantState.value = null
        assertEquals(Delivery.Dropped, sender.send(call))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a server error is retried`() = runBlocking {
        val sender = homeAssistantSender()
        server.dispatcher = FakeHomeAssistantDispatcher(home) { 503 }

        assertEquals(Delivery.Retry(), sender.send(call))
    }
}
