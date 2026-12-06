package uk.co.aaronburt.satellite.feature.settings.notifications

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.co.aaronburt.satellite.designsystem.theme.SatelliteTheme
import uk.co.aaronburt.satellite.feature.settings.R

@Composable
fun NotificationsRoute(viewModel: NotificationsViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // The user changes notification access in a system screen, so look again whenever they come back.
    LifecycleResumeEffect(Unit) {
        viewModel.refreshAccess()
        onPauseOrDispose { }
    }

    NotificationsScreen(
        state = state,
        actions = NotificationsActions(
            onEnabledChange = viewModel::onEnabledChange,
            onOpenAccessSettings = {
                if (!NotificationAccess.openSettings(context)) {
                    Toast.makeText(context, R.string.notifications_access_unavailable, Toast.LENGTH_LONG).show()
                }
            },
            onQueryChange = viewModel::onQueryChange,
            onFilterChange = viewModel::onFilterChange,
            onAppToggle = viewModel::onAppToggle,
            onSelectShown = viewModel::onSelectShown,
            onClearSelection = viewModel::onClearSelection,
        ),
    )
}

@Composable
fun NotificationsScreen(state: NotificationsUiState, actions: NotificationsActions, modifier: Modifier = Modifier) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { SwitchCard(state, actions) }
        item { AccessCard(state, actions) }
        item { PickerHeader(state, actions) }

        when {
            state.loading -> item { Loading() }
            state.rows.isEmpty() -> item { EmptyMessage(state) }
            else -> items(state.rows, key = { it.app.packageName }) { row ->
                AppRowItem(row, onToggle = { actions.onAppToggle(row.app.packageName, it) })
            }
        }
    }
}

@Composable
private fun SwitchCard(state: NotificationsUiState, actions: NotificationsActions) {
    val title = stringResource(R.string.notifications_switch_title)
    ElevatedCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = stringResource(R.string.notifications_switch_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.enabled,
                    onCheckedChange = actions.onEnabledChange,
                    modifier = Modifier.testTag("notifications_enabled").semantics { contentDescription = title },
                )
            }
            Text(
                text = stringResource(R.string.notifications_privacy),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AccessCard(state: NotificationsUiState, actions: NotificationsActions) {
    ElevatedCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.notifications_access_title), style = MaterialTheme.typography.bodyLarge)
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                if (state.accessGranted) {
                    Text(
                        text = stringResource(R.string.settings_granted),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.notifications_access_needed),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.needsAccess) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            if (!state.accessGranted) {
                Text(
                    text = stringResource(R.string.notifications_access_restricted_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(
                onClick = actions.onOpenAccessSettings,
                modifier = Modifier.fillMaxWidth().testTag("notifications_open_access"),
            ) {
                Text(stringResource(R.string.notifications_access_open))
            }
        }
    }
}

@Composable
private fun PickerHeader(state: NotificationsUiState, actions: NotificationsActions) {
    val focus = LocalFocusManager.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.notifications_apps_title).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp).semantics { heading() },
        )
        OutlinedTextField(
            value = state.query,
            onValueChange = actions.onQueryChange,
            label = { Text(stringResource(R.string.notifications_search)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = { actions.onQueryChange("") }) {
                        Icon(
                            Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.notifications_clear_search)
                        )
                    }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth().testTag("notifications_search"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = state.filter == AppFilter.ALL,
                onClick = { actions.onFilterChange(AppFilter.ALL) },
                label = { Text(stringResource(R.string.notifications_filter_all)) },
            )
            FilterChip(
                selected = state.filter == AppFilter.SELECTED,
                onClick = { actions.onFilterChange(AppFilter.SELECTED) },
                label = { Text(stringResource(R.string.notifications_filter_selected, state.selectedCount)) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = actions.onSelectShown, enabled = state.canSelectShown) {
                Text(stringResource(R.string.notifications_select_shown))
            }
            TextButton(onClick = actions.onClearSelection, enabled = state.selectedCount > 0) {
                Text(stringResource(R.string.notifications_clear_all))
            }
        }
        Text(
            text = stringResource(R.string.notifications_apps_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Loading() {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(stringResource(R.string.notifications_loading))
    }
}

@Composable
private fun EmptyMessage(state: NotificationsUiState) {
    val message = when {
        state.query.isNotBlank() -> stringResource(R.string.notifications_empty_search, state.query.trim())
        state.filter == AppFilter.SELECTED -> stringResource(R.string.notifications_empty_selected)
        else -> stringResource(R.string.notifications_empty_apps)
    }
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun AppRowItem(row: AppRow, onToggle: (Boolean) -> Unit) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = row.selected, role = Role.Checkbox, onValueChange = onToggle)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AppIcon(row.app.packageName)
            Column(Modifier.weight(1f)) {
                Text(
                    row.app.label,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (row.app.installed) {
                        row.app.packageName
                    } else {
                        stringResource(
                            R.string.notifications_not_installed
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // The whole row toggles; the box only shows the state.
            Checkbox(checked = row.selected, onCheckedChange = null)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private val IconSize = 40.dp

@Composable
private fun AppIcon(packageName: String) {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { IconSize.roundToPx() }
    val icon by produceState<ImageBitmap?>(AppIconCache.get(packageName), packageName) {
        if (value == null) value = withContext(Dispatchers.IO) { AppIconCache.load(context, packageName, sizePx) }
    }
    val bitmap = icon
    if (bitmap != null) {
        Image(bitmap = bitmap, contentDescription = null, modifier = Modifier.size(IconSize))
    } else {
        Spacer(Modifier.size(IconSize))
    }
}

@Suppress("UnusedPrivateMember") // Used by Android Studio previews.
@Preview(name = "Light", showBackground = true)
@Composable
private fun NotificationsScreenPreview() {
    SatelliteTheme {
        NotificationsScreen(
            state = NotificationsUiState(
                enabled = true,
                loading = false,
                selectedCount = 1,
                rows = listOf(
                    AppRow(InstalledApp("com.example.chat", "Chat"), selected = true),
                    AppRow(InstalledApp("com.example.mail", "Mail"), selected = false),
                ),
            ),
            actions = NotificationsActions.None,
        )
    }
}
