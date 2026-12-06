package uk.co.aaronburt.satellite.findphone

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri

/** The alarm tone the user chose for their clock, looping. Falls back to the default alarm, then the ringtone. */
internal class MediaAlarmPlayer(private val context: Context) : AlarmPlayer {

    private var player: MediaPlayer? = null

    // Any failure to open or play the tone means "cannot ring", which the caller reports.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    @Synchronized
    override fun play(): Boolean {
        stop()
        val uri = tone() ?: return false
        return try {
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
            true
        } catch (e: Exception) {
            stop()
            false
        }
    }

    @Synchronized
    override fun stop() {
        player?.let {
            runCatching { it.stop() }
            it.release()
        }
        player = null
    }

    private fun tone(): Uri? = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
}
