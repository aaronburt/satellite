package uk.co.aaronburt.satellite.feature.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType

/** Callbacks for the connection fields of every transport, grouped to keep [SettingsScreen] manageable. */
data class ConnectionActions(
    val onHostChange: (String) -> Unit,
    val onPortChange: (String) -> Unit,
    val onUsernameChange: (String) -> Unit,
    val onPasswordChange: (String) -> Unit,
    val onUseTlsChange: (Boolean) -> Unit,
    val onWebhookUrlChange: (String) -> Unit,
    val onBearerTokenChange: (String) -> Unit,
    val onHomeAssistantUrlChange: (String) -> Unit,
    val onHomeAssistantTokenChange: (String) -> Unit
) {
    companion object {
        val None = ConnectionActions({}, {}, {}, {}, {}, {}, {}, {}, {})
    }
}

/** Broker fields. Turning TLS off asks for confirmation first. */
@Composable
internal fun MqttFields(state: SettingsUiState, fieldFocus: Map<String, FocusRequester>, actions: ConnectionActions) {
    var confirmDisableTls by remember { mutableStateOf(false) }
    BrokerFields(state, fieldFocus, actions)
    TlsToggle(
        useTls = state.useTls,
        enabled = !state.busy,
        onEnable = { actions.onUseTlsChange(true) },
        onDisable = { confirmDisableTls = true },
    )
    if (confirmDisableTls) {
        DisableTlsDialog(
            onConfirm = {
                confirmDisableTls = false
                actions.onUseTlsChange(false)
            },
            onDismiss = { confirmDisableTls = false },
        )
    }
}

@Composable
private fun BrokerFields(state: SettingsUiState, fieldFocus: Map<String, FocusRequester>, actions: ConnectionActions) {
    OutlinedTextField(
        value = state.host,
        isError = state.errors.containsKey("host"),
        supportingText = { state.errors["host"]?.let { Text(stringResource(it)) } },
        onValueChange = actions.onHostChange,
        enabled = !state.busy,
        label = { Text(stringResource(R.string.settings_host)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(fieldFocus.getValue("host"))
            .testTag("settings_host"),
    )
    OutlinedTextField(
        value = state.port,
        isError = state.errors.containsKey("port"),
        supportingText = { state.errors["port"]?.let { Text(stringResource(it)) } },
        onValueChange = actions.onPortChange,
        enabled = !state.busy,
        label = { Text(stringResource(R.string.settings_port)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(fieldFocus.getValue("port"))
            .testTag("settings_port"),
    )
    OutlinedTextField(
        value = state.username,
        onValueChange = actions.onUsernameChange,
        enabled = !state.busy,
        label = { Text(stringResource(R.string.settings_username_optional)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_username"),
    )
    CredentialField(
        input = CredentialInput(state.password, Credential.PASSWORD, enabled = !state.busy),
        onValueChange = actions.onPasswordChange,
        modifier = Modifier.fillMaxWidth().testTag("settings_password"),
    )
}

@Composable
private fun TlsToggle(useTls: Boolean, enabled: Boolean, onEnable: () -> Unit, onDisable: () -> Unit) {
    val tlsLabel = stringResource(R.string.use_tls)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.use_tls), modifier = Modifier.weight(1f))
        Switch(
            checked = useTls,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = tlsLabel },
            onCheckedChange = { checked -> if (checked) onEnable() else onDisable() },
        )
    }
    if (!useTls) {
        Text(
            text = stringResource(R.string.tls_disabled_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun DisableTlsDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_turn_off_encryption)) },
        text = { Text(stringResource(R.string.tls_confirmation)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.settings_turn_off_tls)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_keep_tls_on)) }
        },
    )
}

/** Webhook URL and optional bearer token. */
@Composable
internal fun WebhookFields(
    state: SettingsUiState,
    fieldFocus: Map<String, FocusRequester>,
    actions: ConnectionActions
) {
    OutlinedTextField(
        value = state.webhookUrl,
        isError = state.errors.containsKey("webhookUrl"),
        supportingText = { state.errors["webhookUrl"]?.let { Text(stringResource(it)) } },
        onValueChange = actions.onWebhookUrlChange,
        enabled = !state.busy,
        label = { Text(stringResource(R.string.settings_webhook_url)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(fieldFocus.getValue("webhookUrl"))
            .testTag("settings_webhook_url"),
    )
    CredentialField(
        input = CredentialInput(state.bearerToken, Credential.BEARER_TOKEN, enabled = !state.busy),
        onValueChange = actions.onBearerTokenChange,
        modifier = Modifier.fillMaxWidth().testTag("settings_bearer_token"),
    )
    if (state.webhookUrl.trim().startsWith("http://", ignoreCase = true)) {
        Text(
            text = stringResource(R.string.http_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/** Home Assistant URL and long-lived access token. */
@Composable
internal fun HomeAssistantFields(
    state: SettingsUiState,
    fieldFocus: Map<String, FocusRequester>,
    actions: ConnectionActions
) {
    OutlinedTextField(
        value = state.homeAssistantUrl,
        isError = state.errors.containsKey("homeAssistantUrl"),
        supportingText = { state.errors["homeAssistantUrl"]?.let { Text(stringResource(it)) } },
        onValueChange = actions.onHomeAssistantUrlChange,
        enabled = !state.busy,
        label = { Text(stringResource(R.string.settings_ha_url)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(fieldFocus.getValue("homeAssistantUrl"))
            .testTag("settings_ha_url"),
    )
    CredentialField(
        input = CredentialInput(
            value = state.homeAssistantToken,
            kind = Credential.ACCESS_TOKEN,
            enabled = !state.busy,
            error = state.errors["homeAssistantToken"],
        ),
        onValueChange = actions.onHomeAssistantTokenChange,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(fieldFocus.getValue("homeAssistantToken"))
            .testTag("settings_ha_token"),
    )
    Text(
        text = stringResource(R.string.settings_ha_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
