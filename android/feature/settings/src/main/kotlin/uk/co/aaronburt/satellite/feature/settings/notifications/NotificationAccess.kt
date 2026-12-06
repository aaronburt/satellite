package uk.co.aaronburt.satellite.feature.settings.notifications

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/**
 * Notification access: the special permission that lets the app's notification listener see other
 * apps' notifications. It is not a runtime permission, so there is nothing to request in a dialog:
 * the user has to switch Satellite on in a system settings screen, which this opens.
 */
object NotificationAccess {

    /** The listener service Android binds once access is granted. Kept in step with the app module by its tests. */
    const val LISTENER_CLASS_NAME = "uk.co.aaronburt.satellite.app.service.SatelliteNotificationListener"

    private const val ENABLED_LISTENERS = "enabled_notification_listeners"

    /** Whether the user has switched notification access on for this app. */
    fun isGranted(context: Context): Boolean {
        // Read the setting directly: NotificationManagerCompat.getEnabledListenerPackages keeps the last
        // answer in a static cache and returns it again when the setting is missing.
        val enabled = Settings.Secure.getString(context.contentResolver, ENABLED_LISTENERS).orEmpty()
        return enabled.split(':').any { ComponentName.unflattenFromString(it)?.packageName == context.packageName }
    }

    /**
     * Where to send the user. On Android 11 and later that is this app's own entry (so the toggle is
     * the first thing they see); earlier, or on a phone that lacks that screen, the list of apps.
     */
    fun settingsIntents(context: Context): List<Intent> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            add(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(context.packageName, LISTENER_CLASS_NAME).flattenToString(),
                ),
            )
        }
        add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    /** Opens the settings screen, trying each of [settingsIntents] until one exists. Returns whether one did. */
    fun openSettings(context: Context): Boolean {
        for (intent in settingsIntents(context)) {
            val opened = runCatching {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (opened) return true
        }
        return false
    }
}
