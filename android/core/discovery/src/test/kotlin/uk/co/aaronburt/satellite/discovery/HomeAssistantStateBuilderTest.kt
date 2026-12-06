package uk.co.aaronburt.satellite.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The helpers that find and address the entities the first Home Assistant transport left behind. */
class HomeAssistantStateBuilderTest {

    @Test
    fun `legacy entity ids are the platform, the slugged device name and the key`() {
        val ids = HomeAssistantStateBuilder.legacyEntityIds("Pixel 8", EntityCatalog.entities)

        assertTrue("sensor.pixel_8_battery" in ids)
        assertTrue("binary_sensor.pixel_8_charging" in ids)
    }

    @Test
    fun `controls and update entities are never among them`() {
        val ids = HomeAssistantStateBuilder.legacyEntityIds("Pixel 8", EntityCatalog.all)

        assertTrue(ids.none { it.startsWith("number.") || it.startsWith("switch.") || it.startsWith("button.") })
        assertTrue(ids.none { it.startsWith("update.") })
        assertTrue(ids.isNotEmpty())
        assertFalse(EntityCatalog.controlEntities.any(HomeAssistantStateBuilder::supports))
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
}
