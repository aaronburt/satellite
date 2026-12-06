package uk.co.aaronburt.satellite.findphone

import android.app.NotificationManager
import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidAlarmSoundTest {

    private class FakePlayer(var canPlay: Boolean = true) : AlarmPlayer {
        var playing = false

        override fun play(): Boolean {
            playing = canPlay
            return canPlay
        }

        override fun stop() {
            playing = false
        }
    }

    private val context = RuntimeEnvironment.getApplication()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val player = FakePlayer()
    private val sound = AndroidAlarmSound(context, player)

    private val maxAlarm get() = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
    private val alarm get() = audio.getStreamVolume(AudioManager.STREAM_ALARM)

    private fun quietAlarmStream() = audio.setStreamVolume(AudioManager.STREAM_ALARM, 1, 0)

    @Test
    fun `plays the tone with the alarm stream at full volume`() {
        quietAlarmStream()

        assertTrue(sound.start())

        assertTrue(player.playing)
        assertEquals(maxAlarm, alarm)
    }

    @Test
    fun `stopping silences the tone and puts the alarm volume back`() {
        quietAlarmStream()
        sound.start()

        sound.stop()

        assertFalse(player.playing)
        assertEquals(1, alarm)
    }

    @Test
    fun `starting again while ringing does not forget the volume to restore`() {
        quietAlarmStream()
        sound.start()

        assertTrue(sound.start())
        sound.stop()

        assertEquals("restored to what the user had, not to the full volume the first start set", 1, alarm)
    }

    @Test
    fun `stopping when not ringing changes nothing`() {
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 3, 0)

        sound.stop()

        assertEquals(3, alarm)
    }

    @Test
    fun `a tone that cannot play leaves the volume as it was and shows no notification`() {
        quietAlarmStream()
        player.canPlay = false

        assertFalse(sound.start())

        assertEquals(1, alarm)
        assertEquals(0, shadowOf(notifications).size())
    }

    @Test
    fun `while it rings a notification offers a Stop button that stops this app's receiver only`() {
        sound.start()

        val notification = shadowOf(notifications).allNotifications.single()
        val stop = notification.actions.single()

        assertEquals(context.getString(R.string.find_phone_stop), stop.title.toString())
        val intent = shadowOf(stop.actionIntent).savedIntent
        assertEquals(AndroidAlarmSound.ACTION_STOP, intent.action)
        assertEquals("not broadcast to other apps", context.packageName, intent.`package`)
    }

    @Test
    fun `the notification is gone once it stops`() {
        sound.start()

        sound.stop()

        assertEquals(0, shadowOf(notifications).size())
    }

    @Test
    fun `Do Not Disturb is lifted while ringing and restored after, when the user allowed it`() {
        shadowOf(notifications).setNotificationPolicyAccessGranted(true)
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)

        sound.start()
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, notifications.currentInterruptionFilter)

        sound.stop()
        assertEquals(NotificationManager.INTERRUPTION_FILTER_NONE, notifications.currentInterruptionFilter)
    }

    @Test
    fun `without Do Not Disturb access it is left alone and the alarm still rings`() {
        shadowOf(notifications).setNotificationPolicyAccessGranted(true)
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
        shadowOf(notifications).setNotificationPolicyAccessGranted(false)

        assertTrue(sound.start())

        assertEquals(NotificationManager.INTERRUPTION_FILTER_NONE, notifications.currentInterruptionFilter)
        assertTrue(player.playing)
    }

    @Test
    fun `Do Not Disturb that was already off is not switched back on or touched`() {
        shadowOf(notifications).setNotificationPolicyAccessGranted(true)
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)

        sound.start()
        sound.stop()

        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, notifications.currentInterruptionFilter)
    }
}
