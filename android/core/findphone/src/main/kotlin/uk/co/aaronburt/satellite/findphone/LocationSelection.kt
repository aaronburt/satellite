package uk.co.aaronburt.satellite.findphone

import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocationFix

/** What stands between a "where is the phone?" request and a position, decided from plain facts. */
object LocationAccess {

    /**
     * Why a position cannot be read right now, or `null` if it can.
     *
     * @param precise precise location is granted
     * @param approximate approximate location is granted
     * @param backgroundAllowed "allow all the time" is granted, or this Android version has no such thing.
     *   The request runs inside a foreground service while the app is off screen, which Android counts as
     *   background and answers with no position at all rather than an error.
     * @param locationEnabled the device's Location switch is on
     */
    fun failure(
        precise: Boolean,
        approximate: Boolean,
        backgroundAllowed: Boolean,
        locationEnabled: Boolean
    ): LocateFailure? = when {
        !precise && !approximate -> LocateFailure.PERMISSION_DENIED
        !backgroundAllowed -> LocateFailure.BACKGROUND_LOCATION_NEEDED
        !locationEnabled -> LocateFailure.LOCATION_OFF
        else -> null
    }
}

/** Picks the position to report from what the providers returned. */
object FixSelection {

    /** A fix this accurate is not worth waiting for a better one. */
    const val GOOD_ENOUGH_METERS = 30f

    /** How old a remembered position may be before it is no answer to "where is it now?". */
    const val MAX_REMEMBERED_AGE_MILLIS = 30 * 60 * 1000L

    /** More accurate wins; a fix with no accuracy is the least trusted; between equals the newer wins. */
    fun best(fixes: List<LocationFix>): LocationFix? = fixes.minWithOrNull(
        compareBy<LocationFix> {
            it.accuracyMeters ?: Float.MAX_VALUE
        }.thenByDescending { it.timeMillis }
    )

    fun isGoodEnough(fix: LocationFix): Boolean = (fix.accuracyMeters ?: Float.MAX_VALUE) <= GOOD_ENOUGH_METERS

    /**
     * The fresh [measured] position if any, otherwise the best of the positions the system [remembered]
     * that are recent enough at [nowMillis]. A remembered fix keeps its own time, so the receiver can see its age.
     */
    fun choose(measured: List<LocationFix>, remembered: List<LocationFix>, nowMillis: Long): LocationFix? =
        best(measured) ?: best(remembered.filter { nowMillis - it.timeMillis in 0..MAX_REMEMBERED_AGE_MILLIS })
}
