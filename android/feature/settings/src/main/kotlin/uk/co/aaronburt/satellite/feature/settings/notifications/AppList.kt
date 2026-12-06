package uk.co.aaronburt.satellite.feature.settings.notifications

/** Which apps the picker shows. */
enum class AppFilter { ALL, SELECTED }

/** One line of the picker. */
data class AppRow(val app: InstalledApp, val selected: Boolean)

/** Builds the picker's list. Pure, so searching, sorting and merging are tested without a screen. */
object AppList {

    private val byLabel = compareBy<InstalledApp, String>(String.CASE_INSENSITIVE_ORDER) { it.label }
        .thenBy { it.packageName }

    /**
     * [installed] plus any [selected] app that is no longer installed, narrowed by [filter] and [query],
     * alphabetically by label. A query matches the label or the application id, and every word in it
     * has to match somewhere, so "goo mail" finds Gmail from Google. Order never depends on the selection,
     * so ticking a box does not move the row under the user's finger.
     */
    fun rows(installed: List<InstalledApp>, selected: Set<String>, query: String, filter: AppFilter): List<AppRow> {
        val known = installed.map { it.packageName }.toSet()
        val missing = (selected - known).map { InstalledApp(it, it, installed = false) }
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }

        return (installed + missing)
            .asSequence()
            .filter { filter == AppFilter.ALL || it.packageName in selected }
            .filter { app ->
                words.all { app.label.lowercase().contains(it) || app.packageName.lowercase().contains(it) }
            }
            .sortedWith(byLabel)
            .map { AppRow(it, it.packageName in selected) }
            .toList()
    }
}
