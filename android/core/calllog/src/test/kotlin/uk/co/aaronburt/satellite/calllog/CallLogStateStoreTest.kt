package uk.co.aaronburt.satellite.calllog

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.CallLogSummary
import uk.co.aaronburt.satellite.model.CallType

@OptIn(ExperimentalCoroutinesApi::class)
class CallLogStateStoreTest {

    private val store = CallLogStateStore()

    @Test
    fun `it reports nothing until a summary is set, so a feature that is off shows no sensors`() {
        assertTrue(store.read().isEmpty())
    }

    @Test
    fun `it reports the sensor values of the summary`() {
        store.set(CallLogSummary(2, CallType.MISSED))

        assertEquals(mapOf("missed_calls" to "2", "last_call" to "missed"), store.read())
    }

    @Test
    fun `clearing it hides the sensors again`() {
        store.set(CallLogSummary(2, CallType.MISSED))
        store.set(null)

        assertTrue(store.read().isEmpty())
    }

    @Test
    fun `a change is announced, the same summary again is not`() = runTest {
        var announced = 0
        val job = store.changes.onEach {
            announced++
        }.launchIn(kotlinx.coroutines.CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        store.set(CallLogSummary(1, CallType.MISSED))
        store.set(CallLogSummary(1, CallType.MISSED))
        store.set(CallLogSummary(0, CallType.INCOMING))
        store.set(null)
        job.cancel()

        assertEquals(3, announced)
    }

    @Test
    fun `a reporter that starts listening is not told about what was already there`() = runTest {
        store.set(CallLogSummary(1, CallType.MISSED))
        var announced = 0
        val job = store.changes.onEach {
            announced++
        }.launchIn(kotlinx.coroutines.CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertEquals(0, announced)
        job.cancel()
    }

    @Test
    fun `the no-op source reports nothing and never changes`() {
        assertTrue(NoCallLogStates.read().isEmpty())
    }
}
