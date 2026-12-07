package uk.co.aaronburt.satellite.reporter

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import uk.co.aaronburt.satellite.calllog.CallLogReader
import uk.co.aaronburt.satellite.calllog.CallLogStateStore
import uk.co.aaronburt.satellite.calllog.CallLogWatcher
import uk.co.aaronburt.satellite.common.coroutines.ApplicationScope
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.discovery.EntityCatalog

/**
 * Watches the phone's call log while the user has it switched on, hands each new call to [CallEvents] and
 * keeps the call log sensors up to date. While it is off, or the permission is missing, it reads nothing.
 *
 * Three rules keep it from saying more than the user asked for:
 * - Switching it on reports calls from then on, never the history already in the log.
 * - Calls that arrive while the app is not running are reported when it next starts, but not more than
 *   [CallLogReader.DEFAULT_LIMIT] of them (the newest).
 * - If the permission is taken away the feature switches itself off, so the Permissions tab shows the truth.
 */
@Singleton
class CallLogMonitor internal constructor(
    private val settingsRepository: SettingsRepository,
    private val reader: CallLogReader,
    private val watcher: CallLogWatcher,
    private val states: CallLogStateStore,
    private val events: CallEvents,
    private val appScope: CoroutineScope
) {

    @Inject
    constructor(
        settingsRepository: SettingsRepository,
        reader: CallLogReader,
        watcher: CallLogWatcher,
        states: CallLogStateStore,
        relay: CallEventRelay,
        @ApplicationScope appScope: CoroutineScope
    ) : this(settingsRepository, reader, watcher, states, relay as CallEvents, appScope)

    private var job: Job? = null

    /** Waits this long after a change before reading, so a call and its contact name arrive together. */
    internal var settleMillis: Long = SETTLE_MILLIS

    /** Starts following the setting. Does nothing if it already is. */
    fun start() {
        if (job?.isActive == true) return
        job = appScope.launch {
            settingsRepository.enabledControls
                .map { EntityCatalog.FEATURE_CALL_LOG in it }
                .distinctUntilChanged()
                .collectLatest { enabled -> if (enabled) watch() else switchedOff() }
        }
    }

    /** Stops reading and hides the sensors. The saved position is kept, so calls in the meantime are not lost. */
    fun stop() {
        job?.cancel()
        job = null
        states.set(null)
    }

    private suspend fun watch() {
        if (!reader.canRead()) {
            // The permission was taken away: the switch must not claim to be on.
            settingsRepository.setControlEnabled(EntityCatalog.FEATURE_CALL_LOG, false)
            return
        }
        var cursor = settingsRepository.callLogCursor.first()
            ?: reader.latestId().also { settingsRepository.saveCallLogCursor(it) }
        cursor = report(cursor)
        states.set(reader.summary())
        watcher.changes().collect {
            delay(settleMillis)
            cursor = report(cursor)
            states.set(reader.summary())
        }
    }

    /** Forgets where it got to, so switching it on again starts from "now" rather than from days ago. */
    private suspend fun switchedOff() {
        states.set(null)
        settingsRepository.saveCallLogCursor(null)
    }

    /** Reports the calls after [after] and returns the id of the newest call seen (or [after] if none). */
    private suspend fun report(after: Long): Long {
        val calls = reader.callsAfter(after)
        calls.forEach(events::report)
        val newest = calls.maxOfOrNull { it.id } ?: return after
        settingsRepository.saveCallLogCursor(newest)
        return newest
    }

    companion object {
        const val SETTLE_MILLIS = 1_000L
    }
}
