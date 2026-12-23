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
import uk.co.aaronburt.satellite.model.MessageDetails
import uk.co.aaronburt.satellite.model.NotificationAction
import uk.co.aaronburt.satellite.model.NotificationEvent
import uk.co.aaronburt.satellite.model.WebhookSettings
import uk.co.aaronburt.satellite.testing.FakeHomeAssistant
import uk.co.aaronburt.satellite.testing.FakeMqttClient
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository.Companion.DEVICE_ID
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository.Companion.DEVICE_NAME
import uk.co.aaronburt.satellite.testing.TestDispatchers

/** Each destination, against what it talks to: a fake broker, a local web server, a model of Home Assistant. */
@RunWith(RobolectricTestRunner::class)
class NotificationSendersTest {

    private val context = RuntimeEnvironment.getApplication()
    private val dispatchers = TestDispatchers(Dispatchers.IO)
    private val server = MockWebServer()
    private val home = FakeHomeAssistant()
    private lateinit var settings: FakeSettingsRepository

    private val posted = NotificationEvent(
        action = NotificationAction.POSTED,
        key = "0|com.example.chat|7|null|10123",
        packageName = "com.example.chat",
        appName = "Chat",
        title = "Anna",
        text = "Dinner at 7?",
        postedAtMillis = 1_792_800_000_000L,
    )
    private val removed = posted.copy(
        action = NotificationAction.REMOVED,
        title = "",
        text = "",
        timestampMillis = 1_792_800_060_000L,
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
    fun `MQTT publishes the event, not retained, under the device`() = runBlocking {
        val client = FakeMqttClient().apply { setConnected() }

        val result = MqttNotificationSender(client, settings).send(posted)

        assertEquals(Delivery.Sent, result)
        val publish = client.published.single()
        assertEquals(Topics(DEVICE_ID).notificationEvent, publish.topic)
        assertEquals(1, publish.qos)
        assertFalse("an event is not state: a late subscriber must not get it", publish.retain)
        assertEquals(300L, publish.expirySeconds)
        val json = JSONObject(publish.payload)
        assertEquals("posted", json.getString("event_type"))
        assertEquals("Dinner at 7?", json.getString("text"))
    }

    @Test
    fun `a chat message reaches MQTT with who it is from and whether it can be replied to`() = runBlocking {
        val client = FakeMqttClient().apply { setConnected() }
        val chat = posted.copy(message = MessageDetails("Anna", "Book club", group = true, canReply = true))

        MqttNotificationSender(client, settings).send(chat)

        val json = JSONObject(client.published.single().payload)
        assertEquals("Anna", json.getString("sender"))
        assertEquals("Book club", json.getString("conversation"))
        assertTrue(json.getBoolean("group"))
        assertTrue(json.getBoolean("can_reply"))
    }

    @Test
    fun `a chat message reaches Home Assistant as a satellite_notification event with the chat fields`() = runBlocking {
        server.dispatcher = FakeHomeAssistantDispatcher(home)
        settings.homeAssistantState.value = HomeAssistantSettings(url("/"), "llat")
        val session = MobileAppSession(settings, MobileAppClient(JsonPoster(dispatchers)), context)
        val chat = posted.copy(message = MessageDetails("Anna", "Anna", group = false, canReply = false))

        assertEquals(Delivery.Sent, HomeAssistantNotificationSender(settings, session).send(chat))

        val data = home.devices.values.single().events.single().getJSONObject("event_data")
        assertEquals("Anna", data.getString("sender"))
        assertEquals(false, data.getBoolean("can_reply"))
    }

    @Test
    fun `MQTT sends a removal without content`() = runBlocking {
        val client = FakeMqttClient().apply { setConnected() }

        MqttNotificationSender(client, settings).send(removed)

        val json = JSONObject(client.published.single().payload)
        assertEquals("removed", json.getString("event_type"))
        assertFalse(json.has("text"))
    }

    @Test
    fun `MQTT asks to retry while the broker is unreachable, and sends nothing`() = runBlocking {
        val client = FakeMqttClient()

        assertEquals(Delivery.Retry(), MqttNotificationSender(client, settings).send(posted))
        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `MQTT asks to retry when the broker rejects the publish`() = runBlocking {
        val client = FakeMqttClient().apply {
            setConnected()
            failingTopics = { true }
        }

        assertEquals(Delivery.Retry(), MqttNotificationSender(client, settings).send(posted))
    }

    // --- webhook ---

    private fun webhookSender() = WebhookNotificationSender(
        settings,
        JsonPoster(dispatchers),
        DeviceInfoProvider(settings, context),
    )

    @Test
    fun `the webhook gets the telemetry envelope with the notification, and the bearer token`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url(), bearerToken = "t0ken")
        reply(200)

        assertEquals(Delivery.Sent, webhookSender().send(posted))

        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("/hook", request.url.encodedPath)
        assertEquals("Bearer t0ken", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Content-Type"])
        val json = JSONObject(request.body!!.utf8())
        assertEquals(DEVICE_ID, json.getString("device_id"))
        assertEquals(DEVICE_NAME, json.getString("device_name"))
        assertEquals("notification", json.getString("event"))
        assertEquals(1_792_800_000_000L, json.getLong("timestamp"))
        assertFalse(json.has("state"))
        assertTrue(json.getString("app_version").isNotBlank())
        val notification = json.getJSONObject("notification")
        assertEquals("posted", notification.getString("event_type"))
        assertEquals("com.example.chat", notification.getString("package"))
        assertEquals("Anna", notification.getString("title"))
        assertEquals("Dinner at 7?", notification.getString("text"))
    }

    @Test
    fun `the webhook sends no Authorization header without a token`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url(), bearerToken = null)
        reply(204)

