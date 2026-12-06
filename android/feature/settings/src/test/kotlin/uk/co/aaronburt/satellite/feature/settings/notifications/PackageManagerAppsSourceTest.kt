package uk.co.aaronburt.satellite.feature.settings.notifications

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import uk.co.aaronburt.satellite.testing.TestDispatchers

@RunWith(RobolectricTestRunner::class)
class PackageManagerAppsSourceTest {

    private val context = RuntimeEnvironment.getApplication()
    private val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    private val source = PackageManagerAppsSource(context, TestDispatchers(Dispatchers.IO))

    private fun launchable(packageName: String, label: String?, activity: String = "$packageName.Main"): ResolveInfo =
        ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                this.packageName = packageName
                name = activity
            }
            nonLocalizedLabel = label
        }

    private fun install(vararg apps: ResolveInfo) {
        shadowOf(context.packageManager).apply { apps.forEach { addResolveInfoForIntent(launcher, it) } }
    }

    private fun apps() = runBlocking { source.launchableApps() }

    @Test
    fun `lists the apps that have a launcher icon, with their names`() {
        install(launchable("com.whatsapp", "WhatsApp"), launchable("org.signal", "Signal"))

        assertEquals(
            setOf(InstalledApp("com.whatsapp", "WhatsApp"), InstalledApp("org.signal", "Signal")),
            apps().toSet(),
        )
    }

    @Test
    fun `leaves this app out, since forwarding its own notifications is pointless`() {
        install(launchable(context.packageName, "Satellite"), launchable("org.signal", "Signal"))

        assertEquals(listOf("org.signal"), apps().map { it.packageName })
    }

    @Test
    fun `an app with several launcher activities is listed once`() {
        install(
            launchable("com.google.android.gm", "Gmail", activity = "ConversationList"),
            launchable("com.google.android.gm", "Gmail", activity = "Compose"),
        )

        assertEquals(listOf("com.google.android.gm"), apps().map { it.packageName })
    }

    @Test
    fun `an app without a name is shown by its application id`() {
        install(launchable("com.nameless", ""), launchable("com.nolabel", null))

        val labels = apps().associate { it.packageName to it.label }

        assertEquals("com.nameless", labels["com.nameless"])
        assertEquals("com.nolabel", labels["com.nolabel"])
    }

    @Test
    fun `names are trimmed`() {
        install(launchable("org.signal", "  Signal \n"))

        assertEquals("Signal", apps().single().label)
    }

    @Test
    fun `no launchable apps is an empty list`() {
        assertTrue(apps().isEmpty())
    }
}
