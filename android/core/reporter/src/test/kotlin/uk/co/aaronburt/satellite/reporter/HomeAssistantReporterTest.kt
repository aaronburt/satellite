package uk.co.aaronburt.satellite.reporter

import android.content.Intent
import java.net.ServerSocket
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_FIND_PHONE
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_LOCATE
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_LOCK_PHONE
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_VOLUME
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocateResult
import uk.co.aaronburt.satellite.model.LocationFix
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.model.UpdateInterval
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.telemetry.AudioControls
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
import uk.co.aaronburt.satellite.testing.FakeDeviceAdmin
import uk.co.aaronburt.satellite.testing.FakeFindPhone
import uk.co.aaronburt.satellite.testing.FakeHomeAssistant
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.TestDispatchers
import uk.co.aaronburt.satellite.testing.idleMainLooper
import uk.co.aaronburt.satellite.testing.setBattery
import uk.co.aaronburt.satellite.testing.settle

@RunWith(RobolectricTestRunner::class)
class HomeAssistantReporterTest {

    private val context = RuntimeEnvironment.getApplication()
    private val audio = AudioControls(context)
    private val status = ReporterStatus()
    private val server = MockWebServer()
    private val home = FakeHomeAssistant()
    private val findPhone = FakeFindPhone()
    private val deviceAdmin = FakeDeviceAdmin()
    private val connector = FakePushConnector()

    /** Statuses to answer the next `update_sensor_states` calls with, instead of the model's answer. */
    private val updateFailures = mutableListOf<Int>()
    private var alwaysFailUpdates: Int? = null
    private lateinit var settings: FakeSettingsRepository

