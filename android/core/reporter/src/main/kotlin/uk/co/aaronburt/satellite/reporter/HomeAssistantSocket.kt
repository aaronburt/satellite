package uk.co.aaronburt.satellite.reporter

/** Ends an attempt to add the buttons with [result], from anywhere inside it. */
internal class ControlButtonsStop(val result: ControlButtonsResult) : Exception(null, null, false, false)

/** The conversation with Home Assistant's websocket API: sign in, then ask questions one at a time. */
internal object HomeAssistantSocket {

    suspend fun authenticate(connection: PushConnection, token: String) {
        while (true) {
            val frame = connection.incoming.receiveCatching().getOrNull()
                ?: throw ControlButtonsStop(ControlButtonsResult.Unreachable)
            when (HomeAssistantPush.parse(frame)) {
                HomeAssistantPush.Inbound.AuthRequired -> connection.send(HomeAssistantPush.authMessage(token))
                HomeAssistantPush.Inbound.AuthOk -> return
                HomeAssistantPush.Inbound.AuthInvalid -> throw ControlButtonsStop(ControlButtonsResult.NotAllowed)
                else -> Unit
            }
        }
    }

    /** Sends [request] and returns what Home Assistant answered to request [id]. */
    suspend fun ask(connection: PushConnection, request: String, id: Int): Any? {
        if (!connection.send(request)) throw ControlButtonsStop(ControlButtonsResult.Unreachable)
        return when (val reply = replyTo(connection, id)) {
            is HomeAssistantLookup.Reply.Success -> reply.result
            is HomeAssistantLookup.Reply.Error -> throw ControlButtonsStop(refusal(reply))
        }
    }

    /** `unauthorized` is Home Assistant saying the token's user is not an administrator. */
    private fun refusal(error: HomeAssistantLookup.Reply.Error) =
        if (error.code == CODE_UNAUTHORIZED) ControlButtonsResult.NotAllowed else ControlButtonsResult.Unreachable

    private suspend fun replyTo(connection: PushConnection, id: Int): HomeAssistantLookup.Reply {
        while (true) {
            val frame = connection.incoming.receiveCatching().getOrNull()
                ?: throw ControlButtonsStop(ControlButtonsResult.Unreachable)
            HomeAssistantLookup.parseReply(frame, id)?.let { return it }
        }
    }

    private const val CODE_UNAUTHORIZED = "unauthorized"
}
