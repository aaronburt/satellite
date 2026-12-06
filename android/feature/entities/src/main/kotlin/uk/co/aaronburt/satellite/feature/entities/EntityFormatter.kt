package uk.co.aaronburt.satellite.feature.entities

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.telemetry.ConnectivityReadings

/** Turns raw published values into what the Entities screen shows. */
internal object EntityFormatter {

    private const val NO_VALUE = "\u2014"

    fun format(key: String, raw: String): String = when (key) {
        "charging", "power_save", "doze", "interactive" ->
            if (raw == "ON") "On" else "Off"
        "battery" -> "$raw%"
        "battery_temperature" -> "$raw \u00b0C"
        "last_boot" -> formatBootTime(raw)
        "storage_free" -> formatGigabytes(raw.toDoubleOrNull())
        "wifi_ssid", "carrier" -> networkValue(raw)
        else -> raw.replaceFirstChar { it.uppercase() }
    }

    private fun networkValue(raw: String): String = when (raw) {
        ConnectivityReadings.DISCONNECTED -> "Not connected"
        ConnectivityReadings.PERMISSION_DENIED -> "Permission needed"
        ConnectivityReadings.LOCATION_OFF -> "Turn on Location"
        ConnectivityReadings.BACKGROUND_LOCATION_NEEDED -> "Allow location all the time"
        ConnectivityReadings.NOT_AVAILABLE -> "Not available"
        else -> raw
    }

    fun controlValue(key: String, volumePercent: Int?, microphoneMuted: Boolean?): String = when (key) {
        EntityCatalog.CONTROL_VOLUME -> volumePercent?.let { "$it%" } ?: NO_VALUE
        EntityCatalog.CONTROL_MIC_MUTE -> when (microphoneMuted) {
            true -> "Muted"
            false -> "Live"
            null -> NO_VALUE
        }
        else -> NO_VALUE
    }

    /** The boot timestamp as "Fri 4 Dec, 08:12" in the phone's time zone. */
    fun formatBootTime(
        raw: String,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String = runCatching {
        DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", locale).withZone(zone).format(Instant.parse(raw))
    }.getOrDefault("unknown")

    /** [gigabytes] as published (already in GB), shown with one decimal. */
    fun formatGigabytes(gigabytes: Double?): String {
        if (gigabytes == null) return "unknown"
        return String.format(Locale.UK, "%.1f GB", gigabytes)
    }
}
