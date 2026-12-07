package uk.co.aaronburt.satellite.reporter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uk.co.aaronburt.satellite.discovery.Topics

class CommandParserTest {

    private val topics = Topics("abcd1234")

    @Test
    fun `parses an in-range volume`() {
        assertEquals(
            SatelliteCommand.SetVolume(70),
            CommandParser.parse(topics.command("volume"), "70", topics),
        )
    }

    @Test
    fun `rejects volume outside 0-100`() {
        assertNull(CommandParser.parse(topics.command("volume"), "101", topics))
        assertNull(CommandParser.parse(topics.command("volume"), "-1", topics))
    }

    @Test
    fun `rejects non-numeric volume`() {
        assertNull(CommandParser.parse(topics.command("volume"), "loud", topics))
    }

    @Test
    fun `parses mute payloads case-insensitively`() {
        assertEquals(
            SatelliteCommand.SetMicrophoneMuted(true),
            CommandParser.parse(topics.command("mute"), "ON", topics),
        )
        assertEquals(
            SatelliteCommand.SetMicrophoneMuted(false),
            CommandParser.parse(topics.command("mute"), "off", topics),
        )
    }

    @Test
    fun `rejects unknown actions`() {
        assertNull(CommandParser.parse(topics.command("reboot"), "ON", topics))
    }

    @Test
    fun `rejects commands for another device`() {
        val other = Topics("99999999")
        assertNull(CommandParser.parse(other.command("volume"), "70", topics))
    }

    @Test
    fun `parses the button press as a refresh request`() {
        assertEquals(
            SatelliteCommand.RefreshDiscovery,
            CommandParser.parse(topics.command("refresh"), " press ", topics),
        )
    }

    @Test
    fun `rejects a refresh payload that is not a button press`() {
        assertNull(CommandParser.parse(topics.command("refresh"), "ON", topics))
        assertNull(CommandParser.parse(topics.command("refresh"), "", topics))
    }

    @Test
    fun `parses ring on and off, case-insensitively`() {
        assertEquals(SatelliteCommand.SetRinging(true), CommandParser.parse(topics.command("ring"), "ON", topics))
        assertEquals(SatelliteCommand.SetRinging(false), CommandParser.parse(topics.command("ring"), " off ", topics))
    }

    @Test
    fun `rejects any other ring payload`() {
        listOf("", "PRESS", "1", "true", "ring").forEach {
            assertNull(it, CommandParser.parse(topics.command("ring"), it, topics))
        }
    }

    @Test
    fun `parses a lock press and nothing else`() {
        assertEquals(SatelliteCommand.LockNow, CommandParser.parse(topics.command("lock"), "PRESS", topics))
        assertEquals(SatelliteCommand.LockNow, CommandParser.parse(topics.command("lock"), "press", topics))
        assertNull(CommandParser.parse(topics.command("lock"), "ON", topics))
        assertNull(CommandParser.parse(topics.command("lock"), "", topics))
        assertNull("not a prefix match", CommandParser.parse(topics.command("lockdown"), "PRESS", topics))
    }

    @Test
    fun `parses a locate press and nothing else`() {
        assertEquals(SatelliteCommand.Locate, CommandParser.parse(topics.command("locate"), "PRESS", topics))
        assertEquals(SatelliteCommand.Locate, CommandParser.parse(topics.command("locate"), "press", topics))
        assertNull(CommandParser.parse(topics.command("locate"), "ON", topics))
        assertNull(CommandParser.parse(topics.command("locate"), "", topics))
    }
}
