package uk.co.aaronburt.satellite.calllog

import android.Manifest
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.CallLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import uk.co.aaronburt.satellite.model.CallType
import uk.co.aaronburt.satellite.testing.TestDispatchers

/** One row of the stand-in call log. */
@Suppress("LongParameterList") // the columns of a call log row
class Row(
    val id: Long,
    val type: Int,
    val number: String? = "+441234567890",
    val name: String? = null,
    val duration: Long = 0,
    val date: Long = 1_800_000_000_000L + id,
    val read: Int = 1
) {
    /** The value of the call log column [name]. */
    fun column(name: String): Any? = when (name) {
        "_id" -> id
        "type" -> type
        "number" -> number
        "name" -> this.name
        "duration" -> duration
        "date" -> date
        else -> error("unexpected column $name")
    }
}

/** The system call log provider, as far as the reader can tell: answers from [rows], newest first. */
class FakeCallLogProvider : ContentProvider() {
    companion object {
        var rows: List<Row> = emptyList()
        val queries = mutableListOf<Bundle>()
        var denied = false
    }

    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?
    ): Cursor {
        queries += queryArgs ?: Bundle()
        if (denied) throw SecurityException("READ_CALL_LOG revoked")
        val selection = queryArgs?.getString(ContentResolver.QUERY_ARG_SQL_SELECTION).orEmpty()
        val args = queryArgs?.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS).orEmpty()
        val byDate = queryArgs?.getString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER)?.startsWith("date") == true
        val matching = when {
            selection.startsWith("_id >") -> rows.filter { it.id > args[0].toLong() }
            selection.contains("is_read") -> rows.filter { it.type == args[0].toInt() && it.read == 0 }
            else -> rows
        }.sortedByDescending { if (byDate) it.date else it.id }
        val columns = projection!!
        val cursor = MatrixCursor(columns)
        matching.forEach { row -> cursor.addRow(columns.map(row::column)) }
        return cursor
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = query(
        uri,
        p,
        Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, s)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, a)
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, o)
        },
        null,
    )

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
}

/**
 * The reader against a stand-in for the system's call log provider. The stand-in answers like the real one
 * for the shapes of query the reader makes, newest row first, and records what it was asked.
 */
@RunWith(RobolectricTestRunner::class)
class AndroidCallLogReaderTest {

    private val context = RuntimeEnvironment.getApplication()
    private val reader = AndroidCallLogReader(context, TestDispatchers(Dispatchers.Unconfined))

    @Before
    fun setUp() {
        FakeCallLogProvider.rows = emptyList()
        FakeCallLogProvider.queries.clear()
        FakeCallLogProvider.denied = false
        Robolectric.buildContentProvider(FakeCallLogProvider::class.java).create(CallLog.AUTHORITY)
        shadowOf(context).grantPermissions(Manifest.permission.READ_CALL_LOG)
    }

    @Test
    fun `the numbers this app uses for call types are the ones Android defines`() {
        assertEquals(CallLog.Calls.INCOMING_TYPE, CallType.INCOMING.androidType)
        assertEquals(CallLog.Calls.OUTGOING_TYPE, CallType.OUTGOING.androidType)
        assertEquals(CallLog.Calls.MISSED_TYPE, CallType.MISSED.androidType)
        assertEquals(CallLog.Calls.VOICEMAIL_TYPE, CallType.VOICEMAIL.androidType)
        assertEquals(CallLog.Calls.REJECTED_TYPE, CallType.REJECTED.androidType)
        assertEquals(CallLog.Calls.BLOCKED_TYPE, CallType.BLOCKED.androidType)
        assertEquals(CallLog.Calls.ANSWERED_EXTERNALLY_TYPE, CallType.ANSWERED_ELSEWHERE.androidType)
    }

    // --- permission ---

    @Test
    fun `it can read once the permission is granted, and not before`() {
        assertTrue(reader.canRead())
        shadowOf(context).denyPermissions(Manifest.permission.READ_CALL_LOG)
        assertEquals(false, reader.canRead())
    }

    @Test
    fun `without the permission it reads nothing and does not even ask the provider`() = runTest {
        FakeCallLogProvider.rows = listOf(Row(1, 3, read = 0))
        shadowOf(context).denyPermissions(Manifest.permission.READ_CALL_LOG)

        assertEquals(0L, reader.latestId())
        assertTrue(reader.callsAfter(0).isEmpty())
        assertEquals(CallLogSummaryEmpty, reader.summary().let { it.missedUnread to it.lastType })
        assertTrue(FakeCallLogProvider.queries.isEmpty())
    }

