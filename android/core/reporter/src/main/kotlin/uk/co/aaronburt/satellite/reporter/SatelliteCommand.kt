package uk.co.aaronburt.satellite.reporter

import uk.co.aaronburt.satellite.discovery.Topics

/** A command Home Assistant can send to this satellite. */
sealed interface SatelliteCommand {
    data class SetVolume(val percent: Int) : SatelliteCommand
    data class SetMicrophoneMuted(val muted: Boolean) : SatelliteCommand

    /** Republish discovery and state; the command a Home Assistant button sends. */
    data object RefreshDiscovery : SatelliteCommand

    /** Start or stop the "find my phone" alarm. */
    data class SetRinging(val ringing: Boolean) : SatelliteCommand

    /** Work out where the phone is and report it; the command a Home Assistant button sends. */
    data object Locate : SatelliteCommand

    /** Lock the screen now; the command a Home Assistant button sends. Needs device admin on the phone. */
    data object LockNow : SatelliteCommand
}

/**
 * Parses `<base>/cmd/<action>` messages. Pure and side-effect free so the
 * payload contract can be unit tested.
 */
object CommandParser {

    fun parse(topic: String, payload: String, topics: Topics): SatelliteCommand? {
        if (!topic.startsWith(topics.commandPrefix)) return null

        val action = topic.removePrefix(topics.commandPrefix).trim()
        val value = payload.trim()

        return when (action) {
            "volume" ->
                value
                    .toIntOrNull()
                    ?.takeIf { it in VOLUME_RANGE }
                    ?.let { SatelliteCommand.SetVolume(it) }

            "mute" -> onOff(value)?.let { SatelliteCommand.SetMicrophoneMuted(it) }

            "refresh" -> SatelliteCommand.RefreshDiscovery.takeIf { isPress(value) }

            "ring" -> onOff(value)?.let { SatelliteCommand.SetRinging(it) }

            "locate" -> SatelliteCommand.Locate.takeIf { isPress(value) }

            "lock" -> SatelliteCommand.LockNow.takeIf { isPress(value) }

            else -> null
        }
    }

    /** `ON` is true, `OFF` is false, anything else is not a switch payload. */
    private fun onOff(value: String): Boolean? = when (value.uppercase()) {
        "ON" -> true
        "OFF" -> false
        else -> null
    }

    private fun isPress(value: String) = value.uppercase() == "PRESS"

    private val VOLUME_RANGE = 0..100
}
