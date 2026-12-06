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
    val groupSummary: Boolean = false
) {
    /** Notification content is private: keep it out of logs and crash reports. */
    override fun toString(): String = "NotificationEvent(action=$action, package=$packageName, key=$key)"
}
