package uk.co.aaronburt.satellite.feature.settings.notifications

/**
 * @property enabled the master switch for forwarding.
 * @property accessGranted Android's Notification access is on for this app.
 * @property loading the installed apps have not been read yet.
 * @property query what the user typed in the search box.
 * @property rows the apps to show, after searching and filtering.
 * @property selectedCount how many apps are picked in all, however they are filtered.
 * @property canSelectShown "select shown" is offered: only while searching, so a single tap cannot pick every app.
 */
data class NotificationsUiState(
    val enabled: Boolean = false,
    val accessGranted: Boolean = false,
    val loading: Boolean = true,
    val query: String = "",
    val filter: AppFilter = AppFilter.ALL,
    val rows: List<AppRow> = emptyList(),
    val selectedCount: Int = 0,
    val canSelectShown: Boolean = false
) {
    /** Forwarding is on and an app is picked, but Android will not deliver any notifications yet. */
    val needsAccess: Boolean get() = enabled && !accessGranted
}
