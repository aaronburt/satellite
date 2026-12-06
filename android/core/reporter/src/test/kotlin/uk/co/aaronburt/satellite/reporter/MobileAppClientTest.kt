package uk.co.aaronburt.satellite.reporter

import java.net.ServerSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.DeviceInfo
import uk.co.aaronburt.satellite.model.ClientIdentity
import uk.co.aaronburt.satellite.model.HomeAssistantRegistration
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.reporter.MobileAppClient.RegisterResult
import uk.co.aaronburt.satellite.reporter.MobileAppClient.SyncResult
import uk.co.aaronburt.satellite.testing.FakeHomeAssistant
import uk.co.aaronburt.satellite.testing.FakeHomeAssistant.UnknownWebhook
import uk.co.aaronburt.satellite.testing.MtlsTestServer
import uk.co.aaronburt.satellite.testing.TestDispatchers
import uk.co.aaronburt.satellite.testing.TlsFixtures

/**
 * The mobile app protocol end to end: a real HTTP client, over mutual TLS, against a model of
 * Home Assistant that enforces the rules that matter (token on registration, entities registered
 * before they are updated, an unknown webhook answered the way Home Assistant answers it).
 */
class MobileAppClientTest {

    private val client = MobileAppClient(JsonPoster(TestDispatchers(Dispatchers.IO)))
    private val servers = mutableListOf<MtlsTestServer>()
    private val mtls = TlsSettings(
        identity = ClientIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD, "test"),
        caCertificatesPem = TlsFixtures.CA_PEM,
        caLabel = "CA",
    )
    private val info = DeviceInfo("abcd1234", "Pixel 8", "0.52", "Google", "Pixel 8", "15")

    @After
    fun tearDown() = servers.forEach { it.close() }

    private fun serve(ha: FakeHomeAssistant) = MtlsTestServer(respond = ha::handle).also { servers += it }

    private fun settings(server: MtlsTestServer, token: String = "llat") =
        HomeAssistantSettings("https://localhost:${server.port}", token)

    private fun readings(vararg pairs: Pair<String, String>) =
        HomeAssistantMobileApp.readings(EntityCatalog.all, pairs.toMap())

    private val everything get() = readings(*EntityCatalog.all.map { it.key to "1" }.toTypedArray())

    private fun register(settings: HomeAssistantSettings): HomeAssistantRegistration =
        (runBlocking { client.register(settings, info, mtls) } as RegisterResult.Registered).registration

    // --- registering ---

    @Test
    fun `registers the phone as a device, authenticated with the token, over mutual TLS`() {
        val ha = FakeHomeAssistant()
        val server = serve(ha)

        val registration = register(settings(server))

        val call = ha.calls.single()
        assertEquals("Bearer llat", call.authorization)
        assertEquals("abcd1234", call.json!!.getString("device_id"))
        assertEquals("Pixel 8", call.json!!.getString("device_name"))
        assertEquals(ha.devices.keys.single(), registration.webhookId)
        assertEquals("https://localhost:${server.port}", registration.url)
        assertNull(registration.cloudhookUrl)
    }

    @Test
    fun `a cloudhook URL in the reply is kept`() {
        val ha = FakeHomeAssistant(cloudhookUrl = "https://hooks.example/abc")

        val registration = register(settings(serve(ha)))

        assertEquals("https://hooks.example/abc", registration.cloudhookUrl)
    }

    @Test
    fun `without the client certificate the server never answers and registering fails`() {
        val ha = FakeHomeAssistant()
        val server = serve(ha)

        val result = runBlocking {
            client.register(settings(server), info, TlsSettings(caCertificatesPem = TlsFixtures.CA_PEM))
        }

        assertTrue(result is RegisterResult.Failed)
        assertTrue(ha.calls.isEmpty())
    }

    @Test
    fun `a wrong token is refused and trying again would not help`() {
        val server = serve(FakeHomeAssistant())

        val result = runBlocking { client.register(settings(server, token = "wrong"), info, mtls) }

        val failure = (result as RegisterResult.Failed).result
        assertEquals(401, failure.code)
        assertFalse(failure.retryable)
    }

    @Test
    fun `an instance without the mobile app integration is a permanent failure`() {
        val ha = FakeHomeAssistant().apply { mobileAppEnabled = false }

        val result = runBlocking { client.register(settings(serve(ha)), info, mtls) }

        val failure = (result as RegisterResult.Failed).result
        assertEquals(404, failure.code)
        assertFalse(failure.retryable)
    }

    @Test
    fun `an unreachable instance is a failure worth retrying`() {
        val closedPort = ServerSocket(0).use { it.localPort }

        val result = runBlocking {
            client.register(HomeAssistantSettings("https://localhost:$closedPort", "llat"), info, mtls)
        }

        val failure = (result as RegisterResult.Failed).result
        assertNull(failure.code)
        assertTrue(failure.retryable)
    }

    @Test
    fun `a reply that is not a registration is rejected`() {
        val server = MtlsTestServer(respond = { MtlsTestServer.Reply(201, "{}") }).also { servers += it }

        val result = runBlocking { client.register(settings(server), info, mtls) }

        val failure = (result as RegisterResult.Failed).result
        assertFalse(failure.retryable)
    }

    // --- sending states ---

    @Test
    fun `the first send creates every sensor under one device and sets its state`() {
        val ha = FakeHomeAssistant()
        val registration = register(settings(serve(ha)))
        val readings = everything

        assertEquals(SyncResult.Delivered, runBlocking { client.sync(registration, readings, mtls) })

        val device = ha.devices.getValue(registration.webhookId)
        assertEquals(readings.map { it.spec.key }.toSet(), device.sensors.keys)
        assertEquals(1, ha.devices.size)
        assertEquals("battery", device.sensors.getValue("battery").getString("unique_id"))
        assertTrue(readings.isNotEmpty())
    }

    @Test
    fun `later sends are one request each and register nothing`() {
        val ha = FakeHomeAssistant()
        val registration = register(settings(serve(ha)))
        runBlocking { client.sync(registration, readings("battery" to "80", "charging" to "ON"), mtls) }
        val registrations = ha.webhookCalls("register_sensor").size

        runBlocking { client.sync(registration, readings("battery" to "79", "charging" to "OFF"), mtls) }

        assertEquals(registrations, ha.webhookCalls("register_sensor").size)
        assertEquals(2, ha.webhookCalls("update_sensor_states").size)
        val device = ha.devices.getValue(registration.webhookId)
        assertEquals(79, device.states["battery"])
        assertEquals(false, device.states["charging"])
    }

    @Test
    fun `refreshing sensors updates the unit of one Home Assistant already has`() {
        val ha = FakeHomeAssistant()
        val registration = register(settings(serve(ha)))
        val storage = readings("storage_free" to "181.39")
        runBlocking { client.sync(registration, storage, mtls) }
        // What an install that registered the old bytes sensor holds.
        val device = ha.devices.getValue(registration.webhookId)
        device.sensors.getValue("storage_free").put("unit_of_measurement", "B")

        runBlocking { client.sync(registration, storage, mtls) }
        assertEquals("B", device.sensors.getValue("storage_free").getString("unit_of_measurement"))

        assertEquals(
            SyncResult.Delivered,
            runBlocking {
                client.sync(registration, storage, mtls, refreshSensors = true)
            }
        )
        assertEquals("GB", device.sensors.getValue("storage_free").getString("unit_of_measurement"))
        assertEquals(181.39, (device.states["storage_free"] as Number).toDouble(), 0.0)
    }

    @Test
    fun `a sensor added later is registered the first time it is reported`() {
        val ha = FakeHomeAssistant()
        val registration = register(settings(serve(ha)))
        runBlocking { client.sync(registration, readings("battery" to "80"), mtls) }

        runBlocking { client.sync(registration, readings("battery" to "79", "charging" to "ON"), mtls) }

        val device = ha.devices.getValue(registration.webhookId)
        assertEquals(setOf("battery", "charging"), device.sensors.keys)
        assertEquals(true, device.states["charging"])
    }

    @Test
    fun `a registration deleted while Home Assistant runs is reported as gone`() {
        val ha = FakeHomeAssistant().apply { unknownWebhook = UnknownWebhook.GONE }
        val registration = register(settings(serve(ha)))
        ha.removeAllRegistrations()

        val result = runBlocking { client.sync(registration, readings("battery" to "80"), mtls) }

        assertEquals(SyncResult.RegistrationGone, result)
    }

    @Test
    fun `a registration forgotten across a restart answers an empty 200 and is reported as gone`() {
        val ha = FakeHomeAssistant().apply { unknownWebhook = UnknownWebhook.EMPTY_OK }
        val registration = register(settings(serve(ha)))
        ha.removeAllRegistrations()

        val result = runBlocking { client.sync(registration, readings("battery" to "80"), mtls) }

        assertEquals(SyncResult.RegistrationGone, result)
    }

    @Test
    fun `a 404 from the webhook is treated as gone too`() {
        val server = MtlsTestServer(respond = { MtlsTestServer.Reply(404) }).also { servers += it }
        val registration = HomeAssistantRegistration("https://localhost:${server.port}", "abc")

        val result = runBlocking { client.sync(registration, readings("battery" to "80"), mtls) }

        assertEquals(SyncResult.RegistrationGone, result)
    }

    @Test
    fun `the webhook is called without the token, because the webhook id is the credential`() {
        val ha = FakeHomeAssistant()
        val registration = register(settings(serve(ha)))

        runBlocking { client.sync(registration, readings("battery" to "80"), mtls) }

        assertTrue(ha.calls.filter { it.path.startsWith("/api/webhook/") }.all { it.authorization == null })
    }

    @Test
    fun `a server error is a retryable failure`() {
        val server = MtlsTestServer(respond = { MtlsTestServer.Reply(503) }).also { servers += it }
        val registration = HomeAssistantRegistration("https://localhost:${server.port}", "abc")

        val result = runBlocking { client.sync(registration, readings("battery" to "80"), mtls) }

        assertTrue((result as SyncResult.Failed).result.retryable)
    }

    @Test
    fun `an entity Home Assistant rejects is a permanent failure that is not registered again`() {
        val reply = """{"battery":{"success":false,"error":{"code":"invalid_format","message":"no"}}}"""
        var requests = 0
        val server = MtlsTestServer(respond = {
            requests++
            MtlsTestServer.Reply(200, reply)
        }).also { servers += it }
        val registration = HomeAssistantRegistration("https://localhost:${server.port}", "abc")

        val result = runBlocking { client.sync(registration, readings("battery" to "80"), mtls) }

        assertFalse((result as SyncResult.Failed).result.retryable)
        assertEquals("one update, and no attempt to register the sensor", 1, requests)
    }

    @Test
    fun `an unreachable instance falls back to the cloudhook`() {
        val ha = FakeHomeAssistant()
        val cloud = serve(ha)
        val deadPort = ServerSocket(0).use { it.localPort }
        // Register against the live server, then point the direct address at a dead port.
        val registration = register(settings(cloud))
        val viaCloud = registration.copy(
            url = "https://localhost:$deadPort",
            cloudhookUrl = "https://localhost:${cloud.port}/api/webhook/${registration.webhookId}",
        )

        val result = runBlocking { client.sync(viaCloud, readings("battery" to "80"), mtls) }

        assertEquals(SyncResult.Delivered, result)
        assertEquals(80, ha.devices.getValue(registration.webhookId).states["battery"])
    }

    // --- housekeeping ---

    @Test
    fun `old REST entities are deleted with the token and missing ones are ignored`() {
        val ha = FakeHomeAssistant().apply { legacyStates += "sensor.pixel_8_battery" }
        val server = serve(ha)

        runBlocking {
            client.deleteLegacyStates(settings(server), listOf("sensor.pixel_8_battery", "sensor.pixel_8_other"), mtls)
        }

        assertTrue(ha.legacyStates.isEmpty())
        assertEquals(listOf("DELETE", "DELETE"), ha.calls.map { it.method })
        assertTrue(ha.calls.all { it.authorization == "Bearer llat" })
    }

    @Test
    fun `cleaning up stops at the first unreachable response`() {
        val deadPort = ServerSocket(0).use { it.localPort }

        runBlocking {
            client.deleteLegacyStates(
                HomeAssistantSettings("https://localhost:$deadPort", "llat"),
                listOf("sensor.a", "sensor.b", "sensor.c"),
                mtls,
            )
        }
        // Completing at all, rather than waiting out three connection timeouts per entity, is the point.
    }

    @Test
    fun `renaming the device or updating the app is sent as a registration update`() {
        val ha = FakeHomeAssistant()
        val registration = register(settings(serve(ha)))

        runBlocking {
            client.updateRegistration(registration, info.copy(deviceName = "Aaron's Pixel", appVersion = "0.53"), mtls)
        }

        val device = ha.devices.getValue(registration.webhookId)
        assertEquals("Aaron's Pixel", device.registration.getString("device_name"))
        assertEquals("0.53", device.registration.getString("app_version"))
        assertEquals("abcd1234", device.registration.getString("device_id"))
    }
}
