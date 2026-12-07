package uk.co.aaronburt.satellite.model

// CallLog.Calls.*_TYPE, written out so this module needs no Android classes. AndroidCallLogReaderTest pins them.
private const val ANDROID_INCOMING = 1
private const val ANDROID_OUTGOING = 2
private const val ANDROID_MISSED = 3
private const val ANDROID_VOICEMAIL = 4
private const val ANDROID_REJECTED = 5
private const val ANDROID_BLOCKED = 6
private const val ANDROID_ANSWERED_ELSEWHERE = 7
private const val NO_ANDROID_TYPE = -1

/**
 * What kind of call a call log row records. [wire] is the value sent over every transport and shown by
 * the `last_call` sensor.
 *
 * [androidType] is the value of `CallLog.Calls.TYPE`; it is written out here so this module needs no
 * Android classes, and a test pins each one to the constant it stands for.
 */
enum class CallType(val wire: String, val androidType: Int) {
    INCOMING("incoming", ANDROID_INCOMING),
    OUTGOING("outgoing", ANDROID_OUTGOING),

    /** Rang and was not answered. */
    MISSED("missed", ANDROID_MISSED),
    VOICEMAIL("voicemail", ANDROID_VOICEMAIL),

    /** The user turned the caller away. */
    REJECTED("rejected", ANDROID_REJECTED),

    /** Turned away by the phone's own call blocking. */
    BLOCKED("blocked", ANDROID_BLOCKED),

    /** Answered on another device on the same number. */
    ANSWERED_ELSEWHERE("answered_elsewhere", ANDROID_ANSWERED_ELSEWHERE),

    /** A type this app does not know (newer Android, or an OEM's own), so a call is never silently dropped. */
    OTHER("other", NO_ANDROID_TYPE);

    companion object {
        /** The type for an Android `CallLog.Calls.TYPE` value; [OTHER] if it is not one this app knows. */
        fun fromAndroid(type: Int): CallType = entries.firstOrNull { it != OTHER && it.androidType == type } ?: OTHER

        /** Every value the `last_call` sensor can take. */
        val wireValues: List<String> = entries.map { it.wire }
    }
}

/**
 * One row of the phone's call log.
 *
 * @property id the call log's own row id; rises with every call, which is how new calls are told from old
 * @property number the other party's number as the call log stores it; empty for a private or unknown caller
 * @property name the contact name the phone cached for [number]; empty when it is not in the contacts
 * @property durationSeconds how long the call was connected; 0 for one that never connected
 * @property timestampMillis when the call started (Unix milliseconds)
 */
data class CallEvent(
    val id: Long,
    val type: CallType,
    val number: String,
    val name: String,
    val durationSeconds: Long,
    val timestampMillis: Long
) {
    /** Who someone called is private: keep it out of logs and crash reports. */
    override fun toString(): String = "CallEvent(id=$id, type=$type)"
}

/**
 * What the call log sensors report, kept small on purpose: Home Assistant keeps the state of every sensor in
 * its database forever, so the numbers and names of calls go in events, not here.
 *
 * @property missedUnread missed calls the user has not looked at yet (the phone clears them when the call
 * log is opened)
 * @property lastType the type of the newest call, or `null` when the log is empty
 */
data class CallLogSummary(val missedUnread: Int, val lastType: CallType?) {

    /** The sensor values, by entity key. */
    fun states(): Map<String, String> = mapOf(
        KEY_MISSED_CALLS to missedUnread.toString(),
        KEY_LAST_CALL to (lastType?.wire ?: NONE),
    )

    companion object {
        const val KEY_MISSED_CALLS = "missed_calls"
        const val KEY_LAST_CALL = "last_call"

        /** The `last_call` value for an empty call log. */
        const val NONE = "none"
    }
}
