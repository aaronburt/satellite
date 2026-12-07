package uk.co.aaronburt.satellite.feature.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ElevatedCard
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

/**
 * The Calls section: the "Report calls" switch. It shows on only while the user wants it and Android has
 * granted the call log permission, so it never claims more than is true.
 */
@Composable
internal fun CallLogSection(callLog: CallLogViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val enabled by callLog.enabled.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(context.isGranted(Manifest.permission.READ_CALL_LOG)) }
    val askForCallLog = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { answer ->
        granted = answer
        // The switch goes on only once Android has said yes: the user asked for calls to be reported, and
        // the answer to "may it read them" decides whether that can happen.
        callLog.setEnabled(answer)
        if (!answer) Toast.makeText(context, R.string.call_log_denied, Toast.LENGTH_LONG).show()
    }
    // The permission can be changed in system settings while this screen is away.
    LifecycleResumeEffect(Unit) {
        granted = context.isGranted(Manifest.permission.READ_CALL_LOG)
        onPauseOrDispose { }
    }

    Text(
        text = stringResource(R.string.settings_calls).uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp).semantics { heading() },
    )
    ElevatedCard {
        CallLogRow(
            on = enabled && granted,
            onChange = { wanted ->
                when {
                    !wanted -> callLog.setEnabled(false)
                    granted -> callLog.setEnabled(true)
                    else -> askForCallLog.launch(Manifest.permission.READ_CALL_LOG)
                }
            },
        )
    }
}

/** Call log: what it does, and the switch. Switching on asks Android for the call log permission first. */
@Composable
private fun CallLogRow(on: Boolean, onChange: (Boolean) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column {
            Text(stringResource(R.string.call_log_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(R.string.call_log_rationale),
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
                text = stringResource(R.string.call_log_switch),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Switch(
                checked = on,
                onCheckedChange = onChange,
                modifier = Modifier.testTag("permissions_call_log"),
            )
        }
    }
}

private fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
