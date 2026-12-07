package uk.co.aaronburt.satellite.testing

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import uk.co.aaronburt.satellite.calllog.CallLogReader
import uk.co.aaronburt.satellite.calllog.CallLogWatcher
import uk.co.aaronburt.satellite.model.CallEvent
import uk.co.aaronburt.satellite.model.CallLogSummary
import uk.co.aaronburt.satellite.model.CallType

/**
 * A call log held in memory. [add] appends a row the way the phone does (ids rise); [readable] is whether the
 * permission is granted. Reads count how often the log was touched, so a test can prove it was left alone.
 */
class FakeCallLog(var readable: Boolean = true) :
    CallLogReader,
    CallLogWatcher {

    private val rows = mutableListOf<CallEvent>()
    private val changed =
        MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** How many times the log was queried at all. */
    var reads = 0
        private set

    /** How many collectors are watching for changes right now. */
    val watchers get() = changed.subscriptionCount.value

    /** Marks calls as seen, as opening the call log does. */
    var missedUnread: Int? = null

    @Suppress("LongParameterList") // a row of the call log has this many columns
    fun add(
        type: CallType,
        number: String = "+441234567890",
        name: String = "",
        durationSeconds: Long = 0,
        timestampMillis: Long = EPOCH + rows.size,
        notify: Boolean = true
    ): CallEvent {
        val call = CallEvent(
            id = (rows.maxOfOrNull { it.id } ?: 0L) + 1,
            type = type,
            number = number,
            name = name,
            durationSeconds = durationSeconds,
            timestampMillis = timestampMillis,
        )
        rows += call
        if (notify) changed.tryEmit(Unit)
        return call
    }

    /** Tells watchers the log changed without adding anything (a call was marked read, say). */
    fun touch() {
        changed.tryEmit(Unit)
    }

    override fun canRead() = readable

    override suspend fun latestId(): Long {
        reads++
        return if (readable) rows.maxOfOrNull { it.id } ?: 0L else 0L
    }

    override suspend fun callsAfter(id: Long, limit: Int): List<CallEvent> {
        reads++
        if (!readable) return emptyList()
        return rows.filter { it.id > id }.takeLast(limit)
    }

    override suspend fun summary(): CallLogSummary {
        reads++
        if (!readable) return CallLogSummary(0, null)
        return CallLogSummary(
            missedUnread = missedUnread ?: rows.count { it.type == CallType.MISSED },
            lastType = rows.lastOrNull()?.type,
        )
    }

    override fun changes(): Flow<Unit> = changed

    private companion object {
        const val EPOCH = 1_800_000_000_000L
    }
}
