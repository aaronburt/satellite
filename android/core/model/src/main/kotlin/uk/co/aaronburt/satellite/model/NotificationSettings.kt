package uk.co.aaronburt.satellite.model

/**
 * Whether, and for which apps, notifications are forwarded to the selected transport.
 *
 * Forwarding is **off by default** and an app is never forwarded unless the user picked it, so
 * installing the app and granting Notification access sends nothing on its own.
 *
 * @property enabled master switch for forwarding.
 * @property packages application ids (e.g. `com.whatsapp`) the user chose.
 */
data class NotificationSettings(val enabled: Boolean = false, val packages: Set<String> = emptySet()) {

    /** True when a notification posted by [packageName] may be forwarded. */
    fun forwards(packageName: String): Boolean = enabled && packageName in packages
}
