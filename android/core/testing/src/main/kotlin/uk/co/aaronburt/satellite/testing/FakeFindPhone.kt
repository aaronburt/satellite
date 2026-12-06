package uk.co.aaronburt.satellite.testing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uk.co.aaronburt.satellite.findphone.FindPhone
import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocateResult

/**
 * A [FindPhone] that makes no sound and reads no location, and records what it was asked.
 * [onLocate] decides each answer, so a test can return a fix, a failure, or suspend to hold a search open.
 */
class FakeFindPhone(
    /** Whether [startRinging] succeeds, as it fails on a phone that cannot make a sound. */
    var canRing: Boolean = true,
    var onLocate: suspend () -> LocateResult? = { LocateResult.Failed(LocateFailure.TIMED_OUT) }
) : FindPhone {

    private val ringingState = MutableStateFlow(false)
    override val ringing: StateFlow<Boolean> = ringingState

    var startCount = 0
        private set
    var stopCount = 0
        private set
    var locateCount = 0
        private set

    override fun startRinging(): Boolean {
        startCount++
        if (canRing) ringingState.value = true
        return canRing
    }

    override fun stopRinging() {
        stopCount++
        ringingState.value = false
    }

    override suspend fun locate(): LocateResult? {
        locateCount++
        return onLocate()
    }
}
