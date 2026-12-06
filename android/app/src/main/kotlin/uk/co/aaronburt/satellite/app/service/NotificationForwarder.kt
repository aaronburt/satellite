package uk.co.aaronburt.satellite.app.service

import android.app.Notification
import uk.co.aaronburt.satellite.reporter.NotificationIntake
import uk.co.aaronburt.satellite.reporter.NotificationRelay

/**
 * The listener's logic without the Android service around it: ask whether the app was picked
 * **before** doing anything else, so a notification from any other app is never read, labelled
 * or mapped; then map the rest and hand it on.
 */
internal class NotificationForwarder(
    private val intake: NotificationIntake,
    private val appLabel: (String) -> String,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {

    /** `null` when the app was not picked and the notification was not looked at. */
    fun posted(
        packageName: String,
        key: String,
        postTimeMillis: Long,
        notification: Notification
    ): NotificationRelay.Outcome? {
        if (!intake.wants(packageName)) return null
        return intake.submit(NotificationMapper.posted(source(packageName, key, postTimeMillis, notification)))
    }

    /** `null` when the app was not picked. */
    fun removed(
        packageName: String,
        key: String,
        postTimeMillis: Long,
        notification: Notification
    ): NotificationRelay.Outcome? {
        if (!intake.wants(packageName)) return null
        return intake.submit(
            NotificationMapper.removed(source(packageName, key, postTimeMillis, notification), nowMillis()),
        )
    }

    private fun source(packageName: String, key: String, postTimeMillis: Long, notification: Notification) =
        NotificationMapper.Source(packageName, appLabel(packageName), key, postTimeMillis, notification)
}
