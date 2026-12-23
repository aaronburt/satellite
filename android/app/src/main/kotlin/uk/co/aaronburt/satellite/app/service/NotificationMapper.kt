package uk.co.aaronburt.satellite.app.service

import android.app.Notification
import androidx.core.app.NotificationCompat
import uk.co.aaronburt.satellite.model.MessageDetails
import uk.co.aaronburt.satellite.model.NotificationAction
import uk.co.aaronburt.satellite.model.NotificationEvent

/**
 * Turns what the system hands the notification listener into a [NotificationEvent].
 *
 * Only called for apps the user picked, so reading a notification's content here is the point of
 * the feature rather than a leak. A removal does not read it at all.
 */
internal object NotificationMapper {

    /** Titles and texts are cut here so one huge notification cannot make an oversized request. */
    const val MAX_TITLE_LENGTH = 256
    const val MAX_TEXT_LENGTH = 2048

    /** What the system told the listener about one notification. */
    class Source(
        val packageName: String,
        val appName: String,
        val key: String,
        val postTimeMillis: Long,
        val notification: Notification
    )

    fun posted(source: Source): NotificationEvent {
        val notification = source.notification
        val extras = notification.extras
        val title = firstNotBlank(
            extras?.getCharSequence(Notification.EXTRA_TITLE),
            extras?.getCharSequence(Notification.EXTRA_TITLE_BIG),
        ).take(MAX_TITLE_LENGTH)
        return NotificationEvent(
            action = NotificationAction.POSTED,
            key = source.key,
            packageName = source.packageName,
            appName = source.appName,
            title = title,
            text = firstNotBlank(
                extras?.getCharSequence(Notification.EXTRA_BIG_TEXT),
                extras?.getCharSequence(Notification.EXTRA_TEXT),
                extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n"),
            ).take(MAX_TEXT_LENGTH),
            postedAtMillis = source.postTimeMillis,
            ongoing = notification.isOngoing(),
            groupSummary = notification.isGroupSummary(),
            message = messageDetails(notification, title),
        )
    }

    /**
     * What makes a notification a chat message. Apps that post one as a "messaging" notification (which is how
     * Google Messages does it for SMS and RCS, and WhatsApp, Signal and Telegram do it too) tell Android who
     * wrote each message and which conversation it is in; that is read from the newest message. An app that only
     * marks its notification as a message (`CATEGORY_MESSAGE`) has told us nothing more than its title.
     */
    private fun messageDetails(notification: Notification, title: String): MessageDetails? {
        val canReply = ReplyAction.find(notification) != null
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        if (style == null) {
            return if (notification.category == Notification.CATEGORY_MESSAGE) {
                MessageDetails(sender = title, conversation = title, group = false, canReply = canReply)
            } else {
                null
            }
        }
        // A message with no author of its own can come back attributed to the user (the "Me" of the style),
        // which says nothing about who wrote it, so only another person's name counts as the sender.
        val own = style.user.name?.toString()?.trim().orEmpty()
        val author = style.messages.lastOrNull()?.person?.name?.toString()?.trim().orEmpty()
        val sender = author.takeUnless { it == own }.orEmpty().ifBlank { title }
        val conversation = style.conversationTitle?.toString()?.trim().orEmpty().ifBlank { sender }
        return MessageDetails(
            sender = sender.take(MAX_TITLE_LENGTH),
            conversation = conversation.take(MAX_TITLE_LENGTH),
            group = style.isGroupConversation,
            canReply = canReply,
        )
    }

    /** A removal does not read the content at all, only what it needs to know whether to report it. */
    fun removed(source: Source, nowMillis: Long) = NotificationEvent(
        action = NotificationAction.REMOVED,
        key = source.key,
        packageName = source.packageName,
        appName = source.appName,
        postedAtMillis = source.postTimeMillis,
        timestampMillis = nowMillis,
        ongoing = source.notification.isOngoing(),
        groupSummary = source.notification.isGroupSummary(),
    )

    /** Ongoing events (a playing track, a call) and foreground-service notifications cannot be swiped away. */
    private fun Notification.isOngoing() =
        flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0

    private fun Notification.isGroupSummary() = flags and Notification.FLAG_GROUP_SUMMARY != 0

    private fun firstNotBlank(vararg candidates: CharSequence?): String =
        candidates.firstOrNull { !it.isNullOrBlank() }?.toString()?.trim().orEmpty()
}
