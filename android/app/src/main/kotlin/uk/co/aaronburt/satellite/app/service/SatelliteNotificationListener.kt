package uk.co.aaronburt.satellite.app.service

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import uk.co.aaronburt.satellite.reporter.NotificationRelay

/**
 * Receives every notification the phone shows, once the user has granted Notification access in
 * system settings, and hands the ones from picked apps to the [NotificationRelay].
 *
 * Android binds and unbinds this service itself; it does nothing unless access is granted. For an
 * app that was not picked it reads nothing but the package name (see [NotificationForwarder]).
 */
@AndroidEntryPoint
class SatelliteNotificationListener : NotificationListenerService() {

    @Inject
    lateinit var relay: NotificationRelay

    private val forwarder by lazy { NotificationForwarder(relay, ::appLabel) }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        forwarder.posted(sbn.packageName, sbn.key, sbn.postTime, sbn.notification)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        forwarder.removed(sbn.packageName, sbn.key, sbn.postTime, sbn.notification)
    }

    /** The app's name as the user knows it, or its application id if Android will not say. */
    private fun appLabel(packageName: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName
}
