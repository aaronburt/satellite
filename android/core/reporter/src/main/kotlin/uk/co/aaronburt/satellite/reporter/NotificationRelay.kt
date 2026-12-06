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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import uk.co.aaronburt.satellite.common.coroutines.ApplicationScope
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.model.NotificationDeduplicator
import uk.co.aaronburt.satellite.model.NotificationEvent
import uk.co.aaronburt.satellite.model.NotificationFilter
import uk.co.aaronburt.satellite.model.NotificationSettings
import uk.co.aaronburt.satellite.model.NotificationVerdict
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.mqtt.MqttClient

/** What the notification listener needs from the relay: which apps to read, and somewhere to send events. */
interface NotificationIntake {
    /** True if a notification from [packageName] could be forwarded, so the listener should read it. */
    fun wants(packageName: String): Boolean

    /** Filters, deduplicates and queues [event]. Safe to call from any thread. */
    fun submit(event: NotificationEvent): NotificationRelay.Outcome
}

/**
 * Takes the notifications the system's notification listener sees and forwards the ones the user
 * asked for over the selected transport (MQTT, webhook or Home Assistant).
 *
 * Nothing is sent unless forwarding is switched on, reporting itself is on, and the app was picked:
 * [wants] lets the listener skip everything else before it reads a notification's content.
 * What passes is filtered (ongoing and group-summary notifications are noise), deduplicated, and
 * queued. Delivery is one at a time, in order, so a notification and its removal cannot overtake each
 * other, with the same retry policy as the webhook ([WebhookDeliveryPolicy]): at most 5 attempts, and
 * nothing older than 5 minutes. The queue holds [MAX_QUEUED] events, dropping the oldest, and lives
 * only in memory: nothing about a notification is written to disk.
 */
@Singleton
class NotificationRelay internal constructor(
    private val settingsRepository: SettingsRepository,
    private val senders: (Transport) -> NotificationSender,
    private val ownPackage: String,
    appScope: CoroutineScope
) : NotificationIntake {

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
            mqtt = MqttNotificationSender(mqttClient, settingsRepository),
            webhook = WebhookNotificationSender(
                settingsRepository,
                webhookReporter.poster,
                DeviceInfoProvider(settingsRepository, context),
            ),
            homeAssistant = HomeAssistantNotificationSender(settingsRepository, homeAssistantReporter.session),
        )::forTransport,
        ownPackage = context.packageName,
        appScope = appScope,
    )

    private class Senders(
        val mqtt: NotificationSender,
        val webhook: NotificationSender,
        val homeAssistant: NotificationSender
    ) {
        fun forTransport(transport: Transport) = when (transport) {
            Transport.MQTT -> mqtt
            Transport.WEBHOOK -> webhook
            Transport.HOME_ASSISTANT -> homeAssistant
        }
    }

    /** What [submit] did with an event. Only [QUEUED] sends anything. */
    enum class Outcome {
        QUEUED,
        DISABLED,
        NOT_SELECTED,
        OWN_APP,
        ONGOING,
        GROUP_SUMMARY,
        EMPTY,

        /** A repeat of one just sent, or the removal of a notification that was never sent. */
        DUPLICATE
    }

    /** Source of retry jitter in [0,1). Tests pin it. */
    internal var jitter: () -> Double = { Random.nextDouble() }
    internal var clock: () -> Long = { System.currentTimeMillis() }

    private val deduplicator = NotificationDeduplicator()

    /** The user's choice, forced off while reporting is switched off. */
    private val settings: StateFlow<NotificationSettings> = combine(
        settingsRepository.notificationSettings,
        settingsRepository.reportingEnabled,
    ) { notifications, reporting -> if (reporting) notifications else NotificationSettings() }
        .stateIn(appScope, SharingStarted.Eagerly, NotificationSettings())

    private val queue = Channel<NotificationEvent>(MAX_QUEUED, BufferOverflow.DROP_OLDEST)

    init {
        appScope.launch {
            for (event in queue) deliver(event)
        }
    }

    override fun wants(packageName: String): Boolean = packageName != ownPackage && settings.value.forwards(packageName)

    override fun submit(event: NotificationEvent): Outcome {
        val verdict = NotificationFilter.evaluate(event, settings.value, ownPackage)
        val rejected = when (verdict) {
            NotificationVerdict.FORWARD -> null
            NotificationVerdict.DISABLED -> Outcome.DISABLED
            NotificationVerdict.NOT_SELECTED -> Outcome.NOT_SELECTED
            NotificationVerdict.OWN_APP -> Outcome.OWN_APP
            NotificationVerdict.ONGOING -> Outcome.ONGOING
            NotificationVerdict.GROUP_SUMMARY -> Outcome.GROUP_SUMMARY
            NotificationVerdict.EMPTY -> Outcome.EMPTY
        }
        if (rejected != null) return rejected
        if (!deduplicator.shouldForward(event)) return Outcome.DUPLICATE
        queue.trySend(event)
        return Outcome.QUEUED
    }

    /** Sends [event], retrying per the policy. Stops at once if the user switches forwarding off meanwhile. */
    private suspend fun deliver(event: NotificationEvent) {
        val startedAt = clock()
        var attempt = 1
        while (settings.value.forwards(event.packageName)) {
            val delivery = attemptOnce(event)
            if (delivery !is Delivery.Retry || attempt >= WebhookDeliveryPolicy.MAX_ATTEMPTS) return
            attempt++
            delay(WebhookDeliveryPolicy.delayMillis(attempt, delivery.afterMillis, jitter()))
            if (clock() - startedAt > WebhookDeliveryPolicy.MAX_AGE_MILLIS) return
        }
    }

    // One notification that cannot be sent must not stop the ones behind it, whatever went wrong with it.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun attemptOnce(event: NotificationEvent): Delivery = try {
        senders(settingsRepository.transport.first()).send(event)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Delivery.Dropped
    }

    companion object {
        const val MAX_QUEUED = 50
    }
}
