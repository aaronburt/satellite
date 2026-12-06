package uk.co.aaronburt.satellite.reporter

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.first
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.DeviceInfo
import uk.co.aaronburt.satellite.discovery.NotificationPayloadBuilder
import uk.co.aaronburt.satellite.discovery.Topics
import uk.co.aaronburt.satellite.model.ConnectionState
import uk.co.aaronburt.satellite.model.NotificationEvent
import uk.co.aaronburt.satellite.mqtt.MqttClient

/** What came of one attempt to send a notification. */
internal sealed interface Delivery {
    /** The destination has it. */
    data object Sent : Delivery

    /** Trying again later can help; [afterMillis] is how long the destination asked to wait, or 0. */
    data class Retry(val afterMillis: Long = 0) : Delivery

    /** Nowhere to send it, or the destination refused it for good. */
    data object Dropped : Delivery
}

/** Sends one notification event to one kind of destination. */
internal fun interface NotificationSender {
    suspend fun send(event: NotificationEvent): Delivery
}

/**
 * The HTTP outcome as a [Delivery]: success is sent, a transient failure retries, anything else is final.
 * `null` is how [MobileAppSession] reports success.
 */
internal fun PostResult?.toDelivery(): Delivery = when {
    this == null || ok -> Delivery.Sent
    retryable -> Delivery.Retry(retryAfterMillis)
    else -> Delivery.Dropped
}

/** Describes this phone the way every transport's envelope does. */
internal class DeviceInfoProvider(private val settingsRepository: SettingsRepository, private val context: Context) {

    suspend fun info() = DeviceInfo(
        deviceId = settingsRepository.deviceId(),
        deviceName = settingsRepository.deviceName(),
        appVersion = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "unknown",
        manufacturer = Build.MANUFACTURER ?: "unknown",
        model = Build.MODEL ?: "Android",
        osVersion = Build.VERSION.RELEASE ?: "unknown",
    )
}

/**
 * Publishes to `satellite/<device_id>/event/notification`, QoS 1, not retained: a notification is an
 * event, and a late subscriber must not be told about something that happened hours ago. While
 * the broker is unreachable it asks to retry, so a notification posted during a brief drop is not lost.
 */
internal class MqttNotificationSender(
    private val client: MqttClient,
    private val settingsRepository: SettingsRepository
) : NotificationSender {

    override suspend fun send(event: NotificationEvent): Delivery {
        if (client.connectionState.value !is ConnectionState.Connected) return Delivery.Retry()
        val topic = Topics(settingsRepository.deviceId()).notificationEvent
        val result = client.publish(
            topic = topic,
            payload = NotificationPayloadBuilder.mqtt(event),
            qos = 1,
            retain = false,
            expirySeconds = EXPIRY_SECONDS,
        )
        return if (result.isSuccess) Delivery.Sent else Delivery.Retry()
    }

    companion object {
        /** Matches [WebhookDeliveryPolicy.MAX_AGE_MILLIS]: the broker drops what is too old to matter. */
        const val EXPIRY_SECONDS = WebhookDeliveryPolicy.MAX_AGE_MILLIS / 1000
    }
}

/** POSTs the notification to the webhook, in the telemetry envelope, with the same token and TLS settings. */
internal class WebhookNotificationSender(
    private val settingsRepository: SettingsRepository,
    private val poster: JsonPoster,
    private val device: DeviceInfoProvider
) : NotificationSender {

    override suspend fun send(event: NotificationEvent): Delivery {
        val settings = settingsRepository.webhookSettings.first()?.takeIf { it.url.isNotBlank() }
            ?: return Delivery.Dropped
        return poster.post(
            settings.url,
            NotificationPayloadBuilder.webhook(device.info(), event),
            settings.bearerToken,
            settingsRepository.tlsSettings.first(),
        ).toDelivery()
    }
}

/** Reports through the mobile app registration: the app's sensor, then the `satellite_notification` event. */
internal class HomeAssistantNotificationSender(
    private val settingsRepository: SettingsRepository,
    private val session: MobileAppSession
) : NotificationSender {

    override suspend fun send(event: NotificationEvent): Delivery {
        val settings = settingsRepository.homeAssistantSettings.first()
            ?.takeIf { it.url.isNotBlank() && it.accessToken.isNotBlank() }
            ?: return Delivery.Dropped
        return session.deliver(settings, event).toDelivery()
    }
}
