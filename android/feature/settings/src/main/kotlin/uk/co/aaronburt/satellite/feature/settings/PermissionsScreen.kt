package uk.co.aaronburt.satellite.feature.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.co.aaronburt.satellite.feature.settings.notifications.NotificationAccess

private data class RuntimePermission(
    val permission: String,
    val label: Int,
    val rationale: Int,
    val group: Int,
    val minSdk: Int = 0,
    val maxSdk: Int = Int.MAX_VALUE
)

private fun runtimePermissions(): List<RuntimePermission> = buildList {
    add(
        RuntimePermission(
            Manifest.permission.ACCESS_FINE_LOCATION,
            R.string.settings_precise_location,
            R.string.permission_fine_rationale,
            R.string.settings_sensors,
        ),
    )
    add(
        RuntimePermission(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            R.string.settings_approximate_location,
            R.string.permission_coarse_rationale,
            R.string.settings_sensors,
        ),
    )
    add(
        RuntimePermission(
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            R.string.settings_background_location,
            R.string.permission_background_rationale,
            R.string.settings_sensors,
            minSdk = Build.VERSION_CODES.Q,
        ),
    )
    add(
        RuntimePermission(
            Manifest.permission.READ_PHONE_STATE,
            R.string.settings_phone_state,
            R.string.permission_phone_rationale,
            R.string.settings_sensors,
        ),
    )
    add(
        RuntimePermission(
            Manifest.permission.POST_NOTIFICATIONS,
            R.string.settings_notifications,
            R.string.permission_notification_rationale,
            R.string.settings_reliability,
            minSdk = Build.VERSION_CODES.TIRAMISU,
        ),
    )
}.filter { Build.VERSION.SDK_INT in it.minSdk..it.maxSdk }

@Composable
fun PermissionsScreen(modifier: Modifier = Modifier, deviceAdmin: DeviceAdminViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val deviceAdminActive by deviceAdmin.active.collectAsStateWithLifecycle()
    val enableDeviceAdmin = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        deviceAdmin.refresh()
    }
    val deviceAdminExplanation = stringResource(R.string.device_admin_explanation)
    val permissions = remember { runtimePermissions() }
    var granted by remember {
        mutableStateOf(permissions.associate { it.permission to context.isGranted(it.permission) })
    }

    // Notification access is a switch in system settings, not a runtime permission, so it is
    // tracked on its own and does not count towards the runtime permissions above.
    var notificationAccess by remember { mutableStateOf(NotificationAccess.isGranted(context)) }

    var doNotDisturbAccess by remember { mutableStateOf(DoNotDisturbAccess.isGranted(context)) }

    LifecycleResumeEffect(Unit) {
        granted = permissions.associate { it.permission to context.isGranted(it.permission) }
        notificationAccess = NotificationAccess.isGranted(context)
        doNotDisturbAccess = DoNotDisturbAccess.isGranted(context)
        deviceAdmin.refresh()
        onPauseOrDispose { }
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        granted = granted + result
    }

    val grantedCount = permissions.count { granted[it.permission] == true }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ElevatedCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.permissions_count, grantedCount, permissions.size),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(R.string.settings_more_unlocks_more_entities),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LinearProgressIndicator(
                    progress = { grantedCount.toFloat() / permissions.size },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                )
            }
        }

        permissions.groupBy { it.group }.forEach { (group, items) ->
            SectionLabel(stringResource(group))
            ElevatedCard {
                Column(Modifier.fillMaxWidth()) {
                    items.forEachIndexed { index, item ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        PermissionRow(
                            item = item,
                            granted = granted[item.permission] == true,
                            onGrant = { launcher.launch(requestFor(item.permission, granted)) },
                        )
                    }
                }
            }
        }

        CallLogSection()

        SectionLabel(stringResource(R.string.settings_special_access))
        ElevatedCard {
            Column(Modifier.fillMaxWidth()) {
                NotificationAccessRow(
                    granted = notificationAccess,
                    onOpen = {
                        if (!NotificationAccess.openSettings(context)) {
                            Toast.makeText(context, R.string.notifications_access_unavailable, Toast.LENGTH_LONG).show()
                        }
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DoNotDisturbAccessRow(
                    granted = doNotDisturbAccess,
                    onOpen = {
                        if (!DoNotDisturbAccess.openSettings(context)) {
                            Toast.makeText(context, R.string.dnd_access_unavailable, Toast.LENGTH_LONG).show()
                        }
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DeviceAdminRow(
                    active = deviceAdminActive,
                    onChange = { wanted ->
                        if (!wanted) {
                            deviceAdmin.disable()
                        } else {
                            val launched = runCatching {
                                enableDeviceAdmin.launch(deviceAdmin.enableIntent(deviceAdminExplanation))
                            }.isSuccess
                            if (!launched) {
                                Toast.makeText(context, R.string.device_admin_unavailable, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                )
            }
        }

        SectionLabel(stringResource(R.string.settings_battery))
        ElevatedCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column {
                    Text(
                        stringResource(R.string.settings_battery_optimisation),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = stringResource(R.string.battery_rationale),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(
                    onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                        )
                    },
                ) {
                    Text(stringResource(R.string.open_battery_settings))
                }
            }
        }
    }
}

/**
 * What to ask the system for. Android refuses background location until precise
 * location is held, so that row first asks for the foreground pair.
 */
private fun requestFor(permission: String, granted: Map<String, Boolean>): Array<String> =
    if (permission == Manifest.permission.ACCESS_BACKGROUND_LOCATION &&
        granted[Manifest.permission.ACCESS_FINE_LOCATION] != true
    ) {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    } else {
        arrayOf(permission)
    }

@Composable
private fun PermissionRow(item: RuntimePermission, granted: Boolean, onGrant: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column {
            Text(stringResource(item.label), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(item.rationale),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (granted) {
            Text(
                text = stringResource(R.string.settings_granted),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier,
            )
        } else {
            Button(onClick = onGrant) {
                Text(stringResource(R.string.grant_permission, stringResource(item.label)))
            }
        }
    }
}

/** Notification access: the status, and the way to the system screen where it is switched on. */
@Composable
private fun NotificationAccessRow(granted: Boolean, onOpen: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column {
            Text(stringResource(R.string.notifications_access_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(R.string.permission_notification_access_rationale),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (granted) {
            Text(
                text = stringResource(R.string.settings_granted),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else {
            Text(
                text = stringResource(R.string.notifications_access_restricted_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(onClick = onOpen, modifier = Modifier.testTag("permissions_notification_access")) {
            Text(stringResource(R.string.notifications_access_open))
        }
    }
}

/** Do Not Disturb access: the status, and the way to the system screen where it is switched on. */
@Composable
private fun DoNotDisturbAccessRow(granted: Boolean, onOpen: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column {
            Text(stringResource(R.string.dnd_access_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(R.string.permission_dnd_access_rationale),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (granted) {
            Text(
                text = stringResource(R.string.settings_granted),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Button(onClick = onOpen, modifier = Modifier.testTag("permissions_dnd_access")) {
            Text(stringResource(R.string.dnd_access_open))
        }
    }
}

/** Device admin: what it does, and the switch. Switching on opens the system's own confirmation screen. */
@Composable
private fun DeviceAdminRow(active: Boolean, onChange: (Boolean) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column {
            Text(stringResource(R.string.device_admin_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(R.string.device_admin_rationale),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.device_admin_switch),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Switch(
                checked = active,
                onCheckedChange = onChange,
                modifier = Modifier.testTag("permissions_device_admin"),
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp).semantics { heading() },
    )
}

private fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
