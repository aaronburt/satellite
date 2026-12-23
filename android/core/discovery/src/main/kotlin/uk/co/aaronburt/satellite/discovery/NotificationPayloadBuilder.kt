package uk.co.aaronburt.satellite.discovery

import org.json.JSONObject
import uk.co.aaronburt.satellite.model.NotificationAction
import uk.co.aaronburt.satellite.model.NotificationEvent

/**
 * The JSON sent to MQTT and to a webhook for a forwarded notification.
 *
 * Both carry the same notification fields:
 *
 * | field | |
 * | --- | --- |
 * | `event_type` | `posted` or `removed` |
 * | `package` | application id, e.g. `com.whatsapp` |
 * | `app` | the app's label |
 * | `key` | the system's key for the notification; the same on post and removal |
 * | `posted_at` | when it was posted, Unix milliseconds |
 * | `title`, `text` | the content; only on `posted` |
 * | `sender`, `conversation`, `group`, `can_reply` | only on a `posted` chat message: who wrote it, which
 * conversation it is in (the group's name, or the sender), whether that has more than two people, and whether the
 * notification has a reply action |
 *
 * **MQTT** publishes those fields, plus `timestamp` (when the event happened, Unix milliseconds),
 * to [Topics.notificationEvent]. The device is already in the topic.
 *
 * **Webhook** wraps them like a telemetry snapshot: the same device fields and `timestamp` at the
 * top, `"event": "notification"` where telemetry has `state`, and the fields under `notification`.
 * Telemetry bodies have no `event`, so a receiver can tell the two apart by that key.
 */
object NotificationPayloadBuilder {

    /** The value of `event` in a webhook body that carries a notification. */
    const val WEBHOOK_EVENT = "notification"

    fun mqtt(event: NotificationEvent): String = fields(event).put("timestamp", event.timestampMillis).toString()

    fun webhook(device: HomeAssistantMobileApp.DeviceInfo, event: NotificationEvent): String = JSONObject().apply {
        put("device_id", device.deviceId)
        put("device_name", device.deviceName)
        put("manufacturer", device.manufacturer)
        put("model", device.model)
        put("app_version", device.appVersion)
        put("android_version", device.osVersion)
        put("timestamp", event.timestampMillis)
        put("event", WEBHOOK_EVENT)
        put("notification", fields(event))
    }.toString()

    /** The fields every transport shares. */
    internal fun fields(event: NotificationEvent): JSONObject = JSONObject().apply {
        put("event_type", event.action.wire)
        put("package", event.packageName)
        put("app", event.appName)
        put("key", event.key)
        put("posted_at", event.postedAtMillis)
        if (event.action == NotificationAction.POSTED) {
            put("title", event.title)
            put("text", event.text)
            putMessage(this, event)
        }
    }

    /** Adds the chat fields if [event] is a chat message. */
    internal fun putMessage(target: JSONObject, event: NotificationEvent) {
        val message = event.message ?: return
        target.put("sender", message.sender)
        target.put("conversation", message.conversation)
        target.put("group", message.group)
        target.put("can_reply", message.canReply)
    }
}
