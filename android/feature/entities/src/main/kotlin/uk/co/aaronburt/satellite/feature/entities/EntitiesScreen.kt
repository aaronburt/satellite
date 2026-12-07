package uk.co.aaronburt.satellite.feature.entities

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import uk.co.aaronburt.satellite.designsystem.theme.SatelliteTheme

@Composable
fun EntitiesScreen(
    state: EntitiesUiState,
    onControlToggled: (String, Boolean) -> Unit,
    onAddButtons: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionLabel("Sensors")
        ElevatedCard {
            Column(Modifier.fillMaxWidth()) {
                state.sensors.forEachIndexed { index, row ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    SensorRow(row)
                }
            }
        }

        SectionLabel("Controls")
        Text(
            text = "Off by default. Turn one on to let Home Assistant change it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        ElevatedCard {
            Column(Modifier.fillMaxWidth()) {
                state.controls.forEachIndexed { index, control ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    ControlItem(control, onControlToggled)
                }
            }
        }

        state.buttons?.let { HomeAssistantButtonsCard(it, onAddButtons) }
    }
}

/**
 * One-tap Ring / Stop ringing / Locate buttons for the phone's device in Home Assistant. Home Assistant's
 * mobile app integration cannot create buttons itself, so the app creates them as helpers on request.
 */
@Composable
private fun HomeAssistantButtonsCard(card: ButtonsCard, onAddButtons: () -> Unit) {
    SectionLabel("Buttons in Home Assistant")
    ElevatedCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Home Assistant can't show real buttons for this phone on its own. Add one-tap Ring, " +
                    "Stop ringing and Locate buttons to the phone's device. They are template helpers, made with " +
                    "your token, so it must belong to an administrator. Delete them in Home Assistant to remove them.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onAddButtons,
                enabled = !card.busy,
                modifier = Modifier.testTag("add_buttons"),
            ) {
                Text(if (card.busy) "Adding\u2026" else "Add buttons to Home Assistant")
            }
            card.message?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (card.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("add_buttons_message"),
                )
            }
        }
    }
}

@Composable
private fun SensorRow(row: EntityRow) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = row.label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = row.value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun ControlItem(control: ControlRow, onControlToggled: (String, Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = control.label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (control.available) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Text(
                text = if (!control.available) {
                    "Not supported on this device"
                } else {
                    "${control.value} \u00b7 " + if (control.enabled) {
                        "Visible to Home Assistant"
                    } else {
                        "Hidden from Home Assistant"
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = control.enabled,
            onCheckedChange = { onControlToggled(control.key, it) },
            enabled = control.available,
            modifier = Modifier.testTag("control_${control.key}"),
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp),
    )
}

@Preview(showBackground = true)
@Composable
private fun EntitiesScreenPreview() {
    SatelliteTheme {
        EntitiesScreen(
            state = EntitiesUiState(
                sensors = listOf(
                    EntityRow("battery", "Battery", "78%"),
                    EntityRow("charging", "Charging", "On"),
                    EntityRow("wifi_ssid", "Wi-Fi network", "HomeNet"),
                ),
                controls = listOf(
                    ControlRow("volume_media", "Media volume", "70%", enabled = false),
                    ControlRow("mic_muted", "Microphone muted", "Live", enabled = false, available = false),
                ),
                buttons = ButtonsCard(message = "Added 3 buttons to the phone's device in Home Assistant."),
            ),
            onControlToggled = { _, _ -> },
            onAddButtons = {},
        )
    }
}
