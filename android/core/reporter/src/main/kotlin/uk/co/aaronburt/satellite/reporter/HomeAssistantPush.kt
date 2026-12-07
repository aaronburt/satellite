package uk.co.aaronburt.satellite.reporter

import org.json.JSONException
import org.json.JSONObject

/**
 * The messages of Home Assistant's **local push** channel, which is how a phone that has no Google
 * push service still receives what `notify.mobile_app_<phone>` sends it. The phone opens Home
 * Assistant's websocket API, authenticates with its long-lived token, and subscribes with
 * `mobile_app/push_notification_channel`; from then on every notification sent to it arrives as an
 * event on that connection.
 *
 * Satellite does not show those notifications. It reads their `message` as a command:
 *
 * | message | does |
 * | --- | --- |
 * | `ring_phone` | starts the "find my phone" alarm |
 * | `stop_ringing` | stops it |
 * | `request_location_update` | reports where the phone is (the same message the official apps use) |
 * | `lock_phone` | locks the screen (needs device admin) |
 *
 * Anything else is ignored. Each command only works if its control is switched on in the app.
 *
 * Pure functions only, so the protocol can be tested without a socket.
 */
internal object HomeAssistantPush {

    const val MESSAGE_RING = "ring_phone"
    const val MESSAGE_STOP_RINGING = "stop_ringing"
    const val MESSAGE_LOCATE = "request_location_update"
    const val MESSAGE_LOCK = "lock_phone"

    /** The request id the subscription is made under; its events carry the same id. */
    const val SUBSCRIPTION_ID = 1

    /** The websocket endpoint of the instance at [baseUrl], from the same address the REST calls use. */
    fun websocketUrl(baseUrl: String): String {
        val root = baseUrl.trim().trimEnd('/').removeSuffix("/api").trimEnd('/')
        val socket = when {
            root.startsWith("https://", ignoreCase = true) -> "wss://" + root.substring("https://".length)
            root.startsWith("http://", ignoreCase = true) -> "ws://" + root.substring("http://".length)
            else -> root
        }
        return "$socket/api/websocket"
    }

    fun authMessage(accessToken: String): String =
        JSONObject().put("type", "auth").put("access_token", accessToken).toString()

    /**
     * Opens the channel. `support_confirm` makes Home Assistant wait for [confirmMessage] before it
     * treats a push as delivered.
     */
    fun subscribeMessage(webhookId: String): String = JSONObject()
        .put("id", SUBSCRIPTION_ID)
        .put("type", "mobile_app/push_notification_channel")
        .put("webhook_id", webhookId)
        .put("support_confirm", true)
        .toString()

    /** Tells Home Assistant the push [confirmId] arrived; without it Home Assistant gives up on this connection. */
    fun confirmMessage(requestId: Int, webhookId: String, confirmId: String): String = JSONObject()
        .put("id", requestId)
        .put("type", "mobile_app/push_notification_confirm")
        .put("webhook_id", webhookId)
        .put("confirm_id", confirmId)
        .toString()

    /** A notification sent to this phone. */
    data class Push(val message: String, val confirmId: String?)

    sealed interface Inbound {
        data object AuthRequired : Inbound

        data object AuthOk : Inbound

        data object AuthInvalid : Inbound

        /** The answer to a request; `success` is false when Home Assistant refused it. */
        data class Result(val id: Int, val success: Boolean) : Inbound

        data class Event(val id: Int, val push: Push) : Inbound

        /** Anything else Home Assistant sends (pongs, other events). */
        data object Ignored : Inbound
    }

    fun parse(text: String): Inbound {
        val json = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return Inbound.Ignored
        }
        return when (json.optString("type")) {
            "auth_required" -> Inbound.AuthRequired
            "auth_ok" -> Inbound.AuthOk
            "auth_invalid" -> Inbound.AuthInvalid
            "result" -> Inbound.Result(json.optInt("id", -1), json.optBoolean("success", false))
            "event" -> json.optJSONObject("event")?.let { event ->
                Inbound.Event(
                    json.optInt("id", -1),
                    Push(event.optString("message"), event.optString("hass_confirm_id").takeIf { it.isNotEmpty() }),
                )
            } ?: Inbound.Ignored
            else -> Inbound.Ignored
        }
    }

    /** The command a push asks for, or `null` for a notification that is not one. */
    fun command(push: Push): SatelliteCommand? = when (push.message.trim().lowercase()) {
        MESSAGE_RING -> SatelliteCommand.SetRinging(true)
        MESSAGE_STOP_RINGING -> SatelliteCommand.SetRinging(false)
        MESSAGE_LOCATE -> SatelliteCommand.Locate
        MESSAGE_LOCK -> SatelliteCommand.LockNow
        else -> null
    }
}
