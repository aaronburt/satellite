package uk.co.aaronburt.satellite.reporter

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import uk.co.aaronburt.satellite.reporter.HomeAssistantButtons.Button

/**
 * Home Assistant's config flow for the "Template" helper, as its REST API speaks it: start, pick "button", fill
 * in the form.
 */
internal object HomeAssistantConfigFlow {

    /** The address of Home Assistant's config flow API at [baseUrl]. */
    fun url(baseUrl: String, flowId: String? = null): String {
        val root = baseUrl.trim().trimEnd('/').removeSuffix("/api").trimEnd('/')
        return "$root/api/config/config_entries/flow" + flowId?.let { "/$it" }.orEmpty()
    }

    fun startBody(): String = JSONObject().put("handler", "template").put("show_advanced_options", false).toString()

    fun menuChoiceBody(): String = JSONObject().put("next_step_id", "button").toString()

    /** The form of the template button helper: its name, what it does when pressed, and the device it belongs to. */
    fun buttonBody(name: String, service: String, button: Button, haDeviceId: String): String = JSONObject()
        .put("name", name)
        .put(
            "press",
            JSONArray().put(
                JSONObject()
                    .put("action", "notify.$service")
                    .put("data", JSONObject().put("message", button.message)),
            ),
        )
        .put("device_id", haDeviceId)
        .toString()

    /** The step type of a config flow answer (`menu`, `form`, `create_entry`, `abort`), or `null` if it is not one. */
    fun step(body: String): FlowStep? {
        val json = try {
            JSONObject(body)
        } catch (_: JSONException) {
            return null
        }
        val flowId = json.optString("flow_id").takeIf { it.isNotEmpty() }
        return FlowStep(json.optString("type"), flowId)
    }

    data class FlowStep(val type: String, val flowId: String?)
}
