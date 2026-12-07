package uk.co.aaronburt.satellite.reporter

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.calllog.CallLogStateStore
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.model.CallEvent
import uk.co.aaronburt.satellite.model.CallType
import uk.co.aaronburt.satellite.testing.FakeCallLog
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.settle

/** When calls are looked for, what is reported, and what is left alone. */
class CallLogMonitorTest {

    private val settings = FakeSettingsRepository()
    private val callLog = FakeCallLog()
    private val states = CallLogStateStore()
    private val reported = mutableListOf<CallEvent>()

    private fun TestScope.monitor(): CallLogMonitor = CallLogMonitor(
        settingsRepository = settings,
        reader = callLog,
        watcher = callLog,
        states = states,
        events = { reported += it },
        appScope = backgroundScope,
    ).also {
        it.settleMillis = SETTLE
        it.start()
        settle()
    }

    private fun switchOn() {
        settings.controlsState.value = setOf(EntityCatalog.FEATURE_CALL_LOG)
    }

    private fun TestScope.waitForSettle() = settle(SETTLE + 1)

    // --- off by default ---

    @Test
    fun `while it is off the call log is not read, watched or reported`() = runTest {
        callLog.add(CallType.MISSED, notify = false)
        monitor()

        callLog.add(CallType.INCOMING)
        waitForSettle()

        assertEquals(0, callLog.reads)
        assertEquals(0, callLog.watchers)
        assertTrue(reported.isEmpty())
        assertTrue(states.read().isEmpty())
    }

    @Test
    fun `other controls do not switch it on`() = runTest {
        settings.controlsState.value = setOf(EntityCatalog.CONTROL_FIND_PHONE, EntityCatalog.CONTROL_LOCK_PHONE)
        monitor()

        assertEquals(0, callLog.reads)
        assertEquals(0, callLog.watchers)
    }

    // --- switching on ---

    @Test
    fun `switching it on reports calls from then on, never the history already in the log`() = runTest {
        callLog.add(CallType.MISSED, notify = false)
        callLog.add(CallType.INCOMING, notify = false)
        monitor()

        switchOn()
        settle()

        assertTrue("the old calls are history", reported.isEmpty())
        assertEquals("but it starts counting from the newest", 2L, settings.callLogCursorState.value)
    }

    @Test
    fun `a call after it was switched on is reported once, with its details`() = runTest {
        monitor()
        switchOn()
        settle()

        callLog.add(CallType.MISSED, number = "+442071234567", name = "Mum", timestampMillis = 1_800_000_000_123L)
        waitForSettle()

        val call = reported.single()
        assertEquals(CallType.MISSED, call.type)
        assertEquals("+442071234567", call.number)
        assertEquals("Mum", call.name)
        assertEquals(1_800_000_000_123L, call.timestampMillis)
    }

    @Test
    fun `changes that bring nothing new report nothing again`() = runTest {
        monitor()
        switchOn()
        settle()
        callLog.add(CallType.INCOMING, durationSeconds = 30)
        waitForSettle()

        callLog.touch()
        callLog.touch()
        waitForSettle()

        assertEquals(1, reported.size)
    }

    @Test
    fun `calls come out in the order they happened, each exactly once`() = runTest {
        monitor()
        switchOn()
        settle()

        callLog.add(CallType.INCOMING, notify = false)
        callLog.add(CallType.OUTGOING, notify = false)
        callLog.add(CallType.MISSED)
        waitForSettle()

        assertEquals(listOf(CallType.INCOMING, CallType.OUTGOING, CallType.MISSED), reported.map { it.type })
    }

    // --- sensors ---

    @Test
    fun `the sensors show the missed count and the last call, and follow the log`() = runTest {
        monitor()
        switchOn()
        settle()
        assertEquals(mapOf("missed_calls" to "0", "last_call" to "none"), states.read())

        callLog.add(CallType.MISSED)
        waitForSettle()
        assertEquals(mapOf("missed_calls" to "1", "last_call" to "missed"), states.read())

        callLog.missedUnread = 0 // the user opened the call log
        callLog.touch()
        waitForSettle()
        assertEquals("0", states.read()["missed_calls"])
        assertEquals("a read missed call is still the last call", "missed", states.read()["last_call"])
    }

    // --- catching up ---

    @Test
    fun `calls that arrived while the app was not running are reported when it starts`() = runTest {
        callLog.add(CallType.INCOMING, notify = false)
        settings.callLogCursorState.value = 1L // where it got to last time
        callLog.add(CallType.MISSED, notify = false)
        callLog.add(CallType.OUTGOING, notify = false)
        switchOn()
        monitor()

        assertEquals(listOf(CallType.MISSED, CallType.OUTGOING), reported.map { it.type })
        assertEquals(3L, settings.callLogCursorState.value)
    }

    @Test
    fun `a restart does not report the same calls twice`() = runTest {
        switchOn()
        val first = monitor()
        callLog.add(CallType.MISSED)
        waitForSettle()
        first.stop()

        monitor()

        assertEquals(1, reported.size)
    }

    @Test
    fun `at most the newest calls are caught up after a long absence`() = runTest {
        settings.callLogCursorState.value = 0L
        repeat(30) { callLog.add(CallType.INCOMING, notify = false) }
        switchOn()
        monitor()

        assertEquals(20, reported.size)
        assertEquals((11L..30L).toList(), reported.map { it.id })
    }

    // --- switching off ---

    @Test
    fun `switching it off stops watching, hides the sensors and forgets where it was`() = runTest {
        monitor()
        switchOn()
        settle()
        callLog.add(CallType.MISSED)
        waitForSettle()
        assertEquals(1, callLog.watchers)

        settings.controlsState.value = emptySet()
        settle()

        assertEquals(0, callLog.watchers)
        assertTrue(states.read().isEmpty())
        assertNull(settings.callLogCursorState.value)
    }

    @Test
    fun `calls made while it was off are not reported when it is switched on again`() = runTest {
        monitor()
        switchOn()
        settle()
        settings.controlsState.value = emptySet()
        settle()
        callLog.add(CallType.MISSED, notify = false)

        switchOn()
        settle()

        assertTrue(reported.isEmpty())
    }

    @Test
    fun `stopping the monitor hides the sensors but keeps its place, so nothing is lost or repeated`() = runTest {
        val monitor = monitor()
        switchOn()
        settle()
        callLog.add(CallType.MISSED)
        waitForSettle()

        monitor.stop()
        settle()

        assertTrue(states.read().isEmpty())
        assertEquals(1L, settings.callLogCursorState.value)
        assertEquals(0, callLog.watchers)
    }

    // --- permission ---

    @Test
    fun `without the permission it switches itself off and reads nothing`() = runTest {
        callLog.readable = false
        switchOn()
        monitor()

        assertFalse(EntityCatalog.FEATURE_CALL_LOG in settings.controlsState.value)
        assertEquals(0, callLog.reads)
        assertEquals(0, callLog.watchers)
        assertTrue(reported.isEmpty())
    }

    @Test
    fun `starting twice does not watch twice`() = runTest {
        val monitor = monitor()
        switchOn()
        settle()

        monitor.start()
        settle()

        assertEquals(1, callLog.watchers)
    }

    private companion object {
        const val SETTLE = 500L
    }
}
