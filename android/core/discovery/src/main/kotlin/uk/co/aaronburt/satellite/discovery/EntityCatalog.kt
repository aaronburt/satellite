package uk.co.aaronburt.satellite.discovery

import uk.co.aaronburt.satellite.model.CallLogSummary
import uk.co.aaronburt.satellite.model.CallType
import uk.co.aaronburt.satellite.model.LocateResult
import uk.co.aaronburt.satellite.model.LockResult

/**
 * The entities the satellite reports by default. Every entry here needs no
 * runtime permission. Permission-gated entities are added in a later pass.
 */
object EntityCatalog {

    /** Controllable entity keys, shared by the reporter and the command router. */
    const val CONTROL_VOLUME = "volume_media"
    const val CONTROL_MIC_MUTE = "mic_muted"
    const val CONTROL_REFRESH = "refresh_discovery"
    const val CONTROL_FIND_PHONE = "find_phone"
    const val CONTROL_LOCATE = "locate_phone"
    const val CONTROL_LOCK_PHONE = "lock_phone"

    /**
     * Not an entity: the opt-in for reporting phone calls. It is stored with the controls (so it follows
     * the same rules: off by default, and its sensors appear and disappear with it) and switched on from
     * the Permissions tab, where the call log permission is asked for.
     */
    const val FEATURE_CALL_LOG = "call_log"

    /** Key of the sensor that reports how the last refresh request went. */
    const val REFRESH_RESULT = "refresh_result"

    /** Companions of [CONTROL_LOCATE]: the last position, and how the last request went. */
    const val LOCATION = "location"
    const val LOCATE_RESULT = "locate_result"

    /** Companion of [CONTROL_LOCK_PHONE]: how the last lock request went. */
    const val LOCK_RESULT = "lock_result"

    /** Read-only entities, published unconditionally. */
    val entities: List<EntitySpec> = listOf(
        EntitySpec(
            key = "battery",
            platform = "sensor",
            name = "Battery",
            deviceClass = "battery",
            unit = "%",
            stateClass = "measurement",
            icon = "mdi:battery",
        ),
        EntitySpec(
            key = "charging",
            platform = "binary_sensor",
            name = "Charging",
            deviceClass = "battery_charging",
            icon = "mdi:battery-charging",
        ),
        EntitySpec(
            key = "charger_type",
            platform = "sensor",
            name = "Charger type",
            deviceClass = "enum",
            icon = "mdi:power-plug",
            options = listOf("none", "ac", "usb", "wireless", "dock"),
        ),
        EntitySpec(
            key = "battery_temperature",
            platform = "sensor",
            name = "Battery temperature",
            deviceClass = "temperature",
            unit = "°C",
            stateClass = "measurement",
            icon = "mdi:thermometer",
        ),
        EntitySpec(
            key = "power_save",
            platform = "binary_sensor",
            name = "Power save",
            deviceClass = "power",
            icon = "mdi:leaf",
        ),
        EntitySpec(
            key = "doze",
            platform = "binary_sensor",
            name = "Doze",
            icon = "mdi:sleep",
        ),
        EntitySpec(
            key = "interactive",
            platform = "binary_sensor",
            name = "Interactive",
            icon = "mdi:cellphone",
        ),
        EntitySpec(
            key = "app_version",
            platform = "sensor",
            name = "App version",
            icon = "mdi:cellphone-arrow-down",
        ),
        EntitySpec(
            key = "app_update",
            platform = "update",
            name = "App update",
            deviceClass = "firmware",
            icon = "mdi:update",
        ),
        EntitySpec(
            key = "update_status",
            platform = "sensor",
            name = "Update status",
            deviceClass = "enum",
            icon = "mdi:cloud-download",
            options = listOf("idle", "checking", "up_to_date", "downloading", "ready", "failed"),
        ),
        EntitySpec(
            key = "android_version",
            platform = "sensor",
            name = "Android version",
            icon = "mdi:android",
        ),
        EntitySpec(
            key = "last_boot",
            platform = "sensor",
            name = "Last boot",
            deviceClass = "timestamp",
            icon = "mdi:restart",
        ),
        EntitySpec(
            key = "network_transport",
            platform = "sensor",
            name = "Network transport",
            deviceClass = "enum",
            icon = "mdi:network",
            options = listOf("wifi", "cellular", "ethernet", "vpn", "none"),
        ),
        EntitySpec(
            key = "storage_free",
            platform = "sensor",
            name = "Storage free",
            deviceClass = "data_size",
            // Gigabytes, not bytes: 181390123008 B is unreadable. Home Assistant converts the display unit.
            unit = "GB",
            stateClass = "measurement",
            icon = "mdi:harddisk",
        ),
        EntitySpec(
            key = "ringer_mode",
            platform = "sensor",
            name = "Ringer mode",
            deviceClass = "enum",
            icon = "mdi:volume-high",
            options = listOf("normal", "vibrate", "silent"),
        ),
        EntitySpec(
            key = "wifi_ssid",
            platform = "sensor",
            name = "Wi-Fi network",
            icon = "mdi:wifi",
        ),
        EntitySpec(
            key = "carrier",
            platform = "sensor",
            name = "Carrier",
            icon = "mdi:sim",
        ),
    )

