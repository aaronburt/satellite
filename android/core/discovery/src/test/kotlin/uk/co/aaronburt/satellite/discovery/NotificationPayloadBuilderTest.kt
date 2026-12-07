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

class NotificationPayloadBuilderTest {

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

    private val removed = NotificationEvent(
        action = NotificationAction.REMOVED,
        key = posted.key,
        packageName = "com.whatsapp",
        appName = "WhatsApp",
        postedAtMillis = posted.postedAtMillis,
        timestampMillis = 1_792_800_060_000L,
    )

    // --- MQTT ---

    @Test
    fun `an MQTT event carries the notification and when it happened`() {
        val json = JSONObject(NotificationPayloadBuilder.mqtt(posted))

        assertEquals("posted", json.getString("event_type"))
        assertEquals("com.whatsapp", json.getString("package"))
        assertEquals("WhatsApp", json.getString("app"))
        assertEquals("Anna", json.getString("title"))
        assertEquals("Dinner at 7?", json.getString("text"))
        assertEquals(posted.key, json.getString("key"))
        assertEquals(1_792_800_000_000L, json.getLong("posted_at"))
        assertEquals(1_792_800_000_000L, json.getLong("timestamp"))
    }

    @Test
    fun `an MQTT removal has no content and is stamped with when it was removed`() {
        val json = JSONObject(NotificationPayloadBuilder.mqtt(removed))

        assertEquals("removed", json.getString("event_type"))
        assertEquals(posted.key, json.getString("key"))
        assertEquals(1_792_800_000_000L, json.getLong("posted_at"))
        assertEquals(1_792_800_060_000L, json.getLong("timestamp"))
        assertFalse(json.has("title"))
        assertFalse(json.has("text"))
    }

    @Test
    fun `quotes, newlines and unicode survive as JSON`() {
        val event = posted.copy(title = "He said \"hi\"", text = "line one\nline two ☕ 😀")

        val json = JSONObject(NotificationPayloadBuilder.mqtt(event))

        assertEquals("He said \"hi\"", json.getString("title"))
        assertEquals("line one\nline two ☕ 😀", json.getString("text"))
    }

    // --- webhook ---

    @Test
    fun `a webhook body has the telemetry envelope, with event and notification where state would be`() {
        val json = JSONObject(NotificationPayloadBuilder.webhook(device, posted))

        assertEquals("abcd1234", json.getString("device_id"))
        assertEquals("Pixel 8", json.getString("device_name"))
        assertEquals("Google", json.getString("manufacturer"))
        assertEquals("Pixel 8", json.getString("model"))
        assertEquals("0.54", json.getString("app_version"))
        assertEquals("16", json.getString("android_version"))
        assertEquals(1_792_800_000_000L, json.getLong("timestamp"))
        assertEquals("notification", json.getString("event"))
        assertFalse("telemetry receivers must not mistake it for a snapshot", json.has("state"))

        val notification = json.getJSONObject("notification")
        assertEquals("posted", notification.getString("event_type"))
        assertEquals("com.whatsapp", notification.getString("package"))
        assertEquals("WhatsApp", notification.getString("app"))
        assertEquals("Anna", notification.getString("title"))
        assertEquals("Dinner at 7?", notification.getString("text"))
        assertEquals(posted.key, notification.getString("key"))
        assertEquals(1_792_800_000_000L, notification.getLong("posted_at"))
        assertFalse("the time is at the top, as in telemetry", notification.has("timestamp"))
    }

    @Test
    fun `a webhook removal is stamped with when it was removed and has no content`() {
        val json = JSONObject(NotificationPayloadBuilder.webhook(device, removed))

        assertEquals(1_792_800_060_000L, json.getLong("timestamp"))
        val notification = json.getJSONObject("notification")
        assertEquals("removed", notification.getString("event_type"))
        assertEquals(1_792_800_000_000L, notification.getLong("posted_at"))
        assertFalse(notification.has("title"))
        assertFalse(notification.has("text"))
    }

    @Test
    fun `the MQTT payload's notification fields match the webhook's`() {
        val webhook = JSONObject(NotificationPayloadBuilder.webhook(device, posted)).getJSONObject("notification")
        val mqtt = JSONObject(NotificationPayloadBuilder.mqtt(posted)).apply { remove("timestamp") }

        assertEquals(webhook.keys().asSequence().toSet(), mqtt.keys().asSequence().toSet())
        webhook.keys().forEach { assertEquals(webhook.get(it), mqtt.get(it)) }
    }

    private val chat = posted.copy(
        message = MessageDetails(sender = "Anna", conversation = "Book club", group = true, canReply = true),
    )

    @Test
    fun `a chat message says who wrote it, in which conversation, and whether it can be replied to`() {
        val json = JSONObject(NotificationPayloadBuilder.mqtt(chat))

        assertEquals("Anna", json.getString("sender"))
        assertEquals("Book club", json.getString("conversation"))
        assertTrue(json.getBoolean("group"))
        assertTrue(json.getBoolean("can_reply"))
    }

    @Test
    fun `a webhook chat message carries the same chat fields inside the notification`() {
        val notification = JSONObject(NotificationPayloadBuilder.webhook(device, chat)).getJSONObject("notification")

        assertEquals("Anna", notification.getString("sender"))
        assertEquals("Book club", notification.getString("conversation"))
        assertTrue(notification.getBoolean("group"))
        assertTrue(notification.getBoolean("can_reply"))
    }

    @Test
    fun `a notification that is not a chat message has no chat fields`() {
        val json = JSONObject(NotificationPayloadBuilder.mqtt(posted))

        listOf("sender", "conversation", "group", "can_reply").forEach { assertFalse(it, json.has(it)) }
    }

    @Test
    fun `a removed chat message carries no chat fields either, only what is needed to find it`() {
        val json = JSONObject(NotificationPayloadBuilder.mqtt(removed.copy(message = chat.message)))

        listOf("sender", "conversation", "group", "can_reply", "text").forEach { assertFalse(it, json.has(it)) }
        assertEquals(posted.key, json.getString("key"))
    }

    @Test
    fun `the notification topic is under the device and is not a state topic`() {
        val topics = Topics("abcd1234")

        assertEquals("satellite/abcd1234/event/notification", topics.notificationEvent)
        assertTrue(topics.notificationEvent != topics.state("notification"))
        assertFalse("commands cannot be injected through it", topics.notificationEvent.startsWith(topics.commandPrefix))
    }
}
