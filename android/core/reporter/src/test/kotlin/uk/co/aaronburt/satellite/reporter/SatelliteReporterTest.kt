package uk.co.aaronburt.satellite.reporter

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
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
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_FIND_PHONE
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_LOCATE
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_MIC_MUTE
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_REFRESH
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_VOLUME
import uk.co.aaronburt.satellite.discovery.Topics
import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocateResult
import uk.co.aaronburt.satellite.model.LocationFix
import uk.co.aaronburt.satellite.model.UpdateInterval
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.telemetry.AudioControls
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
import uk.co.aaronburt.satellite.testing.FakeDeviceAdmin
import uk.co.aaronburt.satellite.testing.FakeFindPhone
import uk.co.aaronburt.satellite.testing.FakeMqttClient
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository.Companion.DEVICE_ID
import uk.co.aaronburt.satellite.testing.idleMainLooper
import uk.co.aaronburt.satellite.testing.setBattery
import uk.co.aaronburt.satellite.testing.settle

@RunWith(RobolectricTestRunner::class)
class SatelliteReporterTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val client = FakeMqttClient()
    private val audio = AudioControls(context)
    private val telemetry = DeviceStateReader(context, audio)
    private val status = ReporterStatus()
    private val topics = Topics(DEVICE_ID)
    private val settings = FakeSettingsRepository()
    private val findPhone = FakeFindPhone()

    @Before
    fun setUp() {
        context.setBattery(level = 73)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
    }

    private fun TestScope.startReporter(): SatelliteReporter = SatelliteReporter(
        client = client,
        settingsRepository = settings,
        telemetry = telemetry,
        commandRouter = CommandRouter(settings, audio, findPhone, FakeDeviceAdmin()),
        audioControls = audio,
        status = status,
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

    private fun stateKeysPublished(): Set<String> = client.published
        .filter { it.topic.startsWith("${topics.base}/state/") && it.payload.isNotEmpty() }
        .map { it.topic.removePrefix("${topics.base}/state/") }
        .toSet()

    @Test
    fun `on connect publishes discovery, retained, with a week's expiry`() = runTest {
        startReporter()
        connect()

        val discovery = client.publishesTo(topics.discovery).last()
        assertTrue(discovery.retain)
        assertEquals(1, discovery.qos)
        assertEquals(7 * 24 * 60 * 60L, discovery.expirySeconds)

        val components = lastDiscovery().getJSONObject("components")
        EntityCatalog.entities.forEach { assertTrue("missing ${it.key}", components.has(it.key)) }
    }

    @Test
    fun `controls stay out of discovery until enabled, and are first removed with stubs`() = runTest {
        startReporter()
        connect()

        val (stub, full) = client.publishesTo(topics.discovery).map { JSONObject(it.payload) }
        // Home Assistant's removal procedure: a stub with only the platform...
        val stubComponents = stub.getJSONObject("components")
        assertEquals("number", stubComponents.getJSONObject(CONTROL_VOLUME).getString("platform"))
        assertEquals(1, stubComponents.getJSONObject(CONTROL_VOLUME).length())
        // ...then the full config without the control.
        val components = full.getJSONObject("components")
        assertFalse(components.has(CONTROL_VOLUME))
        assertFalse(components.has(CONTROL_MIC_MUTE))
    }

    @Test
    fun `a sensor dropped by this version is removed from Home Assistant and its state cleared`() = runTest {
        startReporter()
        connect()

        val (stub, full) = client.publishesTo(topics.discovery).map {
            JSONObject(it.payload).getJSONObject("components")
        }
        assertEquals("sensor", stub.getJSONObject("uptime").getString("platform"))
        assertEquals(1, stub.getJSONObject("uptime").length())
        assertFalse(full.has("uptime"))
        assertTrue(full.has("last_boot"))

        val cleared = client.publishesTo(topics.state("uptime")).single()
        assertEquals("", cleared.payload)
        assertTrue(cleared.retain)
    }

    @Test
    fun `on connect publishes the device state, retained, with an hour's expiry`() = runTest {
        startReporter()
        connect()

        val battery = client.publishesTo(topics.state("battery")).single()
        assertEquals("73", battery.payload)
        assertTrue(battery.retain)
        assertEquals(60 * 60L, battery.expirySeconds)
        assertNotNull(status.lastPublishedAtMillis.value)
    }

    @Test
    fun `only publishes state for active entities`() = runTest {
        startReporter()
        connect()

        val published = stateKeysPublished()
        assertTrue(published.isNotEmpty())
        assertTrue(
            "published $published, allowed ${EntityCatalog.activeKeys(emptySet())}",
            EntityCatalog.activeKeys(emptySet()).containsAll(published),
        )
        assertFalse(CONTROL_VOLUME in published)
        assertFalse(CONTROL_MIC_MUTE in published)
    }

    @Test
    fun `nothing is published while disconnected`() = runTest {
        startReporter()
        settle(UpdateInterval.FIVE_MINUTES.seconds * 1000 + 1)

        assertTrue(client.published.isEmpty())
        assertNull(status.lastPublishedAtMillis.value)
    }

    @Test
    fun `subscribes to the Home Assistant birth topic and this device's commands`() = runTest {
        startReporter()
        connect()

        assertTrue(Topics.BIRTH_TOPIC in client.subscribeCalls)
        assertTrue(topics.commandWildcard in client.subscribeCalls)
    }

    @Test
    fun `Home Assistant coming online triggers a full republish`() = runTest {
        startReporter()
        connect()
        client.clearRecords()

        client.deliver(Topics.BIRTH_TOPIC, "online")
        settle()

        assertEquals(2, client.publishesTo(topics.discovery).size)
        assertEquals("73", client.lastPayload(topics.state("battery")))
    }

    @Test
    fun `Home Assistant going offline does not republish`() = runTest {
        startReporter()
        connect()
        client.clearRecords()

        client.deliver(Topics.BIRTH_TOPIC, "offline")
        settle()

        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `republishes everything and resubscribes after a reconnect`() = runTest {
        startReporter()
        connect()
        client.dropConnection()
        settle()
        client.clearRecords()

        context.setBattery(level = 40)
        connect()

        assertEquals("40", client.lastPayload(topics.state("battery")))
        assertTrue(client.publishesTo(topics.discovery).isNotEmpty())
        assertTrue(topics.commandWildcard in client.subscribeCalls)
    }

    @Test
    fun `periodic mode republishes state on the configured interval`() = runTest {
        settings.updateIntervalState.value = UpdateInterval.ONE_MINUTE
        startReporter()
        connect()
        client.clearRecords()

        // start and connect already used up 2s of the 60s wait
        context.setBattery(level = 60)
        settle(57_000)
        assertTrue("not yet due", client.published.isEmpty())

        settle(2_000)
        assertEquals("60", client.lastPayload(topics.state("battery")))
        assertTrue("the periodic tick only refreshes state", client.publishesTo(topics.discovery).isEmpty())
    }

    @Test
    fun `the periodic tick skips publishing while disconnected`() = runTest {
        settings.updateIntervalState.value = UpdateInterval.THIRTY_SECONDS
        startReporter()
        connect()
        client.dropConnection()
        settle()
        client.clearRecords()

        settle(31_000)

        assertTrue(client.calls.none { it.startsWith("publish") })
    }

    @Test
    fun `event-driven mode publishes shortly after a relevant broadcast`() = runTest {
        settings.updateModeState.value = UpdateMode.EVENT_DRIVEN
        startReporter()
        connect()
        client.clearRecords()

        context.setBattery(level = 55)
        context.sendBroadcast(Intent(Intent.ACTION_POWER_CONNECTED))
        idleMainLooper()
        settle(1_000)
        assertTrue("debounced", client.published.isEmpty())

        settle(1_500)
        assertEquals("55", client.lastPayload(topics.state("battery")))
    }

    @Test
    fun `periodic mode ignores broadcasts`() = runTest {
        startReporter()
        connect()
        client.clearRecords()

        context.sendBroadcast(Intent(Intent.ACTION_POWER_CONNECTED))
        idleMainLooper()
        settle(5_000)

        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `a volume command is applied when the control is enabled and the new state published`() = runTest {
        settings.controlsState.value = setOf(CONTROL_VOLUME)
        startReporter()
        connect()
        client.clearRecords()

        client.deliver(topics.command("volume"), "100")
        settle()

        assertEquals(
            audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC),
        )
        assertEquals("100", client.lastPayload(topics.state(CONTROL_VOLUME)))
    }

    @Test
    fun `commands for a control that is not enabled are ignored`() = runTest {
        startReporter()
        connect()
        client.clearRecords()

        client.deliver(topics.command("volume"), "100")
        settle()

        assertEquals(0, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `enabling a control republishes discovery with it and starts publishing its state`() = runTest {
        startReporter()
        connect()
        client.clearRecords()

        settings.setControlEnabled(CONTROL_VOLUME, true)
        settle()

        val volume = lastDiscovery().getJSONObject("components").getJSONObject(CONTROL_VOLUME)
        assertEquals(topics.command("volume"), volume.getString("command_topic"))
        assertNotNull(client.lastPayload(topics.state(CONTROL_VOLUME)))
    }

    @Test
    fun `disabling a control clears its retained state and removes it from discovery`() = runTest {
        settings.controlsState.value = setOf(CONTROL_VOLUME)
        startReporter()
        connect()
        client.clearRecords()

        settings.setControlEnabled(CONTROL_VOLUME, false)
        settle()

        val cleared = client.publishesTo(topics.state(CONTROL_VOLUME)).single()
        assertEquals("", cleared.payload)
        assertTrue("an empty retained message deletes the retained state", cleared.retain)
        assertFalse(lastDiscovery().getJSONObject("components").has(CONTROL_VOLUME))
    }

    @Test
    fun `a control disabled while offline has its retained state cleared on the next connect`() = runTest {
        settings.controlsState.value = setOf(CONTROL_VOLUME)
        startReporter()
        settings.setControlEnabled(CONTROL_VOLUME, false)
        settle()

        connect()

        val cleared = client.publishesTo(topics.state(CONTROL_VOLUME)).single()
        assertEquals("", cleared.payload)
        assertTrue(cleared.retain)
        assertFalse(lastDiscovery().getJSONObject("components").has(CONTROL_VOLUME))
    }

    @Test
    fun `connecting never clears the state of an enabled control`() = runTest {
        settings.controlsState.value = setOf(CONTROL_VOLUME)
        startReporter()
        connect()

        assertTrue(client.publishesTo(topics.state(CONTROL_VOLUME)).none { it.payload.isEmpty() })
        assertTrue(client.publishesTo(topics.state(CONTROL_MIC_MUTE)).all { it.payload.isEmpty() && it.retain })
    }

    @Test
    fun `removing from Home Assistant deletes discovery, every state and availability`() = runTest {
        settings.controlsState.value = setOf(CONTROL_VOLUME)
        val reporter = startReporter()
        connect()
        client.clearRecords()

        assertTrue(reporter.removeFromHomeAssistant())

        val expected = listOf(topics.discovery, topics.availability) +
            EntityCatalog.all.map { topics.state(it.key) }
        expected.forEach { topic ->
            val publish = client.publishesTo(topic).single()
            assertEquals("$topic must be deleted", "", publish.payload)
            assertTrue("$topic deletion must be retained", publish.retain)
        }
        assertTrue("only this device's topics are touched", client.published.all { it.topic in expected })
    }

    @Test
    fun `removing from Home Assistant fails and publishes nothing while disconnected`() = runTest {
        val reporter = startReporter()

        assertFalse(reporter.removeFromHomeAssistant())
        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `the device ID is stable across reconnects so Home Assistant keeps the same device`() = runTest {
        startReporter()
        connect()
        val first = lastDiscovery().getJSONObject("device").getJSONArray("identifiers").toString()
        client.dropConnection()
        settle()
        connect()

        assertEquals(first, lastDiscovery().getJSONObject("device").getJSONArray("identifiers").toString())
        assertTrue(client.published.all { it.topic.contains(DEVICE_ID) || it.topic == Topics.BIRTH_TOPIC })
    }

    @Test
    fun `disabling the microphone control unmutes the microphone`() = runTest {
        settings.controlsState.value = setOf(CONTROL_MIC_MUTE)
        startReporter()
        connect()
        client.deliver(topics.command("mute"), "ON")
        settle()
        assertTrue(audioManager.isMicrophoneMute)

        settings.setControlEnabled(CONTROL_MIC_MUTE, false)
        settle()

        assertFalse(audioManager.isMicrophoneMute)
    }

    @Test
    fun `disabling the microphone control while offline still unmutes the microphone`() = runTest {
        // Regression: the unmute used to be skipped when not connected, leaving
        // the mic muted with no control left to unmute it.
        settings.controlsState.value = setOf(CONTROL_MIC_MUTE)
        startReporter()
        connect()
        client.deliver(topics.command("mute"), "ON")
        settle()
        client.dropConnection()
        settle()

        settings.setControlEnabled(CONTROL_MIC_MUTE, false)
        settle()

        assertFalse(audioManager.isMicrophoneMute)
    }

    @Test
    fun `refresh publishes immediately when connected`() = runTest {
        val reporter = startReporter()
        connect()
        client.clearRecords()

        assertTrue(reporter.refresh())
        assertTrue(client.publishesTo(topics.discovery).isNotEmpty())
        assertEquals("73", client.lastPayload(topics.state("battery")))
    }

    @Test
    fun `refresh reports failure when disconnected`() = runTest {
        val reporter = startReporter()

        assertFalse(reporter.refresh())
        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `refresh reports failure when the broker rejects the state`() = runTest {
        // Regression: the test button said "sent" whenever we were connected,
        // even if nothing reached the broker.
        val reporter = startReporter()
        connect()
        status.reset()
        client.failingTopics = { it.contains("/state/") }

        assertFalse(reporter.refresh())
        assertNull("a failed publish is not a publish", status.lastPublishedAtMillis.value)
    }

    private fun TestScope.connectedWithRefreshEnabled() {
        settings.controlsState.value = setOf(CONTROL_REFRESH)
        startReporter()
        connect()
        client.clearRecords()
    }

    private fun resultPayload() = client.lastPayload(topics.state(EntityCatalog.REFRESH_RESULT))

    @Test
    fun `a refresh press republishes discovery and state once and reports ok`() = runTest {
        connectedWithRefreshEnabled()

        client.deliver(topics.command("refresh"), "PRESS")
        settle()

        assertTrue(client.publishesTo(topics.discovery).isNotEmpty())
        assertEquals("73", client.lastPayload(topics.state("battery")))
        assertEquals(1, client.publishesTo(topics.state("battery")).size)
        assertEquals("ok", resultPayload())
    }

    @Test
    fun `a refresh press adds no subscriptions`() = runTest {
        connectedWithRefreshEnabled()
        val subscriptions = client.subscribeCalls.size

        client.deliver(topics.command("refresh"), "PRESS")
        settle()

        assertEquals(subscriptions, client.subscribeCalls.size)
    }

    @Test
    fun `repeated presses during a refresh republish once`() = runTest {
        connectedWithRefreshEnabled()

        repeat(5) { client.deliver(topics.command("refresh"), "PRESS") }
        settle()

        assertEquals(1, client.publishesTo(topics.state("battery")).size)
        assertEquals(1, client.publishesTo(topics.state(EntityCatalog.REFRESH_RESULT)).size)
    }

    @Test
    fun `a press after the cooldown is served again`() = runTest {
        connectedWithRefreshEnabled()

        client.deliver(topics.command("refresh"), "PRESS")
        settle(SatelliteReporter.REFRESH_COOLDOWN_MILLIS + 1_000)
        client.deliver(topics.command("refresh"), "PRESS")
        settle()

        assertEquals(2, client.publishesTo(topics.state("battery")).size)
    }

    @Test
    fun `a refresh press is ignored while the control is disabled`() = runTest {
        startReporter()
        connect()
        client.clearRecords()

        client.deliver(topics.command("refresh"), "PRESS")
        settle()

        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `a refresh press with the wrong payload is ignored`() = runTest {
        connectedWithRefreshEnabled()

        client.deliver(topics.command("refresh"), "ON")
        settle()

        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `a refresh reports partial when only the state is rejected`() = runTest {
        connectedWithRefreshEnabled()
        client.failingTopics = { it.contains("/state/battery") }

        client.deliver(topics.command("refresh"), "PRESS")
        settle()

        assertEquals("partial", resultPayload())
    }

    @Test
    fun `a refresh reports failed when the broker rejects discovery and state`() = runTest {
        connectedWithRefreshEnabled()
        client.failingTopics = { it == topics.discovery || it.contains("/state/") && !it.endsWith("refresh_result") }

        client.deliver(topics.command("refresh"), "PRESS")
        settle()

        assertEquals("failed", resultPayload())
    }

    @Test
    fun `enabling refresh exposes the button and sensor, disabling clears the result`() = runTest {
        startReporter()
        connect()

        settings.setControlEnabled(CONTROL_REFRESH, true)
        settle()
        val components = lastDiscovery().getJSONObject("components")
        assertTrue(components.has(CONTROL_REFRESH))
        assertTrue(components.has(EntityCatalog.REFRESH_RESULT))

        client.deliver(topics.command("refresh"), "PRESS")
        settle(3_000)
        client.clearRecords()

        settings.setControlEnabled(CONTROL_REFRESH, false)
        settle()
        val cleared = client.publishesTo(topics.state(EntityCatalog.REFRESH_RESULT)).single()
        assertEquals("", cleared.payload)
        assertTrue(cleared.retain)
        assertFalse(lastDiscovery().getJSONObject("components").has(CONTROL_REFRESH))
    }

    @Test
    fun `stop ends periodic publishing and connection handling`() = runTest {
        settings.updateIntervalState.value = UpdateInterval.THIRTY_SECONDS
        val reporter = startReporter()
        connect()
        reporter.stop()
        client.clearRecords()

        settle(61_000)
        client.dropConnection()
        settle()
        connect()

        assertTrue(client.published.isEmpty())
    }

    @Test
    fun `start is idempotent`() = runTest {
        val reporter = startReporter()
        reporter.start()
        settle()
        connect()

        // One stub + one full discovery per connect, not one pair per start().
        assertEquals(2, client.publishesTo(topics.discovery).size)
    }

    @Test
    fun `can be started again after stop`() = runTest {
        val reporter = startReporter()
        reporter.stop()
        reporter.start()
        settle()
        connect()

        assertEquals("73", client.lastPayload(topics.state("battery")))
    }
}
