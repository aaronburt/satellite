package uk.co.aaronburt.satellite.reporter

import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import uk.co.aaronburt.satellite.model.TlsSettings

/** One open websocket to Home Assistant. */
internal interface PushConnection {
    /** The text frames Home Assistant sends. Closes when the connection ends, for any reason. */
    val incoming: ReceiveChannel<String>

    /** Why the connection ended, if it did and the socket said (a refused address, a closing code), for messages. */
    val failure: String? get() = null

    /** False if the frame could not be queued, because the connection is closing or closed. */
    fun send(text: String): Boolean

    fun close()
}

/** Why [PushConnector.connect] gave up before opening anything. */
internal enum class ConnectRefusal { ADDRESS, CERTIFICATE }

/** Opens websockets. Faked in tests; [OkHttpPushConnector] is the real one. */
internal interface PushConnector {
    /** Why the last [connect] returned `null`: an unusable address, or a client certificate that could not be read. */
    val lastRefusal: ConnectRefusal? get() = null

    /** `null` if no connection can be made at all (a malformed address, an unusable certificate). */
    fun connect(url: String, tls: TlsSettings): PushConnection?
}

/** How a [PushSession] ended. */
internal sealed interface PushEnd {
    /** Home Assistant did not accept the token. Trying again with it cannot help. */
    data object Unauthorized : PushEnd

    /** Home Assistant refused the subscription (the registration is gone, or belongs to another user). */
    data object Refused : PushEnd

    /** The connection ended; [subscribed] says whether it ever worked, which decides how soon to try again. */
    data class Closed(val subscribed: Boolean) : PushEnd
}

/**
 * One connection's conversation, from the greeting to the end: authenticate, subscribe, then hand
 * every command that arrives to [onCommand], confirming each push first so Home Assistant knows it
 * got through. Commands are handled one at a time, in order; a slow one belongs on its own coroutine.
 */
internal class PushSession(private val accessToken: String, private val webhookId: String) {

    suspend fun run(connection: PushConnection, onCommand: suspend (SatelliteCommand) -> Unit): PushEnd {
        var subscribed = false
        var nextRequestId = HomeAssistantPush.SUBSCRIPTION_ID + 1

        for (frame in connection.incoming) {
            when (val message = HomeAssistantPush.parse(frame)) {
                HomeAssistantPush.Inbound.AuthRequired -> connection.send(HomeAssistantPush.authMessage(accessToken))
                HomeAssistantPush.Inbound.AuthOk -> connection.send(HomeAssistantPush.subscribeMessage(webhookId))
                HomeAssistantPush.Inbound.AuthInvalid -> return PushEnd.Unauthorized
                is HomeAssistantPush.Inbound.Result -> {
                    if (message.id != HomeAssistantPush.SUBSCRIPTION_ID) continue
                    if (!message.success) return PushEnd.Refused
                    subscribed = true
                }
                is HomeAssistantPush.Inbound.Event -> {
                    if (message.id == HomeAssistantPush.SUBSCRIPTION_ID) {
                        onPush(connection, message.push, nextRequestId++, onCommand)
                    }
                }
                HomeAssistantPush.Inbound.Ignored -> Unit
            }
        }
        return PushEnd.Closed(subscribed)
    }

    /** Confirms [push] under [requestId] if it asks for it, then runs the command it carries, if any. */
    private suspend fun onPush(
        connection: PushConnection,
        push: HomeAssistantPush.Push,
        requestId: Int,
        onCommand: suspend (SatelliteCommand) -> Unit
    ) {
        push.confirmId?.let { connection.send(HomeAssistantPush.confirmMessage(requestId, webhookId, it)) }
        HomeAssistantPush.command(push)?.let { onCommand(it) }
    }
}

/** How long to wait before reconnecting after the [failures]th failure in a row. */
internal object PushBackoff {
    private const val FIRST_DELAY_MILLIS = 2_000L
    const val MAX_DELAY_MILLIS = 5 * 60 * 1000L

    /** 2 s, 4 s, 8 s … up to five minutes, which is also where a refused or unauthorised phone waits. */
    fun delayMillis(failures: Int): Long {
        if (failures <= 0) return 0
        val exponent = min(failures - 1, MAX_DOUBLINGS)
        return min(FIRST_DELAY_MILLIS shl exponent, MAX_DELAY_MILLIS)
    }

    private const val MAX_DOUBLINGS = 10
}

/**
 * Keeps the push channel open for as long as it is called: connects, runs a [PushSession], and when
 * the connection ends for any reason waits and connects again. Returns only when cancelled.
 */
internal class PushListener(private val connector: PushConnector) {

    /** Called with each reason a connection attempt ended, for the log. */
    var onEnded: (PushEnd?) -> Unit = {}

    suspend fun listen(
        url: String,
        tls: TlsSettings,
        accessToken: String,
        webhookId: String,
        onCommand: suspend (SatelliteCommand) -> Unit
    ) {
        var failures = 0
        while (true) {
            val end = connectOnce(url, tls, PushSession(accessToken, webhookId), onCommand)
            onEnded(end)
            failures = when {
                end == null || end == PushEnd.Unauthorized || end == PushEnd.Refused -> MAX_FAILURES
                end is PushEnd.Closed && end.subscribed -> 1 // it worked: reconnect promptly, then back off
                else -> failures + 1
            }
            delay(PushBackoff.delayMillis(failures))
        }
    }

    // A connection that dies in any way is just a reason to reconnect; only cancellation must get through.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun connectOnce(
        url: String,
        tls: TlsSettings,
        session: PushSession,
        onCommand: suspend (SatelliteCommand) -> Unit
    ): PushEnd? {
        val connection = connector.connect(url, tls) ?: return null
        return try {
            session.run(connection, onCommand)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PushEnd.Closed(subscribed = false)
        } finally {
            connection.close()
        }
    }

    private companion object {
        const val MAX_FAILURES = 100
    }
}
