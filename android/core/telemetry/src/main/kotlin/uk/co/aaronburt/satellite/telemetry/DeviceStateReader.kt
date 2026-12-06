package uk.co.aaronburt.satellite.telemetry

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Reads the current device state as a map of entity key → MQTT payload.
 *
 * Permission-dependent values (Wi-Fi name, carrier) are always present, using
 * the [ConnectivityReadings] placeholders when there is no real reading.
 */
class DeviceStateReader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val audioControls: AudioControls
) {

    /** The last boot time reported, so clock jitter does not change it on every read. */
    @Volatile
    private var lastBoot: Instant? = null

    @Suppress("InlinedApi")
    fun read(): Map<String, String> {
        val values = mutableMapOf<String, String>()
        runCatching { readBattery(values) }
        runCatching { readPower(values) }
        runCatching { readApp(values) }
        runCatching { readNetwork(values) }
        runCatching { readStorage(values) }
        runCatching { readAudio(values) }
        runCatching { readCarrier(values) }
        return values
    }

    private fun readBattery(values: MutableMap<String, String>) {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level >= 0 && scale > 0) {
            values["battery"] = ((level * 100f) / scale).roundToInt().toString()
        }

        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = plugged != 0 ||
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        values["charging"] = if (charging) "ON" else "OFF"

        values["charger_type"] = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            BATTERY_PLUGGED_DOCK -> "dock"
            else -> "none"
        }

        val temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        if (temperature != Int.MIN_VALUE) {
            values["battery_temperature"] = (temperature / 10.0).toString()
        }
    }

    private fun readPower(values: MutableMap<String, String>) {
        val powerManager = context.getSystemService(PowerManager::class.java) ?: return
        values["power_save"] = if (powerManager.isPowerSaveMode) "ON" else "OFF"
        values["interactive"] = if (powerManager.isInteractive) "ON" else "OFF"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            values["doze"] = if (powerManager.isDeviceIdleMode) "ON" else "OFF"
        }
    }

    private fun readApp(values: MutableMap<String, String>) {
        val versionName = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()
        values["app_version"] = versionName ?: "unknown"
        values["android_version"] = Build.VERSION.RELEASE ?: "unknown"
        val boot = BootTime.stable(
            previous = lastBoot,
            now = Instant.now(),
            elapsedSinceBoot = Duration.ofMillis(SystemClock.elapsedRealtime()),
        )
        lastBoot = boot
        values["last_boot"] = BootTime.format(boot)
    }

    private fun readNetwork(values: MutableMap<String, String>) {
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
            ?: return
        val capabilities = connectivityManager.activeNetwork
            ?.let { connectivityManager.getNetworkCapabilities(it) }

        values["network_transport"] = when {
            capabilities == null -> "none"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "none"
        }
        readWifi(values, capabilities)
    }

    private fun readWifi(values: MutableMap<String, String>, capabilities: NetworkCapabilities?) {
        val onWifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        // Android redacts the SSID unless the app holds precise location (NEARBY_WIFI_DEVICES
        // does not lift it), the Location switch is on, and the app is on screen or holds
        // background location. The reporting service is not a location service, so for it
        // the last one matters.
        val permitted = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val locationEnabled = context.isLocationEnabled()
        val backgroundAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            hasPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

        // WifiManager.connectionInfo is deprecated but still the only one-off SSID read: on
        // Android 12+ the active network's WifiInfo is always redacted. The onWifi check above
        // keeps a stale value from being used.
        @Suppress("DEPRECATION")
        val raw = if (onWifi && permitted && locationEnabled) {
            context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid
        } else {
            null
        }
        values["wifi_ssid"] = ConnectivityReadings.wifiSsid(onWifi, permitted, locationEnabled, backgroundAllowed, raw)
    }

    private fun readStorage(values: MutableMap<String, String>) {
        runCatching {
            val statFs = StatFs(Environment.getDataDirectory().path)
            values["storage_free"] = DataSizes.gigabytes(statFs.availableBytes)
        }
    }

    private fun readAudio(values: MutableMap<String, String>) {
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return
        values["ringer_mode"] = when (audioManager.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "silent"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            else -> "normal"
        }

        audioControls.mediaVolumePercent()?.let { values["volume_media"] = it.toString() }
        audioControls.isMicrophoneMuted()?.let { values["mic_muted"] = if (it) "ON" else "OFF" }
    }

    private fun readCarrier(values: MutableMap<String, String>) {
        val permitted = hasPermission(Manifest.permission.READ_PHONE_STATE)
        val name = if (permitted) {
            context.getSystemService(TelephonyManager::class.java)?.networkOperatorName
        } else {
            null
        }
        values["carrier"] = ConnectivityReadings.carrier(permitted, name)
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val BATTERY_PLUGGED_DOCK = 8
    }
}

/** The device-wide Location switch; assumed on when the system will not say. */
private fun Context.isLocationEnabled(): Boolean =
    getSystemService(LocationManager::class.java)?.let(LocationManagerCompat::isLocationEnabled) ?: true
