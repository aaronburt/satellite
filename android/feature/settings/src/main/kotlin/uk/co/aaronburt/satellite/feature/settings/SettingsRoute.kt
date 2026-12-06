package uk.co.aaronburt.satellite.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

@Composable
fun SettingsRoute(onOpenNotifications: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // PKCS#12 files have no reliable MIME type, so the picker must not filter by it.
    val pickClientCertificate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { viewModel.onClientCertificateFile(readCertificateFile(context, uri)) }
    }
    val pickCaCertificate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { viewModel.onCaCertificateFile(readCertificateFile(context, uri)) }
    }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshUpdateCapabilities()
        onPauseOrDispose { }
    }

    SettingsScreen(
        state = state,
        onDeviceNameChange = viewModel::onDeviceNameChange,
        onThemeChange = viewModel::onThemeChange,
        onReportingChange = viewModel::onReportingChange,
        onUpdateModeChange = viewModel::onUpdateModeChange,
        onUpdateIntervalChange = viewModel::onUpdateIntervalChange,
        onTransportChange = viewModel::onTransportChange,
        connection = ConnectionActions(
            onHostChange = viewModel::onHostChange,
            onPortChange = viewModel::onPortChange,
            onUsernameChange = viewModel::onUsernameChange,
            onPasswordChange = viewModel::onPasswordChange,
            onUseTlsChange = viewModel::onUseTlsChange,
            onWebhookUrlChange = viewModel::onWebhookUrlChange,
            onBearerTokenChange = viewModel::onBearerTokenChange,
            onHomeAssistantUrlChange = viewModel::onHomeAssistantUrlChange,
            onHomeAssistantTokenChange = viewModel::onHomeAssistantTokenChange,
        ),
        certificates = CertificateActions(
            onPickClientCertificate = { pickClientCertificate.launch(arrayOf("*/*")) },
            onChooseSystemCertificate = {
                context.findActivity()?.let { chooseSystemCertificate(it, viewModel::onSystemCertificateChosen) }
            },
            onClientCertificatePasswordChange = viewModel::onClientCertificatePasswordChange,
            onClearClientCertificate = viewModel::onClearClientCertificate,
            onPickCaCertificate = { pickCaCertificate.launch(arrayOf("*/*")) },
            onClearCaCertificate = viewModel::onClearCaCertificate,
        ),
        onSave = viewModel::save,
        onTest = viewModel::onTest,
        onCheckForUpdates = viewModel::onCheckForUpdates,
        onInstallUpdate = viewModel::onInstallUpdate,
        onOpenInstallSettings = { context.startActivity(viewModel.unknownSourcesIntent()) },
        onOpenNotifications = onOpenNotifications,
    )
}
