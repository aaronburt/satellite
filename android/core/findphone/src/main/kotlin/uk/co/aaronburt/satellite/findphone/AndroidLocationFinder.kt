package uk.co.aaronburt.satellite.findphone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocateResult
import uk.co.aaronburt.satellite.model.LocationFix

/**
 * Asks the phone's location providers where it is right now, using the platform's own
 * [LocationManager] (no Google Play services, so it works on every device Satellite does).
 *
 * Every enabled provider is asked at once. The answer is the most accurate fix that arrives within
 * [TIMEOUT_MILLIS], without waiting for the rest once one is within [FixSelection.GOOD_ENOUGH_METERS].
 * If nothing is measured in time, a position the system remembers from the last half hour is
 * used, carrying its real time so the receiver can tell it is not fresh.
 */
@Singleton
class AndroidLocationFinder @Inject constructor(@ApplicationContext private val context: Context) : LocationFinder {

    @Suppress("ReturnCount")
    override suspend fun locate(): LocateResult {
        val manager = context.getSystemService(LocationManager::class.java)
            ?: return LocateResult.Failed(LocateFailure.TIMED_OUT)

        val precise = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val failure = LocationAccess.failure(
            precise = precise,
            approximate = granted(Manifest.permission.ACCESS_COARSE_LOCATION),
            backgroundAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
            locationEnabled = LocationManagerCompat.isLocationEnabled(manager),
        )
        if (failure != null) return LocateResult.Failed(failure)

        val providers = providers(manager, precise)
        val measured = measure(manager, providers)
        val remembered = if (measured.isEmpty()) remembered(manager, providers) else emptyList()

        return FixSelection.choose(measured, remembered, System.currentTimeMillis())
            ?.let { LocateResult.Found(it) }
            ?: LocateResult.Failed(LocateFailure.TIMED_OUT)
    }

    /** The enabled providers this app may use: GPS only with precise location, the network and fused ones always. */
    private fun providers(manager: LocationManager, precise: Boolean): List<String> = buildList {
        if (precise) add(LocationManager.GPS_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
    }.filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }

    private suspend fun measure(manager: LocationManager, providers: List<String>): List<LocationFix> {
        val collected = CopyOnWriteArrayList<LocationFix>()
        withTimeoutOrNull(TIMEOUT_MILLIS) {
            coroutineScope {
                val goodEnough = CompletableDeferred<Unit>()
                val jobs = providers.map { provider ->
                    launch {
                        current(manager, provider)?.toFix()?.let {
                            collected += it
                            if (FixSelection.isGoodEnough(it)) goodEnough.complete(Unit)
                        }
                    }
                }
                val allAnswered = launch { jobs.joinAll() }
                select {
                    goodEnough.onAwait { }
                    allAnswered.onJoin { }
                }
                jobs.forEach { it.cancel() } // the ones still waiting are no longer needed
            }
        }
        return collected.toList()
    }

    // locate() has checked the permission and the Location switch; a withdrawal in between is caught below.
    @SuppressLint("MissingPermission")
    private suspend fun current(manager: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                LocationManagerCompat.getCurrentLocation(manager, provider, signal, { it.run() }) { location ->
                    continuation.resume(location)
                }
            } catch (_: SecurityException) {
                continuation.resume(null) // permission withdrawn between the check and the request
            } catch (_: IllegalArgumentException) {
                continuation.resume(null) // provider vanished
            }
        }

    @SuppressLint("MissingPermission") // locate() has checked the permission; runCatching covers a withdrawal
    private fun remembered(manager: LocationManager, providers: List<String>): List<LocationFix> =
        (providers + LocationManager.PASSIVE_PROVIDER).mapNotNull { provider ->
            runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.toFix()
        }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val TIMEOUT_MILLIS = 30_000L
    }
}

internal fun Location.toFix(): LocationFix = LocationFix(
    latitude = latitude,
    longitude = longitude,
    accuracyMeters = if (hasAccuracy()) accuracy else null,
    altitudeMeters = if (hasAltitude()) altitude else null,
    verticalAccuracyMeters = if (hasVerticalAccuracy()) verticalAccuracyMeters else null,
    speedMetersPerSecond = if (hasSpeed()) speed else null,
    bearingDegrees = if (hasBearing()) bearing else null,
    timeMillis = time,
    provider = provider ?: "unknown",
)
