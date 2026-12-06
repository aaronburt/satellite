package uk.co.aaronburt.satellite.findphone

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocateResult

class DefaultFindPhoneTest {

    private class FakeSound : AlarmSound {
        override fun start() = true

        override fun stop() = Unit
    }

    private class GatedFinder : LocationFinder {
        val gate = CompletableDeferred<LocateResult>()
        var calls = 0

        override suspend fun locate(): LocateResult {
            calls++
            return gate.await()
        }
    }

    private val timedOut = LocateResult.Failed(LocateFailure.TIMED_OUT)

    @Test
    fun `a second search while one runs is declined rather than run in parallel`() = runTest {
        val finder = GatedFinder()
        val findPhone = DefaultFindPhone(RingController(FakeSound(), backgroundScope), finder)

        val first = async { findPhone.locate() }
        testScheduler.runCurrent()
        val second = findPhone.locate()
        finder.gate.complete(timedOut)

        assertNull(second)
        assertEquals(timedOut, first.await())
        assertEquals(1, finder.calls)
    }

    @Test
    fun `once a search ends the next one runs`() = runTest {
        val finder = GatedFinder().apply { gate.complete(timedOut) }
        val findPhone = DefaultFindPhone(RingController(FakeSound(), backgroundScope), finder)

        findPhone.locate()
        findPhone.locate()

        assertEquals(2, finder.calls)
    }

    @Test
    fun `a search that fails releases the way for the next`() = runTest {
        val finder = object : LocationFinder {
            override suspend fun locate(): LocateResult = error("provider crashed")
        }
        val findPhone = DefaultFindPhone(RingController(FakeSound(), backgroundScope), finder)

        runCatching { findPhone.locate() }
        val second = runCatching { findPhone.locate() }

        assertTrue("the second call ran (and failed the same way) instead of being declined", second.isFailure)
    }

    @Test
    fun `ringing follows the controller`() = runTest {
        val findPhone = DefaultFindPhone(RingController(FakeSound(), backgroundScope), GatedFinder())

        assertTrue(findPhone.startRinging())
        assertTrue(findPhone.ringing.value)

        findPhone.stopRinging()
        assertEquals(false, findPhone.ringing.value)
    }
}
