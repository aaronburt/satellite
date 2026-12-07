package uk.co.aaronburt.satellite.reporter

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.model.ClientIdentity
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.FakeSystemKeys
import uk.co.aaronburt.satellite.testing.MtlsTestServer
import uk.co.aaronburt.satellite.testing.MtlsTestServer.Reply
import uk.co.aaronburt.satellite.testing.TestDispatchers
import uk.co.aaronburt.satellite.testing.TlsFixtures

/**
 * Adding the buttons end to end: Home Assistant's websocket (a scripted [FakePushConnection]) for the
 * device, services and helpers, and its config flow (a real HTTPS client, over mutual TLS, against
 * [FakeConfigFlow]) for creating them.
 */
class HomeAssistantControlButtonsTest {

    private val deviceId = FakeSettingsRepository.DEVICE_ID
    private val deviceName = FakeSettingsRepository.DEVICE_NAME
    private val service = HomeAssistantButtons.notifyService(deviceName)
    private val mtls = TlsSettings(
        identity = ClientIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD, "test"),
        caCertificatesPem = TlsFixtures.CA_PEM,
        caLabel = "CA",
    )
    private val servers = mutableListOf<MtlsTestServer>()

    @After
    fun tearDown() = servers.forEach { it.close() }

    /** Home Assistant's config flow for the template helper. */
    private class FakeConfigFlow(
        /** Status for every call, instead of answering (401: the token's user is not an administrator). */
        val refuseWith: Int? = null,
        /** The form comes back with errors instead of creating the helper. */
        val rejectForm: Boolean = false
    ) {
        class Call(val method: String, val path: String, val authorization: String?, val body: String)

        val calls = CopyOnWriteArrayList<Call>()
        val created = CopyOnWriteArrayList<JSONObject>()
        private var nextFlow = 0

        fun handle(raw: String): Reply {
            val head = raw.substringBefore("\r\n\r\n")
            val (method, path) = head.lineSequence().first().split(" ")
            val authorization = head.lineSequence().firstOrNull { it.startsWith("Authorization:", true) }
                ?.substringAfter(":")?.trim()
            val body = raw.substringAfter("\r\n\r\n", "")
            calls += Call(method, path, authorization, body)
            refuseWith?.let { return Reply(it) }
            return when {
                method == "DELETE" -> Reply(200, """{"message":"Flow aborted"}""")
                path == FLOW -> Reply(200, """{"type":"menu","flow_id":"f${++nextFlow}","handler":"template"}""")
                JSONObject(body).has("next_step_id") ->
                    Reply(200, """{"type":"form","flow_id":"f$nextFlow","step_id":"button"}""")
                rejectForm -> Reply(200, """{"type":"form","flow_id":"f$nextFlow","errors":{"base":"invalid"}}""")
                else -> {
                    created += JSONObject(body)
                    Reply(200, """{"type":"create_entry","title":"x"}""")
                }
            }
        }

        val deletes get() = calls.count { it.method == "DELETE" }

        companion object {
            const val FLOW = "/api/config/config_entries/flow"
        }
    }

    private fun serve(flow: FakeConfigFlow) = MtlsTestServer(respond = flow::handle).also { servers += it }

    private fun reply(id: Int, result: String) = """{"id":$id,"type":"result","success":true,"result":$result}"""

    private fun error(id: Int, code: String) =
        """{"id":$id,"type":"result","success":false,"error":{"code":"$code","message":"no"}}"""

    private val phoneDevice = """[{"id":"ha-device","identifiers":[["mobile_app","$deviceId"]]}]"""
    private val services get() = """{"notify":{"send_message":{},"$service":{}}}"""

    /** What Home Assistant says on the websocket, in order, after greeting the app. */
    private fun script(
        devices: String = reply(1, phoneDevice),
        servicesReply: String = reply(2, services),
        entries: String = reply(3, "[]")
    ) = listOf(FakePushConnection.AUTH_REQUIRED, FakePushConnection.AUTH_OK, devices, servicesReply, entries)

    /** Home Assistant drops the connection once it has said its piece, and the socket may say why. */
    private class HangUp(val reason: String? = null)

    private class Scenario(val connector: FakePushConnector, val buttons: HomeAssistantControlButtons) {
        val connection get() = connector.connections.single()
    }

    private fun scenario(
        server: MtlsTestServer?,
        frames: List<String>,
        controls: Set<String> = setOf(EntityCatalog.CONTROL_FIND_PHONE, EntityCatalog.CONTROL_LOCATE),
        hangsUp: HangUp? = null,
        settings: HomeAssistantSettings? = server?.let { HomeAssistantSettings("https://localhost:${it.port}", "llat") }
    ): Scenario {
        val repository = FakeSettingsRepository(homeAssistant = settings, tls = mtls, enabledControls = controls)
        val connector = object : PushConnector {
            val inner = FakePushConnector()
            override val lastRefusal get() = inner.lastRefusal
            override fun connect(url: String, tls: TlsSettings): PushConnection? =
                inner.connect(url, tls)?.also { connection ->
                    frames.forEach { (connection as FakePushConnection).say(it) }
                    hangsUp?.let {
                        (connection as FakePushConnection).failure = it.reason
                        connection.hangUp()
                    }
                }
        }
        val dispatchers = TestDispatchers(Dispatchers.IO)
        val buttons = HomeAssistantControlButtons(repository, dispatchers, FakeSystemKeys())
        buttons.connector = connector
        return Scenario(connector.inner, buttons)
    }

    private fun add(scenario: Scenario) = runBlocking { scenario.buttons.add() }

    // --- the happy path ---

    @Test
    fun `creates a button for each enabled control on the phone's device`() {
        val flow = FakeConfigFlow()
        val scenario = scenario(serve(flow), script())

        val result = add(scenario)

        assertEquals(ControlButtonsResult.Done(created = 3, alreadyThere = 0), result)
        assertEquals(
            listOf("$deviceName Ring", "$deviceName Stop ringing", "$deviceName Locate"),
            flow.created.map { it.getString("name") },
        )
        assertEquals(setOf("ha-device"), flow.created.map { it.getString("device_id") }.toSet())
        assertEquals(
            listOf("ring_phone", "stop_ringing", "request_location_update"),
            flow.created.map { it.getJSONArray("press").getJSONObject(0).getJSONObject("data").getString("message") },
        )
        assertEquals(
            setOf("notify.$service"),
            flow.created.map { it.getJSONArray("press").getJSONObject(0).getString("action") }.toSet(),
        )
    }

    @Test
    fun `authenticates with the token and closes the connection afterwards`() {
        val scenario = scenario(serve(FakeConfigFlow()), script())

        add(scenario)

        assertTrue(scenario.connection.closed)
        val sent = scenario.connection.sent.map { JSONObject(it) }
        assertEquals("auth", sent.first().getString("type"))
        assertEquals("llat", sent.first().getString("access_token"))
        assertEquals(
            listOf("config/device_registry/list", "get_services", "config_entries/get"),
            sent.drop(1).map { it.getString("type") },
        )
        assertTrue(scenario.connector.urls.single().startsWith("wss://localhost:"))
    }

    @Test
    fun `every call presents the token and the client certificate`() {
        val flow = FakeConfigFlow()
        val server = serve(flow)
        add(scenario(server, script()))

        assertTrue(flow.calls.isNotEmpty())
        assertEquals(setOf("Bearer llat"), flow.calls.map { it.authorization }.toSet())
        assertEquals("CN=${TlsFixtures.CLIENT_COMMON_NAME}", server.next().getOrThrow().clientSubject)
    }

    @Test
    fun `only the find my phone buttons are made while locate is off`() {
        val flow = FakeConfigFlow()

        val result = add(scenario(serve(flow), script(), controls = setOf(EntityCatalog.CONTROL_FIND_PHONE)))

        assertEquals(ControlButtonsResult.Done(created = 2, alreadyThere = 0), result)
        assertEquals(2, flow.created.size)
    }

    @Test
    fun `a repeat leaves the helpers that exist alone`() {
        val flow = FakeConfigFlow()
        val entries = reply(3, """[{"title":"$deviceName Ring"},{"title":"$deviceName Locate"}]""")

        val result = add(scenario(serve(flow), script(entries = entries)))

        assertEquals(ControlButtonsResult.Done(created = 1, alreadyThere = 2), result)
        assertEquals(listOf("$deviceName Stop ringing"), flow.created.map { it.getString("name") })
    }

    @Test
    fun `when everything exists nothing is created`() {
        val flow = FakeConfigFlow()
        val titles = listOf("Ring", "Stop ringing", "Locate").joinToString(",") { """{"title":"$deviceName $it"}""" }

        val result = add(scenario(serve(flow), script(entries = reply(3, "[$titles]"))))

        assertEquals(ControlButtonsResult.Done(created = 0, alreadyThere = 3), result)
        assertTrue(flow.calls.isEmpty())
    }

    // --- what stops it ---

    @Test
    fun `without a control switched on there is nothing to add and Home Assistant is not contacted`() {
        val scenario = scenario(serve(FakeConfigFlow()), script(), controls = setOf(EntityCatalog.CONTROL_VOLUME))

        assertEquals(ControlButtonsResult.NoControlsEnabled, add(scenario))
        assertTrue(scenario.connector.connections.isEmpty())
    }

    @Test
    fun `without an address and token it says so`() {
        val scenario = scenario(null, script(), settings = HomeAssistantSettings(" ", ""))

        assertEquals(ControlButtonsResult.NotConfigured, add(scenario))
        assertTrue(scenario.connector.connections.isEmpty())
    }

    @Test
    fun `a token Home Assistant refuses is not allowed`() {
        val scenario = scenario(
            serve(FakeConfigFlow()),
            listOf(FakePushConnection.AUTH_REQUIRED, FakePushConnection.AUTH_INVALID),
        )

        assertEquals(ControlButtonsResult.NotAllowed, add(scenario))
    }

    @Test
    fun `a user who is not an administrator is not allowed, on the websocket`() {
        val scenario = scenario(serve(FakeConfigFlow()), script(devices = error(1, "unauthorized")))

        assertEquals(ControlButtonsResult.NotAllowed, add(scenario))
    }

    @Test
    fun `a user who is not an administrator is not allowed, on the config flow`() {
        val flow = FakeConfigFlow(refuseWith = 401)

        assertEquals(ControlButtonsResult.NotAllowed, add(scenario(serve(flow), script())))
        assertEquals(1, flow.calls.size)
    }

    @Test
    fun `a phone Home Assistant has no device for yet is reported`() {
        val flow = FakeConfigFlow()

        val result =
            add(scenario(serve(flow), script(devices = reply(1, """[{"id":"x","identifiers":[["hue","1"]]}]"""))))

        assertEquals(ControlButtonsResult.DeviceNotFound, result)
        assertTrue(flow.calls.isEmpty())
    }

    @Test
    fun `a phone with no notify service is reported with the name that was expected`() {
        val flow = FakeConfigFlow()

        val result = add(scenario(serve(flow), script(servicesReply = reply(2, """{"notify":{"send_message":{}}}"""))))

        assertEquals(ControlButtonsResult.NotifyUnavailable("notify.$service"), result)
        assertTrue(flow.calls.isEmpty())
    }

    private fun unreachable(result: ControlButtonsResult) =
        (result as ControlButtonsResult.Unreachable).detail.orEmpty()

    @Test
    fun `a connection that cannot be made says where it tried`() {
        val scenario = scenario(serve(FakeConfigFlow()), script())
        scenario.connector.available = false

        val detail = unreachable(add(scenario))

        assertTrue(detail, detail.startsWith("couldn't open a connection to wss://localhost:"))
    }

    @Test
    fun `a client certificate that cannot be read is reported as that, not as unreachable`() {
        val scenario = scenario(serve(FakeConfigFlow()), script())
        scenario.connector.available = false
        scenario.connector.lastRefusal = ConnectRefusal.CERTIFICATE

        assertEquals(ControlButtonsResult.CertificateUnavailable, add(scenario))
    }

    @Test
    fun `the connection is made off the calling thread, since the system key store refuses the main thread`() {
        val scenario = scenario(serve(FakeConfigFlow()), script())

        add(scenario)

        val caller = Thread.currentThread()
        assertTrue(scenario.connector.threads.isNotEmpty())
        assertTrue(scenario.connector.threads.none { it === caller })
    }

    @Test
    fun `a connection that drops says when, and why if the socket said`() {
        val frames = listOf(FakePushConnection.AUTH_REQUIRED, FakePushConnection.AUTH_OK)
        val scenario = scenario(serve(FakeConfigFlow()), frames, hangsUp = HangUp("SSLHandshakeException: no"))

        assertEquals(
            "the connection ended while asking for the device list: SSLHandshakeException: no",
            unreachable(add(scenario)),
        )
    }

    @Test
    fun `a connection that drops before signing in says so`() {
        val scenario = scenario(serve(FakeConfigFlow()), listOf(FakePushConnection.AUTH_REQUIRED), hangsUp = HangUp())

        assertEquals("the connection ended while signing in", unreachable(add(scenario)))
    }

    @Test
    fun `any other refusal from Home Assistant says which question and why`() {
        val scenario = scenario(serve(FakeConfigFlow()), script(servicesReply = error(2, "not_found")))

        assertEquals(
            ControlButtonsResult.Refused("asking for the service list: not_found"),
            add(scenario),
        )
    }

    @Test
    fun `a config flow that answers with an error says the status`() {
        val flow = FakeConfigFlow(refuseWith = 500)

        val result = add(scenario(serve(flow), script()))

        assertEquals(ControlButtonsResult.Failed(created = 0, detail = "HTTP 500"), result)
    }

    @Test
    fun `a form Home Assistant rejects is closed and reported with what was made before it`() {
        val flow = FakeConfigFlow(rejectForm = true)

        val result = add(scenario(serve(flow), script()))

        val failed = result as ControlButtonsResult.Failed
        assertEquals(0, failed.created)
        assertTrue(failed.detail, failed.detail!!.startsWith("HTTP 200"))
        assertEquals(1, flow.deletes)
        assertTrue(flow.created.isEmpty())
    }
}
