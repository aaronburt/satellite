package uk.co.aaronburt.satellite.reporter

/** Ends an attempt to add the buttons with [result], from anywhere inside it. */
internal class ControlButtonsStop(val result: ControlButtonsResult) : Exception(null, null, false, false)

/** The conversation with Home Assistant's websocket API: sign in, then ask questions one at a time. */
internal object HomeAssistantSocket {

    suspend fun authenticate(connection: PushConnection, token: String) {
        while (true) {
            val frame = connection.incoming.receiveCatching().getOrNull() ?: throw lost(connection, "signing in")
            when (HomeAssistantPush.parse(frame)) {
                HomeAssistantPush.Inbound.AuthRequired -> connection.send(HomeAssistantPush.authMessage(token))
                HomeAssistantPush.Inbound.AuthOk -> return
                HomeAssistantPush.Inbound.AuthInvalid -> throw ControlButtonsStop(ControlButtonsResult.NotAllowed)
                else -> Unit
            }
        }
    }

    /** Sends [request] and returns what Home Assistant answered to request [id], which asks for [what]. */
    suspend fun ask(connection: PushConnection, request: String, id: Int, what: String): Any? {
        if (!connection.send(request)) throw lost(connection, what)
        return when (val reply = replyTo(connection, id, what)) {
            is HomeAssistantLookup.Reply.Success -> reply.result
            is HomeAssistantLookup.Reply.Error -> throw ControlButtonsStop(refusal(reply, what))
        }
    }

    /** `unauthorized` is Home Assistant saying the token's user is not an administrator. */
    private fun refusal(error: HomeAssistantLookup.Reply.Error, what: String) = if (error.code == CODE_UNAUTHORIZED) {
        ControlButtonsResult.NotAllowed
    } else {
        ControlButtonsResult.Refused("$what: ${error.code.ifEmpty { "no reason given" }}")
    }

    private suspend fun replyTo(connection: PushConnection, id: Int, what: String): HomeAssistantLookup.Reply {
        while (true) {
            val frame = connection.incoming.receiveCatching().getOrNull() ?: throw lost(connection, what)
            HomeAssistantLookup.parseReply(frame, id)?.let { return it }
        }
    }

    /** The connection ended while [during], and says why if the socket did. */
    fun lost(connection: PushConnection, during: String) = ControlButtonsStop(
        ControlButtonsResult.Unreachable(
            "the connection ended while $during" + connection.failure?.let {
                ": $it"
            }.orEmpty()
        ),
    )

    /** Why [connector] could not open a connection to [address]. */
    fun refused(connector: PushConnector, address: String) = when (connector.lastRefusal) {
        ConnectRefusal.CERTIFICATE -> ControlButtonsResult.CertificateUnavailable
        else -> ControlButtonsResult.Unreachable("couldn't open a connection to $address (is the address valid?)")
    }

    private const val CODE_UNAUTHORIZED = "unauthorized"
}
