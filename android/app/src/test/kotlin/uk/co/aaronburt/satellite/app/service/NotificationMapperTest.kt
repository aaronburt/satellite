package uk.co.aaronburt.satellite.app.service

import android.app.Application
import android.app.Notification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uk.co.aaronburt.satellite.model.NotificationAction

// A plain Application keeps Hilt's generated app class out of these tests.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NotificationMapperTest {

    private val context = RuntimeEnvironment.getApplication()

    private fun builder() = Notification.Builder(context, "channel").setSmallIcon(android.R.drawable.ic_dialog_info)

    private fun posted(notification: Notification, key: String = "0|com.example.chat|1|null|10100") =
        NotificationMapper.posted(source(notification, key, 1_792_800_000_000L))

    private fun source(notification: Notification, key: String = "k", postTime: Long = 0L) =
        NotificationMapper.Source("com.example.chat", "Chat", key, postTime, notification)

    @Test
    fun `reads the title and text`() {
        val event = posted(builder().setContentTitle("Anna").setContentText("Dinner at 7?").build())

        assertEquals(NotificationAction.POSTED, event.action)
        assertEquals("com.example.chat", event.packageName)
        assertEquals("Chat", event.appName)
        assertEquals("Anna", event.title)
        assertEquals("Dinner at 7?", event.text)
        assertEquals("0|com.example.chat|1|null|10100", event.key)
        assertEquals(1_792_800_000_000L, event.postedAtMillis)
        assertEquals("a posted event happened when it was posted", 1_792_800_000_000L, event.timestampMillis)
        assertFalse(event.ongoing)
        assertFalse(event.groupSummary)
    }

    @Test
    fun `prefers the full text of an expanded notification`() {
        val notification = builder()
            .setContentTitle("Anna")
            .setContentText("Dinner at 7? I booked the…")
            .setStyle(Notification.BigTextStyle().bigText("Dinner at 7? I booked the table by the window."))
            .build()

        assertEquals("Dinner at 7? I booked the table by the window.", posted(notification).text)
    }

    @Test
    fun `joins the lines of an inbox notification when there is no other text`() {
        val notification = builder()
            .setContentTitle("3 new emails")
            .setStyle(Notification.InboxStyle().addLine("Invoice").addLine("Lunch?").addLine("Re: plans"))
            .build()
        notification.extras.remove(Notification.EXTRA_TEXT)

        assertEquals("Invoice\nLunch?\nRe: plans", posted(notification).text)
    }

    @Test
    fun `styled text becomes plain text`() {
        val styled = android.text.SpannableString("Bold").apply {
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, 4, 0)
        }

        assertEquals("Bold", posted(builder().setContentTitle(styled).setContentText(styled).build()).title)
    }

    @Test
    fun `a notification without a title or text maps to empty strings`() {
        val event = posted(builder().build())

        assertEquals("", event.title)
        assertEquals("", event.text)
    }

    @Test
    fun `falls back to the big title when there is no title`() {
        val notification = builder().setStyle(Notification.BigTextStyle().setBigContentTitle("Big title")).build()
        notification.extras.remove(Notification.EXTRA_TITLE)

        assertEquals("Big title", posted(notification).title)
    }

    @Test
    fun `surrounding whitespace is dropped`() {
        val event = posted(builder().setContentTitle("  Anna \n").setContentText("\thello  ").build())

        assertEquals("Anna", event.title)
        assertEquals("hello", event.text)
    }

    @Test
    fun `huge content is cut`() {
        // Notification.Builder itself shortens long text (to 1024 characters on recent Android), so
        // put the huge values straight into the extras, as an app that builds its own can.
        val notification = builder().setContentTitle("x").setContentText("x").build()
        notification.extras.putCharSequence(
            Notification.EXTRA_TITLE,
            "t".repeat(NotificationMapper.MAX_TITLE_LENGTH * 4),
        )
        notification.extras.putCharSequence(
            Notification.EXTRA_TEXT,
            "x".repeat(NotificationMapper.MAX_TEXT_LENGTH * 4),
        )
        val event = posted(notification)

        assertEquals(NotificationMapper.MAX_TITLE_LENGTH, event.title.length)
        assertEquals(NotificationMapper.MAX_TEXT_LENGTH, event.text.length)
    }

    @Test
    fun `flags ongoing notifications`() {
        assertTrue(posted(builder().setContentTitle("Playing").setOngoing(true).build()).ongoing)
    }

    @Test
    fun `a foreground service notification counts as ongoing`() {
        val notification = builder().setContentTitle("Syncing").build()
        notification.flags = notification.flags or Notification.FLAG_FOREGROUND_SERVICE

        assertTrue(posted(notification).ongoing)
    }

    @Test
    fun `flags group summaries`() {
        val summary = posted(builder().setContentTitle("5 messages").setGroup("chats").setGroupSummary(true).build())

        assertTrue(summary.groupSummary)
        assertFalse(summary.ongoing)
    }

    @Test
    fun `a removal carries no content, keeps the post time and is stamped with when it happened`() {
        val notification = builder().setContentTitle("Anna").setContentText("secret").build()

        val event = NotificationMapper.removed(source(notification, postTime = 1_000L), nowMillis = 5_000L)

        assertEquals(NotificationAction.REMOVED, event.action)
        assertEquals("", event.title)
        assertEquals("", event.text)
        assertEquals(1_000L, event.postedAtMillis)
        assertEquals(5_000L, event.timestampMillis)
    }

    @Test
    fun `a removal still knows if the notification was ongoing or a summary`() {
        val ongoing = NotificationMapper.removed(source(builder().setOngoing(true).build()), 1)
        val summary = NotificationMapper.removed(
            source(builder().setGroup("g").setGroupSummary(true).build()),
            nowMillis = 1,
        )

        assertTrue(ongoing.ongoing)
        assertTrue(summary.groupSummary)
    }
}
