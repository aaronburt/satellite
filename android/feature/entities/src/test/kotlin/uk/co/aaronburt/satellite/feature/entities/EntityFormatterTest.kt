package uk.co.aaronburt.satellite.feature.entities

import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class EntityFormatterTest {

    @Test
    fun `on-off sensors read as On or Off`() {
        for (key in listOf("charging", "power_save", "doze", "interactive")) {
            assertEquals(key, "On", EntityFormatter.format(key, "ON"))
            assertEquals(key, "Off", EntityFormatter.format(key, "OFF"))
        }
    }

    @Test
    fun `units are added where the raw value has none`() {
        assertEquals("64%", EntityFormatter.format("battery", "64"))
        assertEquals("31.5 °C", EntityFormatter.format("battery_temperature", "31.5"))
    }

    @Test
    fun `last boot is shown as a local date and time`() {
        val raw = "2026-12-04T08:12:31Z"
        assertEquals("Fri 4 Dec, 08:12", EntityFormatter.formatBootTime(raw, ZoneId.of("UTC"), Locale.UK))
        assertEquals("Fri 4 Dec, 09:12", EntityFormatter.formatBootTime(raw, ZoneId.of("Europe/Paris"), Locale.UK))
        assertEquals("unknown", EntityFormatter.format("last_boot", "soon"))
        assertEquals("unknown", EntityFormatter.format("last_boot", ""))
    }

    @Test
    fun `free storage is shown in decimal gigabytes`() {
        // The published value is already in gigabytes.
        assertEquals("12.3 GB", EntityFormatter.format("storage_free", "12.35"))
        assertEquals("181.4 GB", EntityFormatter.format("storage_free", "181.39"))
        assertEquals("0.0 GB", EntityFormatter.format("storage_free", "0.00"))
        assertEquals("unknown", EntityFormatter.format("storage_free", ""))
    }

    @Test
    fun `everything else is capitalised`() {
        assertEquals("Wifi", EntityFormatter.format("network_transport", "wifi"))
        assertEquals("Vibrate", EntityFormatter.format("ringer_mode", "vibrate"))
        assertEquals("HomeNet", EntityFormatter.format("wifi_ssid", "HomeNet"))
        assertEquals("", EntityFormatter.format("carrier", ""))
    }

    @Test
    fun `control values`() {
        assertEquals("40%", EntityFormatter.controlValue("volume_media", 40, null))
        assertEquals("—", EntityFormatter.controlValue("volume_media", null, true))
        assertEquals("Muted", EntityFormatter.controlValue("mic_muted", null, true))
        assertEquals("Live", EntityFormatter.controlValue("mic_muted", 10, false))
        assertEquals("—", EntityFormatter.controlValue("mic_muted", 10, null))
        assertEquals("—", EntityFormatter.controlValue("unknown", 10, true))
    }

    @Test
    fun `network placeholders read as plain words`() {
        assertEquals("Not connected", EntityFormatter.format("wifi_ssid", "disconnected"))
        assertEquals("Permission needed", EntityFormatter.format("wifi_ssid", "permission_denied"))
        assertEquals("Not available", EntityFormatter.format("carrier", "not_available"))
        assertEquals("Turn on Location", EntityFormatter.format("wifi_ssid", "location_off"))
        assertEquals("Allow location all the time", EntityFormatter.format("wifi_ssid", "background_location_needed"))
        assertEquals("Permission needed", EntityFormatter.format("carrier", "permission_denied"))
        assertEquals("eduroam", EntityFormatter.format("wifi_ssid", "eduroam"))
    }
}
