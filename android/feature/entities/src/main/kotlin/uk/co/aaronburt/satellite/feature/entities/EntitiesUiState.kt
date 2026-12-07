package uk.co.aaronburt.satellite.feature.entities

/** One read-only entity row: the Home Assistant key, its label and the value. */
data class EntityRow(val key: String, val label: String, val value: String)

/**
 * One controllable entity row.
 *
 * @property enabled whether Home Assistant is allowed to change it (off by default)
 * @property available whether this device can actually honour it
 */
data class ControlRow(
    val key: String,
    val label: String,
    val value: String,
    val enabled: Boolean,
    val available: Boolean = true
)

/**
 * The "buttons in Home Assistant" card, shown only on the Home Assistant transport while a control that
 * has buttons is on.
 *
 * @property busy the buttons are being created
 * @property message how the last attempt ended, or `null` before one
 * @property failed whether [message] reports a problem
 */
data class ButtonsCard(val busy: Boolean = false, val message: String? = null, val failed: Boolean = false)

data class EntitiesUiState(
    val sensors: List<EntityRow> = emptyList(),
    val controls: List<ControlRow> = emptyList(),
    val buttons: ButtonsCard? = null
)
