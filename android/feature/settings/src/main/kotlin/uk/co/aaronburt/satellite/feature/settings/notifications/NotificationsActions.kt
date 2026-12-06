package uk.co.aaronburt.satellite.feature.settings.notifications

/** What the screen can ask for. */
data class NotificationsActions(
    val onEnabledChange: (Boolean) -> Unit,
    val onOpenAccessSettings: () -> Unit,
    val onQueryChange: (String) -> Unit,
    val onFilterChange: (AppFilter) -> Unit,
    val onAppToggle: (String, Boolean) -> Unit,
    val onSelectShown: () -> Unit,
    val onClearSelection: () -> Unit
) {
    companion object {
        val None = NotificationsActions({}, {}, {}, {}, { _, _ -> }, {}, {})
    }
}