    @Before
    fun setUp() {
        server.dispatcher = FakeHomeAssistantDispatcher(home) { request ->
            val isUpdate = request.body?.utf8()?.contains("update_sensor_states") == true
            if (isUpdate) updateFailures.removeFirstOrNull() ?: alwaysFailUpdates else null
        }
        server.start()
        context.setBattery(level = 73)
        settings = FakeSettingsRepository(
            homeAssistant = HomeAssistantSettings(server.url("/").toString(), accessToken = "llat"),
        )
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun TestScope.reporter() = HomeAssistantReporter(
        settingsRepository = settings,
        telemetry = DeviceStateReader(context, audio),
        status = status,
        dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
        commandRouter = CommandRouter(settings, audio, findPhone, deviceAdmin),
        context = context,
        appScope = backgroundScope,
    ).also { r ->
        r.jitter = { 0.0 } // delays are exactly half the backoff: 1s, 2s, 4s, 8s
        r.clock = { testScheduler.currentTime + EPOCH }
        r.pushConnector = connector
    }

    private fun updates() = home.webhookCalls("update_sensor_states")
    private fun device() = home.devices.values.single()

    // --- registering ---

    @Test
    fun `registers the phone with the token and creates its sensors under one device`() = runTest {
        assertTrue(reporter().refresh())

        val registration = home.calls.first { it.path == "/api/mobile_app/registrations" }
        assertEquals("Bearer llat", registration.authorization)
        assertEquals("Test Phone", registration.json!!.getString("device_name"))
        assertEquals(FakeSettingsRepository.DEVICE_ID, registration.json!!.getString("device_id"))
        assertEquals("one device", 1, home.devices.size)
        assertTrue("sensors were created: ${device().sensors.keys}", device().sensors.size > 5)
        assertEquals("battery", device().sensors.getValue("battery").getString("unique_id"))
        assertEquals(73, device().states["battery"])
        assertNotNull(status.lastPublishedAtMillis.value)
    }

    @Test
    fun `the webhook is called without the token`() = runTest {
        reporter().refresh()

        assertTrue(home.calls.filter { it.path.startsWith("/api/webhook/") }.all { it.authorization == null })
    }

    @Test
    fun `the registration is saved, and a later send reuses it`() = runTest {
        val reporter = reporter()
        reporter.refresh()
        val saved = settings.homeAssistantRegistrationState.value!!
        assertEquals(device().webhookId, saved.webhookId)

        reporter.refresh()

        assertEquals("registered once", 1, home.registrationCount)
        assertEquals(2, updates().size)
    }

    @Test
    fun `after a restart of the app the saved registration is used, not a new device`() = runTest {
        reporter().refresh()

        reporter().refresh()

        assertEquals(1, home.registrationCount)
        assertEquals(1, home.devices.size)
    }

    @Test
    fun `a new run tells Home Assistant the current device name and version once`() = runTest {
        reporter().refresh()
        assertTrue("a fresh registration is already current", home.webhookCalls("update_registration").isEmpty())

        val restarted = reporter()
        restarted.refresh()
        restarted.refresh()

        assertEquals(1, home.webhookCalls("update_registration").size)
    }

    @Test
    fun `a new run registers every sensor again once, so a changed unit reaches Home Assistant`() = runTest {
        reporter().refresh()
        val created = home.webhookCalls("register_sensor").size
        assertEquals("a fresh registration is not registered twice", device().sensors.size, created)

        val restarted = reporter()
        restarted.refresh()
        assertEquals(created * 2, home.webhookCalls("register_sensor").size)

        restarted.refresh()
        assertEquals("only once per run", created * 2, home.webhookCalls("register_sensor").size)
    }

    @Test
    fun `two sends at the same moment register only once`() = runTest {
        val reporter = reporter()

        val results = listOf(async { reporter.refresh() }, async { reporter.refresh() }).awaitAll()

        assertEquals(listOf(true, true), results)
        assertEquals("a second registration would leave a duplicate device", 1, home.registrationCount)
    }

    @Test
    fun `pointing at another Home Assistant registers there`() = runTest {
        val reporter = reporter()
        reporter.refresh()

        settings.homeAssistantState.value = HomeAssistantSettings("http://127.0.0.1:${server.port}", "llat")
        reporter.refresh()

        assertEquals(2, home.registrationCount)
        assertEquals("http://127.0.0.1:${server.port}", settings.homeAssistantRegistrationState.value!!.url)
    }

    @Test
    fun `a registration that is gone is replaced and the states are still delivered`() = runTest {
        val reporter = reporter()
        reporter.refresh()
        val old = device().webhookId
        home.removeAllRegistrations()

        assertTrue(reporter.refresh())

        assertEquals(2, home.registrationCount)
        assertTrue(device().webhookId != old)
        assertEquals(73, device().states["battery"])
        assertEquals(device().webhookId, settings.homeAssistantRegistrationState.value!!.webhookId)
    }

    @Test
    fun `a registration forgotten across a restart of Home Assistant is replaced too`() = runTest {
        home.unknownWebhook = FakeHomeAssistant.UnknownWebhook.EMPTY_OK
        val reporter = reporter()
        reporter.refresh()
        home.removeAllRegistrations()

        assertTrue(reporter.refresh())

        assertEquals(2, home.registrationCount)
        assertEquals(73, device().states["battery"])
    }

    @Test
    fun `old REST entities are removed when switching so the new ones keep their names`() = runTest {
        home.legacyStates += "sensor.test_phone_battery"

        reporter().refresh()

        assertTrue(home.legacyStates.isEmpty())
        assertTrue(home.calls.any { it.method == "DELETE" && it.path == "/api/states/sensor.test_phone_battery" })
    }

    @Test
    fun `controls are never reported, even when enabled, because only MQTT can receive their commands`() = runTest {
        settings.setControlEnabled(CONTROL_VOLUME, true)

        reporter().refresh()

        assertFalse(CONTROL_VOLUME in device().sensors.keys)
        assertTrue(device().sensors.values.none { it.getString("type") !in setOf("sensor", "binary_sensor") })
    }

    // --- not sending ---

    @Test
    fun `does nothing without a URL or a token`() = runTest {
        settings.homeAssistantState.value = null
        assertFalse(reporter().refresh())

        settings.homeAssistantState.value = HomeAssistantSettings("  ", "llat")
        assertFalse(reporter().refresh())

        settings.homeAssistantState.value = HomeAssistantSettings(server.url("/").toString(), "  ")
        assertFalse(reporter().refresh())

        assertEquals(0, server.requestCount)
        assertNull(status.lastPublishedAtMillis.value)
    }

    @Test
    fun `a rejected token is not retried and nothing is saved`() = runTest {
        settings.homeAssistantState.value = HomeAssistantSettings(server.url("/").toString(), "wrong")

        assertFalse(reporter().refresh())
        val first = server.requestCount
        settle(10 * 60_000)

        assertEquals("a 401 will not improve by retrying", first, server.requestCount)
        assertNull(settings.homeAssistantRegistrationState.value)
        assertNull(status.lastPublishedAtMillis.value)
    }

    @Test
    fun `an instance without the mobile app integration is not retried`() = runTest {
        home.mobileAppEnabled = false

        assertFalse(reporter().refresh())
        val first = server.requestCount
        settle(10 * 60_000)

        assertEquals(first, server.requestCount)
        assertNull(status.lastPublishedAtMillis.value)
    }

    @Test
    fun `an unreachable server counts as not sent`() = runTest {
        val closedPort = ServerSocket(0).use { it.localPort }
        settings.homeAssistantState.value = HomeAssistantSettings("http://127.0.0.1:$closedPort", "llat")

        assertFalse(reporter().refresh())
        assertNull(status.lastPublishedAtMillis.value)
    }

    @Test
    fun `an invalid URL counts as not sent`() = runTest {
        settings.homeAssistantState.value = HomeAssistantSettings("not a url", "llat")

        assertFalse(reporter().refresh())
    }

    // --- retrying ---

    @Test
    fun `a failed send is retried after the backoff and then counts as published`() = runTest {
        updateFailures += listOf(503, 503)
        val reporter = reporter()

        assertFalse(reporter.refresh())
        assertEquals(1, updates().size)
        assertNull(status.lastPublishedAtMillis.value)

        settle(999)
        assertEquals("waits the 1s backoff", 1, updates().size)
        settle(1)
        assertEquals(2, updates().size)
        assertNull(status.lastPublishedAtMillis.value)

        settle(2_000)
        assertEquals(3, updates().size)
        assertNotNull("published once everything is accepted", status.lastPublishedAtMillis.value)
        settle(60_000)
        assertEquals("no more retries after success", 3, updates().size)
    }

    @Test
    fun `retries keep the original values`() = runTest {
        updateFailures += 500
        val reporter = reporter()
        reporter.refresh()

        context.setBattery(level = 20)
        settle(1_000)

        assertEquals("the retry resends the snapshot, not a fresh reading", 73, device().states["battery"])
    }

    @Test
    fun `a new send replaces a retry in progress`() = runTest {
        updateFailures += 500
        val reporter = reporter()
        reporter.refresh()

        context.setBattery(level = 20)
        assertTrue(reporter.refresh())
        settle(60_000)

        assertEquals(20, device().states["battery"])
        assertEquals("the stale retry never ran", 2, updates().size)
    }

    @Test
    fun `offline delivery gives up after the attempt limit`() = runTest {
        reporter().refresh() // register while Home Assistant is up
        alwaysFailUpdates = 503
        val before = updates().size
        reporter().refresh()

        settle(10 * 60_000)

        assertEquals(WebhookDeliveryPolicy.MAX_ATTEMPTS, updates().size - before)
        assertEquals(1, home.registrationCount)
    }

    // --- scheduling ---

    @Test
    fun `start sends straight away and again whenever the connection settings change`() = runTest {
        reporter().start()
        settle()
        val first = updates().size
        assertTrue(first > 0)

        settings.saveHomeAssistantSettings(HomeAssistantSettings(server.url("/").toString(), "new-token"))
        settle()

        assertTrue(updates().size > first)
        assertEquals("the same registration, only the token changed", 1, home.registrationCount)
    }

    @Test
    fun `changing the certificates sends again`() = runTest {
        reporter().start()
        settle()
        val first = updates().size

        settings.saveTlsSettings(TlsSettings(caCertificatesPem = "x", caLabel = "CA"))
        settle()

        assertTrue("new certificates mean the connection must be re-established", updates().size > first)
    }

    @Test
    fun `start sends on the configured interval`() = runTest {
        settings.updateIntervalState.value = UpdateInterval.THIRTY_SECONDS
        reporter().start()
        settle()
        val first = updates().size

        settle(30_000)
        assertEquals(first + 1, updates().size)
        settle(30_000)
        assertEquals(first + 2, updates().size)
    }

    @Test
    fun `event-driven mode sends shortly after a relevant broadcast`() = runTest {
        settings.updateModeState.value = UpdateMode.EVENT_DRIVEN
        reporter().start()
        settle()
        val first = updates().size

        context.sendBroadcast(Intent(Intent.ACTION_POWER_CONNECTED))
        idleMainLooper()
        settle(2_500)

        assertTrue(updates().size > first)
    }

    @Test
    fun `stop ends all sending`() = runTest {
        settings.updateIntervalState.value = UpdateInterval.THIRTY_SECONDS
        val reporter = reporter()
        reporter.start()
        settle()
        val first = server.requestCount

        reporter.stop()
        settle(61_000)
        settings.saveHomeAssistantSettings(HomeAssistantSettings(server.url("/").toString(), "again"))
        settle()

        assertEquals(first, server.requestCount)
    }

    @Test
    fun `start is idempotent`() = runTest {
        val reporter = reporter()
        reporter.start()
        reporter.start()
        settle()

        assertEquals("one device, not one per start()", 1, home.devices.size)
        assertEquals(1, home.registrationCount)
    }

    private companion object {
        const val EPOCH = 1_700_000_000_000L
    }

    // --- find my phone, through Home Assistant's local push channel ---

    private val position = LocationFix(
        latitude = 51.5007,
        longitude = -0.1246,
        accuracyMeters = 5f,
        timeMillis = 1_700_000_000_000,
        provider = "gps",
    )

    /** A registered phone with the push channel wanted, and the websocket open and subscribed. */
    private suspend fun TestScope.listening(vararg controls: String): FakePushConnection {
        settings.controlsState.value = controls.toSet()
        val reporter = reporter()
        reporter.refresh() // registers the phone
        reporter.start()
        settle()
        val connection = connector.connections.single()
        connection.say(FakePushConnection.AUTH_REQUIRED)
        connection.say(FakePushConnection.AUTH_OK)
        connection.say(FakePushConnection.SUBSCRIBED)
        settle()
        return connection
    }

    @Test
    fun `no connection is held open while neither control is switched on`() = runTest {
        val reporter = reporter()
        reporter.refresh()

        reporter.start()
        settle()

        assertTrue(connector.urls.isEmpty())
    }

    @Test
    fun `switching a control on opens the channel, and switching them all off closes it`() = runTest {
        val reporter = reporter()
        reporter.refresh()
        reporter.start()
        settle()

        settings.setControlEnabled(CONTROL_FIND_PHONE, true)
        settle()
        val connection = connector.connections.single()
        assertFalse(connection.closed)

        settings.setControlEnabled(CONTROL_FIND_PHONE, false)
        settle()
        assertTrue(connection.closed)
    }

    @Test
    fun `a control that does not use the channel does not open it`() = runTest {
        val reporter = reporter()
        reporter.refresh()

        settings.setControlEnabled(CONTROL_VOLUME, true)
        reporter.start()
        settle()

        assertTrue(connector.urls.isEmpty())
    }

    @Test
    fun `the channel opens as soon as the phone has registered, having had nothing to subscribe with before`() =
        runTest {
            settings.controlsState.value = setOf(CONTROL_FIND_PHONE)
            assertEquals(null, settings.homeAssistantRegistrationState.value)

            reporter().start()
            settle()

            assertEquals(device().webhookId, settings.homeAssistantRegistrationState.value!!.webhookId)
            assertEquals(1, connector.connections.size)
        }

    @Test
    fun `it connects to the instance's websocket and signs in with the token and this phone's webhook`() = runTest {
        val connection = listening(CONTROL_FIND_PHONE)

        val expected = HomeAssistantPush.websocketUrl(server.url("/").toString())
        assertEquals(expected, connector.urls.single())
        assertEquals("llat", JSONObject(connection.sent[0]).getString("access_token"))
        assertEquals(device().webhookId, JSONObject(connection.sent[1]).getString("webhook_id"))
    }

    @Test
    fun `it uses the certificate settings the other calls use`() = runTest {
        listening(CONTROL_FIND_PHONE)

        assertEquals(TlsSettings.NONE, connector.tlsSettings.single())
    }

    @Test
    fun `a ring push starts the alarm and a stop push ends it`() = runTest {
        val connection = listening(CONTROL_FIND_PHONE)

        connection.say(FakePushConnection.push("ring_phone"))
        settle()
        assertEquals(1, findPhone.startCount)
        assertTrue(findPhone.ringing.value)

        connection.say(FakePushConnection.push("stop_ringing"))
        settle()
        assertFalse(findPhone.ringing.value)
    }

    @Test
    fun `each push is confirmed to Home Assistant`() = runTest {
        val connection = listening(CONTROL_FIND_PHONE)

        connection.say(FakePushConnection.push("ring_phone", confirmId = "abc"))
        settle()

        assertTrue(connection.sent.any { JSONObject(it).optString("confirm_id") == "abc" })
    }

    @Test
    fun `a push for a control that is off does nothing`() = runTest {
        val connection = listening(CONTROL_LOCATE)

        connection.say(FakePushConnection.push("ring_phone"))
        settle()

        assertEquals(0, findPhone.startCount)
    }

    @Test
    fun `an ordinary notification does nothing`() = runTest {
        val connection = listening(CONTROL_FIND_PHONE, CONTROL_LOCATE)

        connection.say(FakePushConnection.push("Dinner is ready"))
        settle()

        assertEquals(0, findPhone.startCount)
        assertEquals(0, findPhone.locateCount)
    }

    @Test
    fun `a location request reports the position through the update_location webhook`() = runTest {
        findPhone.onLocate = { LocateResult.Found(position) }
        val connection = listening(CONTROL_LOCATE)

        connection.say(FakePushConnection.push("request_location_update"))
        settle()

        val data = device().locations.single()
        assertEquals(51.5007, data.getJSONArray("gps").getDouble(0), 0.0)
        assertEquals(-0.1246, data.getJSONArray("gps").getDouble(1), 0.0)
        assertEquals(5.0, data.getDouble("gps_accuracy"), 0.0)
    }

    @Test
    fun `a location request that fails fires an event saying why`() = runTest {
        findPhone.onLocate = { LocateResult.Failed(LocateFailure.LOCATION_OFF) }
        val connection = listening(CONTROL_LOCATE)

        connection.say(FakePushConnection.push("request_location_update"))
        settle()

        assertTrue(device().locations.isEmpty())
        val event = device().events.single()
        assertEquals("satellite_locate_failed", event.getString("event_type"))
        assertEquals("location_off", event.getJSONObject("event_data").getString("reason"))
    }

    @Test
    fun `a location request is not asked for while that control is off`() = runTest {
        val connection = listening(CONTROL_FIND_PHONE)

        connection.say(FakePushConnection.push("request_location_update"))
        settle()

        assertEquals(0, findPhone.locateCount)
        assertTrue(device().locations.isEmpty())
    }

    @Test
    fun `a lock push locks the phone and reports nothing when it worked`() = runTest {
        val connection = listening(CONTROL_LOCK_PHONE)

        connection.say(FakePushConnection.push("lock_phone"))
        settle()

        assertEquals(1, deviceAdmin.lockCount)
        assertTrue(device().events.isEmpty())
    }

    @Test
    fun `a lock push without device admin fires an event saying so`() = runTest {
        deviceAdmin.granted = false
        val connection = listening(CONTROL_LOCK_PHONE)

        connection.say(FakePushConnection.push("lock_phone"))
        settle()

        val event = device().events.single()
        assertEquals("satellite_lock_failed", event.getString("event_type"))
        assertEquals("not_admin", event.getJSONObject("event_data").getString("reason"))
    }

    @Test
    fun `a lock push is ignored while that control is off`() = runTest {
        val connection = listening(CONTROL_FIND_PHONE, CONTROL_LOCATE)

        connection.say(FakePushConnection.push("lock_phone"))
        settle()

        assertEquals(0, deviceAdmin.lockCount)
    }

    @Test
    fun `the lock control alone is enough to open the push channel`() = runTest {
        listening(CONTROL_LOCK_PHONE)

        assertEquals(1, connector.connections.size)
    }

    @Test
    fun `a slow location search does not hold up stopping the alarm`() = runTest {
        val finish = kotlinx.coroutines.CompletableDeferred<LocateResult>()
        findPhone.onLocate = { finish.await() }
        val connection = listening(CONTROL_FIND_PHONE, CONTROL_LOCATE)
        connection.say(FakePushConnection.push("ring_phone"))
        connection.say(FakePushConnection.push("request_location_update"))
        connection.say(FakePushConnection.push("stop_ringing"))
        settle()

        assertFalse("the stop was not stuck behind the search", findPhone.ringing.value)
        finish.complete(LocateResult.Found(position))
        settle()
        assertEquals(1, device().locations.size)
    }

    @Test
    fun `when the connection drops it reconnects`() = runTest {
        val connection = listening(CONTROL_FIND_PHONE)

        connection.hangUp()
        settle(3_000)

        assertEquals(2, connector.connections.size)
    }

    @Test
    fun `stopping the reporter closes the channel`() = runTest {
        settings.controlsState.value = setOf(CONTROL_FIND_PHONE)
        val reporter = reporter()
        reporter.refresh()
        reporter.start()
        settle()
        val connection = connector.connections.single()

        reporter.stop()
        settle()

        assertTrue(connection.closed)
    }

    @Test
    fun `the registration tells Home Assistant to expect a push channel`() = runTest {
        reporter().refresh()

        val app = home.calls.first { it.path == "/api/mobile_app/registrations" }.json!!.getJSONObject("app_data")
        assertTrue(app.getBoolean("push_websocket_channel"))
    }
}
