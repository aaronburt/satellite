package uk.co.aaronburt.satellite.model

/**
 * One wrong PIN, pattern or password typed on the phone's lock screen, as the device admin saw it.
 * Only what is needed to tell Home Assistant "someone is trying to get in": never what was typed.
 *
 * @property failedAttempts wrong tries since the last successful unlock, this one included
 * @property timestampMillis when it happened (Unix milliseconds)
 */
data class UnlockFailure(val failedAttempts: Int, val timestampMillis: Long)

/** What a "lock the phone now" request came to. */
enum class LockResult(val wire: String) {
    /** The screen was locked. */
    LOCKED("locked"),

    /** Device admin is not switched on, so Android would not let the app lock the phone. */
    NOT_ADMIN("not_admin");

    companion object {
        /** Every value the `lock_result` sensor can take. */
        val wireValues: List<String> = entries.map { it.wire }
    }
}
