package uk.co.aaronburt.satellite.reporter

import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.DeviceInfo
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.Reading
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.UpdateOutcome
import uk.co.aaronburt.satellite.discovery.HomeAssistantNotifications
import uk.co.aaronburt.satellite.discovery.HomeAssistantStateBuilder
import uk.co.aaronburt.satellite.model.CallEvent
import uk.co.aaronburt.satellite.model.HomeAssistantRegistration
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.LocateFailure
import uk.co.aaronburt.satellite.model.LocationFix
import uk.co.aaronburt.satellite.model.LockResult
import uk.co.aaronburt.satellite.model.NotificationAction
import uk.co.aaronburt.satellite.model.NotificationEvent
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.model.UnlockFailure

/**
 * Talks to Home Assistant's mobile app integration: registers this phone as a device, creates
 * its sensors, and keeps their states up to date. Every call goes through [JsonPoster], so mutual
 * TLS applies to all of them.
 *
 * It holds no state of its own. The caller keeps the [HomeAssistantRegistration] and decides what
 * to do when a call fails; this only reports what Home Assistant said.
 */
@Suppress("TooManyFunctions") // one small function per call of the protocol
internal class MobileAppClient(private val poster: JsonPoster) {

    sealed interface RegisterResult {
        data class Registered(val registration: HomeAssistantRegistration) : RegisterResult

        /** Home Assistant refused or could not be reached; [result] says whether trying again can help. */
        data class Failed(val result: PostResult) : RegisterResult
    }

    sealed interface SyncResult {
        /** Home Assistant has every state. */
        data object Delivered : SyncResult

        /** The registration no longer exists in Home Assistant: register again, then send again. */
        data object RegistrationGone : SyncResult

        data class Failed(val result: PostResult) : SyncResult
    }

    /** Creates this phone's registration. Needs the long-lived token, which nothing else does. */
    suspend fun register(settings: HomeAssistantSettings, info: DeviceInfo, tls: TlsSettings): RegisterResult {
        val result = poster.post(
            HomeAssistantMobileApp.registrationsUrl(settings.url),
            HomeAssistantMobileApp.registrationBody(info),
            settings.accessToken,
            tls,
        )
        if (!result.ok) return RegisterResult.Failed(result)
        val registration = HomeAssistantMobileApp.parseRegistration(result.body)
            ?: return RegisterResult.Failed(PostResult(result.code, permanent = true)) // not Home Assistant's reply
        return RegisterResult.Registered(
            HomeAssistantRegistration(settings.url.trim(), registration.webhookId, registration.cloudhookUrl),
        )
    }

    /**
     * Sends every reading, creating the entities Home Assistant does not know yet. With
     * [refreshSensors], every sensor is also registered again afterwards: Home Assistant updates the
     * unit, device class, name and icon of one it already has, which is how a changed unit (storage
     * went from bytes to gigabytes) reaches an install that registered the old one.
     */
    suspend fun sync(
        registration: HomeAssistantRegistration,
        readings: List<Reading>,
        tls: TlsSettings,
        refreshSensors: Boolean = false
    ): SyncResult {
        val update = hook(registration, HomeAssistantMobileApp.updateStatesBody(readings), tls)
        val result = when {
            update.code == HTTP_NOT_FOUND || update.code == HTTP_GONE -> SyncResult.RegistrationGone
            !update.ok -> SyncResult.Failed(update)
            else -> when (val outcome = HomeAssistantMobileApp.parseUpdate(update.body)) {
                UpdateOutcome.Accepted -> SyncResult.Delivered
                UpdateOutcome.RegistrationGone -> SyncResult.RegistrationGone
                is UpdateOutcome.Partial -> registerMissing(registration, readings, outcome, tls)
            }
        }
        if (refreshSensors && result == SyncResult.Delivered) refreshSensors(registration, readings, tls)
        return result
    }

    /** Best effort: the states are already delivered, so a failure here is simply tried again next run. */
    private suspend fun refreshSensors(
        registration: HomeAssistantRegistration,
        readings: List<Reading>,
        tls: TlsSettings
    ) {
        for (reading in readings) {
            if (!hook(registration, HomeAssistantMobileApp.registerSensorBody(reading), tls).ok) return
        }
    }

    private suspend fun registerMissing(
        registration: HomeAssistantRegistration,
        readings: List<Reading>,
        outcome: UpdateOutcome.Partial,
        tls: TlsSettings
    ): SyncResult {
        for (reading in readings.filter { HomeAssistantMobileApp.uniqueId(it.spec) in outcome.notRegistered }) {
            val result = hook(registration, HomeAssistantMobileApp.registerSensorBody(reading), tls)
            if (result.code == HTTP_NOT_FOUND || result.code == HTTP_GONE) return SyncResult.RegistrationGone
            if (!result.ok) return SyncResult.Failed(result)
        }
        // Refused for a reason registering cannot fix: report it, but do not retry what will fail again.
        return if (outcome.rejected.isEmpty()) {
            SyncResult.Delivered
        } else {
            SyncResult.Failed(PostResult(HTTP_OK, permanent = true))
        }
    }

