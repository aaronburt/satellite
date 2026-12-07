package uk.co.aaronburt.satellite.discovery

import org.json.JSONObject
import uk.co.aaronburt.satellite.model.CallEvent

/**
 * The JSON sent to MQTT and to a webhook for each call in the phone's call log. A call shows up once it has
 * ended (that is when Android writes it), so `duration` is final.
 *
 * | field | |
 * | --- | --- |
 * | `id` | the call log's row id; rises with every call |
 * | `type` | `incoming`, `outgoing`, `missed`, `voicemail`, `rejected`, `blocked`, `answered_elsewhere` or `other` |
 * | `number` | the other party's number; empty for a private caller |
 * | `name` | the contact name the phone has for it; empty when it is not in the contacts |
 * | `duration` | seconds connected; 0 when the call never connected |
 * | `timestamp` | when the call started, Unix milliseconds |
 *
 * **MQTT** publishes those fields to [Topics.callEvent]; the device is in the topic.
 *
 * **Webhook** wraps them like a telemetry snapshot: the device fields at the top, `"event": "call"` where
 * telemetry has `state`, and the call's own fields beside it. `timestamp` is the call's, not the
 * time it was sent.
 */
object CallPayloadBuilder {

    /** The value of `event` in a webhook body that carries a call. */
    const val WEBHOOK_EVENT = "call"

    fun mqtt(call: CallEvent): String = JSONObject().also { putCall(it, call) }.toString()

    fun webhook(device: HomeAssistantMobileApp.DeviceInfo, call: CallEvent): String = JSONObject().apply {
        put("device_id", device.deviceId)
        put("device_name", device.deviceName)
        put("manufacturer", device.manufacturer)
        put("model", device.model)
        put("app_version", device.appVersion)
        put("android_version", device.osVersion)
        put("event", WEBHOOK_EVENT)
        putCall(this, call)
    }.toString()

    /** The call's own fields, shared by every transport. */
    internal fun putCall(target: JSONObject, call: CallEvent) {
        target.put("id", call.id)
        target.put("type", call.type.wire)
        target.put("number", call.number)
        target.put("name", call.name)
        target.put("duration", call.durationSeconds)
        target.put("timestamp", call.timestampMillis)
    }
}
