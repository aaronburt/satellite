package uk.co.aaronburt.satellite.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallEventTest {

    @Test
    fun `each Android call type maps to its own type`() {
        // The numbers are CallLog.Calls.*_TYPE; AndroidCallLogReaderTest checks they still are.
        assertEquals(CallType.INCOMING, CallType.fromAndroid(1))
        assertEquals(CallType.OUTGOING, CallType.fromAndroid(2))
        assertEquals(CallType.MISSED, CallType.fromAndroid(3))
        assertEquals(CallType.VOICEMAIL, CallType.fromAndroid(4))
        assertEquals(CallType.REJECTED, CallType.fromAndroid(5))
        assertEquals(CallType.BLOCKED, CallType.fromAndroid(6))
        assertEquals(CallType.ANSWERED_ELSEWHERE, CallType.fromAndroid(7))
    }

    @Test
    fun `a type nobody knows is other, so the call is still reported`() {
        assertEquals(CallType.OTHER, CallType.fromAndroid(0))
        assertEquals(CallType.OTHER, CallType.fromAndroid(99))
        assertEquals(CallType.OTHER, CallType.fromAndroid(-1))
    }

    @Test
    fun `wire values are unique, lowercase and what the sensor lists`() {
        val wires = CallType.entries.map { it.wire }
        assertEquals(wires.size, wires.toSet().size)
        assertTrue(wires.all { it == it.lowercase() && it.isNotBlank() })
        assertEquals(wires, CallType.wireValues)
    }

    @Test
    fun `the summary reports a count and the last type, and none for an empty log`() {
        assertEquals(
            mapOf("missed_calls" to "3", "last_call" to "missed"),
            CallLogSummary(3, CallType.MISSED).states(),
        )
        assertEquals(
            mapOf("missed_calls" to "0", "last_call" to "none"),
            CallLogSummary(0, null).states(),
        )
    }

    @Test
    fun `the sensor options cover every value the summary can produce`() {
        val options = CallType.wireValues + CallLogSummary.NONE
        CallType.entries.forEach { assertTrue(CallLogSummary(0, it).states().getValue("last_call") in options) }
    }

    @Test
    fun `who was called is kept out of logs`() {
        val call = CallEvent(7, CallType.OUTGOING, "+441234567890", "Mum", 61, 1L)

        assertFalse(call.toString().contains("441234567890"))
        assertFalse(call.toString().contains("Mum"))
        assertTrue(call.toString().contains("OUTGOING"))
    }
}
