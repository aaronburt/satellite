package uk.co.aaronburt.satellite.discovery

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.DeviceInfo
import uk.co.aaronburt.satellite.model.NotificationAction
import uk.co.aaronburt.satellite.model.NotificationEvent

/**
 * Forwarded notifications as Home Assistant's mobile app integration wants them. Two things are
 * sent for a posted notification:
 *
 * - a **sensor per app**, "<app> notification", whose state is the latest title (or text) and whose
 *   attributes are the whole notification. Created the first time the app posts something, so
 *   only apps the user picked ever appear, and it keeps its history and name like any entity.
 * - a **`satellite_notification` event**, which is what automations should trigger on: a sensor
 *   that is set to the same text twice does not change, an event always fires. A removal sends
 *   only the event, since "the last notification" does not stop being the last one when it is dismissed.
 *
 * Pure functions only, like [HomeAssistantMobileApp], which defines the request shapes.
 */
object HomeAssistantNotifications {

    /** The `event_type` of the Home Assistant event. */
    const val EVENT_TYPE = "satellite_notification"

    private const val MAX_STATE_LENGTH = 255
    private const val ICON = "mdi:bell-outline"

    /** The sensor's unique id: stable per app, safe in an entity id. */
    fun sensorId(packageName: String): String =
        "notification_" + packageName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_')

    /** What the sensor shows: the title, or the text of a notification without one. */
    internal fun stateOf(event: NotificationEvent): String =
        event.title.ifBlank { event.text }.trim().take(MAX_STATE_LENGTH)

    private fun attributes(event: NotificationEvent) = JSONObject().apply {
        put("package", event.packageName)
        put("app", event.appName)
        put("title", event.title)
        put("text", event.text)
        put("key", event.key)
        put("posted_at", event.postedAtMillis)
    }

    /** Creates the app's sensor, already holding [event]. */
    fun registerSensorBody(event: NotificationEvent): String = webhook(
        "register_sensor",
        JSONObject().apply {
            put("type", "sensor")
            put("unique_id", sensorId(event.packageName))
            put("name", "${event.appName} notification")
            put("state", stateOf(event))
            put("icon", ICON)
            put("attributes", attributes(event))
        },
    )

    /** Sets the app's sensor to [event]. Answered with `not_registered` the first time. */
    fun updateSensorBody(event: NotificationEvent): String = webhook(
        "update_sensor_states",
        JSONArray().put(
            JSONObject().apply {
                put("type", "sensor")
                put("unique_id", sensorId(event.packageName))
                put("state", stateOf(event))
                put("icon", ICON)
                put("attributes", attributes(event))
            },
        ),
    )

    /** Fires the event. `action` is `posted` or `removed`; a removal has no title or text. */
    fun fireEventBody(device: DeviceInfo, event: NotificationEvent): String = webhook(
        "fire_event",
        JSONObject().apply {
            put("event_type", EVENT_TYPE)
            put(
                "event_data",
                JSONObject().apply {
                    put("action", event.action.wire)
                    put("device_id", device.deviceId)
                    put("device_name", device.deviceName)
                    put("package", event.packageName)
                    put("app", event.appName)
                    put("key", event.key)
                    put("posted_at", event.postedAtMillis)
                    put("timestamp", event.timestampMillis)
                    if (event.action == NotificationAction.POSTED) {
                        put("title", event.title)
                        put("text", event.text)
                        NotificationPayloadBuilder.putMessage(this, event)
                    }
                },
            )
        },
    )

    private fun webhook(type: String, data: Any) = JSONObject().put("type", type).put("data", data).toString()
}
