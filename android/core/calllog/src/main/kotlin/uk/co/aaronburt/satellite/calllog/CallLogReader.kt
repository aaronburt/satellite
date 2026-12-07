package uk.co.aaronburt.satellite.calllog

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.os.Bundle
import android.provider.CallLog
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import uk.co.aaronburt.satellite.common.coroutines.DispatchersProvider
import uk.co.aaronburt.satellite.model.CallEvent
import uk.co.aaronburt.satellite.model.CallLogSummary
import uk.co.aaronburt.satellite.model.CallType

/**
 * Reads the phone's call log. Everything here needs the `READ_CALL_LOG` permission; without it each call
 * answers as if the log were empty rather than failing, because the permission can be taken away at any time.
 */
interface CallLogReader {

    /** Whether the user has granted the permission to read the call log. */
    fun canRead(): Boolean

    /** The id of the newest row, or 0 when the log is empty or cannot be read. */
    suspend fun latestId(): Long

    /**
     * The calls after row [id], oldest first, at most [limit] of them: when more than that arrived, the
     * newest are kept.
     */
    suspend fun callsAfter(id: Long, limit: Int = DEFAULT_LIMIT): List<CallEvent>

    /** The numbers the call log sensors show. */
    suspend fun summary(): CallLogSummary

    companion object {
        const val DEFAULT_LIMIT = 20
    }
}

/** [CallLogReader] on the system's call log provider. */
@Singleton
class AndroidCallLogReader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatchersProvider
) : CallLogReader {

    override fun canRead(): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) ==
        PackageManager.PERMISSION_GRANTED

    override suspend fun latestId(): Long = query(
        projection = arrayOf(CallLog.Calls._ID),
        selection = null,
        args = null,
        sortOrder = "${CallLog.Calls._ID} DESC",
        limit = 1,
    ) { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L } ?: 0L

    override suspend fun callsAfter(id: Long, limit: Int): List<CallEvent> = query(
        projection = CALL_COLUMNS,
        selection = "${CallLog.Calls._ID} > ?",
        args = arrayOf(id.toString()),
        sortOrder = "${CallLog.Calls._ID} DESC",
        limit = limit,
    ) { cursor ->
        buildList {
            while (size < limit && cursor.moveToNext()) add(cursor.toCall())
        }.asReversed()
    }.orEmpty()

    override suspend fun summary(): CallLogSummary {
        val missedUnread = query(
            projection = arrayOf(CallLog.Calls._ID),
            selection = "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.IS_READ} = 0",
            args = arrayOf(CallType.MISSED.androidType.toString()),
            sortOrder = null,
            limit = null,
        ) { it.count } ?: 0
        val last = query(
            projection = arrayOf(CallLog.Calls.TYPE),
            selection = null,
            args = null,
            sortOrder = "${CallLog.Calls.DATE} DESC",
            limit = 1,
        ) { cursor -> if (cursor.moveToFirst()) CallType.fromAndroid(cursor.getInt(0)) else null }
        return CallLogSummary(missedUnread, last)
    }

    /**
     * Runs one query and hands the cursor to [read]. `null` when the permission is missing or the provider
     * is not there (a phone without a dialer), so the caller can tell "nothing" from "no calls".
     */
    @SuppressLint("MissingPermission") // checked by canRead() on the line below, which lint cannot see through
    @Suppress("LongParameterList") // one query: what, which rows, in what order, how many
    private suspend fun <T> query(
        projection: Array<String>,
        selection: String?,
        args: Array<String>?,
        sortOrder: String?,
        limit: Int?,
        read: (Cursor) -> T
    ): T? = withContext(dispatchers.io) {
        if (!canRead()) return@withContext null
        val extras = Bundle().apply {
            selection?.let { putString(ContentResolver.QUERY_ARG_SQL_SELECTION, it) }
            args?.let { putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, it) }
            sortOrder?.let { putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, it) }
            limit?.let { putInt(ContentResolver.QUERY_ARG_LIMIT, it) }
        }
        try {
            context.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, extras, null)?.use(read)
        } catch (_: SecurityException) {
            null // revoked a moment ago
        }
    }

    private fun Cursor.toCall() = CallEvent(
        id = getLong(COLUMN_ID),
        type = CallType.fromAndroid(getInt(COLUMN_TYPE)),
        number = getString(COLUMN_NUMBER).orEmpty(),
        name = getString(COLUMN_NAME).orEmpty(),
        durationSeconds = getLong(COLUMN_DURATION),
        timestampMillis = getLong(COLUMN_DATE),
    )

    private companion object {
        val CALL_COLUMNS = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.TYPE,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.DURATION,
            CallLog.Calls.DATE,
        )
        const val COLUMN_ID = 0
        const val COLUMN_TYPE = 1
        const val COLUMN_NUMBER = 2
        const val COLUMN_NAME = 3
        const val COLUMN_DURATION = 4
        const val COLUMN_DATE = 5
    }
}
