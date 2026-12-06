package uk.co.aaronburt.satellite.reporter

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.TlsSettings

@OptIn(ExperimentalCoroutinesApi::class)
class PushChannelTest {

    private val session = PushSession(accessToken = "llat", webhookId = "hook123")
    private val commands = mutableListOf<SatelliteCommand>()

    private suspend fun run(connection: FakePushConnection): PushEnd = session.run(connection) { commands += it }

    private fun FakePushConnection.sentTypes() = sent.map { JSONObject(it).getString("type") }

    // --- the conversation ---

    @Test
    fun `authenticates when asked, then subscribes once accepted`() = runTest {
        val connection = FakePushConnection()
        connection.say(FakePushConnection.AUTH_REQUIRED)
        connection.say(FakePushConnection.AUTH_OK)
        connection.hangUp()

        run(connection)

        assertEquals(listOf("auth", "mobile_app/push_notification_channel"), connection.sentTypes())
        assertEquals("llat", JSONObject(connection.sent[0]).getString("access_token"))
        assertEquals("hook123", JSONObject(connection.sent[1]).getString("webhook_id"))
    }

    @Test
    fun `sends nothing before Home Assistant speaks`() = runTest {
        val connection = FakePushConnection()
        connection.hangUp()

        run(connection)

        assertTrue(connection.sent.isEmpty())
    }

    @Test
    fun `a rejected token ends the session as unauthorised, without subscribing`() = runTest {
        val connection = FakePushConnection()
        connection.say(FakePushConnection.AUTH_REQUIRED)
        connection.say(FakePushConnection.AUTH_INVALID)

        assertEquals(PushEnd.Unauthorized, run(connection))
        assertEquals(listOf("auth"), connection.sentTypes())
    }

    @Test
    fun `a refused subscription ends the session as refused`() = runTest {
        val connection = FakePushConnection()
        connection.say(FakePushConnection.AUTH_OK)
        connection.say(FakePushConnection.REFUSED)

        assertEquals(PushEnd.Refused, run(connection))
    }

    @Test
    fun `a connection that ends after subscribing reports that it had worked`() = runTest {
        val connection = FakePushConnection()
        connection.say(FakePushConnection.AUTH_OK)
        connection.say(FakePushConnection.SUBSCRIBED)
        connection.hangUp()

        assertEquals(PushEnd.Closed(subscribed = true), run(connection))
    }

    @Test
    fun `a connection that ends before subscribing reports that it never worked`() = runTest {
        val connection = FakePushConnection()
        connection.say(FakePushConnection.AUTH_REQUIRED)
        connection.hangUp()

        assertEquals(PushEnd.Closed(subscribed = false), run(connection))
    }

    @Test
    fun `the answer to some other request is not the subscription`() = runTest {
        val connection = FakePushConnection()
        connection.say("""{"id":7,"type":"result","success":false}""")
        connection.hangUp()

        assertEquals(PushEnd.Closed(subscribed = false), run(connection))
    }

    // --- the pushes ---

    @Test
    fun `a push is confirmed, then run as a command`() = runTest {
        val connection = FakePushConnection()
        connection.say(FakePushConnection.push("ring_phone", confirmId = "abc"))
        connection.hangUp()

        run(connection)

        assertEquals(listOf<SatelliteCommand>(SatelliteCommand.SetRinging(true)), commands)
        val confirm = JSONObject(connection.sent.single())
        assertEquals("mobile_app/push_notification_confirm", confirm.getString("type"))
        assertEquals("abc", confirm.getString("confirm_id"))
        assertEquals("hook123", confirm.getString("webhook_id"))
    }

    @Test
    fun `each confirmation is a new request, which Home Assistant requires`() = runTest {
        val connection = FakePushConnection()
        connection.say(FakePushConnection.push("ring_phone", confirmId = "a"))
        connection.say(FakePushConnection.push("stop_ringing", confirmId = "b"))
        connection.say(FakePushConnection.push("request_location_update", confirmId = "c"))
        connection.hangUp()

        run(connection)

        val ids = connection.sent.map { JSONObject(it).getInt("id") }
        assertEquals("ids are unique and never reuse the subscription's", 3, ids.toSet().size)
        assertFalse(HomeAssistantPush.SUBSCRIPTION_ID in ids)
    }

    @Test
    fun `commands run in the order they arrived`() = runTest {
        val connection = FakePushConnection()
        listOf("ring_phone", "stop_ringing", "request_location_update").forEach {
            connection.say(FakePushConnection.push(it))
        }
        connection.hangUp()

        run(connection)

        assertEquals(
            listOf(SatelliteCommand.SetRinging(true), SatelliteCommand.SetRinging(false), SatelliteCommand.Locate),
            commands,
        )
    }

    @Test
    fun `a push is confirmed even when it is not a command, so Home Assistant keeps the channel`() = runTest {
        val connection = FakePushConnection()
        connection.say(FakePushConnection.push("Dinner is ready", confirmId = "x"))
        connection.hangUp()

        run(connection)

        assertTrue(commands.isEmpty())
        assertEquals(1, connection.sent.size)
    }

    @Test
    fun `a push with nothing to confirm is still carried out`() = runTest {
        val connection = FakePushConnection()
        connection.say(FakePushConnection.push("ring_phone", confirmId = null))
        connection.hangUp()

        run(connection)

        assertEquals(1, commands.size)
        assertTrue(connection.sent.isEmpty())
    }

    @Test
    fun `an event for some other subscription is not ours to obey`() = runTest {
        val connection = FakePushConnection()
        connection.say(FakePushConnection.push("ring_phone", id = 9))
        connection.hangUp()

        run(connection)

        assertTrue(commands.isEmpty())
        assertTrue(connection.sent.isEmpty())
    }

