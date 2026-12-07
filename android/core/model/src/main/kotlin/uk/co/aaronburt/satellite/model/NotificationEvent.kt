package uk.co.aaronburt.satellite.model

/** What happened to a notification. [wire] is the value sent over every transport. */
enum class NotificationAction(val wire: String) {
    POSTED("posted"),
    REMOVED("removed")
}

/**
 * One notification being posted or removed, as seen by the notification listener.
 *
 * A [NotificationAction.REMOVED] event carries no [title] or [text]: whoever listens for a
 * dismissal only needs to know which notification went, so the content is not sent twice.
 *
 * @property key the system's key for the notification; the same value on post and removal.
 * @property packageName application id of the app that posted it.
 * @property appName the app's label, or [packageName] when it cannot be read.
 * @property postedAtMillis when the notification was posted (Unix milliseconds).
 * @property timestampMillis when this event happened (Unix milliseconds): the post time for a
 * posted event, the removal time for a removed one.
 * @property ongoing the notification cannot be dismissed (media players, running services, ...).
 * @property groupSummary the notification only summarises a group of others.
 * @property message what a chat notification adds (who wrote it, which conversation, whether it can be
 * replied to); `null` for a notification that is not a chat message.
 */
data class NotificationEvent(
    val action: NotificationAction,
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String = "",
    val text: String = "",
    val postedAtMillis: Long,
    val timestampMillis: Long = postedAtMillis,
    val ongoing: Boolean = false,
    val groupSummary: Boolean = false,
    val message: MessageDetails? = null
) {
    /** Notification content is private: keep it out of logs and crash reports. */
    override fun toString(): String = "NotificationEvent(action=$action, package=$packageName, key=$key)"
}

/**
 * The messaging side of a notification from a chat app (SMS, RCS, WhatsApp, Signal, ...). The text of the
 * newest message is the event's own [NotificationEvent.text]; this says who it is from.
 *
 * Apps tell Android who wrote a message and which conversation it belongs to by posting the notification
 * as a "messaging" one. That is all Satellite sees: it cannot read an app's message history, only the
 * messages in the notifications the app currently shows.
 *
 * @property sender who wrote the newest message (the contact's name as the app shows it); falls back
 * to the notification's title
 * @property conversation the name of the conversation: the group's name, or the sender in a one-to-one chat
 * @property group the conversation has more than two people
 * @property canReply the notification has a reply action, so a reply could be sent through it
 */
data class MessageDetails(val sender: String, val conversation: String, val group: Boolean, val canReply: Boolean)
