package uk.co.aaronburt.satellite.reporter

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.DeviceInfo
import uk.co.aaronburt.satellite.model.HomeAssistantRegistration
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.NotificationAction
import uk.co.aaronburt.satellite.model.NotificationEvent
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.reporter.MobileAppClient.RegisterResult
import uk.co.aaronburt.satellite.reporter.MobileAppClient.SyncResult
import uk.co.aaronburt.satellite.testing.FakeHomeAssistant
import uk.co.aaronburt.satellite.testing.TestDispatchers

/** How the client reports a notification, and how each thing that can go wrong on the way is told apart. */
class MobileAppClientNotificationTest {

    private val client = MobileAppClient(JsonPoster(TestDispatchers(Dispatchers.IO)))
    private val server = MockWebServer()
    private val home = FakeHomeAssistant()
    private val info = DeviceInfo("abcd1234", "Pixel 8", "0.54", "Google", "Pixel 8", "16")
    private val tls = TlsSettings.NONE

    /** Status to answer a request with instead of the model, chosen by what the request asks for. */
    private var failWhen: (String) -> Int? = { null }

    private val posted = NotificationEvent(
        action = NotificationAction.POSTED,
        key = "k1",
        packageName = "com.example.chat",
        appName = "Chat",
        title = "Anna",
        text = "Dinner at 7?",
        postedAtMillis = 1_792_800_000_000L,
    )

    @Before
    fun setUp() {
        server.dispatcher = FakeHomeAssistantDispatcher(home) { request -> failWhen(request.body?.utf8().orEmpty()) }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun registration(): HomeAssistantRegistration = runBlocking {
        val settings = HomeAssistantSettings(server.url("/").toString(), "llat")
        (client.register(settings, info, tls) as RegisterResult.Registered).registration
    }

    private fun send(registration: HomeAssistantRegistration, event: NotificationEvent = posted) =
        runBlocking { client.sendNotification(registration, info, event, tls) }

    private fun device() = home.devices.values.single()

    @Test
    fun `a first notification creates the sensor, then fires the event`() {
        assertEquals(SyncResult.Delivered, send(registration()))

        val types = home.calls.mapNotNull { it.webhookType }
        assertEquals(listOf("update_sensor_states", "register_sensor", "fire_event"), types)
        assertEquals("Anna", device().states["notification_com_example_chat"])
        assertEquals(1, device().events.size)
    }

    @Test
    fun `once the sensor exists a notification is an update and an event`() {
        val registration = registration()
        send(registration)
        home.calls.clear()

        assertEquals(SyncResult.Delivered, send(registration, posted.copy(title = "Ben")))

        assertEquals(listOf("update_sensor_states", "fire_event"), home.calls.mapNotNull { it.webhookType })
        assertEquals("Ben", device().states["notification_com_example_chat"])
    }

    @Test
    fun `a removal is only an event`() {
        val registration = registration()
        send(registration)
        home.calls.clear()

        val removal = posted.copy(action = NotificationAction.REMOVED, title = "", text = "")
        assertEquals(SyncResult.Delivered, send(registration, removal))

        assertEquals(listOf("fire_event"), home.calls.mapNotNull { it.webhookType })
        assertEquals("Anna", device().states["notification_com_example_chat"])
    }

    @Test
    fun `a registration that has gone is reported, whichever call finds out`() {
        val registration = registration()

        failWhen = { if ("update_sensor_states" in it) 410 else null }
        assertEquals(SyncResult.RegistrationGone, send(registration))

        failWhen = { if ("register_sensor" in it) 404 else null }
        assertEquals(SyncResult.RegistrationGone, send(registration))

        failWhen = { null }
        send(registration) // the sensor now exists
        failWhen = { if ("fire_event" in it) 410 else null }
        assertEquals(SyncResult.RegistrationGone, send(registration))
    }

    @Test
    fun `an empty reply to the sensor update means the registration is gone`() {
        val registration = registration()
        home.unknownWebhook = FakeHomeAssistant.UnknownWebhook.EMPTY_OK
        home.removeAllRegistrations()

        assertEquals(SyncResult.RegistrationGone, send(registration))
    }

    @Test
    fun `a failing sensor update stops before the event, so a retry cannot fire it twice`() {
        val registration = registration()
        failWhen = { if ("update_sensor_states" in it) 500 else null }

        val result = send(registration)

        assertTrue(result is SyncResult.Failed)
        assertEquals(500, (result as SyncResult.Failed).result.code)
        assertTrue(result.result.retryable)
        assertTrue(device().events.isEmpty())
    }

    @Test
    fun `a failing event is reported with the sensor already updated`() {
        val registration = registration()
        failWhen = { if ("fire_event" in it) 503 else null }

        val result = send(registration)

        assertTrue(result is SyncResult.Failed)
        assertTrue((result as SyncResult.Failed).result.retryable)
        assertEquals("Anna", device().states["notification_com_example_chat"])
        assertTrue(device().events.isEmpty())
    }

    @Test
    fun `a failing sensor registration is reported and fires nothing`() {
        val registration = registration()
        failWhen = { if ("register_sensor" in it) 500 else null }

        assertTrue(send(registration) is SyncResult.Failed)
        assertTrue(device().events.isEmpty())
    }

    @Test
    fun `a refused event is final`() {
        val registration = registration()
        failWhen = { if ("fire_event" in it) 400 else null }

        val result = send(registration) as SyncResult.Failed

        assertEquals(400, result.result.code)
        assertEquals(false, result.result.retryable)
    }
}
