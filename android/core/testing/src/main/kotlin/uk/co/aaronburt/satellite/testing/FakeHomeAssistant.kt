package uk.co.aaronburt.satellite.testing

import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject

/**
 * A stand-in for the parts of Home Assistant the mobile app transport talks to: registering a
 * device, the webhook that creates and updates its sensors, and deleting a state. It follows
 * Home Assistant's observable behaviour closely enough to catch the mistakes that matter:
 * entities must be registered before they get states, an unknown webhook answers `410` (deleted
 * while running) or an empty `200` (forgotten across a restart), and registrations need the token.
 *
 * Use [handle] as a [MtlsTestServer] responder, or call it from a mock web server.
 */
@Suppress("TooManyFunctions") // one handler per endpoint
class FakeHomeAssistant(
    /** The long-lived access token `/api/mobile_app/registrations` and `/api/states` require. */
    private val token: String = "llat",
    /** Returned as `cloudhook_url` in registrations, as Home Assistant Cloud users get. */
    private val cloudhookUrl: String? = null
) {

    /** How Home Assistant answers a webhook id it does not know. */
    enum class UnknownWebhook { GONE, EMPTY_OK }

    /** One call, as received. */
    class Call(val method: String, val path: String, val authorization: String?, val body: String) {
        val json: JSONObject? get() = runCatching { JSONObject(body) }.getOrNull()
        val webhookType: String? get() = json?.optString("type")?.takeIf { it.isNotEmpty() }
    }

    /** What a registered device holds. */
    class Device(val webhookId: String, val registration: JSONObject) {
        /** Registered sensors by unique id: the `register_sensor` data. */
        val sensors = mutableMapOf<String, JSONObject>()

        /** Current states by unique id. */
        val states = mutableMapOf<String, Any?>()

        /** Current attributes by unique id, as last registered or updated. */
        val attributes = mutableMapOf<String, JSONObject?>()

        /** Events fired through the webhook (`fire_event` data), oldest first. */
        val events = CopyOnWriteArrayList<JSONObject>()

        /** Locations reported through `update_location`, oldest first. */
        val locations = CopyOnWriteArrayList<JSONObject>()
    }

    /** Whether the mobile app integration is loaded; when not, registering gives `404`. */
    @Volatile
    var mobileAppEnabled = true

    @Volatile
    var unknownWebhook = UnknownWebhook.GONE

    /** `entity_id`s that exist as plain states, as the old REST transport left them. */
    val legacyStates = mutableSetOf<String>()

    val calls = CopyOnWriteArrayList<Call>()
    val devices = mutableMapOf<String, Device>()

    private var counter = 0

    /** Calls to the webhook of type [type], oldest first. */
    fun webhookCalls(type: String): List<Call> = calls.filter { it.webhookType == type }

    val registrationCount: Int get() = calls.count { it.path == REGISTRATIONS && it.method == "POST" }

    /** Home Assistant forgets every registration, as if the integration entry were removed. */
    fun removeAllRegistrations() = devices.clear()

    /** Answers a raw HTTP request, as [MtlsTestServer] hands it over. */
    fun handle(raw: String): MtlsTestServer.Reply {
        val lines = raw.substringBefore("\r\n\r\n").lines()
        val (method, path) = lines.first().split(' ').let { it[0] to it[1] }
        val authorization = lines.drop(1).firstOrNull { it.startsWith("Authorization:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
        return handle(method, path, authorization, raw.substringAfter("\r\n\r\n", ""))
    }

    /** Answers one request, for callers that already have it taken apart. */
    fun handle(method: String, path: String, authorization: String?, body: String): MtlsTestServer.Reply =
        respond(record(method, path, authorization, body))

    /** Logs a request without answering it, for callers that fail it before it reaches Home Assistant. */
    fun record(method: String, path: String, authorization: String?, body: String): Call =
        Call(method, path, authorization, body).also { calls += it }

    private fun respond(call: Call): MtlsTestServer.Reply = when {
        call.path == REGISTRATIONS && call.method == "POST" -> register(call)
        call.path.startsWith(WEBHOOK) && call.method == "POST" -> webhook(call)
        call.path.startsWith(STATES) && call.method == "DELETE" -> deleteState(call)
        else -> MtlsTestServer.Reply(NOT_FOUND)
    }

    private fun register(call: Call): MtlsTestServer.Reply {
        if (call.authorization != "Bearer $token") return MtlsTestServer.Reply(UNAUTHORIZED)
        if (!mobileAppEnabled) return MtlsTestServer.Reply(NOT_FOUND)
        val registration = call.json ?: return MtlsTestServer.Reply(BAD_REQUEST)
        val id = "webhook" + (++counter).toString().padStart(ID_DIGITS, '0')
        devices[id] = Device(id, registration)
        val reply = JSONObject().put("webhook_id", id)
        cloudhookUrl?.let { reply.put("cloudhook_url", it) }
        return MtlsTestServer.Reply(CREATED, reply.toString())
    }

    private fun webhook(call: Call): MtlsTestServer.Reply {
        val device = devices[call.path.removePrefix(WEBHOOK)] ?: return unknown()
        val json = call.json ?: return MtlsTestServer.Reply(BAD_REQUEST)
        return when (json.optString("type")) {
            "register_sensor" -> registerSensor(device, json.getJSONObject("data"))
            "update_sensor_states" -> updateStates(device, json.getJSONArray("data"))
            "fire_event" -> fireEvent(device, json.getJSONObject("data"))
            "update_location" -> updateLocation(device, json.getJSONObject("data"))
            "update_registration" -> {
                val data = json.getJSONObject("data")
                data.keys().forEach { device.registration.put(it, data.get(it)) }
                MtlsTestServer.Reply(OK, JSONObject().put("success", true).toString())
            }
            else -> MtlsTestServer.Reply(BAD_REQUEST)
        }
    }

    /** Home Assistant answers a fired event with `204 No Content`. */
    private fun fireEvent(device: Device, data: JSONObject): MtlsTestServer.Reply {
        if (data.optString("event_type").isBlank()) return MtlsTestServer.Reply(BAD_REQUEST)
        device.events += data
        return MtlsTestServer.Reply(NO_CONTENT)
    }

    /**
     * Home Assistant's `update_location` schema: `gps` is a latitude/longitude pair and comes with
     * `gps_accuracy`; speed, course and vertical accuracy are non-negative whole numbers.
     */
    private fun updateLocation(device: Device, data: JSONObject): MtlsTestServer.Reply {
        val gps = data.optJSONArray("gps")
        val validGps = gps == null || (gps.length() == 2 && gps.optDouble(0).isFinite() && gps.optDouble(1).isFinite())
        val accuracyOk = !data.has("gps") || data.optDouble("gps_accuracy", -1.0) >= 0
        val wholeNumbers = listOf("speed", "course", "vertical_accuracy").all { key ->
            !data.has(key) || (data.opt(key) is Int && data.getInt(key) >= 0)
        }
        if (!validGps || !accuracyOk || !wholeNumbers) return MtlsTestServer.Reply(BAD_REQUEST)
        device.locations += data
        return MtlsTestServer.Reply(OK)
    }

    private fun unknown() = when (unknownWebhook) {
        UnknownWebhook.GONE -> MtlsTestServer.Reply(GONE)
        UnknownWebhook.EMPTY_OK -> MtlsTestServer.Reply(OK)
    }

    private fun registerSensor(device: Device, data: JSONObject): MtlsTestServer.Reply {
        val id = data.getString("unique_id")
        val isNew = id !in device.sensors
        device.sensors[id] = data
        device.states[id] = data.opt("state")
        device.attributes[id] = data.optJSONObject("attributes")
        return MtlsTestServer.Reply(if (isNew) CREATED else OK, JSONObject().put("success", true).toString())
    }

    private fun updateStates(device: Device, entries: JSONArray): MtlsTestServer.Reply {
        val reply = JSONObject()
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONObject(index)
            val id = entry.getString("unique_id")
            if (id in device.sensors) {
                device.states[id] = entry.opt("state")
                if (entry.has("attributes")) device.attributes[id] = entry.optJSONObject("attributes")
                reply.put(id, JSONObject().put("success", true))
            } else {
                val error = JSONObject().put("code", "not_registered").put("message", "$id is not registered")
                reply.put(id, JSONObject().put("success", false).put("error", error))
            }
        }
        return MtlsTestServer.Reply(OK, reply.toString())
    }

    private fun deleteState(call: Call): MtlsTestServer.Reply {
        if (call.authorization != "Bearer $token") return MtlsTestServer.Reply(UNAUTHORIZED)
        val removed = legacyStates.remove(call.path.removePrefix(STATES))
        return MtlsTestServer.Reply(if (removed) OK else NOT_FOUND)
    }

    private companion object {
        const val REGISTRATIONS = "/api/mobile_app/registrations"
        const val WEBHOOK = "/api/webhook/"
        const val STATES = "/api/states/"
        const val OK = 200
        const val CREATED = 201
        const val NO_CONTENT = 204
        const val BAD_REQUEST = 400
        const val UNAUTHORIZED = 401
        const val NOT_FOUND = 404
        const val GONE = 410
        const val ID_DIGITS = 4
    }
}
