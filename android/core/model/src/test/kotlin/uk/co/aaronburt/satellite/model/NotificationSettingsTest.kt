package uk.co.aaronburt.satellite.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationSettingsTest {

    @Test
    fun `forwarding is off and selects nothing by default`() {
        val settings = NotificationSettings()

        assertFalse(settings.enabled)
        assertTrue(settings.packages.isEmpty())
        assertFalse(settings.forwards("com.example.chat"))
    }

    @Test
    fun `a picked app is forwarded only while the switch is on`() {
        val picked = setOf("com.example.chat")

        assertTrue(NotificationSettings(enabled = true, packages = picked).forwards("com.example.chat"))
        assertFalse(NotificationSettings(enabled = false, packages = picked).forwards("com.example.chat"))
    }

    @Test
    fun `an app that was not picked is never forwarded`() {
        val settings = NotificationSettings(enabled = true, packages = setOf("com.example.chat"))

        assertFalse(settings.forwards("com.example.mail"))
        assertFalse("a prefix is not a match", settings.forwards("com.example"))
    }

    @Test
    fun `an event's text stays out of its string form`() {
        val text = posted(title = "Bank", text = "Your code is 123456").toString()

        assertFalse(text.contains("123456"))
        assertFalse(text.contains("Bank"))
        assertTrue(text.contains("com.example.chat"))
        assertEquals("posted", NotificationAction.POSTED.wire)
        assertEquals("removed", NotificationAction.REMOVED.wire)
    }
}
