package uk.co.aaronburt.satellite.reporter

import java.io.IOException
import java.security.GeneralSecurityException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.tls.SystemKeys
import uk.co.aaronburt.satellite.tls.TlsFactory
import uk.co.aaronburt.satellite.tls.TlsImportException

/**
 * Websockets over OkHttp, presenting the client certificate and trusting the extra CA from
 * [TlsSettings] exactly as the HTTP calls do. A ping every [PING_SECONDS] seconds makes a connection
 * that silently died (a phone that changed network) fail promptly instead of looking open forever.
 */
internal class OkHttpPushConnector(private val systemKeys: SystemKeys = SystemKeys.Unavailable) : PushConnector {

    @Volatile
    override var lastRefusal: ConnectRefusal? = null
        private set

    private fun refuse(reason: ConnectRefusal): PushConnection? {
        lastRefusal = reason
        return null
    }

    @Suppress("ReturnCount", "SwallowedException")
    override fun connect(url: String, tls: TlsSettings): PushConnection? {
        lastRefusal = null
        val request = try {
            Request.Builder().url(url).build()
        } catch (e: IllegalArgumentException) {
            return refuse(ConnectRefusal.ADDRESS) // malformed address
        }
        val client = try {
            OkHttpClient.Builder()
                .pingInterval(PING_SECONDS, TimeUnit.SECONDS)
                .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .apply {
                    TlsFactory.clientSsl(tls, systemKeys)?.let { sslSocketFactory(it.socketFactory, it.trustManager) }
                }
                .build()
        } catch (e: TlsImportException) {
            return refuse(ConnectRefusal.CERTIFICATE) // the stored certificate no longer opens
        } catch (e: GeneralSecurityException) {
            return refuse(ConnectRefusal.CERTIFICATE)
        } catch (e: IOException) {
            return refuse(ConnectRefusal.CERTIFICATE)
        }

        val incoming = Channel<String>(Channel.UNLIMITED)
        val ended = AtomicReference<String?>(null)
        val socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    incoming.trySend(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    ended.compareAndSet(null, "closed by Home Assistant (code $code ${reason.trim()})".trim())
                    webSocket.close(code, reason)
                    incoming.close()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    incoming.close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val status = response?.let { " (HTTP ${it.code})" }.orEmpty()
                    ended.compareAndSet(
                        null,
                        "${t.javaClass.simpleName}: ${t.message.orEmpty().take(MAX_DETAIL)}$status"
                    )
                    incoming.close()
                }
            },
        )

        return object : PushConnection {
            override val incoming: ReceiveChannel<String> = incoming

            override val failure: String? get() = ended.get()

            override fun send(text: String): Boolean = socket.send(text)

            override fun close() {
                socket.close(NORMAL_CLOSURE, null)
                incoming.close()
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    private companion object {
        const val PING_SECONDS = 30L
        const val CONNECT_TIMEOUT_SECONDS = 15L
        const val NORMAL_CLOSURE = 1000
        const val MAX_DETAIL = 120
    }
}
