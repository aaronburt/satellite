package uk.co.aaronburt.satellite.discovery

import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import uk.co.aaronburt.satellite.model.CallEvent
import uk.co.aaronburt.satellite.model.LocationFix
import uk.co.aaronburt.satellite.model.UnlockFailure

/**
 * The payloads and replies of Home Assistant's mobile app integration, the "Native
 * App" API the official companion apps use. Registering once gives Home Assistant a
 * device, and every sensor registered through its webhook belongs to that device and
 * keeps its identity (and history) across restarts.
 *
 * Only read-only `sensor` and `binary_sensor` entities are reported: controls need
 * the MQTT transport, which is what lets Home Assistant send commands back.
 *
 * Pure functions only, so the whole protocol can be tested without a network.
 */
@Suppress("TooManyFunctions") // one small function per message of the protocol
object HomeAssistantMobileApp {

    /** Identifies this install and phone to Home Assistant when registering. */
    data class DeviceInfo(
        val deviceId: String,
        val deviceName: String,
        val appVersion: String,
        val manufacturer: String,
        val model: String,
        val osVersion: String
    )

    /** What Home Assistant returned for a registration. */
    data class Registration(val webhookId: String, val cloudhookUrl: String?)

    /** One entity's current value, ready to report. */
    data class Reading(val spec: EntitySpec, val value: String)

    /** Whether [spec] can be reported through the mobile app webhook. */
    fun supports(spec: EntitySpec): Boolean = HomeAssistantStateBuilder.supports(spec)

    /** The readings of every supported entity in [specs] that has a value in [states]. */
    fun readings(specs: List<EntitySpec>, states: Map<String, String>): List<Reading> =
        specs.filter(::supports).mapNotNull { spec ->
            states[spec.key]?.let { Reading(spec, it) }?.takeIf { stateOf(spec, it.value) != null }
        }

    // --- addresses ---

    private fun root(baseUrl: String) = baseUrl.trim().trimEnd('/').removeSuffix("/api").trimEnd('/')

    /** `POST` here, with the access token, to register. */
    fun registrationsUrl(baseUrl: String): String = root(baseUrl) + "/api/mobile_app/registrations"

    /** The webhook of a registration. It needs no token: knowing the id is the credential. */
    fun webhookUrl(baseUrl: String, webhookId: String): String = root(baseUrl) + "/api/webhook/" + webhookId

    // --- requests ---

    fun registrationBody(info: DeviceInfo): String = JSONObject().apply {
        put("device_id", info.deviceId)
        put("app_id", APP_ID)
        put("app_name", APP_NAME)
        put("app_version", info.appVersion)
        put("device_name", info.deviceName)
        put("manufacturer", info.manufacturer)
        put("model", info.model)
        put("os_name", "Android")
        put("os_version", info.osVersion)
        put("supports_encryption", false)
        // Tells Home Assistant this phone listens for pushed commands over its websocket (local push),
        // which is what makes it show up as a `notify` target. Without it nothing can be sent to the phone.
        put("app_data", appData())
    }.toString()

    /** Refreshes the device's name and versions after the app or the device name changed. */
    fun updateRegistrationBody(info: DeviceInfo): String = webhook(
        "update_registration",
        JSONObject().apply {
            put("app_version", info.appVersion)
            put("device_name", info.deviceName)
            put("manufacturer", info.manufacturer)
            put("model", info.model)
            put("os_version", info.osVersion)
            // A registration made before local push existed learns about it here.
            put("app_data", appData())
        },
    )

    /** The `event_type` fired when a requested location could not be read, so an automation can notice. */
    const val LOCATE_FAILED_EVENT = "satellite_locate_failed"

    /** Fires [LOCATE_FAILED_EVENT]; [reason] is the `locate_result` value (`permission_denied`, …). */
    fun locateFailedEventBody(info: DeviceInfo, reason: String): String =
        fireEvent(LOCATE_FAILED_EVENT, info) { put("reason", reason) }

