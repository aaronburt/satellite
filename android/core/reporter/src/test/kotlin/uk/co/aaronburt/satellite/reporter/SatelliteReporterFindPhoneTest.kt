package uk.co.aaronburt.satellite.reporter

import android.app.Application
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_FIND_PHONE
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_LOCATE
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_LOCK_PHONE
import uk.co.aaronburt.satellite.discovery.Topics
import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocateResult
import uk.co.aaronburt.satellite.model.LocationFix
import uk.co.aaronburt.satellite.model.UpdateInterval
import uk.co.aaronburt.satellite.telemetry.AudioControls
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
import uk.co.aaronburt.satellite.testing.FakeDeviceAdmin
import uk.co.aaronburt.satellite.testing.FakeFindPhone
import uk.co.aaronburt.satellite.testing.FakeMqttClient
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository.Companion.DEVICE_ID
import uk.co.aaronburt.satellite.testing.setBattery
import uk.co.aaronburt.satellite.testing.settle

/** "Find my phone" over MQTT: the ring switch, the locate button, and the tracker that follows it. */
@RunWith(RobolectricTestRunner::class)
class SatelliteReporterFindPhoneTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val client = FakeMqttClient()
    private val audio = AudioControls(context)
    private val topics = Topics(DEVICE_ID)
    private val settings = FakeSettingsRepository()
    private val findPhone = FakeFindPhone()
    private val deviceAdmin = FakeDeviceAdmin()

    @Before
    fun setUp() {
        context.setBattery(level = 73)
    }

    private fun TestScope.startReporter(): SatelliteReporter = SatelliteReporter(
        client = client,
        settingsRepository = settings,
        telemetry = DeviceStateReader(context, audio),
        commandRouter = CommandRouter(settings, audio, findPhone, deviceAdmin),
        audioControls = audio,
        status = ReporterStatus(),
        context = context,
        appScope = backgroundScope,
    ).also {
        it.start()
        settle()
    }

    private fun TestScope.connect() {
        client.setConnected()
        settle()
    }

    private fun lastDiscovery(): JSONObject = JSONObject(client.lastPayload(topics.discovery)!!)

    private val position = LocationFix(
        latitude = 51.5007,
        longitude = -0.1246,
        accuracyMeters = 5f,
        timeMillis = 1_700_000_000_000,
        provider = "gps",
    )

    private fun TestScope.connectedWith(vararg controls: String) {
        settings.controlsState.value = controls.toSet()
        startReporter()
        connect()
        client.clearRecords()
    }

    private fun ringState() = client.lastPayload(topics.state(CONTROL_FIND_PHONE))

    @Test
    fun `the ring switch reports off until the phone rings`() = runTest {
        settings.controlsState.value = setOf(CONTROL_FIND_PHONE)
        startReporter()
        connect()

        assertEquals("OFF", ringState())
    }

    @Test
    fun `the ring switch is not published while its control is off`() = runTest {
        startReporter()
        connect()

        // An inactive control's retained state is cleared with an empty payload, never given a value.
        assertTrue(ringState().isNullOrEmpty())
    }

    @Test
    fun `ring on starts the alarm and the switch reports on`() = runTest {
        connectedWith(CONTROL_FIND_PHONE)

        client.deliver(topics.command("ring"), "ON")
        settle()

        assertEquals(1, findPhone.startCount)
        assertEquals("ON", ringState())
    }

    @Test
    fun `ring off stops the alarm and the switch reports off`() = runTest {
        connectedWith(CONTROL_FIND_PHONE)
        client.deliver(topics.command("ring"), "ON")
        settle()

        client.deliver(topics.command("ring"), "OFF")
        settle()

        assertEquals(1, findPhone.stopCount)
        assertEquals("OFF", ringState())
    }

    @Test
    fun `a phone that could not ring says so instead of showing on`() = runTest {
        findPhone.canRing = false
        connectedWith(CONTROL_FIND_PHONE)

        client.deliver(topics.command("ring"), "ON")
        settle()

        assertEquals("OFF", ringState())
    }

    @Test
    fun `stopping the alarm on the phone is reported to Home Assistant straight away`() = runTest {
        connectedWith(CONTROL_FIND_PHONE)
        client.deliver(topics.command("ring"), "ON")
        settle()

        findPhone.stopRinging()
        settle()

        assertEquals("OFF", ringState())
    }

    @Test
    fun `a ring command is ignored while the control is off`() = runTest {
        connectedWith()

        client.deliver(topics.command("ring"), "ON")
        settle()

        assertEquals(0, findPhone.startCount)
        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `locate publishes the position, retained, and then ok`() = runTest {
        findPhone.onLocate = { LocateResult.Found(position) }
        connectedWith(CONTROL_LOCATE)

        client.deliver(topics.command("locate"), "PRESS")
        settle()

        val published = client.publishesTo(topics.state(EntityCatalog.LOCATION)).single()
        assertTrue("kept for Home Assistant's next restart", published.retain)
        assertEquals(51.5007, JSONObject(published.payload).getDouble("latitude"), 0.0)
        assertEquals("ok", client.lastPayload(topics.state(EntityCatalog.LOCATE_RESULT)))
    }

    @Test
    fun `a locate that fails publishes why and leaves the last position alone`() = runTest {
        findPhone.onLocate = { LocateResult.Failed(LocateFailure.BACKGROUND_LOCATION_NEEDED) }
        connectedWith(CONTROL_LOCATE)

        client.deliver(topics.command("locate"), "PRESS")
        settle()

        assertEquals("background_location_needed", client.lastPayload(topics.state(EntityCatalog.LOCATE_RESULT)))
        assertTrue(client.publishesTo(topics.state(EntityCatalog.LOCATION)).isEmpty())
    }

    @Test
    fun `the location is only read when the button is pressed, never on the periodic update`() = runTest {
        connectedWith(CONTROL_LOCATE)

        settle(UpdateInterval.FIVE_MINUTES.seconds * 1000L * 2)

        assertEquals(0, findPhone.locateCount)
        assertTrue(client.publishesTo(topics.state(EntityCatalog.LOCATION)).isEmpty())
    }

    @Test
    fun `a locate press is ignored while the control is off`() = runTest {
        connectedWith()

        client.deliver(topics.command("locate"), "PRESS")
        settle()

        assertEquals(0, findPhone.locateCount)
        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `a press while a search is running adds nothing, since that search will answer`() = runTest {
        findPhone.onLocate = { null }
        connectedWith(CONTROL_LOCATE)

        client.deliver(topics.command("locate"), "PRESS")
        settle()

        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `a search finished after the control was switched off publishes nothing`() = runTest {
        val finish = CompletableDeferred<LocateResult>()
        findPhone.onLocate = { finish.await() }
        connectedWith(CONTROL_LOCATE)
        client.deliver(topics.command("locate"), "PRESS")
        settle()

        settings.setControlEnabled(CONTROL_LOCATE, false)
        settle()
        client.clearRecords()
        finish.complete(LocateResult.Found(position))
        settle()

        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `switching locate off clears the retained position`() = runTest {
        findPhone.onLocate = { LocateResult.Found(position) }
        connectedWith(CONTROL_LOCATE)
        client.deliver(topics.command("locate"), "PRESS")
        settle()

        settings.setControlEnabled(CONTROL_LOCATE, false)
        settle()

        assertEquals("", client.lastPayload(topics.state(EntityCatalog.LOCATION)))
        assertEquals("", client.lastPayload(topics.state(EntityCatalog.LOCATE_RESULT)))
    }

    @Test
    fun `locate brings its tracker and result sensor into discovery`() = runTest {
        connectedWith()

        settings.setControlEnabled(CONTROL_LOCATE, true)
        settle()

        val components = lastDiscovery().getJSONObject("components")
        assertTrue(components.has(CONTROL_LOCATE))
        assertTrue(components.has(EntityCatalog.LOCATION))
        assertTrue(components.has(EntityCatalog.LOCATE_RESULT))
    }

    // --- lock phone ---

    @Test
    fun `a lock press locks the phone and publishes locked`() = runTest {
        connectedWith(CONTROL_LOCK_PHONE)

        client.deliver(topics.command("lock"), "PRESS")
        settle()

        assertEquals(1, deviceAdmin.lockCount)
        val published = client.publishesTo(topics.state(EntityCatalog.LOCK_RESULT)).single()
        assertEquals("locked", published.payload)
        assertTrue("kept so Home Assistant has it after a restart", published.retain)
    }

    @Test
    fun `a lock press without device admin says not_admin instead of failing silently`() = runTest {
        deviceAdmin.granted = false
        connectedWith(CONTROL_LOCK_PHONE)

        client.deliver(topics.command("lock"), "PRESS")
        settle()

        assertEquals("not_admin", client.lastPayload(topics.state(EntityCatalog.LOCK_RESULT)))
    }

    @Test
    fun `a lock press is ignored while the control is off`() = runTest {
        connectedWith(CONTROL_LOCATE)

        client.deliver(topics.command("lock"), "PRESS")
        settle()

        assertEquals(0, deviceAdmin.lockCount)
        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `lock is never triggered by the periodic update`() = runTest {
        connectedWith(CONTROL_LOCK_PHONE)

        settle(UpdateInterval.FIVE_MINUTES.seconds * 1000L * 2)

        assertEquals(0, deviceAdmin.lockCount)
    }

    @Test
    fun `switching lock off clears its retained result`() = runTest {
        connectedWith(CONTROL_LOCK_PHONE)
        client.deliver(topics.command("lock"), "PRESS")
        settle()

        settings.setControlEnabled(CONTROL_LOCK_PHONE, false)
        settle()

        assertEquals("", client.lastPayload(topics.state(EntityCatalog.LOCK_RESULT)))
    }

    @Test
    fun `lock brings its button and result sensor into discovery, and nothing else`() = runTest {
        connectedWith()

        settings.setControlEnabled(CONTROL_LOCK_PHONE, true)
        settle()

        val components = lastDiscovery().getJSONObject("components")
        assertTrue(components.has(CONTROL_LOCK_PHONE))
        assertTrue(components.has(EntityCatalog.LOCK_RESULT))
        assertFalse(components.has(CONTROL_LOCATE))
        assertFalse(components.has(CONTROL_FIND_PHONE))
    }
}
