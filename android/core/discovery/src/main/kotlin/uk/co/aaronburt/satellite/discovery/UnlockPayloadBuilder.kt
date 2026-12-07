package uk.co.aaronburt.satellite.discovery

import org.json.JSONObject
import uk.co.aaronburt.satellite.model.UnlockFailure

/**
 * The JSON sent to MQTT and to a webhook when someone types a wrong PIN, pattern or password on the
 * phone. It says that it happened and how many wrong tries there have been, never what was typed
 * (Android does not tell the app).
 *
 * | field | |
 * | --- | --- |
 * | `failed_attempts` | wrong tries since the last successful unlock, this one included |
 * | `timestamp` | when this one happened, Unix milliseconds |
 *
 * **MQTT** publishes those two fields to [Topics.unlockFailedEvent]; the device is in the topic.
 *
 * **Webhook** wraps them like a telemetry snapshot: the device fields and `timestamp` at the top,
 * `"event": "unlock_failed"` where telemetry has `state`, and `failed_attempts` beside it.
 */
object UnlockPayloadBuilder {

    /** The value of `event` in a webhook body that carries an unlock failure. */
    const val WEBHOOK_EVENT = "unlock_failed"

    fun mqtt(failure: UnlockFailure): String = JSONObject().apply {
        put("failed_attempts", failure.failedAttempts)
        put("timestamp", failure.timestampMillis)
    }.toString()

    fun webhook(device: HomeAssistantMobileApp.DeviceInfo, failure: UnlockFailure): String = JSONObject().apply {
        put("device_id", device.deviceId)
        put("device_name", device.deviceName)
        put("manufacturer", device.manufacturer)
        put("model", device.model)
        put("app_version", device.appVersion)
        put("android_version", device.osVersion)
        put("timestamp", failure.timestampMillis)
        put("event", WEBHOOK_EVENT)
        put("failed_attempts", failure.failedAttempts)
    }.toString()
}