    /** The `event_type` fired when "Lock phone" was pressed but could not lock the phone. */
    const val LOCK_FAILED_EVENT = "satellite_lock_failed"

    /** Fires [LOCK_FAILED_EVENT]; [reason] is the `lock_result` value (`not_admin`). */
    fun lockFailedEventBody(info: DeviceInfo, reason: String): String =
        fireEvent(LOCK_FAILED_EVENT, info) { put("reason", reason) }

    /** The `event_type` fired for each wrong unlock attempt on the phone, so an automation can raise the alarm. */
    const val UNLOCK_FAILED_EVENT = "satellite_unlock_failed"

    /** Fires [UNLOCK_FAILED_EVENT] with how many wrong attempts there have been and when this one happened. */
    fun unlockFailedEventBody(info: DeviceInfo, failure: UnlockFailure): String = fireEvent(UNLOCK_FAILED_EVENT, info) {
        put("failed_attempts", failure.failedAttempts)
        put("timestamp", failure.timestampMillis)
    }

    /** The `event_type` fired for each call in the phone's call log, so an automation can react to a missed call. */
    const val CALL_EVENT = "satellite_call"

    /** Fires [CALL_EVENT] with the call's fields (see [CallPayloadBuilder]). */
    fun callEventBody(info: DeviceInfo, call: CallEvent): String =
        fireEvent(CALL_EVENT, info) { CallPayloadBuilder.putCall(this, call) }

    private fun fireEvent(eventType: String, info: DeviceInfo, data: JSONObject.() -> Unit): String = webhook(
        "fire_event",
        JSONObject().apply {
            put("event_type", eventType)
            put(
                "event_data",
                JSONObject().apply {
                    put("device_id", info.deviceId)
                    put("device_name", info.deviceName)
                    data()
                },
            )
        },
    )

    private fun appData() = JSONObject().put("push_websocket_channel", true)

    /**
     * Where the phone is, for the device tracker Home Assistant keeps for it. Home Assistant wants
     * whole numbers for speed and bearing and refuses negative ones, and an accuracy whenever there is a
     * position: a fix without one is reported as unknown (0 would claim a perfect position).
     */
    fun updateLocationBody(fix: LocationFix): String = webhook(
        "update_location",
        JSONObject().apply {
            put("gps", JSONArray().put(fix.latitude).put(fix.longitude))
            put("gps_accuracy", (fix.accuracyMeters ?: UNKNOWN_ACCURACY_METERS).coerceAtLeast(0f).toDouble())
            fix.altitudeMeters?.let { put("altitude", it) }
            fix.verticalAccuracyMeters?.takeIf { it >= 0f }?.let { put("vertical_accuracy", it.roundToInt()) }
            fix.speedMetersPerSecond?.takeIf { it >= 0f }?.let { put("speed", it.roundToInt()) }
            fix.bearingDegrees?.takeIf { it >= 0f }?.let { put("course", it.roundToInt()) }
        },
    )

    /** Creates the entity in Home Assistant, with its current state. */
    fun registerSensorBody(reading: Reading): String {
        val spec = reading.spec
        val data = JSONObject().apply {
            put("type", spec.platform)
            put("unique_id", uniqueId(spec))
            put("name", spec.name)
            put("state", stateOf(spec, reading.value))
            // Enum sensors need their options declared, which this API cannot express; plain text works.
            spec.deviceClass?.takeIf { it != ENUM }?.let { put("device_class", it) }
            spec.unit?.let { put("unit_of_measurement", it) }
            spec.stateClass?.let { put("state_class", it) }
            spec.entityCategory?.let { put("entity_category", it) }
            spec.icon?.let { put("icon", it) }
        }
        return webhook("register_sensor", data)
    }

