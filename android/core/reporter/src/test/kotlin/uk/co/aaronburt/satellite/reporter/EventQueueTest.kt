package uk.co.aaronburt.satellite.reporter

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.settle

/** The queue behind the call events: delivery, ordering and retries, against recording fakes. */
class EventQueueTest {

    /** Any event will do: the queue does not look inside it. */
    private data class Ping(val n: Int)

    private val settings = FakeSettingsRepository()

    private class RecordingSender(var results: MutableList<Delivery> = mutableListOf()) : EventSender<Ping> {
        val sent = mutableListOf<Ping>()
        var failWith: Exception? = null

        override suspend fun send(failure: Ping): Delivery {
            sent += failure
            failWith?.let { throw it }
            return results.removeFirstOrNull() ?: Delivery.Sent
        }
    }

    private val mqtt = RecordingSender()
    private val webhook = RecordingSender()
    private val homeAssistant = RecordingSender()

    private fun TestScope.relay(): EventQueue<Ping> = EventQueue(
        settingsRepository = settings,
        senders = {
            when (it) {
                Transport.MQTT -> mqtt
                Transport.WEBHOOK -> webhook
                Transport.HOME_ASSISTANT -> homeAssistant
            }
        },
        appScope = backgroundScope,
        capacity = CAPACITY,
    ).also {
        it.jitter = { 0.0 }
        it.clock = { testScheduler.currentTime + EPOCH }
        settle()
    }

    private fun event(count: Int) = Ping(count)

    // --- what is sent where ---

    @Test
    fun `an event goes to the selected transport only`() = runTest {
        val relay = relay()

        relay.offer(event(1))
        settle()
        assertEquals(listOf(event(1)), mqtt.sent)

        settings.transportState.value = Transport.WEBHOOK
        relay.offer(event(2))
        settle()
        settings.transportState.value = Transport.HOME_ASSISTANT
        relay.offer(event(3))
        settle()

        assertEquals(listOf(event(2)), webhook.sent)
        assertEquals(listOf(event(3)), homeAssistant.sent)
        assertEquals(1, mqtt.sent.size)
    }

    @Test
    fun `nothing is sent while reporting is switched off`() = runTest {
        settings.reportingState.value = false
        val relay = relay()

        relay.offer(event(1))
        settle(60_000)

        assertTrue(mqtt.sent.isEmpty())
    }

    @Test
    fun `events are sent in the order they happened`() = runTest {
        val relay = relay()

        (1..4).forEach { relay.offer(event(it)) }
        settle()

        assertEquals((1..4).map { event(it) }, mqtt.sent)
    }

    // --- retries ---

    @Test
    fun `a transient failure is retried with the original event until it works`() = runTest {
        mqtt.results = mutableListOf(Delivery.Retry(), Delivery.Retry())
        val relay = relay()

        relay.offer(event(1))
        settle(500)
        assertEquals("first try", 1, mqtt.sent.size)
        settle(1_000)
        assertEquals(2, mqtt.sent.size)
        settle(2_000)
        assertEquals(3, mqtt.sent.size)
        settle(60_000)
        assertEquals("sent, so no more tries", 3, mqtt.sent.size)
        assertTrue(mqtt.sent.all { it == event(1) })
    }

    @Test
    fun `it gives up after five tries`() = runTest {
        mqtt.results = MutableList(20) { Delivery.Retry() }
        val relay = relay()

        relay.offer(event(1))
        settle(10 * 60_000L)

        assertEquals(WebhookDeliveryPolicy.MAX_ATTEMPTS, mqtt.sent.size)
    }

    @Test
    fun `a refusal is final`() = runTest {
        mqtt.results = mutableListOf(Delivery.Dropped)
        val relay = relay()

        relay.offer(event(1))
        settle(10 * 60_000L)

        assertEquals(1, mqtt.sent.size)
    }

    @Test
    fun `an alarm too old to matter is not retried`() = runTest {
        mqtt.results = MutableList(5) { Delivery.Retry(afterMillis = 4 * 60_000L) }
        val relay = relay()

        relay.offer(event(1))
        settle(10 * 60_000L)

        assertEquals("one retry after 4 minutes, then past the 5 minute limit", 2, mqtt.sent.size)
    }

    @Test
    fun `switching reporting off stops a retry in progress`() = runTest {
        mqtt.results = MutableList(5) { Delivery.Retry() }
        val relay = relay()
        relay.offer(event(1))
        settle(500)

        settings.reportingState.value = false
        settle(60_000)

        assertEquals(1, mqtt.sent.size)
    }

    @Test
    fun `an event that fails does not stop the ones behind it`() = runTest {
        mqtt.failWith = IllegalStateException("boom")
        val relay = relay()
        relay.offer(event(1))
        settle()

        mqtt.failWith = null
        relay.offer(event(2))
        settle()

        assertEquals(listOf(event(1), event(2)), mqtt.sent)
    }

    @Test
    fun `a long burst keeps the newest events and drops the oldest`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val delivered = mutableListOf<Int>()
        val relay = EventQueue<Ping>(
            settingsRepository = settings,
            senders = {
                EventSender { failure ->
                    gate.await()
                    delivered += failure.n
                    Delivery.Sent
                }
            },
            appScope = backgroundScope,
            capacity = CAPACITY,
        )
        settle()

        relay.offer(event(0))
        settle() // the first is now in flight
        (1..49).forEach { relay.offer(event(it)) }
        gate.complete(Unit)
        settle()

        assertEquals(0, delivered.first())
        assertEquals(49, delivered.last())
        assertEquals(1 + CAPACITY, delivered.size)
    }

    private companion object {
        const val EPOCH = 1_800_000_000_000L
        const val CAPACITY = 20
    }
}
