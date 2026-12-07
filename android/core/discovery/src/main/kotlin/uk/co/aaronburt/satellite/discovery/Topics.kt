package uk.co.aaronburt.satellite.discovery

/**
 * Topic layout for one satellite device.
 *
 * Base:       `satellite/<deviceId>`
 * Availability: `<base>/availability`        (online/offline, retained, LWT)
 * State:        `<base>/state/<key>`         (retained)
 * Commands:     `<base>/cmd/<action>`        (never retained)
 * Discovery:    `homeassistant/device/satellite_<deviceId>/config` (retained)
 * Notifications: `<base>/event/notification`   (one JSON event per notification, never retained)
 * Unlock alerts: `<base>/event/unlock_failed`   (one JSON event per wrong unlock attempt, never retained)
 * Calls:        `<base>/event/call`   (one JSON event per call in the call log, never retained)
 * HA birth:     `homeassistant/status`
 */
class Topics(private val deviceId: String) {

    val base: String = "satellite/$deviceId"

    val availability: String = "$base/availability"

    val discovery: String = "$DISCOVERY_PREFIX/device/satellite_$deviceId/config"

    fun state(key: String): String = "$base/state/$key"

    /** Where forwarded notifications are published: not retained, so nothing is replayed to a late subscriber. */
    val notificationEvent: String = "$base/event/notification"

    /** Where wrong unlock attempts are published: an alarm, never retained, so a late subscriber hears nothing old. */
    val unlockFailedEvent: String = "$base/event/unlock_failed"

    /** Where calls are published, one event per call once it has ended: never retained, like a notification. */
    val callEvent: String = "$base/event/call"

    val commandPrefix: String = "$base/$COMMAND_SEGMENT/"

    fun command(action: String): String = commandPrefix + action

    /** Matches every command topic for this device. */
    val commandWildcard: String = "$commandPrefix#"

    companion object {
        const val DISCOVERY_PREFIX = "homeassistant"
        const val BIRTH_TOPIC = "homeassistant/status"
        const val COMMAND_SEGMENT = "cmd"
    }
}
