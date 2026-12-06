package uk.co.aaronburt.satellite.tls

import java.net.InetAddress
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.ClientIdentity
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.testing.MtlsTestServer
import uk.co.aaronburt.satellite.testing.TlsFixtures

/**
 * Real TLS handshakes against a server that insists on a client certificate, so
 * these tests fail if the identity or CA is not actually applied to the socket.
 */
class TlsFactoryTest {

    private val servers = mutableListOf<MtlsTestServer>()

    @After
    fun tearDown() = servers.forEach { it.close() }

    private fun server() = MtlsTestServer().also { servers += it }

    private fun identity(p12: ByteArray = TlsFixtures.CLIENT_P12) = ClientIdentity(p12, TlsFixtures.PASSWORD, "test")

    private fun tls(identity: ClientIdentity? = identity(), ca: String? = TlsFixtures.CA_PEM) =
        TlsSettings(identity, ca, ca?.let { "CA" })

    /** Connects with [settings]; returns the client-side failure, or `null` if the handshake completed. */
    private fun connect(server: MtlsTestServer, settings: TlsSettings): Throwable? = runCatching {
        val factory = requireNotNull(TlsFactory.sslSocketFactory(settings)) { "no socket factory" }
        (factory.createSocket(InetAddress.getLoopbackAddress(), server.port) as SSLSocket).use { socket ->
            socket.soTimeout = TIMEOUT_MILLIS
            socket.startHandshake()
            // TLS 1.3 reports a rejected client certificate on the first read.
            socket.inputStream.read()
        }
    }.exceptionOrNull()

    @Test
    fun `presents the client certificate to a server that requires one`() {
        val server = server()

        assertNull(connect(server, tls()))

        assertEquals("CN=${TlsFixtures.CLIENT_COMMON_NAME}", server.next().getOrThrow().clientSubject)
    }

    @Test
    fun `a server that requires a client certificate rejects a client without one`() {
        val server = server()

        connect(server, tls(identity = null))

        assertTrue("server must refuse the handshake", server.next().isFailure)
    }

    @Test
    fun `a certificate from a CA the server does not trust is rejected`() {
        val server = server()

        connect(server, tls(identity(TlsFixtures.ROGUE_P12)))

        assertTrue(server.next().isFailure)
    }

    @Test
    fun `without the custom CA a private server certificate is not trusted`() {
        val server = server()

        val failure = connect(server, tls(ca = null))

        assertNotNull("the private CA must not be trusted by default", failure)
    }

    @Test
    fun `a CA other than the server's does not make its certificate trusted`() {
        val server = server()

        val failure = connect(server, tls(ca = TlsFixtures.OTHER_CA_PEM))

        assertNotNull(failure)
    }

    @Test
    fun `empty settings leave the platform defaults alone`() {
        assertNull(TlsFactory.sslSocketFactory(TlsSettings.NONE))
        assertNull(TlsFactory.keyManagerFactory(TlsSettings.NONE))
        assertNull(TlsFactory.trustManagerFactory(TlsSettings.NONE))
    }

    @Test
    fun `a custom CA is trusted in addition to the system roots, not instead of them`() {
        val trustManager = TlsFactory.trustManagerFactory(tls(identity = null))!!
            .trustManagers.filterIsInstance<X509TrustManager>().single()
        val subjects = trustManager.acceptedIssuers.map { it.subjectX500Principal.name }

        assertTrue(subjects.any { it.contains("Satellite Test CA") })
        assertTrue("system roots must still be trusted", subjects.size > 1)
    }

    @Test
    fun `a CA-only configuration presents no client certificate`() {
        assertNull(TlsFactory.keyManagerFactory(tls(identity = null)))
        assertNotNull(TlsFactory.trustManagerFactory(tls(identity = null)))
    }

    @Test
    fun `a corrupt stored identity fails loudly instead of connecting without it`() {
        val broken = ClientIdentity(byteArrayOf(1, 2, 3), "x", "broken")

        val failure = runCatching { TlsFactory.keyManagerFactory(tls(broken)) }.exceptionOrNull()

        assertTrue(failure is TlsImportException)
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000
    }
}
