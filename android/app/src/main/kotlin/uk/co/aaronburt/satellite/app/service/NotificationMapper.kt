package uk.co.aaronburt.satellite.app.service

import android.app.Notification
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
        return NotificationEvent(
            action = NotificationAction.POSTED,
            key = source.key,
            packageName = source.packageName,
            appName = source.appName,
            title = firstNotBlank(
                extras?.getCharSequence(Notification.EXTRA_TITLE),
                extras?.getCharSequence(Notification.EXTRA_TITLE_BIG),
            ).take(MAX_TITLE_LENGTH),
            text = firstNotBlank(
                extras?.getCharSequence(Notification.EXTRA_BIG_TEXT),
                extras?.getCharSequence(Notification.EXTRA_TEXT),
                extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n"),
            ).take(MAX_TEXT_LENGTH),
            postedAtMillis = source.postTimeMillis,
            ongoing = notification.isOngoing(),
            groupSummary = notification.isGroupSummary(),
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
