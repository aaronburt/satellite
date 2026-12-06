package uk.co.aaronburt.satellite.feature.settings.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppListTest {

    private val apps = listOf(
        InstalledApp("com.whatsapp", "WhatsApp"),
        InstalledApp("com.google.android.gm", "Gmail"),
        InstalledApp("com.android.chrome", "chrome"),
        InstalledApp("org.signal", "Signal"),
        InstalledApp("com.google.android.calendar", "Calendar"),
    )

    private fun labels(
        query: String = "",
        filter: AppFilter = AppFilter.ALL,
        selected: Set<String> = emptySet(),
        installed: List<InstalledApp> = apps
    ) = AppList.rows(installed, selected, query, filter).map { it.app.label }

    @Test
    fun `lists every app alphabetically, ignoring case`() {
        assertEquals(listOf("Calendar", "chrome", "Gmail", "Signal", "WhatsApp"), labels())
    }

    @Test
    fun `apps with the same label are ordered by package so the list does not shuffle`() {
        val twins = listOf(InstalledApp("b.app", "App"), InstalledApp("a.app", "App"))

        assertEquals(
            listOf("a.app", "b.app"),
            AppList.rows(twins, emptySet(), "", AppFilter.ALL).map {
                it.app.packageName
            }
        )
    }

    @Test
    fun `the order does not depend on what is picked, so ticking a box moves nothing`() {
        assertEquals(labels(), labels(selected = setOf("org.signal", "com.whatsapp")))
    }

    @Test
    fun `marks the picked apps`() {
        val rows = AppList.rows(apps, setOf("org.signal"), "", AppFilter.ALL)

        assertEquals(listOf("org.signal"), rows.filter { it.selected }.map { it.app.packageName })
    }

    @Test
    fun `a search matches the label in any case`() {
        assertEquals(listOf("WhatsApp"), labels(query = "whats"))
        assertEquals(listOf("Gmail"), labels(query = "GMAIL"))
    }

    @Test
    fun `a search matches the application id too`() {
        assertEquals(listOf("Calendar", "Gmail"), labels(query = "google"))
    }

    @Test
    fun `every word of a search must match`() {
        assertEquals(listOf("Gmail"), labels(query = "google mail"))
        assertEquals(emptyList<String>(), labels(query = "google signal"))
    }

    @Test
    fun `extra spaces and a blank search change nothing`() {
        assertEquals(labels(), labels(query = ""))
        assertEquals(labels(), labels(query = "   "))
        assertEquals(listOf("Gmail"), labels(query = "  google   mail  "))
    }

    @Test
    fun `a search with no match is empty`() {
        assertTrue(labels(query = "zzz").isEmpty())
    }

    @Test
    fun `the selected filter shows only picked apps, and still searches them`() {
        val selected = setOf("org.signal", "com.whatsapp", "com.google.android.gm")

        assertEquals(listOf("Gmail", "Signal", "WhatsApp"), labels(filter = AppFilter.SELECTED, selected = selected))
        assertEquals(listOf("Gmail"), labels(query = "mail", filter = AppFilter.SELECTED, selected = selected))
        assertTrue(labels(filter = AppFilter.SELECTED).isEmpty())
    }

    @Test
    fun `a picked app that is no longer installed is kept so it can be un-picked`() {
        val rows = AppList.rows(apps, setOf("com.removed.app"), "", AppFilter.SELECTED)

        val row = rows.single()
        assertEquals("com.removed.app", row.app.packageName)
        assertEquals("com.removed.app", row.app.label)
        assertFalse(row.app.installed)
        assertTrue(row.selected)
    }

    @Test
    fun `an app that is installed is not duplicated by being picked`() {
        val rows = AppList.rows(apps, setOf("org.signal"), "", AppFilter.ALL)

        assertEquals(apps.size, rows.size)
        assertTrue(rows.all { it.app.installed })
    }

    @Test
    fun `no apps gives an empty list`() {
        assertTrue(AppList.rows(emptyList(), emptySet(), "", AppFilter.ALL).isEmpty())
    }
}
