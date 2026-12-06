package uk.co.aaronburt.satellite.discovery

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.LocationFix

class LocationPayloadTest {

    private val full = LocationFix(
        latitude = 51.5007,
        longitude = -0.1246,
        accuracyMeters = 8.5f,
        altitudeMeters = 12.0,
        verticalAccuracyMeters = 3f,
        speedMetersPerSecond = 1.5f,
        bearingDegrees = 90f,
        timeMillis = 1_700_000_000_000,
        provider = "gps",
    )

    @Test
    fun `carries the fields a Home Assistant device tracker reads`() {
        val json = JSONObject(LocationPayload.mqtt(full))

        assertEquals(51.5007, json.getDouble("latitude"), 0.0)
        assertEquals(-0.1246, json.getDouble("longitude"), 0.0)
        assertEquals(8.5, json.getDouble("gps_accuracy"), 0.0)
    }

    @Test
    fun `keeps the rest as attributes, including when the position was measured`() {
        val json = JSONObject(LocationPayload.mqtt(full))

        assertEquals(12.0, json.getDouble("altitude"), 0.0)
        assertEquals(1.5, json.getDouble("speed"), 0.0)
        assertEquals(90.0, json.getDouble("bearing"), 0.0)
        assertEquals(1_700_000_000_000, json.getLong("fix_time"))
        assertEquals("gps", json.getString("provider"))
    }

    @Test
    fun `leaves out what the provider did not give`() {
        val json = JSONObject(LocationPayload.mqtt(LocationFix(1.0, 2.0, timeMillis = 5, provider = "network")))

        listOf("gps_accuracy", "altitude", "speed", "bearing").forEach { assertFalse(it, json.has(it)) }
        assertTrue(json.has("latitude") && json.has("longitude"))
    }

    @Test
    fun `a fix does not print its coordinates, so they stay out of logs`() {
        val text = full.toString()

        assertFalse(text.contains("51.5007"))
        assertFalse(text.contains("-0.1246"))
    }
}
