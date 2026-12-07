package uk.co.aaronburt.satellite.feature.entities

import uk.co.aaronburt.satellite.reporter.ControlButtonsResult

/** What the card says about how adding the buttons ended. */
internal object ControlButtonsMessages {

    fun failed(result: ControlButtonsResult): Boolean = result !is ControlButtonsResult.Done

    @Suppress("CyclomaticComplexMethod")
    fun message(result: ControlButtonsResult): String = when (result) {
        is ControlButtonsResult.Done -> done(result)
        ControlButtonsResult.NoControlsEnabled -> "Turn on Find my phone or Locate phone first."
        ControlButtonsResult.NotConfigured -> "Enter the Home Assistant address and token in Settings first."
        is ControlButtonsResult.Unreachable -> "Couldn't reach Home Assistant" + detail(result.detail) +
            ". Check the connection and try again."
        ControlButtonsResult.CertificateUnavailable ->
            "The client certificate couldn't be used. If it comes from the device, choose it again in Settings."
        is ControlButtonsResult.Refused -> "Home Assistant refused a request" + detail(result.detail) + "."
        ControlButtonsResult.NotAllowed ->
            "Home Assistant refused. Creating buttons needs a token from an administrator account."
        ControlButtonsResult.DeviceNotFound ->
            "Home Assistant doesn't have this phone yet. Wait for the first report, then try again."
        is ControlButtonsResult.NotifyUnavailable ->
            "Home Assistant has no ${result.service} service, so a button couldn't reach this phone. " +
                "Open the app once with reporting on, then try again."
        is ControlButtonsResult.Failed ->
            "Home Assistant refused to create a button" +
                (if (result.created > 0) " after adding ${result.created}" else "") +
                detail(result.detail) + "."
    }

    private fun detail(text: String?) = text?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()

    private fun done(result: ControlButtonsResult.Done): String = when {
        result.created == 0 -> "The buttons are already on the phone's device in Home Assistant."
        result.alreadyThere == 0 -> "Added ${count(result.created)} to the phone's device in Home Assistant."
        else -> "Added ${count(result.created)}; ${result.alreadyThere} already existed."
    }

    private fun count(n: Int) = if (n == 1) "1 button" else "$n buttons"
}
