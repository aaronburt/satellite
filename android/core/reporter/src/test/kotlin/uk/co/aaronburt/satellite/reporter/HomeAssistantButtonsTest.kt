package uk.co.aaronburt.satellite.reporter

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.reporter.HomeAssistantButtons.Button
import uk.co.aaronburt.satellite.reporter.HomeAssistantLookup.Reply

/** The messages and rules behind the Ring / Stop ringing / Locate helpers. */
class HomeAssistantButtonsTest {

    @Test
    fun `each button sends the message the app already understands as a command`() {
        assertEquals(HomeAssistantPush.MESSAGE_RING, Button.RING.message)
        assertEquals(HomeAssistantPush.MESSAGE_STOP_RINGING, Button.STOP.message)
        assertEquals(HomeAssistantPush.MESSAGE_LOCATE, Button.LOCATE.message)
        Button.entries.forEach {
            assertTrue(HomeAssistantPush.command(HomeAssistantPush.Push(it.message, null)) != null)
        }
    }

    @Test
    fun `only the buttons whose control is switched on are wanted`() {
        assertEquals(emptyList<Button>(), HomeAssistantButtons.wanted(emptySet()))
        assertEquals(
            listOf(Button.RING, Button.STOP),
            HomeAssistantButtons.wanted(setOf(EntityCatalog.CONTROL_FIND_PHONE)),
        )
        assertEquals(listOf(Button.LOCATE), HomeAssistantButtons.wanted(setOf(EntityCatalog.CONTROL_LOCATE)))
        assertEquals(
            Button.entries,
            HomeAssistantButtons.wanted(setOf(EntityCatalog.CONTROL_FIND_PHONE, EntityCatalog.CONTROL_LOCATE)),
        )
        assertEquals(emptyList<Button>(), HomeAssistantButtons.wanted(setOf(EntityCatalog.CONTROL_VOLUME)))
    }

    @Test
    fun `a helper is named after the phone so its entity reads button dot pixel_8_ring`() {
        assertEquals("Pixel 8 Ring", HomeAssistantButtons.title("Pixel 8", Button.RING))
        assertEquals("Pixel 8 Stop ringing", HomeAssistantButtons.title(" Pixel 8 ", Button.STOP))
        assertEquals("Pixel 8 Locate", HomeAssistantButtons.title("Pixel 8", Button.LOCATE))
    }

    @Test
    fun `the notify service name follows Home Assistant's slug of the device name`() {
        assertEquals("mobile_app_pixel_8", HomeAssistantButtons.notifyService("Pixel 8"))
        assertEquals("mobile_app_aarons_pixel_8_pro", HomeAssistantButtons.notifyService("Aaron's Pixel 8 Pro"))
        assertEquals("mobile_app_galaxy_s24_ultra", HomeAssistantButtons.notifyService("  Galaxy S24-Ultra! "))
        assertEquals("mobile_app_cafe", HomeAssistantButtons.notifyService("Café"))
    }

    // --- websocket ---

    @Test
    fun `requests carry their id and type`() {
        val devices = JSONObject(HomeAssistantLookup.deviceRegistryRequest(4))
        assertEquals(4, devices.getInt("id"))
        assertEquals("config/device_registry/list", devices.getString("type"))
        assertEquals("get_services", JSONObject(HomeAssistantLookup.servicesRequest(5)).getString("type"))
        val entries = JSONObject(HomeAssistantLookup.templateEntriesRequest(6))
        assertEquals("config_entries/get", entries.getString("type"))
        assertEquals("template", entries.getString("domain"))
    }

    @Test
    fun `a reply is matched to its request by id`() {
        val ok = """{"id":2,"type":"result","success":true,"result":[1,2]}"""
        assertTrue((HomeAssistantLookup.parseReply(ok, 2) as Reply.Success).result is JSONArray)
        assertNull(HomeAssistantLookup.parseReply(ok, 3))
        assertNull(HomeAssistantLookup.parseReply("""{"id":2,"type":"event"}""", 2))
        assertNull(HomeAssistantLookup.parseReply("not json", 2))
    }

