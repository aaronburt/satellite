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
            ControlButtonsResult.Unreachable(),
            ControlButtonsResult.Refused("get_services: not_found"),
            ControlButtonsResult.NotAllowed,
            ControlButtonsResult.CertificateUnavailable,
            ControlButtonsResult.DeviceNotFound,
            ControlButtonsResult.NotifyUnavailable("notify.mobile_app_pixel_8"),
            ControlButtonsResult.Failed(0),
        ).forEach { assertTrue("$it", ControlButtonsMessages.failed(it)) }
    }

    @Test
    fun `each problem says what to do about it`() {
        assertTrue(message(ControlButtonsResult.NotAllowed).contains("administrator"))
        assertTrue(message(ControlButtonsResult.CertificateUnavailable).contains("Settings"))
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

    @Test
    fun `the reason is shown when there is one`() {
        assertEquals(
            "Couldn't reach Home Assistant (the connection ended while signing in: EOFException). " +
                "Check the connection and try again.",
            message(ControlButtonsResult.Unreachable("the connection ended while signing in: EOFException")),
        )
        assertEquals(
            "Couldn't reach Home Assistant. Check the connection and try again.",
            message(ControlButtonsResult.Unreachable()),
        )
        assertEquals(
            "Home Assistant refused a request (asking for the service list: not_found).",
            message(ControlButtonsResult.Refused("asking for the service list: not_found")),
        )
        assertEquals(
            "Home Assistant refused to create a button after adding 1 (HTTP 400 bad).",
            message(ControlButtonsResult.Failed(created = 1, detail = "HTTP 400 bad")),
        )
    }
}
