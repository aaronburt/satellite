package uk.co.aaronburt.satellite.findphone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.core.app.NotificationCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Plays the alarm tone, looping, on the alarm stream. */
internal interface AlarmPlayer {
    fun play(): Boolean

    fun stop()
}

/**
 * The phone's alarm, as loud as it goes. Plays on the **alarm** stream, which the ringer's silent and
 * vibrate modes do not touch, at full volume, and puts the volume back afterwards. If the user has
 * granted Do Not Disturb access it also lifts Do Not Disturb while ringing (the alarm stream is still
 * muted by "total silence") and restores it. A notification with a **Stop** button stays up while it
 * rings, so whoever finds the phone can silence it without unlocking it.
 */
@Singleton
class AndroidAlarmSound internal constructor(private val context: Context, private val player: AlarmPlayer) :
    AlarmSound {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context, MediaAlarmPlayer(context))

    /** What [start] changed, so [stop] can put it back. */
    private class Saved(val alarmVolume: Int, val interruptionFilter: Int?)

    private var saved: Saved? = null
    private var focus: AudioFocusRequest? = null

    @Synchronized
    override fun start(): Boolean {
        if (saved != null) return true
        val audio = context.getSystemService(AudioManager::class.java) ?: return false

        saved = Saved(audio.getStreamVolume(AudioManager.STREAM_ALARM), liftDoNotDisturb())
        audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        requestFocus(audio)

        if (!player.play()) {
            restore()
            return false
        }
        showNotification()
        return true
    }

    @Synchronized
    override fun stop() {
        player.stop()
        restore()
    }

    private fun restore() {
        val before = saved ?: return
        saved = null
        context.getSystemService(AudioManager::class.java)?.let { audio ->
            audio.setStreamVolume(AudioManager.STREAM_ALARM, before.alarmVolume, 0)
            focus?.let(audio::abandonAudioFocusRequest)
        }
        focus = null
        before.interruptionFilter?.let { setFilter(it) }
        notificationManager()?.cancel(NOTIFICATION_ID)
    }

    /** Switches Do Not Disturb off if it is on and the user allowed it; returns the filter to restore, or `null`. */
    private fun liftDoNotDisturb(): Int? {
        val manager = notificationManager() ?: return null
        if (!manager.isNotificationPolicyAccessGranted) return null
        val current = manager.currentInterruptionFilter
        if (current == NotificationManager.INTERRUPTION_FILTER_ALL ||
            current == NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        ) {
            return null
        }
        return current.takeIf { setFilter(NotificationManager.INTERRUPTION_FILTER_ALL) }
    }

    private fun setFilter(filter: Int): Boolean = try {
        notificationManager()?.setInterruptionFilter(filter)
        true
    } catch (_: SecurityException) {
        false // access was revoked while ringing: nothing left to restore
    }

    private fun requestFocus(audio: AudioManager) {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .build()
        if (audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = request
    }

    private fun showNotification() {
        val manager = notificationManager() ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.find_phone_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = context.getString(R.string.find_phone_channel_description) },
        )
        val stop = PendingIntent.getBroadcast(
            context,
            0,
            Intent(ACTION_STOP).setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(context.getString(R.string.find_phone_notification_title))
            .setContentText(context.getString(R.string.find_phone_notification_text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setContentIntent(launchApp())
            .addAction(0, context.getString(R.string.find_phone_stop), stop)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Notifications are not allowed: the alarm still rings, and Home Assistant can still stop it.
        }
    }

    private fun launchApp(): PendingIntent? = context.packageManager.getLaunchIntentForPackage(context.packageName)
        ?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) }

    private fun notificationManager(): NotificationManager? = context.getSystemService(NotificationManager::class.java)

    companion object {
        /** Broadcast the notification's Stop button sends, to this app only. */
        const val ACTION_STOP = "uk.co.aaronburt.satellite.action.STOP_RINGING"
        const val CHANNEL_ID = "find_my_phone"
        const val NOTIFICATION_ID = 1002
    }
}
