package uk.co.aaronburt.satellite.feature.settings.notifications

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import uk.co.aaronburt.satellite.common.coroutines.DispatchersProvider
import uk.co.aaronburt.satellite.datastore.SettingsRepository

/**
 * The notification forwarding screen: the switch, whether Android's Notification access is on, and the
 * app picker. Choices are saved as they are made; there is no Save button.
 */
@HiltViewModel
class NotificationsViewModel internal constructor(
    private val settingsRepository: SettingsRepository,
    private val apps: InstalledAppsSource,
    private val accessGranted: () -> Boolean
) : ViewModel() {

    @Inject
    constructor(
        settingsRepository: SettingsRepository,
        dispatchers: DispatchersProvider,
        @ApplicationContext context: Context
    ) : this(
        settingsRepository,
        PackageManagerAppsSource(context, dispatchers),
        { NotificationAccess.isGranted(context) },
    )

    private val installed = MutableStateFlow<List<InstalledApp>?>(null)
    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(AppFilter.ALL)
    private val access = MutableStateFlow(accessGranted())

    val uiState: StateFlow<NotificationsUiState> = combine(
        settingsRepository.notificationSettings,
        installed,
        query,
        filter,
        access,
    ) { settings, list, text, mode, hasAccess ->
        val rows = AppList.rows(list.orEmpty(), settings.packages, text, mode)
        NotificationsUiState(
            enabled = settings.enabled,
            accessGranted = hasAccess,
            loading = list == null,
            query = text,
            filter = mode,
            rows = rows,
            selectedCount = settings.packages.size,
            canSelectShown = text.isNotBlank() && rows.any { !it.selected },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), NotificationsUiState())

    init {
        reloadApps()
    }

    /** Reads the installed apps again, e.g. after the user installed one while this screen was open. */
    fun reloadApps() {
        viewModelScope.launch { installed.value = apps.launchableApps() }
    }

    /** Asks Android again whether notification access is on; it changes in a screen outside this app. */
    fun refreshAccess() {
        access.value = accessGranted()
    }

    fun onEnabledChange(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.saveNotificationsEnabled(enabled) }
    }

    fun onQueryChange(value: String) = query.update { value }

    fun onFilterChange(value: AppFilter) = filter.update { value }

    fun onAppToggle(packageName: String, selected: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationAppSelected(packageName, selected) }
    }

    /** Picks every app the current search shows. Only while searching, so it cannot pick everything at once. */
    fun onSelectShown() {
        if (query.value.isBlank()) return
        viewModelScope.launch {
            val picked = settingsRepository.notificationSettings.first().packages
            val shown = AppList.rows(installed.value.orEmpty(), picked, query.value, filter.value)
            settingsRepository.saveNotificationApps(picked + shown.map { it.app.packageName })
        }
    }

    fun onClearSelection() {
        viewModelScope.launch { settingsRepository.saveNotificationApps(emptySet()) }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
