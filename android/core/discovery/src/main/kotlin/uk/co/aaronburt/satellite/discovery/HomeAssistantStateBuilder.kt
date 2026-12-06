package uk.co.aaronburt.satellite.discovery

import org.json.JSONArray
import org.json.JSONObject

/**
 * Addresses of the entities the first Android Home Assistant transport created through
 * `POST /api/states/<entity_id>`. They have no unique id, so they are not grouped under a device
 * and vanish when Home Assistant restarts. The mobile app transport ([HomeAssistantMobileApp])
 * replaced it, and removes these leftovers (`DELETE /api/states/<entity_id>`) so the new
 * entities can take their names.
 */
object HomeAssistantStateBuilder {

    private val supportedPlatforms = setOf("sensor", "binary_sensor")

    /** Whether [spec] is a read-only entity, the only kind either Home Assistant transport reports. */
    fun supports(spec: EntitySpec): Boolean = spec.platform in supportedPlatforms && !spec.isControl

    /** The `entity_id` of every entity the old transport could have created for [deviceName]. */
    fun legacyEntityIds(deviceName: String, specs: List<EntitySpec>): List<String> =
        specs.filter(::supports).map { entityId(deviceName, it) }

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
}
