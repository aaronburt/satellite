package uk.co.aaronburt.satellite.testing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.SocketException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

/**
 * A TLS server on loopback that **requires** a client certificate signed by
 * [TlsFixtures.CA_PEM] and presents [TlsFixtures.SERVER_P12] (`localhost` /
 * `127.0.0.1`). It lets tests prove that mutual TLS really happens on the wire.
 *
 * With [httpStatus] set it answers each request as a minimal HTTP/1.1 server
 * would, with an empty body. With [respond] it answers with whatever that returns
 * for the raw request (request line, headers and body), which lets a test stand in
 * for a real API; otherwise it just completes the handshake and closes, which is enough
 * to observe an MQTT client's TLS layer.
 *
 * Every connection, accepted or refused, is reported through [next].
 */
class MtlsTestServer(private val httpStatus: Int? = null, private val respond: ((request: String) -> Reply)? = null) :
    AutoCloseable {

    /** An HTTP response for [respond]. */
    class Reply(val status: Int, val body: String = "")

    /** What the server saw on one connection. */
    class Connection(
        /** RFC 2253 subject of the client certificate, e.g. `CN=satellite-test-client`. */
        val clientSubject: String,
        /** The HTTP request line, headers and body, when [httpStatus] is set. */
        val request: String?
    ) {
        fun header(name: String): String? = request?.lineSequence()
            ?.firstOrNull { it.startsWith("$name:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()

        val body: String? get() = request?.substringAfter("\r\n\r\n", "")
    }

    private val results = LinkedBlockingQueue<Result<Connection>>()
    private val socket: SSLServerSocket

    val port: Int get() = socket.localPort

    init {
        val keys = KeyStore.getInstance("PKCS12").apply {
            load(ByteArrayInputStream(TlsFixtures.SERVER_P12), TlsFixtures.PASSWORD.toCharArray())
        }
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(keys, TlsFixtures.PASSWORD.toCharArray()) }
            .keyManagers
        val ca = CertificateFactory.getInstance("X.509")
            .generateCertificate(TlsFixtures.CA_PEM.byteInputStream()) as X509Certificate
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("ca", ca)
        }
        val trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(trusted) }
            .trustManagers

        val context = SSLContext.getInstance("TLS").apply { init(keyManagers, trustManagers, null) }
        socket = context.serverSocketFactory
            .createServerSocket(0, BACKLOG, InetAddress.getLoopbackAddress()) as SSLServerSocket
        socket.needClientAuth = true
        thread(isDaemon = true, name = "mtls-test-server") { serve() }
    }

    private fun serve() {
        while (!socket.isClosed) {
            val client = try {
                socket.accept() as SSLSocket
            } catch (_: SocketException) {
                return // closed
            }
            client.use { results += runCatching { handle(it) } }
        }
    }

    private fun handle(client: SSLSocket): Connection {
        client.soTimeout = TIMEOUT_MILLIS
        client.startHandshake()
        val subject = (client.session.peerCertificates.first() as X509Certificate).subjectX500Principal.name
        val request = if (httpStatus != null || respond != null) {
            readRequest(client.inputStream).also { raw ->
                val reply = respond?.invoke(raw) ?: Reply(requireNotNull(httpStatus))
                val body = reply.body.toByteArray()
                val head = "HTTP/1.1 ${reply.status} X\r\nContent-Type: application/json\r\n" +
                    "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                client.outputStream.write(head.toByteArray() + body)
            }
        } else {
            client.outputStream.write(1)
            null
        }
        client.outputStream.flush()
        return Connection(subject, request)
    }

    private fun readRequest(input: InputStream): String {
        val data = ByteArrayOutputStream()
        var contentLength = 0
        var bodyStart = -1
        while (bodyStart < 0 || data.size() < bodyStart + contentLength) {
            val next = input.read()
            if (next < 0) break
            data.write(next)
            if (bodyStart < 0) {
                val head = String(data.toByteArray(), Charsets.ISO_8859_1)
                if (head.endsWith("\r\n\r\n")) {
                    bodyStart = data.size()
                    contentLength = CONTENT_LENGTH.find(head)?.groupValues?.get(1)?.toInt() ?: 0
                }
            }
        }
        return String(data.toByteArray(), Charsets.UTF_8)
    }

    /** The next connection: what it presented, or why the handshake failed. */
    fun next(): Result<Connection> = requireNotNull(results.poll(TIMEOUT_MILLIS.toLong(), TimeUnit.MILLISECONDS)) {
        "the server saw no connection"
    }

    /** Whether any connection has been reported and not yet taken with [next]. */
    fun hasConnection(): Boolean = results.isNotEmpty()

    override fun close() = socket.close()

    private companion object {
        const val TIMEOUT_MILLIS = 10_000
        const val BACKLOG = 5
        val CONTENT_LENGTH = Regex("(?im)^content-length:\\s*(\\d+)")
    }
}
