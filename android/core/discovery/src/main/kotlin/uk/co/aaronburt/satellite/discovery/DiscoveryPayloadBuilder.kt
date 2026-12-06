package uk.co.aaronburt.satellite.discovery

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the Home Assistant MQTT **device discovery** payload (one message per
 * device, entities under `components`).
 *
 * Controllable entities ([EntitySpec.isControl]) are only included when they are
 * in [enabledControls] — they are opt-in — and so are entities that
 * [EntitySpec.requires] one. To un-expose one that Home Assistant
 * already knows about, Home Assistant's documented removal procedure is used:
 * first publish the component stub (`{ "platform": … }`), then publish the config
 * without it. [stubControls] drives the first half of that; it also takes the keys of
 * sensors an older version published and this one dropped.
 *
 * Topics are written out in full. Home Assistant 2026.10 rejects the whole
 * device payload when the `~` base-topic abbreviation sits at its root, so the
 * abbreviation is not used (found by HomeAssistantSmokeTest, issue #21).
 *
 * Reference: https://www.home-assistant.io/integrations/mqtt/#device-discovery-payload
 */
object DiscoveryPayloadBuilder {

    const val ORIGIN_NAME = "Satellite"
    const val SUPPORT_URL = "https://github.com/aaronburt/satellite"

    fun build(
        deviceId: String,
        deviceName: String,
        manufacturer: String,
        model: String,
        appVersion: String,
        androidVersion: String,
        specs: List<EntitySpec> = EntityCatalog.all,
        enabledControls: Set<String> = emptySet(),
        stubControls: Set<String> = emptySet()
    ): String {
        val topics = Topics(deviceId)

        val device = JSONObject().apply {
            put("identifiers", JSONArray().put("satellite_android_$deviceId"))
            put("name", deviceName)
            put("manufacturer", manufacturer)
            put("model", model)
            put("sw_version", appVersion)
            put("hw_version", androidVersion)
            put("configuration_url", SUPPORT_URL)
        }

        val origin = JSONObject().apply {
            put("name", ORIGIN_NAME)
            put("sw_version", appVersion)
            put("support_url", SUPPORT_URL)
        }

        val components = JSONObject().apply {
            specs.forEach { spec ->
                val stub = spec.key in stubControls
                if (!stub && !EntityCatalog.isExposed(spec, enabledControls)) return@forEach
                put(spec.key, component(spec, deviceId, topics, stub))
            }
            // A stubbed key the catalog no longer has is a sensor an older version published
            // (EntityCatalog.retiredSensorKeys): the stub makes Home Assistant remove it.
            stubControls.filter { !has(it) }.forEach { put(it, JSONObject().put("platform", "sensor")) }
        }

        return JSONObject().apply {
            put("device", device)
            put("origin", origin)
            put("availability_topic", topics.availability)
            put("qos", 1)
            put("components", components)
        }.toString()
    }

    private fun component(spec: EntitySpec, deviceId: String, topics: Topics, stub: Boolean): JSONObject {
        if (stub) {
            return JSONObject().put("platform", spec.platform)
        }

        return JSONObject().apply {
            put("platform", spec.platform)
            put("unique_id", "${deviceId}_${spec.key}")
            put("name", spec.name)
            when {
                // A tracker's position arrives as a JSON object of attributes, not as a state.
                spec.jsonAttributes -> put("json_attributes_topic", topics.state(spec.key))
                // Home Assistant rejects a state topic on a button.
                spec.command?.kind != CommandSpec.Kind.PRESS -> put("state_topic", topics.state(spec.key))
            }
            spec.command?.let { put("command_topic", topics.command(it.action)) }
            spec.deviceClass?.let { put("device_class", it) }
            spec.unit?.let { put("unit_of_measurement", it) }
            spec.stateClass?.let { put("state_class", it) }
            spec.entityCategory?.let { put("entity_category", it) }
            spec.icon?.let { put("icon", it) }
            spec.min?.let { put("min", it) }
            spec.max?.let { put("max", it) }
            spec.step?.let { put("step", it) }
            spec.options?.let { options ->
                put("options", JSONArray().apply { options.forEach { put(it) } })
            }
        }
    }
}
