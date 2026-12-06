package uk.co.aaronburt.satellite.model

/** Why a notification is, or is not, forwarded. Only [FORWARD] sends anything. */
enum class NotificationVerdict {
    FORWARD,
    DISABLED,
    NOT_SELECTED,
    OWN_APP,
    ONGOING,
    GROUP_SUMMARY,
    EMPTY
}

/**
 * Decides which notifications are worth forwarding. Pure, so every rule can be tested.
 *
 * The user's choice is checked first, so a notification from an app they did not pick is never
 * looked at any further. After that the noise is dropped: this app's own notification, ongoing
 * ones (a playing track, a running service, a navigation session) and group summaries (the
 * "3 new messages" line Android adds on top of the three messages it already reported).
 */
object NotificationFilter {

    fun evaluate(event: NotificationEvent, settings: NotificationSettings, ownPackage: String): NotificationVerdict =
        when {
            !settings.enabled -> NotificationVerdict.DISABLED
            event.packageName !in settings.packages -> NotificationVerdict.NOT_SELECTED
            event.packageName == ownPackage -> NotificationVerdict.OWN_APP
            event.ongoing -> NotificationVerdict.ONGOING
            event.groupSummary -> NotificationVerdict.GROUP_SUMMARY
            event.action == NotificationAction.POSTED && event.title.isBlank() && event.text.isBlank() ->
                NotificationVerdict.EMPTY
            else -> NotificationVerdict.FORWARD
        }
}
