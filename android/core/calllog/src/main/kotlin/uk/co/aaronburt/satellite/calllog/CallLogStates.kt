package uk.co.aaronburt.satellite.calllog

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import uk.co.aaronburt.satellite.model.CallLogSummary

/** Supplies the call log sensor states to the reporters. */
interface CallLogStates {

    /** Entity key → payload for `missed_calls` and `last_call`; empty while the call log is not being watched. */
    fun read(): Map<String, String>

    /** Emits each time [read] returns something different, so a reporter can publish it at once. */
    val changes: Flow<Unit>
}

/** Reports nothing; for reporters that have no call log behind them. */
object NoCallLogStates : CallLogStates {
    override fun read(): Map<String, String> = emptyMap()
    override val changes: Flow<Unit> = emptyFlow()
}

/**
 * Holds the latest [CallLogSummary]. The monitor that watches the call log writes it; the reporters read it
 * without touching the call log themselves, so nothing is read while the feature is off.
 */
@Singleton
class CallLogStateStore @Inject constructor() : CallLogStates {

    private val states = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Shows [summary], or nothing for `null` (the feature was switched off or lost its permission). */
    fun set(summary: CallLogSummary?) {
        states.value = summary?.states().orEmpty()
    }

    override fun read(): Map<String, String> = states.value

    override val changes: Flow<Unit> = states.drop(1).map { }
}
