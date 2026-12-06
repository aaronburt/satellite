package uk.co.aaronburt.satellite.discovery

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the calls for Home Assistant's REST API (`POST /api/states/<entity_id>`),
 * one per reported entity.
 *
 * Only read-only `sensor` and `binary_sensor` entities are sent: the REST API can
 * set a state but cannot make Home Assistant send commands back, so controls
 * (volume, mute, refresh) and `update` entities need the MQTT transport.
 */
object HomeAssistantStateBuilder {

    /** One `POST /api/states/[entityId]` call. */
    data class StatePost(val entityId: String, val body: String)

    private val supportedPlatforms = setOf("sensor", "binary_sensor")
    private const val MAX_STATE_LENGTH = 255

    /** Whether [spec] can be reported through the REST API. */
    fun supports(spec: EntitySpec): Boolean = spec.platform in supportedPlatforms && !spec.isControl

    /**
     * @param states raw values by [EntitySpec.key]; keys without a value, or
     * that are not [supports]ed, produce no call.
     */
    fun build(
        deviceId: String,
        deviceName: String,
        specs: List<EntitySpec>,
        states: Map<String, String>
    ): List<StatePost> = specs.filter(::supports).mapNotNull { spec ->
        val value = states[spec.key] ?: return@mapNotNull null
        StatePost(entityId(deviceName, spec), body(deviceId, deviceName, spec, value))
    }

    /**
     * The endpoint for [entityId] under the instance at [baseUrl]. A trailing
     * slash or `/api` on the base URL, both easy to paste by accident, are ignored.
     */
    fun statesUrl(baseUrl: String, entityId: String): String =
        baseUrl.trim().trimEnd('/').removeSuffix("/api").trimEnd('/') + "/api/states/" + entityId

    /** `sensor.pixel_8_battery`: the platform, the slugged device name and the entity key. */
    fun entityId(deviceName: String, spec: EntitySpec): String = "${spec.platform}.${slug(deviceName)}_${spec.key}"

    /** Lower-case ASCII with single underscores, as Home Assistant requires for object ids. */
    fun slug(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "satellite" }

    private fun body(deviceId: String, deviceName: String, spec: EntitySpec, value: String): String {
        val attributes = JSONObject().apply {
            put("friendly_name", "$deviceName ${spec.name}")
            put("satellite_device_id", deviceId)
            spec.unit?.let { put("unit_of_measurement", it) }
            spec.deviceClass?.let { put("device_class", it) }
            spec.stateClass?.let { put("state_class", it) }
            spec.icon?.let { put("icon", it) }
            spec.options?.let { put("options", JSONArray(it)) }
        }
        return JSONObject().apply {
            put("state", state(spec, value))
            put("attributes", attributes)
        }.toString()
    }

    // Telemetry reports binary sensors as ON/OFF; Home Assistant's own states are lower case.
    private fun state(spec: EntitySpec, value: String): String =
        (if (spec.platform == "binary_sensor") value.lowercase() else value).take(MAX_STATE_LENGTH)
}
