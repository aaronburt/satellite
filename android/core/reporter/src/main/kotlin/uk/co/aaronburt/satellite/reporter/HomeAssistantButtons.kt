package uk.co.aaronburt.satellite.reporter

import java.text.Normalizer
import java.util.Locale
import uk.co.aaronburt.satellite.discovery.EntityCatalog

/**
 * The messages and pure rules behind the one-tap **Ring / Stop ringing / Locate** buttons that
 * Satellite can add to the phone's device in Home Assistant.
 *
 * Home Assistant's mobile app integration can only create sensors, so these are not created by the
 * app: they are **template buttons** (the "Template" helper) attached to the phone's device, each
 * one pressing `notify.mobile_app_<phone>` with the message [HomeAssistantPush] already understands.
 * The app creates them through Home Assistant's own config flow, using the long-lived token.
 */
internal object HomeAssistantButtons {

    /** One button: its name in Home Assistant, the notification message it sends, and the control that gates it. */
    enum class Button(val label: String, val message: String, val control: String) {
        RING("Ring", HomeAssistantPush.MESSAGE_RING, EntityCatalog.CONTROL_FIND_PHONE),
        STOP("Stop ringing", HomeAssistantPush.MESSAGE_STOP_RINGING, EntityCatalog.CONTROL_FIND_PHONE),
        LOCATE("Locate", HomeAssistantPush.MESSAGE_LOCATE, EntityCatalog.CONTROL_LOCATE)
    }

    /** The buttons whose control is switched on: a button for a control that is off would do nothing. */
    fun wanted(enabledControls: Set<String>): List<Button> = Button.entries.filter { it.control in enabledControls }

    /** The helper's name: its entity's name (`button.pixel_8_ring`), and how a repeat run recognises it. */
    fun title(deviceName: String, button: Button): String = "${deviceName.trim()} ${button.label}"

    /**
     * Home Assistant's name for the phone's notify service: `slugify(device name)` after
     * `mobile_app_`. Close to Home Assistant's rule (ASCII, lower case, runs of anything else become
     * `_`); the real list of services is checked before anything is created, so a name this gets
     * wrong is reported instead of producing a button that does nothing.
     */
    fun notifyService(deviceName: String): String = "mobile_app_" + slugify(deviceName)

    fun slugify(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"), "")
        .replace("'", "")
        .lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), "_")
        .trim('_')
}