    @Test
    fun `a permission revoked a moment ago is the same as none`() = runTest {
        FakeCallLogProvider.rows = listOf(Row(1, 3))
        FakeCallLogProvider.denied = true

        assertEquals(0L, reader.latestId())
        assertTrue(reader.callsAfter(0).isEmpty())
    }

    // --- latest id ---

    @Test
    fun `the latest id is the newest row's, and 0 for an empty log`() = runTest {
        assertEquals(0L, reader.latestId())

        FakeCallLogProvider.rows = listOf(Row(3, 1), Row(9, 2), Row(5, 3))

        assertEquals(9L, reader.latestId())
    }

    // --- new calls ---

    @Test
    fun `calls after an id come back oldest first with everything the event needs`() = runTest {
        FakeCallLogProvider.rows = listOf(
            Row(1, 1, number = "+441111111111"),
            Row(2, 3, number = "+442222222222", name = "Mum", date = 1_800_000_500_000L),
            Row(3, 2, number = "+443333333333", duration = 61),
        )

        val calls = reader.callsAfter(1)

        assertEquals(listOf(2L, 3L), calls.map { it.id })
        val missed = calls[0]
        assertEquals(CallType.MISSED, missed.type)
        assertEquals("+442222222222", missed.number)
        assertEquals("Mum", missed.name)
        assertEquals(1_800_000_500_000L, missed.timestampMillis)
        assertEquals(CallType.OUTGOING, calls[1].type)
        assertEquals(61L, calls[1].durationSeconds)
    }

    @Test
    fun `a private caller has empty number and name rather than null`() = runTest {
        FakeCallLogProvider.rows = listOf(Row(1, 3, number = null, name = null))

        val call = reader.callsAfter(0).single()

        assertEquals("", call.number)
        assertEquals("", call.name)
    }

    @Test
    fun `an unknown call type is reported as other, not dropped`() = runTest {
        FakeCallLogProvider.rows = listOf(Row(1, 42))

        assertEquals(CallType.OTHER, reader.callsAfter(0).single().type)
    }

    @Test
    fun `nothing new is an empty list`() = runTest {
        FakeCallLogProvider.rows = listOf(Row(1, 1))

        assertTrue(reader.callsAfter(1).isEmpty())
    }

    @Test
    fun `when more calls arrived than the limit the newest are kept, still oldest first`() = runTest {
        FakeCallLogProvider.rows = (1L..10L).map { Row(it, 1) }

        val calls = reader.callsAfter(0, limit = 3)

        assertEquals(listOf(8L, 9L, 10L), calls.map { it.id })
    }

    @Test
    fun `the query asks the provider for rows after the id, newest first, with the limit`() = runTest {
        FakeCallLogProvider.rows = listOf(Row(1, 1))

        reader.callsAfter(7, limit = 5)

        val query = FakeCallLogProvider.queries.single()
        assertEquals("_id > ?", query.getString(ContentResolver.QUERY_ARG_SQL_SELECTION))
        assertEquals(listOf("7"), query.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)!!.toList())
        assertEquals("_id DESC", query.getString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER))
        assertEquals(5, query.getInt(ContentResolver.QUERY_ARG_LIMIT))
    }

    // --- summary ---

    @Test
    fun `the summary counts unread missed calls only, and names the newest call's type`() = runTest {
        FakeCallLogProvider.rows = listOf(
            Row(1, 3, read = 0),
            Row(2, 3, read = 1), // missed but already seen
            Row(3, 1, read = 0), // unread, but not missed
            Row(4, 3, read = 0),
            Row(5, 2, read = 1),
        )

        val summary = reader.summary()

        assertEquals(2, summary.missedUnread)
        assertEquals(CallType.OUTGOING, summary.lastType)
    }

    @Test
    fun `the newest call is the one with the latest date, not the highest id`() = runTest {
        FakeCallLogProvider.rows = listOf(
            Row(1, 1, date = 1_800_000_900_000L),
            Row(2, 2, date = 1_800_000_100_000L),
        )

        assertEquals(CallType.INCOMING, reader.summary().lastType)
    }

    @Test
    fun `an empty log has no missed calls and no last call`() = runTest {
        val summary = reader.summary()

        assertEquals(0, summary.missedUnread)
        assertEquals(null, summary.lastType)
    }

    private companion object {
        val CallLogSummaryEmpty = 0 to null
    }
}