    @Test
    fun `a refusal carries Home Assistant's error code`() {
        val frame =
            """{"id":1,"type":"result","success":false,"error":{"code":"unauthorized","message":"Unauthorized"}}"""
        assertEquals(Reply.Error("unauthorized"), HomeAssistantLookup.parseReply(frame, 1))
        assertEquals(Reply.Error(""), HomeAssistantLookup.parseReply("""{"id":1,"type":"result","success":false}""", 1))
    }

    @Test
    fun `the phone's device is found by its mobile_app identifier`() {
        val registry = JSONArray(
            """[
              {"id":"backup1","identifiers":[["backup","backup_manager"]]},
              {"id":"other","identifiers":[["mobile_app","someone-else"]]},
              {"id":"phone","identifiers":[["mobile_app","abcd1234"]]}
            ]""",
        )
        assertEquals("phone", HomeAssistantLookup.findDevice(registry, "abcd1234"))
        assertNull(HomeAssistantLookup.findDevice(registry, "missing"))
        assertNull(HomeAssistantLookup.findDevice(null, "abcd1234"))
        assertNull(HomeAssistantLookup.findDevice(JSONObject(), "abcd1234"))
    }

    @Test
    fun `a notify service is found in the service list`() {
        val services = JSONObject("""{"notify":{"send_message":{},"mobile_app_pixel_8":{}},"light":{"turn_on":{}}}""")
        assertTrue(HomeAssistantLookup.hasNotifyService(services, "mobile_app_pixel_8"))
        assertFalse(HomeAssistantLookup.hasNotifyService(services, "mobile_app_pixel_9"))
        assertFalse(HomeAssistantLookup.hasNotifyService(services, "turn_on"))
        assertFalse(HomeAssistantLookup.hasNotifyService(null, "mobile_app_pixel_8"))
    }

    @Test
    fun `existing helpers are told apart by title`() {
        val entries = JSONArray("""[{"title":"Pixel 8 Ring"},{"title":"Kitchen timer"},{}]""")
        assertEquals(setOf("Pixel 8 Ring", "Kitchen timer", ""), HomeAssistantLookup.existingTitles(entries))
        assertEquals(emptySet<String>(), HomeAssistantLookup.existingTitles(null))
    }

    // --- config flow ---

    @Test
    fun `the flow address tolerates a trailing slash and an api suffix`() {
        val flow = "https://ha.example:8123/api/config/config_entries/flow"
        assertEquals(flow, HomeAssistantConfigFlow.url("https://ha.example:8123"))
        assertEquals(flow, HomeAssistantConfigFlow.url(" https://ha.example:8123/ "))
        assertEquals(flow, HomeAssistantConfigFlow.url("https://ha.example:8123/api"))
        assertEquals("$flow/abc", HomeAssistantConfigFlow.url("https://ha.example:8123", "abc"))
    }

    @Test
    fun `the form presses the phone's notify service with the button's message, on the phone's device`() {
        val form =
            JSONObject(HomeAssistantConfigFlow.buttonBody("Pixel 8 Ring", "mobile_app_pixel_8", Button.RING, "dev1"))

        assertEquals("Pixel 8 Ring", form.getString("name"))
        assertEquals("dev1", form.getString("device_id"))
        val action = form.getJSONArray("press").getJSONObject(0)
        assertEquals("notify.mobile_app_pixel_8", action.getString("action"))
        assertEquals("ring_phone", action.getJSONObject("data").getString("message"))
    }

    @Test
    fun `the flow starts on the template helper and picks the button type`() {
        assertEquals("template", JSONObject(HomeAssistantConfigFlow.startBody()).getString("handler"))
        assertEquals("button", JSONObject(HomeAssistantConfigFlow.menuChoiceBody()).getString("next_step_id"))
    }

    @Test
    fun `a flow answer is read for its step and id`() {
        assertEquals(
            HomeAssistantConfigFlow.FlowStep("menu", "f1"),
            HomeAssistantConfigFlow.step("""{"type":"menu","flow_id":"f1"}"""),
        )
        assertEquals(
            HomeAssistantConfigFlow.FlowStep("abort", null),
            HomeAssistantConfigFlow.step("""{"type":"abort"}""")
        )
        assertNull(HomeAssistantConfigFlow.step("<html>"))
    }
}
