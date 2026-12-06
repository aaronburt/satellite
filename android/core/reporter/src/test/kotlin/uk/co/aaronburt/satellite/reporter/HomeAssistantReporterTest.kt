package uk.co.aaronburt.satellite.reporter

import android.content.Intent
import java.net.ServerSocket
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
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
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_VOLUME
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.model.UpdateInterval
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.telemetry.AudioControls
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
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
        context = context,
        appScope = backgroundScope,
    ).also { r ->
        r.jitter = { 0.0 } // delays are exactly half the backoff: 1s, 2s, 4s, 8s
        r.clock = { testScheduler.currentTime + EPOCH }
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
}
