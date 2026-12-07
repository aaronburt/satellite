package uk.co.aaronburt.satellite.reporter

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import uk.co.aaronburt.satellite.model.TlsSettings

/** A websocket the test plays Home Assistant on: [say] what it sends, read what the app [sent]. */
internal class FakePushConnection : PushConnection {

    private val frames = Channel<String>(Channel.UNLIMITED)
    override val incoming: ReceiveChannel<String> = frames

    val sent = CopyOnWriteArrayList<String>()

    /** What the socket reports as why it ended, as a real one does after a failure. */
    @Volatile
    override var failure: String? = null

    @Volatile
    var closed = false
        private set

    override fun send(text: String): Boolean {
        sent += text
        return !closed
    }

    override fun close() {
        closed = true
        frames.close()
    }

    /** Home Assistant sends [frame]. */
    fun say(frame: String) {
        frames.trySend(frame)
    }

    /** Home Assistant drops the connection. */
    fun hangUp() {
        frames.close()
    }

    companion object {
        const val AUTH_REQUIRED = """{"type":"auth_required","ha_version":"2026.12.0"}"""
        const val AUTH_OK = """{"type":"auth_ok","ha_version":"2026.12.0"}"""
        const val AUTH_INVALID = """{"type":"auth_invalid","message":"Invalid access token or password"}"""
        const val SUBSCRIBED = """{"id":1,"type":"result","success":true,"result":null}"""
        const val REFUSED =
            """{"id":1,"type":"result","success":false,"error":{"code":"not_found","message":"Webhook ID not found"}}"""

        /** What a `notify.mobile_app_<phone>` call with [message] looks like on the channel. */
        fun push(message: String, confirmId: String? = "c-$message", id: Int = 1): String {
            val confirm = confirmId?.let { ""","hass_confirm_id":"$it"""" }.orEmpty()
            return """{"id":$id,"type":"event","event":{"message":"$message"$confirm}}"""
        }
    }
}

/** Hands out [FakePushConnection]s, and records where each was asked to connect. */
internal class FakePushConnector : PushConnector {

    /** When false, [connect] returns `null` as it does for an unusable address or certificate. */
    var available = true

    override var lastRefusal: ConnectRefusal? = null

    /** The threads [connect] was called on. */
    val threads = CopyOnWriteArrayList<Thread>()

    val connections = CopyOnWriteArrayList<FakePushConnection>()
    val urls = CopyOnWriteArrayList<String>()
    val tlsSettings = CopyOnWriteArrayList<TlsSettings>()

    override fun connect(url: String, tls: TlsSettings): PushConnection? {
        urls += url
        threads += Thread.currentThread()
        tlsSettings += tls
        if (!available) return null
        return FakePushConnection().also { connections += it }
    }
}
