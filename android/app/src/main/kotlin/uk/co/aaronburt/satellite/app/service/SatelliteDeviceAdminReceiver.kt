package uk.co.aaronburt.satellite.app.service

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import uk.co.aaronburt.satellite.app.R
import uk.co.aaronburt.satellite.deviceadmin.DeviceAdmin
import uk.co.aaronburt.satellite.model.UnlockFailure
import uk.co.aaronburt.satellite.reporter.UnlockAlerts

/**
 * What Android tells the app about its device admin. The system, not the app, decides when these
 * arrive, so each one only keeps the app's picture of the world up to date or passes a report on.
 *
 * Only the `force-lock` and `watch-login` policies are requested (res/xml/device_admin.xml), so this
 * is all the app can ever be told about: it never hears what was typed, only that it was wrong.
 */
@AndroidEntryPoint
class SatelliteDeviceAdminReceiver : DeviceAdminReceiver() {

    @Inject
    lateinit var deviceAdmin: DeviceAdmin

    @Inject
    lateinit var unlockAlerts: UnlockAlerts

    /** Source of "now". Tests pin it. */
    internal var clock: () -> Long = { System.currentTimeMillis() }

    override fun onEnabled(context: Context, intent: Intent) = deviceAdmin.refresh()

    override fun onDisabled(context: Context, intent: Intent) = deviceAdmin.refresh()

    /** Shown by Android when the user goes to switch device admin off, before it does. */
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        context.getString(R.string.device_admin_disable_warning)

    override fun onPasswordFailed(context: Context, intent: Intent) {
        unlockAlerts.report(UnlockFailure(deviceAdmin.failedAttempts(), clock()))
    }
}
