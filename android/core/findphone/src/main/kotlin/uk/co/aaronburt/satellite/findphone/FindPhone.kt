package uk.co.aaronburt.satellite.findphone

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import uk.co.aaronburt.satellite.model.LocateResult

/** Works out where the phone is. */
interface LocationFinder {
    suspend fun locate(): LocateResult
}

/**
 * What Home Assistant can ask of a lost phone: ring, and say where it is. Ring and location are
 * independent, so the phone can be located while it rings.
 */
interface FindPhone {
    val ringing: StateFlow<Boolean>

    /** Returns whether the phone is ringing now. */
    fun startRinging(): Boolean

    fun stopRinging()

    /** Finds the phone, or returns `null` if a search is already running (its answer is on its way). */
    suspend fun locate(): LocateResult?
}

@Singleton
class DefaultFindPhone @Inject constructor(private val ring: RingController, private val finder: LocationFinder) :
    FindPhone {

    private val searching = Mutex()

    override val ringing: StateFlow<Boolean> get() = ring.ringing

    override fun startRinging(): Boolean = ring.start()

    override fun stopRinging() = ring.stop()

    override suspend fun locate(): LocateResult? {
        if (!searching.tryLock()) return null
        return try {
            finder.locate()
        } finally {
            searching.unlock()
        }
    }
}
