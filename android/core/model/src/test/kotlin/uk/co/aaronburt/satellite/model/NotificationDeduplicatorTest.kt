package uk.co.aaronburt.satellite.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDeduplicatorTest {

    private val window = 10_000L
    private val dedupe = NotificationDeduplicator(windowMillis = window, capacity = 4)

    @Test
    fun `the first post is forwarded`() {
        assertTrue(dedupe.shouldForward(posted()))
    }

    @Test
    fun `the same content again within the window is a duplicate`() {
        assertTrue(dedupe.shouldForward(posted(at = 1_000)))
        assertFalse(dedupe.shouldForward(posted(at = 1_500)))
        assertFalse(dedupe.shouldForward(posted(at = 1_000 + window)))
    }

    @Test
    fun `a duplicate under another key is still a duplicate`() {
        assertTrue(dedupe.shouldForward(posted(key = "a", at = 1_000)))
        assertFalse(dedupe.shouldForward(posted(key = "b", at = 2_000)))
    }

    @Test
    fun `a dropped duplicate does not extend the window`() {
        assertTrue(dedupe.shouldForward(posted(at = 0)))
        assertFalse(dedupe.shouldForward(posted(at = window - 1)))
        assertTrue("measured from the one that was sent", dedupe.shouldForward(posted(at = window + 1)))
    }

    @Test
    fun `the same content after the window is forwarded again`() {
        assertTrue(dedupe.shouldForward(posted(at = 0)))
        assertTrue(dedupe.shouldForward(posted(at = window + 1)))
    }

    @Test
    fun `different text, title or app is not a duplicate`() {
        assertTrue(dedupe.shouldForward(posted(at = 0)))
        assertTrue(dedupe.shouldForward(posted(text = "Running late", at = 1)))
        assertTrue(dedupe.shouldForward(posted(title = "Ben", at = 2)))
        assertTrue(dedupe.shouldForward(posted(packageName = "com.example.mail", at = 3)))
    }

    @Test
    fun `fields cannot be shifted into each other to forge a match`() {
        assertTrue(dedupe.shouldForward(posted(title = "ab", text = "c", at = 0)))
        assertTrue(dedupe.shouldForward(posted(title = "a", text = "bc", at = 1)))
    }

    @Test
    fun `a removal is forwarded once, for a notification that was forwarded`() {
        dedupe.shouldForward(posted(key = "k", at = 0))

        assertTrue(dedupe.shouldForward(removed(key = "k")))
        assertFalse("already gone", dedupe.shouldForward(removed(key = "k")))
    }

    @Test
    fun `a removal of a notification that was never forwarded is dropped`() {
        assertFalse(dedupe.shouldForward(removed(key = "unknown")))
    }

    @Test
    fun `a removal of a dropped duplicate's own key is dropped`() {
        dedupe.shouldForward(posted(key = "a", at = 0))
        dedupe.shouldForward(posted(key = "b", at = 1)) // duplicate of a

        assertFalse(dedupe.shouldForward(removed(key = "b")))
        assertTrue(dedupe.shouldForward(removed(key = "a")))
    }

    @Test
    fun `a removal does not reset the duplicate window`() {
        dedupe.shouldForward(posted(key = "k", at = 0))
        dedupe.shouldForward(removed(key = "k", at = 100))

        assertFalse("the content is the same and still inside the window", dedupe.shouldForward(posted(at = 200)))
    }

    @Test
    fun `memory is bounded, forgetting the oldest first`() {
        repeat(6) { dedupe.shouldForward(posted(key = "k$it", text = "message $it", at = it.toLong())) }

        assertFalse("k0 was forgotten", dedupe.shouldForward(removed(key = "k0")))
        assertFalse("k1 was forgotten", dedupe.shouldForward(removed(key = "k1")))
        assertTrue(dedupe.shouldForward(removed(key = "k5")))
        assertTrue("an old signature was forgotten too", dedupe.shouldForward(posted(text = "message 0", at = 7)))
    }

    @Test
    fun `a clock that moves backwards does not suppress anything`() {
        assertTrue(dedupe.shouldForward(posted(at = 50_000)))
        assertTrue(dedupe.shouldForward(posted(at = 1_000)))
    }
}
