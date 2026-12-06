package uk.co.aaronburt.satellite.model

/**
 * Stops the same notification being forwarded twice.
 *
 * Android calls the listener again whenever an app re-posts a notification, and many apps do it
 * several times for one message (a refreshed group, a second copy under a new id). Two posted
 * events from the same app with the same title and text within [windowMillis] count as one.
 *
 * A removal is only forwarded for a notification this deduplicator let through as posted, so
 * Home Assistant never hears that something vanished that it never heard about. Memory is bounded
 * and nothing is persisted: after a restart, removals of older notifications are not forwarded.
 *
 * Time comes from the events ([NotificationEvent.timestampMillis]), so there is no clock to fake.
 * Not for concurrent use without the lock it holds itself.
 */
class NotificationDeduplicator(
    private val windowMillis: Long = DEFAULT_WINDOW_MILLIS,
    private val capacity: Int = DEFAULT_CAPACITY
) {

    /** Signature of recently forwarded posts, with when they were forwarded. Oldest first. */
    private val recent = LinkedHashMap<String, Long>()

    /** Keys forwarded as posted and not yet removed. Oldest first. */
    private val forwardedKeys = LinkedHashSet<String>()

    /** True if [event] should be forwarded. Call once per event, only for events that passed the filter. */
    @Synchronized
    fun shouldForward(event: NotificationEvent): Boolean = when (event.action) {
        NotificationAction.POSTED -> admitPost(event)
        NotificationAction.REMOVED -> forwardedKeys.remove(event.key)
    }

    private fun admitPost(event: NotificationEvent): Boolean {
        val now = event.timestampMillis
        recent.values.removeAll { now - it > windowMillis && now >= it }
        val signature = "${event.packageName}\u0000${event.title}\u0000${event.text}"
        val last = recent[signature]
        if (last != null && now - last in 0..windowMillis) return false

        recent.remove(signature) // re-inserting moves it to the end
        recent[signature] = now
        forwardedKeys.remove(event.key)
        forwardedKeys.add(event.key)
        trim()
        return true
    }

    private fun trim() {
        while (recent.size > capacity) recent.remove(recent.keys.first())
        while (forwardedKeys.size > capacity) forwardedKeys.remove(forwardedKeys.first())
    }

    companion object {
        const val DEFAULT_WINDOW_MILLIS = 10_000L
        const val DEFAULT_CAPACITY = 256
    }
}