    /** All current states in one request. */
    fun updateStatesBody(readings: List<Reading>): String = webhook(
        "update_sensor_states",
        JSONArray().apply {
            readings.forEach { reading ->
                put(
                    JSONObject().apply {
                        put("type", reading.spec.platform)
                        put("unique_id", uniqueId(reading.spec))
                        put("state", stateOf(reading.spec, reading.value))
                        reading.spec.icon?.let { put("icon", it) }
                    },
                )
            }
        },
    )

    private fun webhook(type: String, data: Any) = JSONObject().put("type", type).put("data", data).toString()

    /** Stable for the life of the registration, so Home Assistant keeps one entity per sensor. */
    fun uniqueId(spec: EntitySpec): String = spec.key

    // --- replies ---

    /** The registration in Home Assistant's reply, or `null` if it carries no webhook id. */
    fun parseRegistration(body: String): Registration? = parseObject(body)?.let { json ->
        json.optString("webhook_id").takeIf { it.isNotBlank() }?.let { id ->
            Registration(id, json.optString("cloudhook_url").takeIf { it.isNotBlank() })
        }
    }

    /** What Home Assistant did with each state in an `update_sensor_states` request. */
    sealed interface UpdateOutcome {
        /** Every entity was updated. */
        data object Accepted : UpdateOutcome

        /** The webhook no longer exists (the integration entry was removed): register again. */
        data object RegistrationGone : UpdateOutcome

        /**
         * Some entities are unknown to Home Assistant ([notRegistered], to be registered) and/or
         * were refused for another reason ([rejected]).
         */
        data class Partial(val notRegistered: Set<String>, val rejected: Set<String>) : UpdateOutcome
    }

    /**
     * Reads the reply to an `update_sensor_states` request that came back with a success status.
     * An unknown webhook id is answered with an empty body, which is how a registration that
     * was deleted while Home Assistant was restarted shows up.
     */
    fun parseUpdate(body: String): UpdateOutcome {
        val json = parseObject(body) ?: return UpdateOutcome.RegistrationGone
        val notRegistered = mutableSetOf<String>()
        val rejected = mutableSetOf<String>()
        json.keys().forEach { uniqueId ->
            val result = json.optJSONObject(uniqueId) ?: return@forEach
            if (result.optBoolean("success", true)) return@forEach
            val code = result.optJSONObject("error")?.optString("code")
            if (code == NOT_REGISTERED) notRegistered += uniqueId else rejected += uniqueId
        }
        return if (notRegistered.isEmpty() && rejected.isEmpty()) {
            UpdateOutcome.Accepted
        } else {
            UpdateOutcome.Partial(notRegistered, rejected)
        }
    }

    private fun parseObject(body: String): JSONObject? = try {
        body.takeIf { it.isNotBlank() }?.let { JSONObject(it) }
    } catch (_: JSONException) {
        null
    }

    // --- values ---

    /**
     * The state Home Assistant should see: a boolean for binary sensors (telemetry reports ON/OFF),
     * a number for sensors with a unit or state class, text otherwise. `null` if it has no usable state.
     */
    internal fun stateOf(spec: EntitySpec, value: String): Any? = when {
        spec.platform == "binary_sensor" -> when (value.lowercase()) {
            "on", "true" -> true
            "off", "false" -> false
            else -> null
        }
        spec.unit != null || spec.stateClass != null -> number(value) ?: value.take(MAX_STATE_LENGTH)
        else -> value.take(MAX_STATE_LENGTH)
    }

    private fun number(value: String): Number? = value.trim().toDoubleOrNull()?.let { number ->
        if (number % 1.0 == 0.0 && kotlin.math.abs(number) < MAX_EXACT_INTEGER) number.toLong() else number
    }

    private const val APP_ID = "uk.co.aaronburt.satellite"
    private const val APP_NAME = "Satellite"
    private const val ENUM = "enum"
    private const val NOT_REGISTERED = "not_registered"
    private const val MAX_STATE_LENGTH = 255
    private const val UNKNOWN_ACCURACY_METERS = 100_000f
    private const val MAX_EXACT_INTEGER = 9.0e15
}
