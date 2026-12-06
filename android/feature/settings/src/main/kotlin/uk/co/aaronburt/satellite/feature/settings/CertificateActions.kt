package uk.co.aaronburt.satellite.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import uk.co.aaronburt.satellite.model.Transport

/** Callbacks for the mutual-TLS section, grouped to keep [SettingsScreen]'s signature manageable. */
data class CertificateActions(
    val onPickClientCertificate: () -> Unit,
    val onChooseSystemCertificate: () -> Unit,
    val onClientCertificatePasswordChange: (String) -> Unit,
    val onClearClientCertificate: () -> Unit,
    val onPickCaCertificate: () -> Unit,
    val onClearCaCertificate: () -> Unit
) {
    companion object {
        val None = CertificateActions({}, {}, {}, {}, {}, {})
    }
}

/** What one certificate row shows: a title, the current value, and where errors and tests attach. */
private class CertificateEntry(
    val title: String,
    val current: String,
    val hasValue: Boolean,
    @StringRes val importLabel: Int,
    @StringRes val error: Int?,
    val tag: String
)

/** Client certificate and extra CA. Shared by every transport; used whenever the connection is encrypted. */
@Composable
internal fun MutualTlsSection(state: SettingsUiState, actions: CertificateActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.settings_mtls),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.settings_mtls_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        ClientCertificateRows(state, actions)
        CaCertificateRow(state, actions)

        val hasMaterial = state.clientCertificateName != null || state.caCertificateName != null
        if (state.transport == Transport.MQTT && !state.useTls && hasMaterial) {
            Text(
                text = stringResource(R.string.settings_mtls_plain_mqtt),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun ClientCertificateRows(state: SettingsUiState, actions: CertificateActions) {
    val name = state.clientCertificateName
    CertificateRow(
        entry = CertificateEntry(
            title = stringResource(R.string.settings_client_certificate),
            current = when {
                name != null && state.clientCertificateInSystemStore ->
                    stringResource(R.string.settings_client_certificate_system_store, name)
                name != null -> name
                state.clientCertificatePending -> stringResource(R.string.settings_client_certificate_pending)
                else -> stringResource(R.string.settings_client_certificate_none)
            },
            hasValue = name != null || state.clientCertificatePending,
            importLabel = R.string.settings_import_client_certificate,
            error = state.errors["clientCertificate"],
            tag = "settings_client_certificate",
        ),
        enabled = !state.busy,
        onPick = actions.onPickClientCertificate,
        onClear = actions.onClearClientCertificate,
        onPickSystem = actions.onChooseSystemCertificate,
    )
    if (state.clientCertificateUnavailable) {
        Text(
            text = stringResource(R.string.settings_client_certificate_unavailable),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("settings_client_certificate_unavailable"),
        )
    }
    if (state.clientCertificatePending) {
        CredentialField(
            input = CredentialInput(
                value = state.clientCertificatePassword,
                kind = Credential.CERTIFICATE_PASSWORD,
                enabled = !state.busy,
                error = state.errors["clientCertificatePassword"],
            ),
            onValueChange = actions.onClientCertificatePasswordChange,
            modifier = Modifier.fillMaxWidth().testTag("settings_client_certificate_password"),
        )
    }
}

@Composable
private fun CaCertificateRow(state: SettingsUiState, actions: CertificateActions) {
    CertificateRow(
        entry = CertificateEntry(
            title = stringResource(R.string.settings_ca_certificate),
            current = state.caCertificateName ?: stringResource(R.string.settings_client_certificate_none),
            hasValue = state.caCertificateName != null,
            importLabel = R.string.settings_import_ca_certificate,
            error = state.errors["caCertificate"],
            tag = "settings_ca_certificate",
        ),
        enabled = !state.busy,
        onPick = actions.onPickCaCertificate,
        onClear = actions.onClearCaCertificate,
    )
}

@Composable
private fun CertificateRow(
    entry: CertificateEntry,
    enabled: Boolean,
    onPick: () -> Unit,
    onClear: () -> Unit,
    onPickSystem: (() -> Unit)? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text = entry.title, style = MaterialTheme.typography.bodySmall)
        Text(
            text = entry.current,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag("${entry.tag}_name"),
        )
        // Wraps onto a second line on narrow screens rather than squeezing a button's label.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedButton(onClick = onPick, enabled = enabled, modifier = Modifier.testTag("${entry.tag}_import")) {
                Text(stringResource(if (entry.hasValue) R.string.settings_replace_certificate else entry.importLabel))
            }
            onPickSystem?.let { pickSystem ->
                OutlinedButton(
                    onClick = pickSystem,
                    enabled = enabled,
                    modifier = Modifier.testTag("${entry.tag}_system"),
                ) {
                    Text(stringResource(R.string.settings_choose_system_certificate))
                }
            }
            if (entry.hasValue) {
                TextButton(onClick = onClear, enabled = enabled, modifier = Modifier.testTag("${entry.tag}_remove")) {
                    Text(stringResource(R.string.settings_remove))
                }
            }
        }
        entry.error?.let {
            Text(
                text = stringResource(it),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
