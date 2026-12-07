package uk.co.aaronburt.satellite.reporter

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import uk.co.aaronburt.satellite.common.coroutines.ApplicationScope
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.model.CallEvent
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.mqtt.MqttClient

/** Where the call log monitor sends the calls it finds. */
fun interface CallEvents {
    /** Queues [call] to be reported. Safe to call from any thread, and returns at once. */
    fun report(call: CallEvent)
}

/**
 * Tells Home Assistant about each call over the selected transport (MQTT, webhook or Home Assistant).
 * It sends only what the call log monitor hands it, and that runs only while the user has the call log
 * switched on. See [EventQueue] for how delivery and retries work; the queue holds [MAX_QUEUED] calls.
 */
@Singleton
class CallEventRelay internal constructor(
    settingsRepository: SettingsRepository,
    senders: (Transport) -> EventSender<CallEvent>,
    appScope: CoroutineScope
) : CallEvents {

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
            mqtt = MqttCallSender(mqttClient, settingsRepository),
            webhook = WebhookCallSender(
                settingsRepository,
                webhookReporter.poster,
                DeviceInfoProvider(settingsRepository, context),
            ),
            homeAssistant = HomeAssistantCallSender(settingsRepository, homeAssistantReporter.session),
        )::forTransport,
        appScope = appScope,
    )

    private class Senders(
        val mqtt: EventSender<CallEvent>,
        val webhook: EventSender<CallEvent>,
        val homeAssistant: EventSender<CallEvent>
    ) {
        fun forTransport(transport: Transport) = when (transport) {
            Transport.MQTT -> mqtt
            Transport.WEBHOOK -> webhook
            Transport.HOME_ASSISTANT -> homeAssistant
        }
    }

    internal val queue = EventQueue(settingsRepository, senders, appScope, MAX_QUEUED)

    override fun report(call: CallEvent) = queue.offer(call)

    companion object {
        const val MAX_QUEUED = 50
    }
}
