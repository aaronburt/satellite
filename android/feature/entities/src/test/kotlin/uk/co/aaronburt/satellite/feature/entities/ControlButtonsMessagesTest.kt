package uk.co.aaronburt.satellite.feature.entities

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.reporter.ControlButtonsResult

class ControlButtonsMessagesTest {

    private fun message(result: ControlButtonsResult) = ControlButtonsMessages.message(result)

    @Test
    fun `success says how many were added and how many were already there`() {
        assertEquals(
            "Added 3 buttons to the phone's device in Home Assistant.",
            message(ControlButtonsResult.Done(created = 3, alreadyThere = 0)),
        )
        assertEquals(
            "Added 1 button to the phone's device in Home Assistant.",
            message(ControlButtonsResult.Done(created = 1, alreadyThere = 0)),
        )
        assertEquals("Added 2 buttons; 1 already existed.", message(ControlButtonsResult.Done(2, 1)))
        assertEquals(
            "The buttons are already on the phone's device in Home Assistant.",
            message(ControlButtonsResult.Done(0, 3)),
        )
    }

    @Test
    fun `only success is not a failure`() {
        assertFalse(ControlButtonsMessages.failed(ControlButtonsResult.Done(1, 0)))
        listOf(
            ControlButtonsResult.NoControlsEnabled,
            ControlButtonsResult.NotConfigured,
            ControlButtonsResult.Unreachable,
            ControlButtonsResult.NotAllowed,
            ControlButtonsResult.DeviceNotFound,
            ControlButtonsResult.NotifyUnavailable("notify.mobile_app_pixel_8"),
            ControlButtonsResult.Failed(0),
        ).forEach { assertTrue("$it", ControlButtonsMessages.failed(it)) }
    }

    @Test
    fun `each problem says what to do about it`() {
        assertTrue(message(ControlButtonsResult.NotAllowed).contains("administrator"))
        assertTrue(message(ControlButtonsResult.DeviceNotFound).contains("first report"))
        assertTrue(message(ControlButtonsResult.NotConfigured).contains("Settings"))
        assertTrue(message(ControlButtonsResult.NoControlsEnabled).contains("Find my phone"))
        assertTrue(
            message(
                ControlButtonsResult.NotifyUnavailable("notify.mobile_app_pixel_8")
            ).contains("notify.mobile_app_pixel_8")
        )
        assertEquals(
            "Home Assistant refused to create a button after adding 2.",
            message(ControlButtonsResult.Failed(created = 2)),
        )
        assertEquals("Home Assistant refused to create a button.", message(ControlButtonsResult.Failed(0)))
    }
}
