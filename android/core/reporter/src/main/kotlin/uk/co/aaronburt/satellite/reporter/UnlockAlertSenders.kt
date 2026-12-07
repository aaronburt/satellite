package uk.co.aaronburt.satellite.reporter

import kotlinx.coroutines.flow.first
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.discovery.Topics
import uk.co.aaronburt.satellite.discovery.UnlockPayloadBuilder
import uk.co.aaronburt.satellite.model.ConnectionState
import uk.co.aaronburt.satellite.model.UnlockFailure
import uk.co.aaronburt.satellite.mqtt.MqttClient

/** Sends one wrong unlock attempt to one kind of destination. */
internal fun interface UnlockAlertSender {
    suspend fun send(failure: UnlockFailure): Delivery
}

/**
 * Publishes to `satellite/<device_id>/event/unlock_failed`, QoS 1, not retained: an alarm is only worth
 * raising when it is new. While the broker is unreachable it asks to retry.
 */
internal class MqttUnlockAlertSender(
    private val client: MqttClient,
    private val settingsRepository: SettingsRepository
) : UnlockAlertSender {

    override suspend fun send(failure: UnlockFailure): Delivery {
        if (client.connectionState.value !is ConnectionState.Connected) return Delivery.Retry()
        val result = client.publish(
            topic = Topics(settingsRepository.deviceId()).unlockFailedEvent,
            payload = UnlockPayloadBuilder.mqtt(failure),
            qos = 1,
            retain = false,
            expirySeconds = MqttNotificationSender.EXPIRY_SECONDS,
        )
        return if (result.isSuccess) Delivery.Sent else Delivery.Retry()
    }
}

/** POSTs the attempt to the webhook, in the telemetry envelope, with the same token and TLS settings. */
internal class WebhookUnlockAlertSender(
    private val settingsRepository: SettingsRepository,
    private val poster: JsonPoster,
    private val device: DeviceInfoProvider
) : UnlockAlertSender {

    override suspend fun send(failure: UnlockFailure): Delivery {
        val settings = settingsRepository.webhookSettings.first()?.takeIf { it.url.isNotBlank() }
            ?: return Delivery.Dropped
        return poster.post(
            settings.url,
            UnlockPayloadBuilder.webhook(device.info(), failure),
            settings.bearerToken,
            settingsRepository.tlsSettings.first(),
        ).toDelivery()
    }
}

/** Fires the `satellite_unlock_failed` event through the mobile app registration. */
internal class HomeAssistantUnlockAlertSender(
    private val settingsRepository: SettingsRepository,
    private val session: MobileAppSession
) : UnlockAlertSender {

    override suspend fun send(failure: UnlockFailure): Delivery {
        val settings = settingsRepository.homeAssistantSettings.first()
            ?.takeIf { it.url.isNotBlank() && it.accessToken.isNotBlank() }
            ?: return Delivery.Dropped
        return session.deliver(settings, failure).toDelivery()
    }
}
