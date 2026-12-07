package uk.co.aaronburt.satellite.reporter

import kotlinx.coroutines.flow.first
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.discovery.CallPayloadBuilder
import uk.co.aaronburt.satellite.discovery.Topics
import uk.co.aaronburt.satellite.model.CallEvent
import uk.co.aaronburt.satellite.model.ConnectionState
import uk.co.aaronburt.satellite.mqtt.MqttClient

/**
 * Publishes to `satellite/<device_id>/event/call`, QoS 1, not retained: a call is an event, and a late
 * subscriber must not be told about one that ended hours ago. While the broker is unreachable it asks to
 * retry, so a call that ends during a brief drop is not lost.
 */
internal class MqttCallSender(private val client: MqttClient, private val settingsRepository: SettingsRepository) :
    EventSender<CallEvent> {

    override suspend fun send(event: CallEvent): Delivery {
        if (client.connectionState.value !is ConnectionState.Connected) return Delivery.Retry()
        val result = client.publish(
            topic = Topics(settingsRepository.deviceId()).callEvent,
            payload = CallPayloadBuilder.mqtt(event),
            qos = 1,
            retain = false,
            expirySeconds = MqttNotificationSender.EXPIRY_SECONDS,
        )
        return if (result.isSuccess) Delivery.Sent else Delivery.Retry()
    }
}

/** POSTs the call to the webhook, in the telemetry envelope, with the same token and TLS settings. */
internal class WebhookCallSender(
    private val settingsRepository: SettingsRepository,
    private val poster: JsonPoster,
    private val device: DeviceInfoProvider
) : EventSender<CallEvent> {

    override suspend fun send(event: CallEvent): Delivery {
        val settings = settingsRepository.webhookSettings.first()?.takeIf { it.url.isNotBlank() }
            ?: return Delivery.Dropped
        return poster.post(
            settings.url,
            CallPayloadBuilder.webhook(device.info(), event),
            settings.bearerToken,
            settingsRepository.tlsSettings.first(),
        ).toDelivery()
    }
}

/** Fires the `satellite_call` event through the mobile app registration. */
internal class HomeAssistantCallSender(
    private val settingsRepository: SettingsRepository,
    private val session: MobileAppSession
) : EventSender<CallEvent> {

    override suspend fun send(event: CallEvent): Delivery {
        val settings = settingsRepository.homeAssistantSettings.first()
            ?.takeIf { it.url.isNotBlank() && it.accessToken.isNotBlank() }
            ?: return Delivery.Dropped
        return session.deliver(settings, event).toDelivery()
    }
}
