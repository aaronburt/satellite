package uk.co.aaronburt.satellite.mqtt

import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.BrokerSettings
import uk.co.aaronburt.satellite.model.ClientIdentity
import uk.co.aaronburt.satellite.model.ConnectionState
import uk.co.aaronburt.satellite.model.SystemKeyRef
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.testing.FakeSystemKeys
import uk.co.aaronburt.satellite.testing.MtlsTestServer
import uk.co.aaronburt.satellite.testing.TestDispatchers
import uk.co.aaronburt.satellite.testing.TlsFixtures

/**
 * The MQTT client's TLS layer against a server that demands a client certificate.
 * The server is not a broker, so the MQTT connect itself fails; what matters is
 * what the TLS handshake carried.
 */
class HiveMqttClientTlsTest {

    private val clients = mutableListOf<HiveMqttClient>()
    private val servers = mutableListOf<MtlsTestServer>()

    @After
    fun tearDown() {
        runBlocking { clients.forEach { it.disconnect() } }
        servers.forEach { it.close() }
    }

    private fun server() = MtlsTestServer().also { servers += it }

    private fun brokerAt(server: MtlsTestServer, useTls: Boolean = true) = BrokerSettings(
        host = "localhost",
        port = server.port,
        username = null,
        password = null,
        useTls = useTls,
    )

    private val client = ClientIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD, "test")

    private val systemKeys = FakeSystemKeys().install("vpn", TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD)
    private val systemCertificate = TlsSettings(
        caCertificatesPem = TlsFixtures.CA_PEM,
        caLabel = "CA",
        systemKey = SystemKeyRef("vpn", "system"),
    )

    private fun connect(server: MtlsTestServer, tls: TlsSettings): Result<Unit> = runBlocking {
        val mqtt = HiveMqttClient(TestDispatchers(Dispatchers.IO), connectTimeoutSeconds = 3, systemKeys = systemKeys)
            .also { clients += it }
        mqtt.connect(brokerAt(server), "test-" + UUID.randomUUID().toString().take(8), "satellite/t/availability", tls)
    }

    @Test
    fun `presents the client certificate during the TLS handshake`() {
        val server = server()

        connect(server, TlsSettings(client, TlsFixtures.CA_PEM, "CA"))

        assertEquals("CN=${TlsFixtures.CLIENT_COMMON_NAME}", server.next().getOrThrow().clientSubject)
    }

    @Test
    fun `without a client certificate the server refuses and the client reports an error`() {
        val server = server()

        val result = connect(server, TlsSettings(identity = null, caCertificatesPem = TlsFixtures.CA_PEM))

        assertTrue(result.isFailure)
        assertTrue("server must have rejected the handshake", server.next().isFailure)
        assertTrue(clients.single().connectionState.value is ConnectionState.Error)
    }

    @Test
    fun `a certificate from an untrusted CA is refused`() {
        val server = server()
        val rogue = ClientIdentity(TlsFixtures.ROGUE_P12, TlsFixtures.PASSWORD, "rogue")

        connect(server, TlsSettings(rogue, TlsFixtures.CA_PEM, "CA"))

        assertTrue(server.next().isFailure)
    }

    @Test
    fun `a private CA's server certificate is not trusted unless the CA is imported`() {
        val server = server()

        val result = connect(server, TlsSettings(identity = client))

        assertTrue(result.isFailure)
        assertTrue("the client must abort the handshake", server.next().isFailure)
    }

    @Test
    fun `without any certificates the default TLS configuration is used and a private CA is rejected`() {
        val server = server()

        val result = connect(server, TlsSettings.NONE)

        assertTrue(result.isFailure)
        assertTrue(server.next().isFailure)
    }

    @Test
    fun `a corrupt stored certificate is an error, never a silent plain connection`() {
        val server = server()
        val broken = TlsSettings(ClientIdentity(byteArrayOf(1, 2, 3), "x", "broken"), TlsFixtures.CA_PEM, "CA")

        val result = connect(server, broken)

        assertTrue(result.isFailure)
        assertTrue(clients.single().connectionState.value is ConnectionState.Error)
        assertFalse("nothing reached the server", server.hasConnection())
    }

    @Test
    fun `presents a client certificate chosen from the system credential store`() {
        val server = server()

        connect(server, systemCertificate)

        assertEquals("CN=${TlsFixtures.CLIENT_COMMON_NAME}", server.next().getOrThrow().clientSubject)
    }

    @Test
    fun `a system certificate that was removed is an error that says so`() {
        val server = server()
        systemKeys.remove("vpn")

        val result = connect(server, systemCertificate)

        assertTrue(result.isFailure)
        val state = clients.single().connectionState.value as ConnectionState.Error
        assertTrue(state.message, "credential store" in state.message)
        assertFalse("nothing reached the server", server.hasConnection())
    }
}
