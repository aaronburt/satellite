package uk.co.aaronburt.satellite.reporter

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.deviceadmin.DeviceAdmin
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.discovery.Topics
import uk.co.aaronburt.satellite.findphone.FindPhone
import uk.co.aaronburt.satellite.model.LocateResult
import uk.co.aaronburt.satellite.model.LockResult
import uk.co.aaronburt.satellite.telemetry.AudioControls

/**
 * Turns parsed [SatelliteCommand]s into device changes.
 *
 * Commands are only accepted for controllable entities the user has explicitly
 * enabled; anything else is ignored. That makes "off by default" a real
 * guarantee rather than just a discovery-level one.
 *
 * A returned `true` means the command was *accepted*, not that the platform
 * applied it — some Android versions and OEM builds restrict audio changes, so
 * the caller republishes the observed state either way.
 */
@Singleton
class CommandRouter @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val audio: AudioControls,
    private val findPhone: FindPhone,
    private val deviceAdmin: DeviceAdmin
) {

    /** True while the "find my phone" alarm is sounding. */
    val ringing: StateFlow<Boolean> get() = findPhone.ringing

    suspend fun handle(topic: String, payload: String, topics: Topics): Boolean {
        val command = CommandParser.parse(topic, payload, topics) ?: return false
        return execute(command)
    }

    /** Applies [command], whichever way it arrived (MQTT or a push from Home Assistant). */
    suspend fun execute(command: SatelliteCommand): Boolean {
        val enabled = settingsRepository.enabledControls.first()

        return when (command) {
            is SatelliteCommand.SetVolume -> EntityCatalog.CONTROL_VOLUME in enabled && setVolume(command.percent)

            is SatelliteCommand.SetMicrophoneMuted ->
                EntityCatalog.CONTROL_MIC_MUTE in enabled && setMicrophoneMuted(command.muted)

            // Accepting is all the router does: the reporter owns the republish.
            SatelliteCommand.RefreshDiscovery -> EntityCatalog.CONTROL_REFRESH in enabled

            // Stopping needs the control too: it is what the user switched on, and what they can switch off.
            is SatelliteCommand.SetRinging -> EntityCatalog.CONTROL_FIND_PHONE in enabled && setRinging(command.ringing)

            // Accepting is all the router does: the caller owns the search and where its answer goes.
            SatelliteCommand.Locate -> EntityCatalog.CONTROL_LOCATE in enabled

            // Accepting is all the router does: the caller owns the lock and where its outcome is reported.
            SatelliteCommand.LockNow -> EntityCatalog.CONTROL_LOCK_PHONE in enabled
        }
    }

    private fun setVolume(percent: Int): Boolean {
        if (!audio.setMediaVolumePercent(percent)) Log.w(TAG, "Media volume command was refused by the platform")
        return true
    }

    private fun setMicrophoneMuted(muted: Boolean): Boolean {
        if (!audio.setMicrophoneMuted(muted)) {
            Log.w(
                TAG,
                "Microphone mute was not applied; the platform refused it " +
                    "(observed state differs from the request)",
            )
            audio.markMicrophoneMuteUnsupported()
        }
        return true
    }

    private fun setRinging(ringing: Boolean): Boolean {
        if (!ringing) {
            findPhone.stopRinging()
        } else if (!findPhone.startRinging()) {
            Log.w(TAG, "The phone could not start the alarm")
        }
        return true
    }

    /** Finds the phone, or `null` if a search is already running. */
    suspend fun locate(): LocateResult? = findPhone.locate()

    /** Locks the screen. [LockResult.NOT_ADMIN] if the user has not switched device admin on. */
    fun lockNow(): LockResult = deviceAdmin.lockNow()

    private companion object {
        const val TAG = "CommandRouter"
    }
}
