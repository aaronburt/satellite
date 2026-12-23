package uk.co.aaronburt.satellite.app.service

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

// A plain Application keeps Hilt's generated app class out of these tests.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ReplyActionTest {

    private val context = RuntimeEnvironment.getApplication()
    private val intent = PendingIntent.getBroadcast(context, 0, Intent("act"), PendingIntent.FLAG_MUTABLE)

    private fun notification(vararg actions: NotificationCompat.Action): Notification =
        NotificationCompat.Builder(context, "channel").setSmallIcon(android.R.drawable.ic_dialog_info)
            .apply { actions.forEach(::addAction) }
            .build()

    private fun action(
        title: String,
        freeForm: Boolean? = true,
        semanticReply: Boolean = false
    ): NotificationCompat.Action = NotificationCompat.Action.Builder(0, title, intent).apply {
        freeForm?.let { addRemoteInput(RemoteInput.Builder("text").setAllowFreeFormInput(it).build()) }
        if (semanticReply) setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
    }.build()

    private fun found(notification: Notification) = ReplyAction.find(notification)?.title?.toString()

    @Test
    fun `a notification without actions has no reply`() {
        assertNull(found(notification()))
    }

    @Test
    fun `an action that takes typed text is the reply`() {
        assertEquals("Reply", found(notification(action("Reply"))))
    }

    @Test
    fun `an action with no text input is not a reply`() {
        assertNull(found(notification(action("Mark as read", freeForm = null))))
    }

    @Test
    fun `canned answers alone are not a reply, since there is nowhere to put text`() {
        assertNull(found(notification(action("Yes", freeForm = false))))
    }

    @Test
    fun `an action the app marks as a reply wins over another that takes text`() {
        val notification = notification(action("Quick note"), action("Reply", semanticReply = true))

        assertEquals("Reply", found(notification))
    }

    @Test
    fun `without a marked reply the first action that takes text is used`() {
        val notification = notification(action("Mark as read", freeForm = null), action("Answer"), action("Other"))

        assertEquals("Answer", found(notification))
    }
}
