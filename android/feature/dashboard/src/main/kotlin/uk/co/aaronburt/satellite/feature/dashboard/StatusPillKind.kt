package uk.co.aaronburt.satellite.feature.dashboard

import uk.co.aaronburt.satellite.model.ConnectionState
import uk.co.aaronburt.satellite.model.Transport

/** What the pill at the top of the Status screen says. */
internal enum class StatusPillKind(val label: String) {
    PAUSED("Paused"),
    CONNECTED("Connected"),
    ERROR("Error"),
    CONNECTING("Connecting"),

    /** MQTT is set up but the broker is not connected (and nothing is being retried yet). */
    DISCONNECTED("Disconnected"),

    /** Webhook or Home Assistant API reporting: sending, but there is no live link to show. */
    REPORTING("Reporting"),

    /** Webhook or Home Assistant API is set up and nothing has been sent yet. */
    READY("Ready"),
    NOT_CONFIGURED("Not configured")
}

/**
 * The pill for [this] state. The live connection state only describes MQTT, so
 * for the webhook and Home Assistant transports it is ignored: reading it would
 * show "Not configured" for a transport that is set up and working.
 */
internal fun StatusUiState.pillKind(): StatusPillKind = when {
    !reportingEnabled -> StatusPillKind.PAUSED
    !configured -> StatusPillKind.NOT_CONFIGURED
    transport != Transport.MQTT ->
        if (lastPublishedAtMillis != null) StatusPillKind.REPORTING else StatusPillKind.READY
    connectionState is ConnectionState.Connected -> StatusPillKind.CONNECTED
    connectionState is ConnectionState.Error -> StatusPillKind.ERROR
    connectionState is ConnectionState.Connecting -> StatusPillKind.CONNECTING
    else -> StatusPillKind.DISCONNECTED
}
