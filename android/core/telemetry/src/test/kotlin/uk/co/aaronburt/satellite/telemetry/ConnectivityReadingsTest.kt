package uk.co.aaronburt.satellite.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.telemetry.ConnectivityReadings.BACKGROUND_LOCATION_NEEDED
import uk.co.aaronburt.satellite.telemetry.ConnectivityReadings.DISCONNECTED
import uk.co.aaronburt.satellite.telemetry.ConnectivityReadings.LOCATION_OFF
import uk.co.aaronburt.satellite.telemetry.ConnectivityReadings.NOT_AVAILABLE
import uk.co.aaronburt.satellite.telemetry.ConnectivityReadings.PERMISSION_DENIED

class ConnectivityReadingsTest {

    private fun ssid(
        onWifi: Boolean = true,
        permitted: Boolean = true,
        locationEnabled: Boolean = true,
        backgroundAllowed: Boolean = true,
        raw: String? = "\"Home\""
    ) = ConnectivityReadings.wifiSsid(onWifi, permitted, locationEnabled, backgroundAllowed, raw)

    @Test
    fun `off Wi-Fi is disconnected even when a stale SSID is still reported`() {
        assertEquals(DISCONNECTED, ssid(onWifi = false, raw = "\"Old\""))
        assertEquals(DISCONNECTED, ssid(onWifi = false, permitted = false, raw = null))
    }

    @Test
    fun `on Wi-Fi without permission is denied, not disconnected`() {
        assertEquals(PERMISSION_DENIED, ssid(permitted = false))
    }

    @Test
    fun `with permission but the Location switch off it says location is off`() {
        assertEquals(LOCATION_OFF, ssid(locationEnabled = false, raw = "<unknown ssid>"))
        assertEquals(LOCATION_OFF, ssid(locationEnabled = false, backgroundAllowed = false))
    }

    @Test
    fun `a redacted name without background location asks for it, but a real name is still reported`() {
        assertEquals(BACKGROUND_LOCATION_NEEDED, ssid(backgroundAllowed = false, raw = "<unknown ssid>"))
        assertEquals(BACKGROUND_LOCATION_NEEDED, ssid(backgroundAllowed = false, raw = null))
        // Foreground use works without it, so a readable name wins.
        assertEquals("Home", ssid(backgroundAllowed = false))
    }

    @Test
    fun `with every grant in place it reports the name, or not available when still hidden`() {
        assertEquals("Home", ssid())
        assertEquals("Home Net", ssid(raw = " \"Home Net\" "))
        assertEquals(NOT_AVAILABLE, ssid(raw = "<unknown ssid>"))
        assertEquals(NOT_AVAILABLE, ssid(raw = "\"\""))
        assertEquals(NOT_AVAILABLE, ssid(raw = null))
    }

    @Test
    fun `placeholder values never collide with Home Assistant's reserved states`() {
        listOf(DISCONNECTED, PERMISSION_DENIED, LOCATION_OFF, BACKGROUND_LOCATION_NEEDED, NOT_AVAILABLE).forEach {
            assertFalse(it, it == "unavailable" || it == "unknown")
        }
    }

    @Test
    fun `cleanSsid keeps unquoted names and inner quotes`() {
        assertEquals("Cafe", ConnectivityReadings.cleanSsid("Cafe"))
        assertEquals("Bob's \"5G\"", ConnectivityReadings.cleanSsid("\"Bob's \"5G\"\""))
        assertNull(ConnectivityReadings.cleanSsid("   "))
        assertEquals("Home", ConnectivityReadings.cleanSsid("\"\"Home\"\""))
        assertNull(ConnectivityReadings.cleanSsid("\"\"\"\""))
    }

    @Test
    fun `carrier distinguishes denied, not available and a real name`() {
        assertEquals(PERMISSION_DENIED, ConnectivityReadings.carrier(permitted = false, operatorName = "Vodafone"))
        assertEquals(NOT_AVAILABLE, ConnectivityReadings.carrier(permitted = true, operatorName = ""))
        assertEquals(NOT_AVAILABLE, ConnectivityReadings.carrier(permitted = true, operatorName = null))
        assertEquals("Vodafone", ConnectivityReadings.carrier(permitted = true, operatorName = "Vodafone"))
    }

    @Test
    fun `placeholders are recognised so the UI does not show them as names`() {
        listOf(DISCONNECTED, PERMISSION_DENIED, LOCATION_OFF, BACKGROUND_LOCATION_NEEDED, NOT_AVAILABLE, null).forEach {
            assertTrue("$it", ConnectivityReadings.isPlaceholder(it))
        }
        assertFalse(ConnectivityReadings.isPlaceholder("HomeNet"))
    }
}
