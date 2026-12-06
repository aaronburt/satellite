package uk.co.aaronburt.satellite.findphone

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import uk.co.aaronburt.satellite.common.coroutines.ApplicationScope

/** Makes the phone loud, and quiet again. */
interface AlarmSound {
    /** Starts ringing. False if the phone could not make a sound, in which case nothing is left changed. */
    fun start(): Boolean

    /** Stops ringing and puts back whatever [start] changed. Safe to call when not ringing. */
    fun stop()
}

/**
 * Owns whether the phone is ringing. Ringing starts on request and ends when someone stops it, from
 * Home Assistant or from the phone's notification, or after [MAX_RING_MILLIS] so a phone whose
 * stop command never arrives does not ring until its battery dies.
 *
 * Starting while already ringing restarts that time limit instead of layering a second alarm.
 */
@Singleton
class RingController internal constructor(
    private val sound: AlarmSound,
    private val scope: CoroutineScope,
    private val maxRingMillis: Long
) {

    @Inject
    constructor(sound: AlarmSound, @ApplicationScope scope: CoroutineScope) : this(sound, scope, MAX_RING_MILLIS)

    private val _ringing = MutableStateFlow(false)

    /** True while the alarm is sounding. */
    val ringing: StateFlow<Boolean> = _ringing.asStateFlow()

    private var timeout: Job? = null

    /** Returns whether the phone is ringing now. */
    @Synchronized
    fun start(): Boolean {
        if (!_ringing.value && !sound.start()) return false
        _ringing.value = true
        timeout?.cancel()
        timeout = scope.launch {
            delay(maxRingMillis)
            stop()
        }
        return true
    }

    @Synchronized
    fun stop() {
        timeout?.cancel()
        timeout = null
        if (!_ringing.value) return
        sound.stop()
        _ringing.value = false
    }

    companion object {
        /** Long enough to search a house; short enough that a lost stop command is not a drained battery. */
        const val MAX_RING_MILLIS = 10 * 60 * 1000L
    }
}
