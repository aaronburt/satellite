package uk.co.aaronburt.satellite.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation

/** What a [CredentialField] holds: its label and the wording of its show/hide button. */
internal enum class Credential(@StringRes val label: Int, @StringRes val show: Int, @StringRes val hide: Int) {
    PASSWORD(R.string.settings_password_optional, R.string.show_password, R.string.hide_password),
    BEARER_TOKEN(R.string.settings_bearer_token_optional, R.string.show_token, R.string.hide_token),
    ACCESS_TOKEN(R.string.settings_ha_token, R.string.show_token, R.string.hide_token),
    CERTIFICATE_PASSWORD(R.string.settings_client_certificate_password, R.string.show_password, R.string.hide_password)
}

/**
 * What a [CredentialField] shows.
 *
 * @property error string resource shown under the field, if it is invalid.
 */
internal data class CredentialInput(
    val value: String,
    val kind: Credential,
    val enabled: Boolean,
    @StringRes val error: Int? = null
)

/** A masked text field with a show/hide button. */
@Composable
internal fun CredentialField(input: CredentialInput, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    val kind = input.kind
    OutlinedTextField(
        value = input.value,
        onValueChange = onValueChange,
        enabled = input.enabled,
        isError = input.error != null,
        supportingText = input.error?.let { { Text(stringResource(it)) } },
        label = { Text(stringResource(kind.label)) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            TextButton(onClick = { visible = !visible }) {
                Text(stringResource(if (visible) kind.hide else kind.show))
            }
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = modifier,
    )
}
