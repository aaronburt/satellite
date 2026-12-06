package uk.co.aaronburt.satellite.model

/**
 * One position of the phone, as reported to Home Assistant when it asks where the phone is.
 *
 * Optional readings are `null` when the provider did not supply them, never zero: a speed of zero
 * and "no speed" mean different things to an automation.
 *
 * @property accuracyMeters 68% confidence radius of the horizontal position
 * @property timeMillis when the position was measured (Unix milliseconds), not when it was sent
 * @property provider which source produced it (`gps`, `network`, `fused`, …)
 */
data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float? = null,
    val altitudeMeters: Double? = null,
    val verticalAccuracyMeters: Float? = null,
    val speedMetersPerSecond: Float? = null,
    val bearingDegrees: Float? = null,
    val timeMillis: Long,
    val provider: String
) {
    // Where the phone is stays out of logs and crash reports.
    override fun toString(): String = "LocationFix(provider=$provider, accuracyMeters=$accuracyMeters)"
}

/** What a "where is the phone?" request came to. */
sealed interface LocateResult {

    /** The value of the `locate_result` sensor. */
    val wire: String

    data class Found(val fix: LocationFix) : LocateResult {
        override val wire: String get() = "ok"
    }

    /** No position, and [reason] says why, so the user knows what to change on the phone. */
    data class Failed(val reason: LocateFailure) : LocateResult {
        override val wire: String get() = reason.wire
    }

    companion object {
        /** Every value the `locate_result` sensor can take. */
        val wireValues: List<String> = listOf("ok") + LocateFailure.entries.map { it.wire }
    }
}

enum class LocateFailure(val wire: String) {
    /** Location permission is not granted. */
    PERMISSION_DENIED("permission_denied"),

    /** Precise location is granted but not "all the time", which a background request needs. */
    BACKGROUND_LOCATION_NEEDED("background_location_needed"),

    /** The device's Location switch is off. */
    LOCATION_OFF("location_off"),

    /** Nothing answered in time, and no recent position is known. */
    TIMED_OUT("timed_out")
}
