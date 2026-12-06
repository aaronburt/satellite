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
import uk.co.aaronburt.satellite.model.ClientIdentity
import uk.co.aaronburt.satellite.model.SystemKeyRef
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.testing.FakeSystemKeys
import uk.co.aaronburt.satellite.testing.MtlsTestServer
import uk.co.aaronburt.satellite.testing.TestDispatchers
import uk.co.aaronburt.satellite.testing.TlsFixtures

/** The HTTP client shared by the webhook and Home Assistant reporters, against a real mutual-TLS server. */
class JsonPosterTest {

    private val systemKeys = FakeSystemKeys().install("vpn", TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD)
    private val poster = JsonPoster(TestDispatchers(Dispatchers.IO), systemKeys)
    private val servers = mutableListOf<MtlsTestServer>()

    @After
    fun tearDown() = servers.forEach { it.close() }

    private fun server(status: Int = 200) = MtlsTestServer(httpStatus = status).also { servers += it }

    private fun url(server: MtlsTestServer, path: String = "/hook") = "https://localhost:${server.port}$path"

    private val client = ClientIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD, "test")
    private val mtls = TlsSettings(client, TlsFixtures.CA_PEM, "CA")

    private fun post(url: String, tls: TlsSettings, token: String? = "t0ken") =
        runBlocking { poster.post(url, """{"a":1}""", token, tls) }

    @Test
    fun `presents the client certificate, bearer token and body over HTTPS`() {
        val server = server()

        val result = post(url(server), mtls)

        assertTrue(result.ok)
        val seen = server.next().getOrThrow()
        assertEquals("CN=${TlsFixtures.CLIENT_COMMON_NAME}", seen.clientSubject)
        assertEquals("Bearer t0ken", seen.header("Authorization"))
        assertEquals("application/json", seen.header("Content-Type"))
        assertEquals("""{"a":1}""", seen.body)
        assertTrue(seen.request!!.startsWith("POST /hook "))
    }

    @Test
    fun `without a client certificate the server refuses the connection`() {
        val server = server()

        val result = post(url(server), TlsSettings(identity = null, caCertificatesPem = TlsFixtures.CA_PEM))

        assertFalse(result.ok)
        assertTrue("the server must have rejected the handshake", server.next().isFailure)
    }

    @Test
    fun `a certificate from an untrusted CA is refused`() {
        val server = server()
        val rogue = ClientIdentity(TlsFixtures.ROGUE_P12, TlsFixtures.PASSWORD, "rogue")

        val result = post(url(server), TlsSettings(rogue, TlsFixtures.CA_PEM, "CA"))

        assertFalse(result.ok)
        assertTrue(server.next().isFailure)
    }

    @Test
    fun `a private server certificate is only trusted with the custom CA`() {
        val server = server()

        val withoutCa = post(url(server), TlsSettings(client))

        assertFalse(withoutCa.ok)
        assertNull("no response", withoutCa.code)
    }

    @Test
    fun `an unreachable server is retryable`() {
        val closed = ServerSocket(0).use { it.localPort }

        val result = post("https://localhost:$closed/hook", mtls)

        assertFalse(result.ok)
        assertTrue(result.retryable)
    }

    @Test
    fun `a corrupt stored certificate is a permanent failure, not a retry loop`() {
        val server = server()
        val broken = TlsSettings(ClientIdentity(byteArrayOf(1, 2, 3), "x", "broken"), TlsFixtures.CA_PEM, "CA")

        val result = post(url(server), broken)

        assertTrue(result.permanent)
        assertFalse(result.retryable)
    }

    @Test
    fun `HTTP error statuses keep their retry semantics over mutual TLS`() {
        assertTrue(post(url(server(503)), mtls).retryable)
        val unauthorized = post(url(server(401)), mtls)
        assertFalse(unauthorized.ok)
        assertFalse("a rejected token will not improve by waiting", unauthorized.retryable)
    }

    @Test
    fun `the same settings can be used for many posts`() {
        val server = server()

        repeat(3) { assertTrue(post(url(server), mtls).ok) }

        repeat(3) { assertEquals("CN=${TlsFixtures.CLIENT_COMMON_NAME}", server.next().getOrThrow().clientSubject) }
    }

    @Test
    fun `plain HTTP endpoints are unaffected by TLS settings`() {
        val plain = java.net.ServerSocket(0)
        val thread = Thread {
            plain.accept().use { socket ->
                socket.getInputStream().bufferedReader().readLine()
                socket.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
            }
        }.also {
            it.isDaemon = true
            it.start()
        }

        val result = post("http://localhost:${plain.localPort}/hook", mtls)

        thread.join(5_000)
        plain.close()
        assertEquals(204, result.code)
    }

    private val systemCertificate = TlsSettings(
        caCertificatesPem = TlsFixtures.CA_PEM,
        caLabel = "CA",
        systemKey = SystemKeyRef("vpn", "system"),
    )

    @Test
    fun `presents a client certificate chosen from the system credential store`() {
        val server = server()

        val result = post(url(server), systemCertificate)

        assertTrue(result.ok)
        assertEquals("CN=${TlsFixtures.CLIENT_COMMON_NAME}", server.next().getOrThrow().clientSubject)
    }

    @Test
    fun `a system certificate that was removed fails permanently and sends nothing`() {
        val server = server()
        systemKeys.remove("vpn")

        val result = post(url(server), systemCertificate)

        assertFalse(result.ok)
        assertTrue(result.permanent)
        assertFalse(server.hasConnection())
    }

    @Test
    fun `the response body is returned for success and error statuses alike`() {
        val ok = MtlsTestServer(respond = { MtlsTestServer.Reply(200, """{"webhook_id":"abc"}""") })
            .also { servers += it }
        val refused = MtlsTestServer(respond = { MtlsTestServer.Reply(401, "no token") }).also { servers += it }

        assertEquals("""{"webhook_id":"abc"}""", post(url(ok), mtls).body)
        val failure = post(url(refused), mtls)
        assertEquals(401, failure.code)
        assertEquals("no token", failure.body)
    }

    @Test
    fun `an enormous response is cut rather than read whole`() {
        val server = MtlsTestServer(respond = {
            MtlsTestServer.Reply(200, "x".repeat(JsonPoster.MAX_RESPONSE_BYTES * 2))
        })
            .also { servers += it }

        assertEquals(JsonPoster.MAX_RESPONSE_BYTES, post(url(server), mtls).body.length)
    }

    @Test
    fun `a DELETE carries the token and no body`() {
        val server = server()

        val result = runBlocking { poster.delete(url(server, "/api/states/sensor.x"), "t0ken", mtls) }

        assertTrue(result.ok)
        val seen = server.next().getOrThrow()
        assertTrue(seen.request!!.startsWith("DELETE /api/states/sensor.x "))
        assertEquals("Bearer t0ken", seen.header("Authorization"))
        assertNull(seen.header("Content-Type"))
        assertEquals("", seen.body)
    }
}
