package uk.co.aaronburt.satellite.discovery

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAssistantStateBuilderTest {

    private fun build(states: Map<String, String>, specs: List<EntitySpec> = EntityCatalog.entities) =
        HomeAssistantStateBuilder.build("abcd1234", "Pixel 8", specs, states)

    private fun List<HomeAssistantStateBuilder.StatePost>.byId(id: String) =
        JSONObject(single { it.entityId == id }.body)

    @Test
    fun `sensor state carries its unit, device class and friendly name`() {
        val battery = build(mapOf("battery" to "87")).byId("sensor.pixel_8_battery")

        assertEquals("87", battery.getString("state"))
        val attributes = battery.getJSONObject("attributes")
        assertEquals("Pixel 8 Battery", attributes.getString("friendly_name"))
        assertEquals("%", attributes.getString("unit_of_measurement"))
        assertEquals("battery", attributes.getString("device_class"))
        assertEquals("measurement", attributes.getString("state_class"))
        assertEquals("abcd1234", attributes.getString("satellite_device_id"))
    }

    @Test
    fun `binary sensors report lower case on and off, as Home Assistant expects`() {
        val posts = build(mapOf("charging" to "ON", "power_save" to "OFF"))

        assertEquals("on", posts.byId("binary_sensor.pixel_8_charging").getString("state"))
        assertEquals("off", posts.byId("binary_sensor.pixel_8_power_save").getString("state"))
    }

    @Test
    fun `enum sensors list their options`() {
        val charger = build(mapOf("charger_type" to "usb")).byId("sensor.pixel_8_charger_type")
        val options = charger.getJSONObject("attributes").getJSONArray("options")

        val listed = (0 until options.length()).map(options::getString)
        assertEquals(listOf("none", "ac", "usb", "wireless", "dock"), listed)
    }

    @Test
    fun `entities without a reading are skipped`() {
        val posts = build(mapOf("battery" to "50"))

        assertEquals(listOf("sensor.pixel_8_battery"), posts.map { it.entityId })
    }

    @Test
    fun `controls and update entities are not sent, because REST cannot receive commands for them`() {
        val everything = EntityCatalog.all.associate { it.key to "1" }
        val ids = build(everything, EntityCatalog.all).map { it.entityId }

        assertTrue(ids.none { it.startsWith("number.") || it.startsWith("switch.") || it.startsWith("button.") })
        assertTrue(ids.none { it.startsWith("update.") })
        assertTrue(ids.isNotEmpty())
        assertFalse(EntityCatalog.controlEntities.any(HomeAssistantStateBuilder::supports))
    }

    @Test
    fun `an over-long state is cut to Home Assistant's 255 character limit`() {
        val posts = build(mapOf("wifi_ssid" to "x".repeat(400)))

        assertEquals(255, posts.byId("sensor.pixel_8_wifi_ssid").getString("state").length)
    }

    @Test
    fun `slug produces valid object ids`() {
        assertEquals("pixel_8", HomeAssistantStateBuilder.slug("Pixel 8"))
        assertEquals("satellite_1a2b", HomeAssistantStateBuilder.slug("Satellite-1A2B"))
        assertEquals("aaron_s_phone", HomeAssistantStateBuilder.slug("  Aaron's  Phone!! "))
        assertEquals("satellite", HomeAssistantStateBuilder.slug("!!!"))
        assertEquals("satellite", HomeAssistantStateBuilder.slug(""))
    }

    @Test
    fun `statesUrl tolerates trailing slashes and a pasted api suffix`() {
        val expected = "https://ha.local:8123/api/states/sensor.x"
        for (base in listOf(
            "https://ha.local:8123",
            "https://ha.local:8123/",
            " https://ha.local:8123/api ",
            "https://ha.local:8123/api/",
        )) {
            assertEquals(base, expected, HomeAssistantStateBuilder.statesUrl(base, "sensor.x"))
        }
    }

    @Test
    fun `statesUrl keeps a reverse proxy path prefix`() {
        assertEquals(
            "https://example.com/ha/api/states/sensor.x",
            HomeAssistantStateBuilder.statesUrl("https://example.com/ha/", "sensor.x"),
        )
    }

    @Test
    fun `no attributes are invented for entities that do not define them`() {
        val attributes = build(mapOf("app_version" to "1.0")).byId("sensor.pixel_8_app_version")
            .getJSONObject("attributes")

        assertFalse(attributes.has("unit_of_measurement"))
        assertFalse(attributes.has("device_class"))
        assertFalse(attributes.has("options"))
    }
}