    /**
     * Controllable entities. **Off by default** — Home Assistant only learns
     * about these once the user opts in on the Entities screen, so the phone
     * cannot be remote-controlled out of the box.
     */
    val controlEntities: List<EntitySpec> = listOf(
        EntitySpec(
            key = CONTROL_VOLUME,
            platform = "number",
            name = "Media volume",
            unit = "%",
            icon = "mdi:volume-high",
            entityCategory = null,
            command = CommandSpec("volume", CommandSpec.Kind.NUMBER),
            min = 0,
            max = 100,
            step = 5,
        ),
        EntitySpec(
            key = CONTROL_MIC_MUTE,
            platform = "switch",
            name = "Microphone muted",
            icon = "mdi:microphone-off",
            entityCategory = null,
            command = CommandSpec("mute", CommandSpec.Kind.ON_OFF),
        ),
        EntitySpec(
            key = CONTROL_REFRESH,
            platform = "button",
            name = "Refresh discovery",
            icon = "mdi:refresh",
            entityCategory = "config",
            command = CommandSpec("refresh", CommandSpec.Kind.PRESS),
        ),
        EntitySpec(
            key = CONTROL_FIND_PHONE,
            platform = "switch",
            name = "Find my phone",
            icon = "mdi:phone-ring",
            entityCategory = null,
            command = CommandSpec("ring", CommandSpec.Kind.ON_OFF),
        ),
        EntitySpec(
            key = CONTROL_LOCATE,
            platform = "button",
            name = "Locate phone",
            icon = "mdi:crosshairs-gps",
            entityCategory = null,
            command = CommandSpec("locate", CommandSpec.Kind.PRESS),
        ),
        EntitySpec(
            key = CONTROL_LOCK_PHONE,
            platform = "button",
            name = "Lock phone",
            icon = "mdi:phone-lock",
            entityCategory = null,
            command = CommandSpec("lock", CommandSpec.Kind.PRESS),
        ),
    )

    /** Outcomes the [REFRESH_RESULT] sensor can report. */
    val refreshOutcomes: List<String> = listOf("ok", "partial", "failed")

    /**
     * Entities that exist only while the control they [EntitySpec.requires] is
     * enabled. Their state is published by the reporter, not read from the device.
     */
    val companionEntities: List<EntitySpec> = listOf(
        EntitySpec(
            key = REFRESH_RESULT,
            platform = "sensor",
            name = "Refresh result",
            deviceClass = "enum",
            icon = "mdi:refresh-circle",
            options = refreshOutcomes,
            requires = CONTROL_REFRESH,
        ),
        EntitySpec(
            key = LOCATION,
            platform = "device_tracker",
            name = "Location",
            icon = "mdi:cellphone-marker",
            entityCategory = null,
            requires = CONTROL_LOCATE,
            jsonAttributes = true,
        ),
        EntitySpec(
            key = LOCATE_RESULT,
            platform = "sensor",
            name = "Locate result",
            deviceClass = "enum",
            icon = "mdi:crosshairs-question",
            options = LocateResult.wireValues,
            requires = CONTROL_LOCATE,
        ),
        EntitySpec(
            key = LOCK_RESULT,
            platform = "sensor",
            name = "Lock result",
            deviceClass = "enum",
            icon = "mdi:lock-question",
            options = LockResult.wireValues,
            requires = CONTROL_LOCK_PHONE,
        ),
        EntitySpec(
            key = CallLogSummary.KEY_MISSED_CALLS,
            platform = "sensor",
            name = "Missed calls",
            icon = "mdi:phone-missed",
            entityCategory = null,
            stateClass = "measurement",
            requires = FEATURE_CALL_LOG,
        ),
        EntitySpec(
            key = CallLogSummary.KEY_LAST_CALL,
            platform = "sensor",
            name = "Last call",
            deviceClass = "enum",
            icon = "mdi:phone-log",
            entityCategory = null,
            options = CallType.wireValues + CallLogSummary.NONE,
            requires = FEATURE_CALL_LOG,
        ),
    )

    /**
     * Entities an earlier version published and this one no longer does. Their retained MQTT
     * discovery and state are cleared so Home Assistant drops them instead of keeping them stale.
     * `uptime` became `last_boot`.
     */
    val retiredSensorKeys: Set<String> = setOf("uptime")

    /** Everything the app knows how to expose. */
    val all: List<EntitySpec> = entities + controlEntities + companionEntities

    /** Whether [spec] belongs in discovery and state publishing for the enabled controls. */
    fun isExposed(spec: EntitySpec, enabledControls: Set<String>): Boolean = when {
        spec.isControl -> spec.key in enabledControls
        spec.requires != null -> spec.requires in enabledControls
        else -> true
    }

    /** Opt-in entities that are currently hidden from Home Assistant. */
    fun unexposedKeys(enabledControls: Set<String>): Set<String> = (controlEntities + companionEntities)
        .filterNot { isExposed(it, enabledControls) }
        .map { it.key }
        .toSet()

    /**
     * Keys whose state should be published right now: every read-only entity,
     * plus only those controls the user has enabled.
     */
    fun activeKeys(enabledControls: Set<String>): Set<String> =
        all.filter { isExposed(it, enabledControls) }.map { it.key }.toSet()
}
