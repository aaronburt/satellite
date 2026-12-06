package uk.co.aaronburt.satellite.reporter

import android.content.Intent
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_VOLUME
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.model.UpdateInterval
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.telemetry.AudioControls
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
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
    private val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** Status per entity id; anything not listed is accepted. Lets a test fail one entity and then recover. */
    private val failures = mutableMapOf<String, MutableList<Int>>()
    private var defaultStatus = 200
    private lateinit var settings: FakeSettingsRepository

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val entity = request.url.encodedPath.substringAfterLast('/')
                val code = failures[entity]?.removeFirstOrNull() ?: defaultStatus
                return MockResponse.Builder().code(code).build()
            }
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

    private fun RecordedRequest.entityId() = url.encodedPath.substringAfterLast('/')
    private fun RecordedRequest.json() = JSONObject(body!!.utf8())
    private fun requestFor(entityId: String) = requests.last { it.entityId() == entityId }

    @Test
    fun `posts one state per entity to the REST API with the access token`() = runTest {
        assertTrue(reporter().refresh())

        val battery = requestFor("sensor.test_phone_battery")
        assertEquals("POST", battery.method)
        assertEquals("/api/states/sensor.test_phone_battery", battery.url.encodedPath)
        assertEquals("Bearer llat", battery.headers["Authorization"])
        assertEquals("application/json", battery.headers["Content-Type"])
        assertEquals("73", battery.json().getString("state"))
        assertEquals("Test Phone Battery", battery.json().getJSONObject("attributes").getString("friendly_name"))

        val ids = requests.map { it.entityId() }
        assertEquals("each entity exactly once", ids.size, ids.toSet().size)
        assertTrue("more than just the battery: $ids", ids.size > 5)
        assertNotNull(status.lastPublishedAtMillis.value)
    }

    @Test
    fun `controls are never posted, even when enabled, because REST cannot receive their commands`() = runTest {
        settings.setControlEnabled(CONTROL_VOLUME, true)

        reporter().refresh()

        assertTrue(requests.none { it.entityId().startsWith("number.") || it.entityId().startsWith("switch.") })
    }

    @Test
    fun `a pasted api suffix on the URL still reaches the API`() = runTest {
        settings.homeAssistantState.value = HomeAssistantSettings(server.url("/api/").toString(), "llat")

        assertTrue(reporter().refresh())

        assertEquals("/api/states/sensor.test_phone_battery", requestFor("sensor.test_phone_battery").url.encodedPath)
    }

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
    fun `an entity Home Assistant rejects counts as not sent and is not retried`() = runTest {
        failures["sensor.test_phone_battery"] = mutableListOf(400)

        assertFalse(reporter().refresh())
        val first = requests.size
        settle(10 * 60_000)

        assertEquals("a 400 will not improve by retrying", first, requests.size)
        assertNull(status.lastPublishedAtMillis.value)
        assertTrue("the other entities still went out", first > 1)
    }

    @Test
    fun `a rejected token is not retried`() = runTest {
        defaultStatus = 401

        assertFalse(reporter().refresh())
        val first = requests.size
        settle(10 * 60_000)

        assertEquals(first, requests.size)
        assertNull(status.lastPublishedAtMillis.value)
    }

    @Test
    fun `only the entities that failed are retried, then the snapshot counts as published`() = runTest {
        failures["sensor.test_phone_battery"] = mutableListOf(503, 503)
        val reporter = reporter()

        assertFalse(reporter.refresh())
        val firstRound = requests.size
        assertNull(status.lastPublishedAtMillis.value)

        settle(999)
        assertEquals("waits the 1s backoff", firstRound, requests.size)
        settle(1)
        assertEquals("only the battery is resent", firstRound + 1, requests.size)
        assertEquals("sensor.test_phone_battery", requests.last().entityId())
        assertNull(status.lastPublishedAtMillis.value)

        settle(2_000)
        assertEquals(firstRound + 2, requests.size)
        assertNotNull("published once everything is accepted", status.lastPublishedAtMillis.value)
        settle(60_000)
        assertEquals("no more retries after success", firstRound + 2, requests.size)
    }

    @Test
    fun `retries keep the original values`() = runTest {
        failures["sensor.test_phone_battery"] = mutableListOf(500)
        val reporter = reporter()
        reporter.refresh()
        assertEquals("73", requestFor("sensor.test_phone_battery").json().getString("state"))

        context.setBattery(level = 20)
        settle(1_000)

        val resent = requests.last().json().getString("state")
        assertEquals("the retry resends the snapshot, not a fresh reading", "73", resent)
    }

    @Test
    fun `a snapshot with a rejected entity is not marked published even after the rest are retried`() = runTest {
        failures["sensor.test_phone_battery"] = mutableListOf(400)
        failures["binary_sensor.test_phone_charging"] = mutableListOf(503)

        reporter().refresh()
        settle(10_000)

        assertNull(status.lastPublishedAtMillis.value)
    }

    @Test
    fun `offline delivery gives up after the attempt limit`() = runTest {
        defaultStatus = 503
        reporter().refresh()
        val perRound = requests.size

        settle(10 * 60_000)

        assertEquals(WebhookDeliveryPolicy.MAX_ATTEMPTS * perRound, requests.size)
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

    @Test
    fun `start posts straight away and again whenever the connection settings change`() = runTest {
        reporter().start()
        settle()
        val first = requests.size
        assertTrue(first > 0)

        settings.saveHomeAssistantSettings(HomeAssistantSettings(server.url("/").toString(), "new-token"))
        settle()

        assertTrue(requests.size > first)
        assertEquals("Bearer new-token", requests.last().headers["Authorization"])
    }

    @Test
    fun `changing the certificates posts again`() = runTest {
        reporter().start()
        settle()
        val first = requests.size

        settings.saveTlsSettings(TlsSettings(caCertificatesPem = "x", caLabel = "CA"))
        settle()

        assertTrue("new certificates mean the connection must be re-established", requests.size > first)
    }

    @Test
    fun `start posts on the configured interval`() = runTest {
        settings.updateIntervalState.value = UpdateInterval.THIRTY_SECONDS
        reporter().start()
        settle()
        val first = requests.size

        settle(30_000)
        assertEquals(2 * first, requests.size)
        settle(30_000)
        assertEquals(3 * first, requests.size)
    }

    @Test
    fun `event-driven mode posts shortly after a relevant broadcast`() = runTest {
        settings.updateModeState.value = UpdateMode.EVENT_DRIVEN
        reporter().start()
        settle()
        val first = requests.size

        context.sendBroadcast(Intent(Intent.ACTION_POWER_CONNECTED))
        idleMainLooper()
        settle(2_500)

        assertTrue(requests.size > first)
    }

    @Test
    fun `stop ends all posting`() = runTest {
        settings.updateIntervalState.value = UpdateInterval.THIRTY_SECONDS
        val reporter = reporter()
        reporter.start()
        settle()
        val first = requests.size

        reporter.stop()
        settle(61_000)
        settings.saveHomeAssistantSettings(HomeAssistantSettings(server.url("/").toString(), "again"))
        settle()

        assertEquals(first, requests.size)
    }

    @Test
    fun `start is idempotent`() = runTest {
        val reporter = reporter()
        reporter.start()
        reporter.start()
        settle()
        val ids = requests.map { it.entityId() }

        assertEquals("one post per entity, not one per start()", ids.size, ids.toSet().size)
    }

    private companion object {
        const val EPOCH = 1_700_000_000_000L
    }
}
