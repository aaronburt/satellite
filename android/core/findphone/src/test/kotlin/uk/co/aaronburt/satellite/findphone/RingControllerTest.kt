package uk.co.aaronburt.satellite.findphone

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RingControllerTest {

    private class FakeSound(var canStart: Boolean = true) : AlarmSound {
        var starts = 0
        var stops = 0

        override fun start(): Boolean {
            if (canStart) starts++
            return canStart
        }

        override fun stop() {
            stops++
        }
    }

    private val sound = FakeSound()

    private fun TestScope.controller(maxMillis: Long = 10_000) = RingController(sound, backgroundScope, maxMillis)

    @Test
    fun `starts silent`() = runTest {
        assertFalse(controller().ringing.value)
    }

    @Test
    fun `starting rings and reports it`() = runTest {
        val ring = controller()

        assertTrue(ring.start())

        assertTrue(ring.ringing.value)
        assertEquals(1, sound.starts)
    }

    @Test
    fun `a phone that cannot make a sound does not claim to be ringing`() = runTest {
        sound.canStart = false
        val ring = controller()

        assertFalse(ring.start())

        assertFalse(ring.ringing.value)
    }

    @Test
    fun `stopping silences it`() = runTest {
        val ring = controller()
        ring.start()

        ring.stop()

        assertFalse(ring.ringing.value)
        assertEquals(1, sound.stops)
    }

    @Test
    fun `stopping when silent does not touch the speaker or the settings it restores`() = runTest {
        controller().stop()

        assertEquals(0, sound.stops)
    }

    @Test
    fun `asking twice rings once`() = runTest {
        val ring = controller()

        ring.start()
        ring.start()

        assertEquals(1, sound.starts)
        assertTrue(ring.ringing.value)
    }

    @Test
    fun `it stops by itself after the time limit`() = runTest {
        val ring = controller(maxMillis = 10_000)
        ring.start()

        advanceTimeBy(9_999)
        runCurrent()
        assertTrue("still ringing just before the limit", ring.ringing.value)

        advanceTimeBy(2)
        runCurrent()
        assertFalse(ring.ringing.value)
        assertEquals(1, sound.stops)
    }

    @Test
    fun `asking again while ringing restarts the time limit`() = runTest {
        val ring = controller(maxMillis = 10_000)
        ring.start()
        advanceTimeBy(8_000)
        runCurrent()

        ring.start()
        advanceTimeBy(8_000)
        runCurrent()

        assertTrue("16 s after the first ask but only 8 s after the second", ring.ringing.value)
    }

    @Test
    fun `stopping cancels the time limit so a later ring is not cut short by it`() = runTest {
        val ring = controller(maxMillis = 10_000)
        ring.start()
        advanceTimeBy(6_000)
        runCurrent()
        ring.stop()

        advanceTimeBy(2_000)
        runCurrent()
        ring.start()
        advanceTimeBy(6_000)
        runCurrent()

        assertTrue("8 s after the first ring's limit started, but only 6 s into the second", ring.ringing.value)
    }

    @Test
    fun `it can ring again after being stopped`() = runTest {
        val ring = controller()
        ring.start()
        ring.stop()

        assertTrue(ring.start())

        assertEquals(2, sound.starts)
    }
}
