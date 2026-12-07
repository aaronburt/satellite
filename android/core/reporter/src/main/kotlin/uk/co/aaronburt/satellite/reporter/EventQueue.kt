package uk.co.aaronburt.satellite.reporter

import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.model.Transport

/** Sends one event to one kind of destination (MQTT, webhook or Home Assistant). */
internal fun interface EventSender<T> {
    suspend fun send(event: T): Delivery
}

/**
 * Delivers events one at a time, in order, over whichever transport is selected when each is sent, with the
 * same retry policy as the webhook ([WebhookDeliveryPolicy]): at most 5 attempts, and nothing older than
 * 5 minutes. Delivery stops at once while reporting is switched off. The queue holds [capacity] events,
 * dropping the oldest, and lives only in memory.
 */
internal class EventQueue<T : Any>(
    private val settingsRepository: SettingsRepository,
    private val senders: (Transport) -> EventSender<T>,
    appScope: CoroutineScope,
    capacity: Int
) {

    /** Source of retry jitter in [0,1). Tests pin it. */
    var jitter: () -> Double = { Random.nextDouble() }
    var clock: () -> Long = { System.currentTimeMillis() }

    private val queue = Channel<T>(capacity, BufferOverflow.DROP_OLDEST)

    init {
        appScope.launch {
            for (event in queue) deliver(event)
        }
    }

    /** Queues [event]. Safe to call from any thread, and returns at once. */
    fun offer(event: T) {
        queue.trySend(event)
    }

    private suspend fun deliver(event: T) {
        val startedAt = clock()
        var attempt = 1
        while (settingsRepository.reportingEnabled.first()) {
            val delivery = attemptOnce(event)
            if (delivery !is Delivery.Retry || attempt >= WebhookDeliveryPolicy.MAX_ATTEMPTS) return
            attempt++
            delay(WebhookDeliveryPolicy.delayMillis(attempt, delivery.afterMillis, jitter()))
            if (clock() - startedAt > WebhookDeliveryPolicy.MAX_AGE_MILLIS) return
        }
    }

    // One event that cannot be sent must not stop the ones behind it, whatever went wrong with it.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun attemptOnce(event: T): Delivery = try {
        senders(settingsRepository.transport.first()).send(event)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Delivery.Dropped
    }
}