    /**
     * Reports a forwarded notification: a posted one updates its app's sensor (creating it the first
     * time) and then fires the event, a removed one only fires the event. The event goes last because
     * it is the one thing that is not safe to repeat: if the sensor fails the whole call is retried
     * and nothing has fired yet, and if the event itself fails the sensor update is harmless to redo.
     */
    suspend fun sendNotification(
        registration: HomeAssistantRegistration,
        device: DeviceInfo,
        event: NotificationEvent,
        tls: TlsSettings
    ): SyncResult {
        if (event.action == NotificationAction.POSTED) {
            sensorFailure(registration, event, tls)?.let { return it }
        }
        val fired = hook(registration, HomeAssistantNotifications.fireEventBody(device, event), tls)
        return when {
            fired.code == HTTP_NOT_FOUND || fired.code == HTTP_GONE -> SyncResult.RegistrationGone
            !fired.ok -> SyncResult.Failed(fired)
            else -> SyncResult.Delivered
        }
    }

    /** Sets the app's notification sensor, or returns why it must not go on to fire the event. */
    private suspend fun sensorFailure(
        registration: HomeAssistantRegistration,
        event: NotificationEvent,
        tls: TlsSettings
    ): SyncResult? {
        val update = hook(registration, HomeAssistantNotifications.updateSensorBody(event), tls)
        val outcome = if (update.ok) HomeAssistantMobileApp.parseUpdate(update.body) else null
        // A sensor Home Assistant refuses for another reason must not cost the user the event.
        val unknown = outcome is UpdateOutcome.Partial &&
            HomeAssistantNotifications.sensorId(event.packageName) in outcome.notRegistered
        return when {
            update.code == HTTP_NOT_FOUND || update.code == HTTP_GONE -> SyncResult.RegistrationGone
            outcome == UpdateOutcome.RegistrationGone -> SyncResult.RegistrationGone
            !update.ok -> SyncResult.Failed(update)
            unknown -> createSensor(registration, event, tls)
            else -> null
        }
    }

    /** Creates the app's notification sensor, already holding [event]. `null` if that worked. */
    private suspend fun createSensor(
        registration: HomeAssistantRegistration,
        event: NotificationEvent,
        tls: TlsSettings
    ): SyncResult? {
        val created = hook(registration, HomeAssistantNotifications.registerSensorBody(event), tls)
        return when {
            created.code == HTTP_NOT_FOUND || created.code == HTTP_GONE -> SyncResult.RegistrationGone
            !created.ok -> SyncResult.Failed(created)
            else -> null
        }
    }

    /** Sets where the phone is, which moves its device tracker. */
    suspend fun sendLocation(registration: HomeAssistantRegistration, fix: LocationFix, tls: TlsSettings): SyncResult =
        syncResult(hook(registration, HomeAssistantMobileApp.updateLocationBody(fix), tls))

    /** Tells Home Assistant a requested location could not be read, and why. */
    suspend fun sendLocateFailure(
        registration: HomeAssistantRegistration,
        device: DeviceInfo,
        reason: LocateFailure,
        tls: TlsSettings
    ): SyncResult =
        syncResult(hook(registration, HomeAssistantMobileApp.locateFailedEventBody(device, reason.wire), tls))

    /** Tells Home Assistant a lock request could not lock the phone, and why. */
    suspend fun sendLockFailure(
        registration: HomeAssistantRegistration,
        device: DeviceInfo,
        reason: LockResult,
        tls: TlsSettings
    ): SyncResult = syncResult(hook(registration, HomeAssistantMobileApp.lockFailedEventBody(device, reason.wire), tls))

    /** Fires the event for a wrong unlock attempt. */
    suspend fun sendUnlockFailure(
        registration: HomeAssistantRegistration,
        device: DeviceInfo,
        failure: UnlockFailure,
        tls: TlsSettings
    ): SyncResult = syncResult(hook(registration, HomeAssistantMobileApp.unlockFailedEventBody(device, failure), tls))

    /** Fires the event for a call. */
    suspend fun sendCall(
        registration: HomeAssistantRegistration,
        device: DeviceInfo,
        call: CallEvent,
        tls: TlsSettings
    ): SyncResult = syncResult(hook(registration, HomeAssistantMobileApp.callEventBody(device, call), tls))

    private fun syncResult(result: PostResult): SyncResult = when {
        result.code == HTTP_NOT_FOUND || result.code == HTTP_GONE -> SyncResult.RegistrationGone
        !result.ok -> SyncResult.Failed(result)
        else -> SyncResult.Delivered
    }

    /** Tells Home Assistant the device's current name and versions. Best effort. */
    suspend fun updateRegistration(registration: HomeAssistantRegistration, info: DeviceInfo, tls: TlsSettings) =
        hook(registration, HomeAssistantMobileApp.updateRegistrationBody(info), tls)

    /**
     * Removes the entities the old REST transport created, which would otherwise keep the new
     * entities' names. Best effort: there is nothing to remove for most installs.
     */
    suspend fun deleteLegacyStates(settings: HomeAssistantSettings, entityIds: List<String>, tls: TlsSettings) {
        for (id in entityIds) {
            val result = poster.delete(HomeAssistantStateBuilder.statesUrl(settings.url, id), settings.accessToken, tls)
            if (result.code == null) return // unreachable: the rest would fail the same way
        }
    }

    /** One webhook call, falling back to the cloudhook if the instance itself cannot be reached. */
    private suspend fun hook(registration: HomeAssistantRegistration, body: String, tls: TlsSettings): PostResult {
        val direct = poster.post(
            HomeAssistantMobileApp.webhookUrl(registration.url, registration.webhookId),
            body,
            null,
            tls
        )
        val cloudhook = registration.cloudhookUrl
        return if (direct.code == null && cloudhook != null) poster.post(cloudhook, body, null, tls) else direct
    }

    private companion object {
        const val HTTP_OK = 200
        const val HTTP_NOT_FOUND = 404
        const val HTTP_GONE = 410
    }
}
