package uk.co.aaronburt.satellite.reporter

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import uk.co.aaronburt.satellite.common.coroutines.ApplicationScope
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.model.UnlockFailure
import uk.co.aaronburt.satellite.mqtt.MqttClient

/** What the device admin receiver needs from the relay: somewhere to hand a wrong unlock attempt. */
fun interface UnlockAlerts {
    /** Queues [failure] to be reported. Safe to call from any thread, and returns at once. */
    fun report(failure: UnlockFailure)
}

/**
 * Tells Home Assistant about wrong unlock attempts, over the selected transport (MQTT, webhook or Home
 * Assistant). The attempts are heard by the device admin, so this is silent unless the user switched
 * device admin on. It also sends nothing while reporting itself is switched off.
 *
 * Delivery is one at a time, in order, with the same retry policy as the webhook
 * ([WebhookDeliveryPolicy]): at most 5 attempts, and nothing older than 5 minutes (an alarm that is
 * late is no use). The queue holds [MAX_QUEUED] attempts, dropping the oldest, and lives only in memory.
 */
@Singleton
class UnlockAlertRelay internal constructor(
    private val settingsRepository: SettingsRepository,
    private val senders: (Transport) -> UnlockAlertSender,
    appScope: CoroutineScope
) : UnlockAlerts {

    @Inject
    constructor(
        settingsRepository: SettingsRepository,
        mqttClient: MqttClient,
        webhookReporter: WebhookReporter,
        homeAssistantReporter: HomeAssistantReporter,
        @ApplicationContext context: Context,
        @ApplicationScope appScope: CoroutineScope
    ) : this(
        settingsRepository = settingsRepository,
        senders = Senders(
            mqtt = MqttUnlockAlertSender(mqttClient, settingsRepository),
            webhook = WebhookUnlockAlertSender(
                settingsRepository,
                webhookReporter.poster,
                DeviceInfoProvider(settingsRepository, context),
            ),
            homeAssistant = HomeAssistantUnlockAlertSender(settingsRepository, homeAssistantReporter.session),
        )::forTransport,
        appScope = appScope,
    )

    private class Senders(
        val mqtt: UnlockAlertSender,
        val webhook: UnlockAlertSender,
        val homeAssistant: UnlockAlertSender
    ) {
        fun forTransport(transport: Transport) = when (transport) {
            Transport.MQTT -> mqtt
            Transport.WEBHOOK -> webhook
            Transport.HOME_ASSISTANT -> homeAssistant
        }
    }

    /** Source of retry jitter in [0,1). Tests pin it. */
    internal var jitter: () -> Double = { Random.nextDouble() }
    internal var clock: () -> Long = { System.currentTimeMillis() }

    private val queue = Channel<UnlockFailure>(MAX_QUEUED, BufferOverflow.DROP_OLDEST)

    init {
        appScope.launch {
            for (failure in queue) deliver(failure)
        }
    }

    override fun report(failure: UnlockFailure) {
        queue.trySend(failure)
    }

    /** Sends [failure], retrying per the policy. Stops at once if the user switches reporting off meanwhile. */
    private suspend fun deliver(failure: UnlockFailure) {
        val startedAt = clock()
        var attempt = 1
        while (settingsRepository.reportingEnabled.first()) {
            val delivery = attemptOnce(failure)
            if (delivery !is Delivery.Retry || attempt >= WebhookDeliveryPolicy.MAX_ATTEMPTS) return
            attempt++
            delay(WebhookDeliveryPolicy.delayMillis(attempt, delivery.afterMillis, jitter()))
            if (clock() - startedAt > WebhookDeliveryPolicy.MAX_AGE_MILLIS) return
        }
    }

    // One attempt that cannot be sent must not stop the ones behind it, whatever went wrong with it.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun attemptOnce(failure: UnlockFailure): Delivery = try {
        senders(settingsRepository.transport.first()).send(failure)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Delivery.Dropped
    }

    companion object {
        const val MAX_QUEUED = 20
    }
}