        assertEquals(Delivery.Sent, webhookSender().send(posted))
        assertNull(server.takeRequest(1, TimeUnit.SECONDS)!!.headers["Authorization"])
    }

    @Test
    fun `the webhook retries transient failures and honours Retry-After`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url())

        reply(503)
        assertEquals(Delivery.Retry(), webhookSender().send(posted))
        reply(429, retryAfter = "30")
        assertEquals(Delivery.Retry(30_000), webhookSender().send(posted))
    }

    @Test
    fun `the webhook gives up on a refusal`() = runBlocking {
        settings.webhookState.value = WebhookSettings(url())

        reply(401)
        assertEquals(Delivery.Dropped, webhookSender().send(posted))
        reply(404)
        assertEquals(Delivery.Dropped, webhookSender().send(posted))
    }

    @Test
    fun `an unreachable webhook is retried`() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        settings.webhookState.value = WebhookSettings("http://localhost:$closedPort/hook")

        assertEquals(Delivery.Retry(), webhookSender().send(posted))
    }

    @Test
    fun `without a webhook URL nothing is sent`() = runBlocking {
        settings.webhookState.value = null
        assertEquals(Delivery.Dropped, webhookSender().send(posted))

        settings.webhookState.value = WebhookSettings("  ")
        assertEquals(Delivery.Dropped, webhookSender().send(posted))
        assertEquals(0, server.requestCount)
    }

    // --- Home Assistant ---

    private fun homeAssistantSender(token: String = "llat"): HomeAssistantNotificationSender {
        server.dispatcher = FakeHomeAssistantDispatcher(home)
        settings.homeAssistantState.value = HomeAssistantSettings(url("/"), token)
        val session = MobileAppSession(settings, MobileAppClient(JsonPoster(dispatchers)), context)
        return HomeAssistantNotificationSender(settings, session)
    }

    private fun device() = home.devices.values.single()

    @Test
    fun `Home Assistant gets a sensor for the app and an event`() = runBlocking {
        assertEquals(Delivery.Sent, homeAssistantSender().send(posted))

        assertEquals("the phone registered as one device", 1, home.registrationCount)
        val sensor = device().sensors.getValue("notification_com_example_chat")
        assertEquals("Chat notification", sensor.getString("name"))
        assertEquals("Anna", device().states["notification_com_example_chat"])
        assertEquals("Dinner at 7?", device().attributes["notification_com_example_chat"]!!.getString("text"))

        val event = device().events.single()
        assertEquals("satellite_notification", event.getString("event_type"))
        assertEquals("posted", event.getJSONObject("event_data").getString("action"))
        assertEquals("Dinner at 7?", event.getJSONObject("event_data").getString("text"))
        assertEquals(DEVICE_ID, event.getJSONObject("event_data").getString("device_id"))
    }

    @Test
    fun `the next notification from the app updates the same sensor and fires another event`() = runBlocking {
        val sender = homeAssistantSender()
        sender.send(posted)

        sender.send(posted.copy(key = "other", title = "Ben", text = "On my way", postedAtMillis = 1_792_800_030_000L))

        assertEquals("no second device", 1, home.registrationCount)
        assertEquals("one sensor registration", 1, home.webhookCalls("register_sensor").size)
        assertEquals("Ben", device().states["notification_com_example_chat"])
        assertEquals(2, device().events.size)
    }

    @Test
    fun `each app gets its own sensor`() = runBlocking {
        val sender = homeAssistantSender()
        sender.send(posted)

        sender.send(posted.copy(packageName = "com.example.mail", appName = "Mail", key = "m"))

        assertEquals(
            setOf("notification_com_example_chat", "notification_com_example_mail"),
            device().sensors.keys,
        )
    }

    @Test
    fun `a removal fires the event and leaves the sensor alone`() = runBlocking {
        val sender = homeAssistantSender()
        sender.send(posted)

        assertEquals(Delivery.Sent, sender.send(removed))

        assertEquals("Anna", device().states["notification_com_example_chat"])
        assertEquals("removed", device().events.last().getJSONObject("event_data").getString("action"))
        assertFalse(device().events.last().getJSONObject("event_data").has("text"))
    }

    @Test
    fun `a registration removed in Home Assistant is made again`() = runBlocking {
        val sender = homeAssistantSender()
        sender.send(posted)
        home.removeAllRegistrations()

        assertEquals(Delivery.Sent, sender.send(posted.copy(text = "Still there?")))

        assertEquals(2, home.registrationCount)
        assertEquals("Still there?", device().attributes["notification_com_example_chat"]!!.getString("text"))
        assertEquals(1, device().events.size)
    }

    @Test
    fun `a wrong token is final`() = runBlocking {
        assertEquals(Delivery.Dropped, homeAssistantSender(token = "wrong").send(posted))
        assertTrue(home.devices.isEmpty())
    }

    @Test
    fun `without Home Assistant settings nothing is sent`() = runBlocking {
        val sender = homeAssistantSender()
        settings.homeAssistantState.value = HomeAssistantSettings("https://ha.local", accessToken = "")

        assertEquals(Delivery.Dropped, sender.send(posted))
        settings.homeAssistantState.value = null
        assertEquals(Delivery.Dropped, sender.send(posted))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a server error is retried`() = runBlocking {
        val sender = homeAssistantSender()
        server.dispatcher = FakeHomeAssistantDispatcher(home) { 503 }

        assertEquals(Delivery.Retry(), sender.send(posted))
    }
}
