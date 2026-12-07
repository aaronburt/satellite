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
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.UnlockFailure
import uk.co.aaronburt.satellite.model.WebhookSettings
import uk.co.aaronburt.satellite.testing.FakeHomeAssistant
import uk.co.aaronburt.satellite.testing.FakeMqttClient
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository.Companion.DEVICE_ID
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository.Companion.DEVICE_NAME
import uk.co.aaronburt.satellite.testing.TestDispatchers

/** Each destination for a wrong unlock attempt, against what it talks to. */
@RunWith(RobolectricTestRunner::class)
class UnlockAlertSendersTest {

    private val context = RuntimeEnvironment.getApplication()
    private val dispatchers = TestDispatchers(Dispatchers.IO)
    private val server = MockWebServer()
    private val home = FakeHomeAssistant()
    private lateinit var settings: FakeSettingsRepository

    private val failure = UnlockFailure(failedAttempts = 3, timestampMillis = 1_792_800_000_000L)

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
    fun `MQTT publishes the attempt, not retained, to its own topic under the device`() = runBlocking {
        val client = FakeMqttClient().apply { setConnected() }

        val result = MqttUnlockAlertSender(client, settings).send(failure)

        assertEquals(Delivery.Sent, result)
        val publish = client.published.single()
        assertEquals(Topics(DEVICE_ID).unlockFailedEvent, publish.topic)
        assertEquals(1, publish.qos)
        assertFalse("an alarm is not state: a late subscriber must not get it", publish.retain)
        val json = JSONObject(publish.payload)
        assertEquals(3, json.getInt("failed_attempts"))
        assertEquals(1_792_800_000_000L, json.getLong("timestamp"))
    }

    @Test
    fun `MQTT asks to retry while the broker is unreachable, and sends nothing`() = runBlocking {
        val client = FakeMqttClient()

        assertEquals(Delivery.Retry(), MqttUnlockAlertSender(client, settings).send(failure))
        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `MQTT asks to retry when the broker rejects the publish`() = runBlocking {
        val client = FakeMqttClient().apply {
            setConnected()
            failingTopics = { true }
        }

        assertEquals(Delivery.Retry(), MqttUnlockAlertSender(client, settings).send(failure))
    }

    // --- webhook ---

    private fun webhookSender() = WebhookUnlockAlertSender(
        settings,
        JsonPoster(dispatchers),
        DeviceInfoProvider(settings, context),
    )

    @Test
    fun `the webhook gets the telemetry envelope marked as an unlock_failed event, with the bearer token`() =
        runBlocking {
            settings.webhookState.value = WebhookSettings(url(), bearerToken = "t0ken")
            reply(200)

            assertEquals(Delivery.Sent, webhookSender().send(failure))

            val request = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("POST", request.method)
            assertEquals("Bearer t0ken", request.headers["Authorization"])
            val json = JSONObject(request.body!!.utf8())
            assertEquals(DEVICE_ID, json.getString("device_id"))
            assertEquals(DEVICE_NAME, json.getString("device_name"))
            assertEquals("unlock_failed", json.getString("event"))
            assertEquals(3, json.getInt("failed_attempts"))
            assertEquals(1_792_800_000_000L, json.getLong("timestamp"))
            assertFalse(json.has("state"))
        }

    @Test
    fun `the webhook sends no Authorization header without a token`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url(), bearerToken = null)
        reply(204)

        assertEquals(Delivery.Sent, webhookSender().send(failure))
        assertNull(server.takeRequest(1, TimeUnit.SECONDS)!!.headers["Authorization"])
    }

    @Test
    fun `the webhook retries transient failures and honours Retry-After`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url())

        reply(503)
        assertEquals(Delivery.Retry(), webhookSender().send(failure))
        reply(429, retryAfter = "30")
        assertEquals(Delivery.Retry(30_000), webhookSender().send(failure))
    }

    @Test
    fun `the webhook gives up on a refusal`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url())

        reply(401)
        assertEquals(Delivery.Dropped, webhookSender().send(failure))
    }

    @Test
    fun `an unreachable webhook is retried`() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        settings.webhookState.value = WebhookSettings("http://localhost:$closedPort/hook")

        assertEquals(Delivery.Retry(), webhookSender().send(failure))
    }

    @Test
    fun `without a webhook URL nothing is sent`() = runBlocking {
        settings.webhookState.value = null
        assertEquals(Delivery.Dropped, webhookSender().send(failure))

        settings.webhookState.value = WebhookSettings("  ")
        assertEquals(Delivery.Dropped, webhookSender().send(failure))
        assertEquals(0, server.requestCount)
    }

    // --- Home Assistant ---

    private fun homeAssistantSender(token: String = "llat"): HomeAssistantUnlockAlertSender {
        server.dispatcher = FakeHomeAssistantDispatcher(home)
        settings.homeAssistantState.value = HomeAssistantSettings(url("/"), token)
        val session = MobileAppSession(settings, MobileAppClient(JsonPoster(dispatchers)), context)
        return HomeAssistantUnlockAlertSender(settings, session)
    }

    @Test
    fun `Home Assistant gets a satellite_unlock_failed event with the count and the time`() = runBlocking {
        assertEquals(Delivery.Sent, homeAssistantSender().send(failure))

        assertEquals("the phone registered as one device", 1, home.registrationCount)
        val event = home.devices.values.single().events.single()
        assertEquals("satellite_unlock_failed", event.getString("event_type"))
        val data = event.getJSONObject("event_data")
        assertEquals(3, data.getInt("failed_attempts"))
        assertEquals(1_792_800_000_000L, data.getLong("timestamp"))
        assertEquals(DEVICE_ID, data.getString("device_id"))
    }

    @Test
    fun `each attempt is its own event`() = runBlocking {
        val sender = homeAssistantSender()

        sender.send(failure)
        sender.send(failure.copy(failedAttempts = 4))

        assertEquals(
            listOf(3, 4),
            home.devices.values.single().events.map {
                it.getJSONObject("event_data").getInt("failed_attempts")
            }
        )
    }

    @Test
    fun `a registration removed in Home Assistant is made again`() = runBlocking {
        val sender = homeAssistantSender()
        sender.send(failure)
        home.removeAllRegistrations()

        assertEquals(Delivery.Sent, sender.send(failure.copy(failedAttempts = 4)))

        assertEquals(2, home.registrationCount)
        assertEquals(1, home.devices.values.single().events.size)
    }

    @Test
    fun `a wrong token is final`() = runBlocking {
        assertEquals(Delivery.Dropped, homeAssistantSender(token = "wrong").send(failure))
        assertTrue(home.devices.isEmpty())
    }

    @Test
    fun `without Home Assistant settings nothing is sent`() = runBlocking {
        val sender = homeAssistantSender()
        settings.homeAssistantState.value = HomeAssistantSettings("https://ha.local", accessToken = "")

        assertEquals(Delivery.Dropped, sender.send(failure))
        settings.homeAssistantState.value = null
        assertEquals(Delivery.Dropped, sender.send(failure))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a server error is retried`() = runBlocking {
        val sender = homeAssistantSender()
        server.dispatcher = FakeHomeAssistantDispatcher(home) { 503 }

        assertEquals(Delivery.Retry(), sender.send(failure))
    }
}
