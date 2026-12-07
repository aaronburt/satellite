package uk.co.aaronburt.satellite.calllog

import android.os.Looper
import android.provider.CallLog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AndroidCallLogWatcherTest {

    private val context = RuntimeEnvironment.getApplication()
    private val watcher = AndroidCallLogWatcher(context)

    private fun observers() = shadowOf(context.contentResolver).getContentObservers(CallLog.Calls.CONTENT_URI).size

    private fun notifyChange() {
        context.contentResolver.notifyChange(CallLog.Calls.CONTENT_URI, null)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `nothing is watched until somebody collects`() {
        watcher.changes()

        assertEquals(0, observers())
    }

    @Test
    fun `a change to the call log is announced`() = runTest {
        var changes = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { watcher.changes().collect { changes++ } }
        assertEquals("watching", 1, observers())

        notifyChange()

        assertEquals(1, changes)
    }

    @Test
    fun `a change to something else is not`() = runTest {
        var changes = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { watcher.changes().collect { changes++ } }

        context.contentResolver.notifyChange(android.provider.Telephony.Sms.CONTENT_URI, null)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, changes)
    }

    @Test
    fun `it stops watching when the collector goes`() = runTest {
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { watcher.changes().collect { } }
        assertEquals(1, observers())

        job.cancelAndJoin()

        assertEquals(0, observers())
    }
}
