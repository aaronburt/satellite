package uk.co.aaronburt.satellite.app.service

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    // --- chat messages ---

    private val anna = Person.Builder().setName("Anna").build()
    private val me = Person.Builder().setName("Me").build()

    private fun chat(
        conversation: String? = null,
        group: Boolean = false,
        reply: Boolean = false,
        messages: List<Pair<String, Person?>> = listOf("Dinner at 7?" to anna)
    ): Notification {
        val style = NotificationCompat.MessagingStyle(me).setGroupConversation(group)
        conversation?.let(style::setConversationTitle)
        messages.forEachIndexed { index, (text, person) -> style.addMessage(text, 1_000L + index, person) }
        val builder = NotificationCompat.Builder(context, "channel")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(conversation ?: "Anna")
            .setContentText(messages.last().first)
            .setStyle(style)
        if (reply) {
            val send = PendingIntent.getBroadcast(context, 0, Intent("reply"), PendingIntent.FLAG_MUTABLE)
            builder.addAction(
                NotificationCompat.Action.Builder(0, "Reply", send)
                    .addRemoteInput(RemoteInput.Builder("reply_text").build())
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .build(),
            )
        }
        return builder.build()
    }

    @Test
    fun `a notification that is not a chat message has no message details`() {
        assertNull(posted(builder().setContentTitle("Backup").setContentText("Done").build()).message)
    }

    @Test
    fun `a one-to-one message names the sender, and the conversation is the sender`() {
        val message = posted(chat()).message!!

        assertEquals("Anna", message.sender)
        assertEquals("Anna", message.conversation)
        assertFalse(message.group)
        assertFalse(message.canReply)
    }

    @Test
    fun `a group message names who wrote the newest message and the group`() {
        val notification = chat(
            conversation = "Book club",
            group = true,
            messages = listOf("Hi all" to anna, "Count me in" to Person.Builder().setName("Ben").build()),
        )

        val message = posted(notification).message!!

        assertEquals("Ben", message.sender)
        assertEquals("Book club", message.conversation)
        assertTrue(message.group)
    }

    @Test
    fun `a chat notification keeps its title and text`() {
        val event = posted(chat(messages = listOf("Hello" to null)))

        assertEquals("Anna", event.title)
        assertEquals("Hello", event.text)
    }

    @Test
    fun `a message with no named author falls back to the notification title`() {
        val message = posted(chat(messages = listOf("Hello" to null))).message!!

        assertEquals("Anna", message.sender)
    }

    @Test
    fun `a message written by the user is not reported as coming from the contact`() {
        val message = posted(chat(messages = listOf("On my way" to me))).message!!

        assertEquals("Anna", message.sender)
    }

    @Test
    fun `a message you can reply to says so`() {
        assertTrue(posted(chat(reply = true)).message!!.canReply)
    }

    @Test
    fun `an app that only marks its notification as a message has told us only its title`() {
        val notification = builder().setContentTitle(
            "Anna"
        ).setContentText("hi").setCategory(Notification.CATEGORY_MESSAGE)
            .build()

        val message = posted(notification).message!!

        assertEquals("Anna", message.sender)
        assertEquals("Anna", message.conversation)
        assertFalse(message.group)
        assertFalse(message.canReply)
    }

    @Test
    fun `huge sender and conversation names are cut`() {
        val long = "n".repeat(NotificationMapper.MAX_TITLE_LENGTH * 3)
        val notification = chat(
            conversation = long,
            messages = listOf("hi" to Person.Builder().setName(long).build()),
        )

        val message = posted(notification).message!!

        assertEquals(NotificationMapper.MAX_TITLE_LENGTH, message.sender.length)
        assertEquals(NotificationMapper.MAX_TITLE_LENGTH, message.conversation.length)
    }

    @Test
    fun `a removal never reads the content, so it has no message details`() {
        val removal = NotificationMapper.removed(source(chat(reply = true)), 1L)

        assertNull(removal.message)
        assertEquals("", removal.text)
    }
}
