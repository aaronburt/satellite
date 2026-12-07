package uk.co.aaronburt.satellite.calllog

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Tells the app that the call log changed, so it can look for new calls. */
interface CallLogWatcher {

    /**
     * Emits whenever the call log changes. Nothing is watched until it is collected, and watching stops
     * when the collector goes. A burst of changes (a call is written, then its contact name is filled in)
     * may arrive as one.
     */
    fun changes(): Flow<Unit>
}

/** [CallLogWatcher] on a content observer on the system's call log. */
@Singleton
class AndroidCallLogWatcher @Inject constructor(@ApplicationContext private val context: Context) : CallLogWatcher {

    override fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        context.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer)
        awaitClose { context.contentResolver.unregisterContentObserver(observer) }
    }.conflate()
}
