package uk.co.aaronburt.satellite.reporter

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAssistantPushTest {

    // --- the address ---

    @Test
    fun `https becomes wss and http becomes ws`() {
        assertEquals("wss://ha.example.com/api/websocket", HomeAssistantPush.websocketUrl("https://ha.example.com"))
        assertEquals("ws://192.168.1.2:8123/api/websocket", HomeAssistantPush.websocketUrl("http://192.168.1.2:8123"))
    }

    @Test
    fun `a trailing slash or api suffix, easy to paste by accident, is ignored`() {
        assertEquals("wss://ha.example.com/api/websocket", HomeAssistantPush.websocketUrl("https://ha.example.com/"))
        assertEquals("wss://ha.example.com/api/websocket", HomeAssistantPush.websocketUrl("https://ha.example.com/api"))
        assertEquals(
            "wss://ha.example.com/api/websocket",
            HomeAssistantPush.websocketUrl(" https://ha.example.com/api/ ")
        )
    }

    @Test
    fun `a reverse proxy path prefix is kept`() {
        assertEquals("wss://example.com/ha/api/websocket", HomeAssistantPush.websocketUrl("https://example.com/ha/"))
    }

    @Test
    fun `the scheme is matched whatever its case`() {
        assertEquals("wss://ha.example.com/api/websocket", HomeAssistantPush.websocketUrl("HTTPS://ha.example.com"))
    }

    // --- what the phone sends ---

    @Test
    fun `authenticates with the token`() {
        val json = JSONObject(HomeAssistantPush.authMessage("llat"))

        assertEquals("auth", json.getString("type"))
        assertEquals("llat", json.getString("access_token"))
    }

    @Test
    fun `subscribes to its own registration's push channel, asking to confirm each push`() {
        val json = JSONObject(HomeAssistantPush.subscribeMessage("hook123"))

        assertEquals(HomeAssistantPush.SUBSCRIPTION_ID, json.getInt("id"))
        assertEquals("mobile_app/push_notification_channel", json.getString("type"))
        assertEquals("hook123", json.getString("webhook_id"))
        assertTrue(json.getBoolean("support_confirm"))
    }

    @Test
    fun `confirms a push by its id under a new request id`() {
        val json = JSONObject(HomeAssistantPush.confirmMessage(requestId = 4, webhookId = "hook123", confirmId = "abc"))

        assertEquals(4, json.getInt("id"))
        assertEquals("mobile_app/push_notification_confirm", json.getString("type"))
        assertEquals("hook123", json.getString("webhook_id"))
        assertEquals("abc", json.getString("confirm_id"))
    }

    // --- what Home Assistant sends ---

    @Test
    fun `reads the authentication messages`() {
        assertEquals(HomeAssistantPush.Inbound.AuthRequired, HomeAssistantPush.parse(FakePushConnection.AUTH_REQUIRED))
        assertEquals(HomeAssistantPush.Inbound.AuthOk, HomeAssistantPush.parse(FakePushConnection.AUTH_OK))
        assertEquals(HomeAssistantPush.Inbound.AuthInvalid, HomeAssistantPush.parse(FakePushConnection.AUTH_INVALID))
    }

    @Test
    fun `reads whether a request succeeded`() {
        assertEquals(HomeAssistantPush.Inbound.Result(1, true), HomeAssistantPush.parse(FakePushConnection.SUBSCRIBED))
        assertEquals(HomeAssistantPush.Inbound.Result(1, false), HomeAssistantPush.parse(FakePushConnection.REFUSED))
    }

    @Test
    fun `reads a push with its confirm id`() {
        val event = HomeAssistantPush.parse(FakePushConnection.push("ring_phone", confirmId = "abc")) as
            HomeAssistantPush.Inbound.Event

        assertEquals(1, event.id)
        assertEquals(HomeAssistantPush.Push("ring_phone", "abc"), event.push)
    }

    @Test
    fun `a push without a confirm id is still a push`() {
        val event = HomeAssistantPush.parse(FakePushConnection.push("ring_phone", confirmId = null)) as
            HomeAssistantPush.Inbound.Event

        assertNull(event.push.confirmId)
    }

    @Test
    fun `anything it cannot make sense of is ignored rather than failing the connection`() {
        listOf("", "not json", "[]", """{"type":"pong","id":3}""", """{"type":"event"}""", "{}").forEach {
            assertEquals(it, HomeAssistantPush.Inbound.Ignored, HomeAssistantPush.parse(it))
        }
    }

    // --- commands ---

    private fun command(message: String) = HomeAssistantPush.command(HomeAssistantPush.Push(message, null))

    @Test
    fun `the messages Satellite understands become commands`() {
        assertEquals(SatelliteCommand.SetRinging(true), command("ring_phone"))
        assertEquals(SatelliteCommand.SetRinging(false), command("stop_ringing"))
        assertEquals(SatelliteCommand.Locate, command("request_location_update"))
        assertEquals(SatelliteCommand.LockNow, command("lock_phone"))
    }

    @Test
    fun `case and surrounding spaces do not matter`() {
        assertEquals(SatelliteCommand.SetRinging(true), command("  Ring_Phone "))
    }

    @Test
    fun `an ordinary notification is not a command`() {
        listOf("", "Dinner is ready", "ring", "command_ring_phone", "lock", "TTS").forEach {
            assertNull(it, command(it))
        }
    }
}
