package uk.co.aaronburt.satellite.feature.settings.notifications

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.withContext
import uk.co.aaronburt.satellite.common.coroutines.DispatchersProvider

/**
 * An app that can be picked.
 *
 * @property installed false for an app that was picked earlier and has since been uninstalled, which
 * is kept in the list so it can be un-picked.
 */
data class InstalledApp(val packageName: String, val label: String, val installed: Boolean = true)

/** Where the picker gets its apps from. */
fun interface InstalledAppsSource {
    suspend fun launchableApps(): List<InstalledApp>
}

/**
 * The apps with a launcher icon, which is the list a person recognises. Asking for those is covered by
 * a `<queries>` entry in the manifest, so the app needs no QUERY_ALL_PACKAGES permission.
 * An app with no launcher icon (a pure background service) cannot be picked.
 */
class PackageManagerAppsSource(private val context: Context, private val dispatchers: DispatchersProvider) :
    InstalledAppsSource {

    override suspend fun launchableApps(): List<InstalledApp> = withContext(dispatchers.io) {
        val packages = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packages.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packages.queryIntentActivities(launcher, 0)
        }
        resolved
            .map { InstalledApp(it.activityInfo.packageName, it.loadLabel(packages).toString().trim()) }
            .filter { it.packageName != context.packageName }
            .distinctBy { it.packageName }
            .map { if (it.label.isBlank()) it.copy(label = it.packageName) else it }
    }
}
