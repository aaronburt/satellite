package uk.co.aaronburt.satellite.discovery

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.DeviceInfo
import uk.co.aaronburt.satellite.model.MessageDetails
import uk.co.aaronburt.satellite.model.NotificationAction
import uk.co.aaronburt.satellite.model.NotificationEvent

class HomeAssistantNotificationsTest {

    private val device = DeviceInfo("abcd1234", "Pixel 8", "0.54", "Google", "Pixel 8", "16")

    private val posted = NotificationEvent(
        action = NotificationAction.POSTED,
        key = "0|com.whatsapp|7|null|10123",
        packageName = "com.whatsapp",
        appName = "WhatsApp",
        title = "Anna",
        text = "Dinner at 7?",
        postedAtMillis = 1_792_800_000_000L,
    )

    private val removed = posted.copy(
        action = NotificationAction.REMOVED,
        title = "",
        text = "",
        timestampMillis = 1_792_800_060_000L,
    )

    @Test
    fun `an app's sensor id is stable, lower case and safe in an entity id`() {
        assertEquals("notification_com_whatsapp", HomeAssistantNotifications.sensorId("com.whatsapp"))
        assertEquals("notification_com_example_my_app2", HomeAssistantNotifications.sensorId("com.Example.My_App2"))
        assertEquals(
            HomeAssistantNotifications.sensorId("com.whatsapp"),
            HomeAssistantNotifications.sensorId("com.whatsapp"),
        )
    }

    @Test
    fun `different apps get different sensors`() {
        assertTrue(
            HomeAssistantNotifications.sensorId("com.google.android.gm") !=
                HomeAssistantNotifications.sensorId("com.google.android.calendar"),
        )
    }

    @Test
    fun `registering a sensor sends its state, icon and the whole notification as attributes`() {
        val body = JSONObject(HomeAssistantNotifications.registerSensorBody(posted))

        assertEquals("register_sensor", body.getString("type"))
        val data = body.getJSONObject("data")
        assertEquals("sensor", data.getString("type"))
        assertEquals("notification_com_whatsapp", data.getString("unique_id"))
        assertEquals("WhatsApp notification", data.getString("name"))
        assertEquals("Anna", data.getString("state"))
        assertEquals("mdi:bell-outline", data.getString("icon"))
        assertFalse("not a diagnostic entity", data.has("entity_category"))

        val attributes = data.getJSONObject("attributes")
        assertEquals("com.whatsapp", attributes.getString("package"))
        assertEquals("WhatsApp", attributes.getString("app"))
        assertEquals("Anna", attributes.getString("title"))
        assertEquals("Dinner at 7?", attributes.getString("text"))
        assertEquals(posted.key, attributes.getString("key"))
        assertEquals(1_792_800_000_000L, attributes.getLong("posted_at"))
    }

    @Test
    fun `updating the sensor is one entry with the same id and content`() {
        val body = JSONObject(HomeAssistantNotifications.updateSensorBody(posted))

        assertEquals("update_sensor_states", body.getString("type"))
        val entry = body.getJSONArray("data").getJSONObject(0)
        assertEquals(1, body.getJSONArray("data").length())
        assertEquals("notification_com_whatsapp", entry.getString("unique_id"))
        assertEquals("sensor", entry.getString("type"))
        assertEquals("Anna", entry.getString("state"))
        assertEquals("Dinner at 7?", entry.getJSONObject("attributes").getString("text"))
    }

    @Test
    fun `the state is the title, else the text, cut to what Home Assistant accepts`() {
        assertEquals("Dinner at 7?", HomeAssistantNotifications.stateOf(posted.copy(title = "  ")))
        assertEquals("Anna", HomeAssistantNotifications.stateOf(posted.copy(title = " Anna ")))
        assertEquals(255, HomeAssistantNotifications.stateOf(posted.copy(title = "x".repeat(1000))).length)
    }

    @Test
    fun `the full text is kept in the attributes even when the state is cut`() {
        val long = "y".repeat(1000)

        val data = JSONObject(HomeAssistantNotifications.registerSensorBody(posted.copy(text = long)))
            .getJSONObject("data")

        assertEquals(long, data.getJSONObject("attributes").getString("text"))
    }

    @Test
    fun `a posted event fires satellite_notification with the content and which phone it came from`() {
        val body = JSONObject(HomeAssistantNotifications.fireEventBody(device, posted))

        assertEquals("fire_event", body.getString("type"))
        val data = body.getJSONObject("data")
        assertEquals("satellite_notification", data.getString("event_type"))
        val eventData = data.getJSONObject("event_data")
        assertEquals("posted", eventData.getString("action"))
        assertEquals("abcd1234", eventData.getString("device_id"))
        assertEquals("Pixel 8", eventData.getString("device_name"))
        assertEquals("com.whatsapp", eventData.getString("package"))
        assertEquals("WhatsApp", eventData.getString("app"))
        assertEquals("Anna", eventData.getString("title"))
        assertEquals("Dinner at 7?", eventData.getString("text"))
        assertEquals(posted.key, eventData.getString("key"))
        assertEquals(1_792_800_000_000L, eventData.getLong("posted_at"))
        assertEquals(1_792_800_000_000L, eventData.getLong("timestamp"))
    }

    @Test
    fun `a chat message event says who it is from and whether it can be replied to`() {
        val chat = posted.copy(message = MessageDetails("Anna", "Book club", group = true, canReply = true))

        val eventData = JSONObject(HomeAssistantNotifications.fireEventBody(device, chat))
            .getJSONObject("data").getJSONObject("event_data")

        assertEquals("Anna", eventData.getString("sender"))
        assertEquals("Book club", eventData.getString("conversation"))
        assertTrue(eventData.getBoolean("group"))
        assertTrue(eventData.getBoolean("can_reply"))
        assertEquals("Dinner at 7?", eventData.getString("text"))
    }

    @Test
    fun `an ordinary notification event has no chat fields`() {
        val eventData = JSONObject(HomeAssistantNotifications.fireEventBody(device, posted))
            .getJSONObject("data").getJSONObject("event_data")

        assertFalse(eventData.has("sender"))
        assertFalse(eventData.has("can_reply"))
    }

    @Test
    fun `the chat fields stay out of the sensor, whose attributes are kept in the database`() {
        val chat = posted.copy(message = MessageDetails("Anna", "Book club", group = true, canReply = true))

        val attributes = JSONObject(HomeAssistantNotifications.registerSensorBody(chat))
            .getJSONObject("data").getJSONObject("attributes")

        assertFalse(attributes.has("sender"))
        assertFalse(attributes.has("can_reply"))
    }

    @Test
    fun `a removed event has no content`() {
        val eventData = JSONObject(HomeAssistantNotifications.fireEventBody(device, removed))
            .getJSONObject("data").getJSONObject("event_data")

        assertEquals("removed", eventData.getString("action"))
        assertEquals(1_792_800_060_000L, eventData.getLong("timestamp"))
        assertEquals(1_792_800_000_000L, eventData.getLong("posted_at"))
        assertFalse(eventData.has("title"))
        assertFalse(eventData.has("text"))
    }
}
