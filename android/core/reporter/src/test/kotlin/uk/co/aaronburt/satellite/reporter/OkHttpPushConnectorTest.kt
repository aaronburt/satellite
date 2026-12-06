package uk.co.aaronburt.satellite.reporter

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.TlsSettings

/** The real websocket client, against a real websocket server that plays the first moves of Home Assistant. */
class OkHttpPushConnectorTest {

    private val server = MockWebServer()
    private val connector = OkHttpPushConnector()
    private val fromPhone = CopyOnWriteArrayList<String>()
    private val serverSide = CopyOnWriteArrayList<WebSocket>()
    private val hasMessage = CountDownLatch(1)

    @After
    fun tearDown() {
        serverSide.forEach { runCatching { it.cancel() } }
        server.close()
    }

    private fun serveWebSocket(onOpen: (WebSocket) -> Unit = {}) {
        server.enqueue(
            MockResponse.Builder().webSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        serverSide += webSocket
                        onOpen(webSocket)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason) // answer the closing handshake, or the server never finishes
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        fromPhone += text
                        hasMessage.countDown()
                    }
                },
            ).build(),
        )
        server.start()
    }

    private fun url() = HomeAssistantPush.websocketUrl(server.url("/").toString().trimEnd('/'))

    @Test
    fun `receives what Home Assistant says, as it says it`() {
        serveWebSocket { it.send(FakePushConnection.AUTH_REQUIRED) }

        val connection = connector.connect(url(), TlsSettings.NONE)!!

        runBlocking {
            withTimeout(5_000) { assertEquals(FakePushConnection.AUTH_REQUIRED, connection.incoming.receive()) }
        }
        connection.close()
    }

    @Test
    fun `sends to Home Assistant`() {
        serveWebSocket()
        val connection = connector.connect(url(), TlsSettings.NONE)!!

        // Not open yet: OkHttp queues it and sends it once the upgrade completes.
        assertTrue(connection.send(HomeAssistantPush.authMessage("llat")))

        assertTrue(hasMessage.await(5, TimeUnit.SECONDS))
        assertEquals(HomeAssistantPush.authMessage("llat"), fromPhone.single())
        connection.close()
    }

    @Test
    fun `the incoming channel closes when Home Assistant hangs up`() {
        serveWebSocket { it.close(1000, "bye") }
        val connection = connector.connect(url(), TlsSettings.NONE)!!

        runBlocking { withTimeout(5_000) { assertTrue(connection.incoming.receiveCatching().isClosed) } }
        connection.close()
    }

    @Test
    fun `the incoming channel closes when the server cannot be reached`() {
        serveWebSocket()
        val address = url()
        server.close() // nothing is listening any more

        val connection = connector.connect(address, TlsSettings.NONE)!!

        runBlocking { withTimeout(10_000) { assertTrue(connection.incoming.receiveCatching().isClosed) } }
        connection.close()
    }

    @Test
    fun `closing the connection tells Home Assistant and closes the channel`() {
        serveWebSocket { it.send(FakePushConnection.AUTH_REQUIRED) }
        val connection = connector.connect(url(), TlsSettings.NONE)!!
        runBlocking { withTimeout(5_000) { connection.incoming.receive() } }

        connection.close()

        runBlocking { withTimeout(5_000) { assertTrue(connection.incoming.receiveCatching().isClosed) } }
    }

    @Test
    fun `an address that is not a URL makes no connection`() {
        assertNull(connector.connect("not a url", TlsSettings.NONE))
    }

    @Test
    fun `a stored certificate that cannot be opened makes no connection rather than connecting without it`() {
        val broken = TlsSettings(
            identity = uk.co.aaronburt.satellite.model.ClientIdentity(byteArrayOf(1, 2, 3), "wrong", "broken.p12"),
        )

        assertNull(connector.connect("wss://ha.example.com/api/websocket", broken))
    }

    @Test
    fun `a real exchange of the first messages works end to end`() {
        serveWebSocket { it.send(FakePushConnection.AUTH_REQUIRED) }
        val connection = connector.connect(url(), TlsSettings.NONE)!!

        val first = runBlocking { withTimeout(5_000) { connection.incoming.receive() } }
        assertNotNull(HomeAssistantPush.parse(first).takeIf { it == HomeAssistantPush.Inbound.AuthRequired })
        connection.send(HomeAssistantPush.authMessage("llat"))

        assertTrue(hasMessage.await(5, TimeUnit.SECONDS))
        connection.close()
    }
}
