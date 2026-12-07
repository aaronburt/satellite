package uk.co.aaronburt.satellite.reporter

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The questions Satellite asks Home Assistant's websocket API before it creates buttons, and how it
 * reads the answers: which device is this phone, does its notify service exist, which helpers are
 * already there.
 */
internal object HomeAssistantLookup {

    fun deviceRegistryRequest(id: Int): String = request(id, "config/device_registry/list")

    fun servicesRequest(id: Int): String = request(id, "get_services")

    fun templateEntriesRequest(id: Int): String =
        JSONObject().put("id", id).put("type", "config_entries/get").put("domain", "template").toString()

    private fun request(id: Int, type: String) = JSONObject().put("id", id).put("type", type).toString()

    // --- reading the answers ---

    /** What Home Assistant answered to one websocket request. */
    sealed interface Reply {
        data class Success(val result: Any?) : Reply

        /** Home Assistant refused it; `unauthorized` means the token's user is not an administrator. */
        data class Error(val code: String) : Reply
    }

    /** The reply to request [id] in [frame], or `null` if the frame is something else. */
    fun parseReply(frame: String, id: Int): Reply? {
        val json = try {
            JSONObject(frame)
        } catch (_: JSONException) {
            return null
        }
        if (json.optString("type") != "result" || json.optInt("id", -1) != id) return null
        if (json.optBoolean("success", false)) return Reply.Success(json.opt("result"))
        return Reply.Error(json.optJSONObject("error")?.optString("code").orEmpty())
    }

    /** The Home Assistant id of the phone's device: the one whose identifiers include `mobile_app` and [deviceId]. */
    fun findDevice(registry: Any?, deviceId: String): String? {
        val devices = registry as? JSONArray ?: return null
        return (0 until devices.length())
            .mapNotNull { devices.optJSONObject(it) }
            .firstOrNull { it.hasIdentifier(MOBILE_APP_DOMAIN, deviceId) }
            ?.optString("id")
            ?.takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.hasIdentifier(domain: String, id: String): Boolean {
        val identifiers = optJSONArray("identifiers") ?: return false
        return (0 until identifiers.length())
            .mapNotNull { identifiers.optJSONArray(it) }
            .any { it.optString(0) == domain && it.optString(1) == id }
    }

    /** Whether `notify.[service]` exists. */
    fun hasNotifyService(services: Any?, service: String): Boolean =
        (services as? JSONObject)?.optJSONObject("notify")?.has(service) == true

    /** The titles of the template helpers that already exist. */
    fun existingTitles(entries: Any?): Set<String> {
        val list = entries as? JSONArray ?: return emptySet()
        return (0 until list.length()).mapNotNull { list.optJSONObject(it)?.optString("title") }.toSet()
    }

    private const val MOBILE_APP_DOMAIN = "mobile_app"
}
