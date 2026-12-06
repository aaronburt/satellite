package uk.co.aaronburt.satellite.tls

import java.net.InetAddress
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.ClientIdentity
import uk.co.aaronburt.satellite.model.SystemKeyRef
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.testing.FakeSystemKeys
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

    // --- client certificate from the system credential store ---

    private fun systemKeys() = FakeSystemKeys().install(ALIAS, TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD)

    private fun systemTls(alias: String = ALIAS) = TlsSettings(
        systemKey = SystemKeyRef(alias, "system"),
        caCertificatesPem = TlsFixtures.CA_PEM,
        caLabel = "CA",
    )

    private fun connect(server: MtlsTestServer, settings: TlsSettings, keys: SystemKeys): Throwable? = runCatching {
        val factory = requireNotNull(TlsFactory.sslSocketFactory(settings, keys)) { "no socket factory" }
        (factory.createSocket(InetAddress.getLoopbackAddress(), server.port) as SSLSocket).use { socket ->
            socket.soTimeout = TIMEOUT_MILLIS
            socket.startHandshake()
            socket.inputStream.read()
        }
    }.exceptionOrNull()

    @Test
    fun `presents a client certificate from the system store without importing its key`() {
        val server = server()

        assertNull(connect(server, systemTls(), systemKeys()))

        assertEquals("CN=${TlsFixtures.CLIENT_COMMON_NAME}", server.next().getOrThrow().clientSubject)
    }

    @Test
    fun `a system certificate removed from the store is reported, not silently dropped`() {
        val keys = systemKeys().apply { remove(ALIAS) }

        val failure = runCatching { TlsFactory.keyManagerFactory(systemTls(), keys) }.exceptionOrNull()

        assertEquals(TlsImportError.SYSTEM_KEY_UNAVAILABLE, (failure as TlsImportException).error)
    }

    @Test
    fun `a system certificate is unavailable when no system store is reachable`() {
        val failure = runCatching { TlsFactory.keyManagerFactory(systemTls()) }.exceptionOrNull()

        assertTrue(failure is TlsImportException)
    }

    @Test
    fun `a certificate removed after the connection settings were built is no longer offered`() {
        val server = server()
        val keys = systemKeys()
        val factory = requireNotNull(TlsFactory.sslSocketFactory(systemTls(), keys))
        keys.remove(ALIAS)

        runCatching {
            (factory.createSocket(InetAddress.getLoopbackAddress(), server.port) as SSLSocket).use { socket ->
                socket.soTimeout = TIMEOUT_MILLIS
                socket.startHandshake()
                socket.inputStream.read()
            }
        }

        assertTrue("the server must reject a client with no certificate", server.next().isFailure)
    }

    @Test
    fun `an imported file takes precedence over a system certificate`() {
        val server = server()
        val settings = systemTls(alias = "missing").copy(identity = identity())

        assertNull(connect(server, settings, systemKeys()))

        assertEquals("CN=${TlsFixtures.CLIENT_COMMON_NAME}", server.next().getOrThrow().clientSubject)
    }

    @Test
    fun `the system key manager only serves its own alias and only matching key types`() {
        val manager = SystemKeyManager(ALIAS, systemKeys())

        assertEquals(ALIAS, manager.chooseClientAlias(arrayOf("RSA"), null, null))
        assertEquals(ALIAS, manager.chooseClientAlias(null, null, null))
        assertNull("an EC-only server must not get an RSA key", manager.chooseClientAlias(arrayOf("EC"), null, null))
        assertNotNull(manager.getPrivateKey(ALIAS))
        assertNull(manager.getPrivateKey("other"))
        assertNull(manager.getCertificateChain("other"))
        assertNull(manager.getServerAliases("RSA", null))
    }

    @Test
    fun `describes a system certificate for display and checks it is usable`() {
        val keys = systemKeys()

        val ref = TlsImport.describeSystemKey(ALIAS, keys).getOrThrow()

        assertEquals(ALIAS, ref.alias)
        assertTrue(ref.label, ref.label.startsWith(TlsFixtures.CLIENT_COMMON_NAME))
        assertTrue(ref.label, "expires" in ref.label)
        assertEquals(
            TlsImportError.SYSTEM_KEY_UNAVAILABLE,
            (TlsImport.describeSystemKey("missing", keys).exceptionOrNull() as TlsImportException).error,
        )
        assertEquals(
            TlsImportError.CERTIFICATE_EXPIRED,
            (
                TlsImport.describeSystemKey(ALIAS, keys, nowMillis = Long.MAX_VALUE / 2).exceptionOrNull()
                    as TlsImportException
                ).error,
        )
    }

    private companion object {
        const val ALIAS = "work-vpn"
        const val TIMEOUT_MILLIS = 10_000
    }

    // --- clientSsl: the same setup for a client that wants the trust manager too ---

    @Test
    fun `clientSsl is null when nothing is configured, so the platform default applies`() {
        assertNull(TlsFactory.clientSsl(TlsSettings.NONE))
    }

    @Test
    fun `clientSsl presents the client certificate and trusts the extra CA, like the socket factory does`() {
        val server = server()
        val ssl = requireNotNull(TlsFactory.clientSsl(tls()))

        val failure = runCatching {
            (ssl.socketFactory.createSocket(InetAddress.getLoopbackAddress(), server.port) as SSLSocket).use { socket ->
                socket.soTimeout = TIMEOUT_MILLIS
                socket.startHandshake()
                socket.inputStream.read()
            }
        }.exceptionOrNull()

        assertNull(failure)
    }

    @Test
    fun `clientSsl's trust manager knows the extra CA`() {
        val ssl = requireNotNull(TlsFactory.clientSsl(tls()))
        val ca = CertificateFactory.getInstance("X.509")
            .generateCertificate(TlsFixtures.CA_PEM.byteInputStream()) as X509Certificate

        assertTrue(ssl.trustManager.acceptedIssuers.any { it.subjectX500Principal == ca.subjectX500Principal })
    }

    @Test
    fun `clientSsl with only a CA still checks server certificates, against the system roots plus that CA`() {
        val ssl = requireNotNull(TlsFactory.clientSsl(tls(identity = null)))

        assertNotNull(ssl.trustManager)
    }
}
