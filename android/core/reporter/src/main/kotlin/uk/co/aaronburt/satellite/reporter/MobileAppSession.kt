package uk.co.aaronburt.satellite.reporter

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp
import uk.co.aaronburt.satellite.discovery.HomeAssistantStateBuilder
import uk.co.aaronburt.satellite.model.CallEvent
import uk.co.aaronburt.satellite.model.HomeAssistantRegistration
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocationFix
import uk.co.aaronburt.satellite.model.LockResult
import uk.co.aaronburt.satellite.model.NotificationEvent
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.model.UnlockFailure

/**
 * Keeps this phone registered with Home Assistant's mobile app integration and delivers readings
 * to it. Owns the registration: it creates it on first use, reuses the saved one, and makes a new
 * one when Home Assistant says it is gone or the instance URL changed.
 */
@Suppress("TooManyFunctions") // one delivery per kind of message this phone sends
internal class MobileAppSession(
    private val settingsRepository: SettingsRepository,
    private val client: MobileAppClient,
    private val context: Context
) {

    private val deliveryLock = Mutex()

    /** Whether this run has already told Home Assistant the device's current name and versions. */
    private var infoSent = false

    /** Whether this run has registered every sensor again, so changed units and names reach Home Assistant. */
    private var sensorsRefreshed = false

    /**
     * Sends [readings], registering first if needed, and returns why it failed, or `null` on success.
     * One at a time: two overlapping reports must not both register and leave a duplicate device behind.
     */
    suspend fun deliver(settings: HomeAssistantSettings, readings: List<HomeAssistantMobileApp.Reading>): PostResult? =
        deliverWith(settings) { registration, tls ->
            client.sync(registration, readings, tls, refreshSensors = !sensorsRefreshed).also {
                if (it == MobileAppClient.SyncResult.Delivered) sensorsRefreshed = true
            }
        }

    /** Reports [event] the same way: registering first if needed. Returns why it failed, or `null`. */
    suspend fun deliver(settings: HomeAssistantSettings, event: NotificationEvent): PostResult? =
        deliverWith(settings) { registration, tls -> client.sendNotification(registration, deviceInfo(), event, tls) }

    /** Reports where the phone is: registering first if needed. Returns why it failed, or `null`. */
    suspend fun deliver(settings: HomeAssistantSettings, fix: LocationFix): PostResult? =
        deliverWith(settings) { registration, tls -> client.sendLocation(registration, fix, tls) }

    /** Reports that a requested location could not be read. Returns why it failed, or `null`. */
    suspend fun deliver(settings: HomeAssistantSettings, failure: LocateFailure): PostResult? =
        deliverWith(settings) { registration, tls ->
            client.sendLocateFailure(registration, deviceInfo(), failure, tls)
        }

    /** Reports that a lock request could not lock the phone. Returns why it failed, or `null`. */
    suspend fun deliver(settings: HomeAssistantSettings, lock: LockResult): PostResult? =
        deliverWith(settings) { registration, tls -> client.sendLockFailure(registration, deviceInfo(), lock, tls) }

    /** Reports a wrong unlock attempt. Returns why it failed, or `null`. */
    suspend fun deliver(settings: HomeAssistantSettings, failure: UnlockFailure): PostResult? =
        deliverWith(settings) { registration, tls ->
            client.sendUnlockFailure(registration, deviceInfo(), failure, tls)
        }

    /** Reports a call. Returns why it failed, or `null`. */
    suspend fun deliver(settings: HomeAssistantSettings, call: CallEvent): PostResult? =
        deliverWith(settings) { registration, tls -> client.sendCall(registration, deviceInfo(), call, tls) }

    /**
     * Runs [send] against this phone's registration, creating it first if there is none, and creating
     * it again (once) if [send] finds it gone. Shares the lock with every other delivery.
     */
    private suspend fun deliverWith(
        settings: HomeAssistantSettings,
        send: suspend (HomeAssistantRegistration, TlsSettings) -> MobileAppClient.SyncResult
    ): PostResult? = deliveryLock.withLock {
        val tls = settingsRepository.tlsSettings.first()
        var registration = currentRegistration(settings)
        var registeredNow = false
        if (registration == null) {
            registration = when (val result = register(settings, tls)) {
                is MobileAppClient.RegisterResult.Registered -> result.registration
                is MobileAppClient.RegisterResult.Failed -> return@withLock result.result
            }
            registeredNow = true
        }

        var result = send(registration, tls)
        if (result == MobileAppClient.SyncResult.RegistrationGone && !registeredNow) {
            // Removed in Home Assistant (or its restart forgot it): make a fresh one, once.
            settingsRepository.saveHomeAssistantRegistration(null)
            registration = when (val again = register(settings, tls)) {
                is MobileAppClient.RegisterResult.Registered -> again.registration
                is MobileAppClient.RegisterResult.Failed -> return@withLock again.result
            }
            result = send(registration, tls)
        }
        when (result) {
            MobileAppClient.SyncResult.Delivered -> {
                refreshRegistration(registration, tls)
                null
            }
            // A registration that is gone straight after being created will not improve by waiting.
            MobileAppClient.SyncResult.RegistrationGone -> PostResult(code = HTTP_GONE, permanent = true)
            is MobileAppClient.SyncResult.Failed -> result.result
        }
    }

    /** The saved registration, if it belongs to the instance the settings point at now. */
    internal suspend fun currentRegistration(settings: HomeAssistantSettings): HomeAssistantRegistration? =
        settingsRepository.homeAssistantRegistration.first()?.takeIf {
            HomeAssistantMobileApp.registrationsUrl(it.url) == HomeAssistantMobileApp.registrationsUrl(settings.url)
        }

    private suspend fun register(settings: HomeAssistantSettings, tls: TlsSettings): MobileAppClient.RegisterResult {
        val result = client.register(settings, deviceInfo(), tls)
        if (result is MobileAppClient.RegisterResult.Registered) {
            // Saved before anything else: losing it would register a second device next time.
            settingsRepository.saveHomeAssistantRegistration(result.registration)
            infoSent = true
            sensorsRefreshed = true // new sensors are created with their current unit and name
            client.deleteLegacyStates(
                settings,
                HomeAssistantStateBuilder.legacyEntityIds(settingsRepository.deviceName(), EntityCatalog.all),
                tls,
            )
        }
        return result
    }

    /** Once per run, so a renamed device or an updated app shows up in Home Assistant. */
    private suspend fun refreshRegistration(registration: HomeAssistantRegistration, tls: TlsSettings) {
        if (infoSent) return
        infoSent = true
        client.updateRegistration(registration, deviceInfo(), tls)
    }

    private suspend fun deviceInfo() = HomeAssistantMobileApp.DeviceInfo(
        deviceId = settingsRepository.deviceId(),
        deviceName = settingsRepository.deviceName(),
        appVersion = appVersion(),
        manufacturer = Build.MANUFACTURER,
        model = Build.MODEL,
        osVersion = Build.VERSION.RELEASE,
    )

    private fun appVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "unknown"

    private companion object {
        const val HTTP_GONE = 410
    }
}
