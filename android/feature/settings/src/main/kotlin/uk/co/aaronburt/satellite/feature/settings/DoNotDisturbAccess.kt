package uk.co.aaronburt.satellite.feature.settings

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Do Not Disturb access: the special permission that lets "Find my phone" lift Do Not Disturb while it
 * rings. Like notification access it is a switch in system settings, not a runtime permission.
 */
object DoNotDisturbAccess {

    fun isGranted(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true

    /** Opens the system screen where the user switches it on. Returns whether the phone has one. */
    fun openSettings(context: Context): Boolean = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.isSuccess
}
