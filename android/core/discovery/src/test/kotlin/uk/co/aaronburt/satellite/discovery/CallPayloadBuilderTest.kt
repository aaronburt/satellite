package uk.co.aaronburt.satellite.discovery

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.DeviceInfo
import uk.co.aaronburt.satellite.model.CallEvent
import uk.co.aaronburt.satellite.model.CallType

class CallPayloadBuilderTest {

    private val device = DeviceInfo("abcd1234", "Pixel 8", "0.56", "Google", "Pixel 8", "16")
    private val call = CallEvent(
        id = 42,
        type = CallType.MISSED,
        number = "+441234567890",
        name = "Mum",
        durationSeconds = 0,
        timestampMillis = 1_792_800_000_000L,
    )

    private fun assertCallFields(json: JSONObject) {
        assertEquals(42L, json.getLong("id"))
        assertEquals("missed", json.getString("type"))
        assertEquals("+441234567890", json.getString("number"))
        assertEquals("Mum", json.getString("name"))
        assertEquals(0L, json.getLong("duration"))
        assertEquals(1_792_800_000_000L, json.getLong("timestamp"))
    }

    @Test
    fun `an MQTT event carries the call and nothing else`() {
        val json = JSONObject(CallPayloadBuilder.mqtt(call))

        assertCallFields(json)
        assertEquals(6, json.length())
    }

    @Test
    fun `an unknown caller is empty strings, not missing fields, so templates never break`() {
        val json = JSONObject(CallPayloadBuilder.mqtt(call.copy(number = "", name = "")))

        assertEquals("", json.getString("number"))
        assertEquals("", json.getString("name"))
    }

    @Test
    fun `the webhook body has the telemetry envelope with an event marker in place of state`() {
        val json = JSONObject(CallPayloadBuilder.webhook(device, call))

        assertEquals("abcd1234", json.getString("device_id"))
        assertEquals("Pixel 8", json.getString("device_name"))
        assertEquals("Google", json.getString("manufacturer"))
        assertEquals("0.56", json.getString("app_version"))
        assertEquals("16", json.getString("android_version"))
        assertEquals("call", json.getString("event"))
        assertCallFields(json)
        assertFalse("telemetry has state, an event does not", json.has("state"))
    }

    @Test
    fun `a call that connected reports how long it lasted`() {
        val json = JSONObject(CallPayloadBuilder.mqtt(call.copy(type = CallType.INCOMING, durationSeconds = 187)))

        assertEquals("incoming", json.getString("type"))
        assertEquals(187L, json.getLong("duration"))
    }

    @Test
    fun `calls are published to their own topic under the device`() {
        assertEquals("satellite/abcd1234/event/call", Topics("abcd1234").callEvent)
    }

    @Test
    fun `the Home Assistant event carries the same fields plus the device`() {
        val body = JSONObject(HomeAssistantMobileApp.callEventBody(device, call))

        assertEquals("fire_event", body.getString("type"))
        val data = body.getJSONObject("data")
        assertEquals("satellite_call", data.getString("event_type"))
        val eventData = data.getJSONObject("event_data")
        assertCallFields(eventData)
        assertEquals("abcd1234", eventData.getString("device_id"))
        assertEquals("Pixel 8", eventData.getString("device_name"))
    }

    @Test
    fun `the call event is distinct from every other event this app fires`() {
        val events = listOf(
            HomeAssistantMobileApp.CALL_EVENT,
            HomeAssistantMobileApp.LOCATE_FAILED_EVENT,
            HomeAssistantMobileApp.LOCK_FAILED_EVENT,
            HomeAssistantMobileApp.UNLOCK_FAILED_EVENT,
            HomeAssistantNotifications.EVENT_TYPE,
        )
        assertEquals(events.size, events.toSet().size)
    }
}
