package uk.co.aaronburt.satellite.discovery

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.DeviceInfo
import uk.co.aaronburt.satellite.model.UnlockFailure

class UnlockPayloadBuilderTest {

    private val device = DeviceInfo("abcd1234", "Pixel 8", "0.54", "Google", "Pixel 8", "16")
    private val failure = UnlockFailure(failedAttempts = 3, timestampMillis = 1_792_800_000_000L)

    @Test
    fun `an MQTT event carries the count and when it happened, and nothing else`() {
        val json = JSONObject(UnlockPayloadBuilder.mqtt(failure))

        assertEquals(3, json.getInt("failed_attempts"))
        assertEquals(1_792_800_000_000L, json.getLong("timestamp"))
        assertEquals(2, json.length())
    }

    @Test
    fun `the webhook body has the telemetry envelope with an event marker in place of state`() {
        val json = JSONObject(UnlockPayloadBuilder.webhook(device, failure))

        assertEquals("abcd1234", json.getString("device_id"))
        assertEquals("Pixel 8", json.getString("device_name"))
        assertEquals("Google", json.getString("manufacturer"))
        assertEquals("0.54", json.getString("app_version"))
        assertEquals("16", json.getString("android_version"))
        assertEquals(1_792_800_000_000L, json.getLong("timestamp"))
        assertEquals("unlock_failed", json.getString("event"))
        assertEquals(3, json.getInt("failed_attempts"))
        assertFalse("telemetry has state, an event does not", json.has("state"))
    }

    @Test
    fun `an event is published to its own topic under the device`() {
        assertEquals("satellite/abcd1234/event/unlock_failed", Topics("abcd1234").unlockFailedEvent)
    }
}