    @Test
    fun `the next push waits for the command before it to finish`() = runTest {
        val connection = FakePushConnection()
        val release = CompletableDeferred<Unit>()
        connection.say(FakePushConnection.push("ring_phone"))
        connection.say(FakePushConnection.push("stop_ringing"))
        connection.hangUp()

        val running = launch {
            session.run(connection) {
                commands += it
                if (it == SatelliteCommand.SetRinging(true)) release.await()
            }
        }
        runCurrent()
        assertEquals(listOf<SatelliteCommand>(SatelliteCommand.SetRinging(true)), commands)

        release.complete(Unit)
        runCurrent()
        running.join()

        assertEquals(2, commands.size)
    }

    // --- backoff ---

    @Test
    fun `reconnecting waits 2 s, then doubles, up to five minutes`() {
        assertEquals(0, PushBackoff.delayMillis(0))
        assertEquals(2_000, PushBackoff.delayMillis(1))
        assertEquals(4_000, PushBackoff.delayMillis(2))
        assertEquals(8_000, PushBackoff.delayMillis(3))
        assertEquals(PushBackoff.MAX_DELAY_MILLIS, PushBackoff.delayMillis(20))
        assertEquals(PushBackoff.MAX_DELAY_MILLIS, PushBackoff.delayMillis(Int.MAX_VALUE))
    }

    @Test
    fun `the delay never shrinks as failures mount`() {
        val delays = (0..40).map { PushBackoff.delayMillis(it) }

        assertEquals(delays.sorted(), delays)
    }

    // --- the listener ---

    private fun TestScope.listen(
        connector: FakePushConnector,
        onCommand: (SatelliteCommand) -> Unit = {
            commands += it
        }
    ) = backgroundScope.launch {
        PushListener(connector).listen("ws://ha/api/websocket", TlsSettings.NONE, "llat", "hook123") {
            onCommand(it)
        }
    }

    @Test
    fun `connects to the address it was given with the TLS settings it was given`() = runTest {
        val connector = FakePushConnector()

        listen(connector)
        runCurrent()

        assertEquals(listOf("ws://ha/api/websocket"), connector.urls)
        assertEquals(listOf(TlsSettings.NONE), connector.tlsSettings)
    }

    @Test
    fun `after a working connection drops it reconnects within seconds`() = runTest {
        val connector = FakePushConnector()
        listen(connector)
        runCurrent()
        connector.connections[0].run {
            say(FakePushConnection.AUTH_OK)
            say(FakePushConnection.SUBSCRIBED)
            runCurrent()
            hangUp()
        }
        runCurrent()
        assertEquals(1, connector.connections.size)

        advanceTimeBy(2_001)
        runCurrent()

        assertEquals(2, connector.connections.size)
    }

    @Test
    fun `a connection that never works is retried with growing delays`() = runTest {
        val connector = FakePushConnector()
        listen(connector)
        runCurrent()

        connector.connections[0].hangUp()
        advanceTimeBy(2_001)
        runCurrent()
        assertEquals(2, connector.connections.size)

        connector.connections[1].hangUp()
        advanceTimeBy(3_999)
        runCurrent()
        assertEquals("the second wait is 4 s, not 2 s", 2, connector.connections.size)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(3, connector.connections.size)
    }

    @Test
    fun `a connection that worked resets the delay, so one outage is not punished for good`() = runTest {
        val connector = FakePushConnector()
        listen(connector)
        runCurrent()
        connector.connections[0].hangUp()
        advanceTimeBy(2_001)
        runCurrent()
        connector.connections[1].hangUp()
        advanceTimeBy(4_001)
        runCurrent()
        assertEquals(3, connector.connections.size)

        connector.connections[2].run {
            say(FakePushConnection.AUTH_OK)
            say(FakePushConnection.SUBSCRIBED)
            runCurrent()
            hangUp()
        }
        runCurrent()
        advanceTimeBy(2_001)
        runCurrent()

        assertEquals(4, connector.connections.size)
    }

    @Test
    fun `a rejected token is retried only after the longest wait`() = runTest {
        val connector = FakePushConnector()
        listen(connector)
        runCurrent()
        connector.connections[0].run {
            say(FakePushConnection.AUTH_INVALID)
        }
        runCurrent()

        advanceTimeBy(PushBackoff.MAX_DELAY_MILLIS - 1)
        runCurrent()
        assertEquals(1, connector.connections.size)

        advanceTimeBy(2)
        runCurrent()
        assertEquals(2, connector.connections.size)
    }

    @Test
    fun `when no connection can be made at all it waits the longest time before trying again`() = runTest {
        val connector = FakePushConnector().apply { available = false }
        listen(connector)
        runCurrent()
        assertEquals(1, connector.urls.size)

        advanceTimeBy(PushBackoff.MAX_DELAY_MILLIS - 1)
        runCurrent()
        assertEquals(1, connector.urls.size)

        advanceTimeBy(2)
        runCurrent()
        assertEquals(2, connector.urls.size)
    }

    @Test
    fun `cancelling closes the connection`() = runTest {
        val connector = FakePushConnector()
        val job = listen(connector)
        runCurrent()
        val connection = connector.connections.single()

        job.cancel()
        runCurrent()

        assertTrue(connection.closed)
    }

    @Test
    fun `a command that fails ends only that connection, and it reconnects`() = runTest {
        val connector = FakePushConnector()
        listen(connector) { error("boom") }
        runCurrent()
        connector.connections[0].run {
            say(FakePushConnection.push("ring_phone"))
        }
        runCurrent()
        assertTrue(connector.connections[0].closed)

        advanceTimeBy(2_001)
        runCurrent()

        assertEquals(2, connector.connections.size)
    }
}
