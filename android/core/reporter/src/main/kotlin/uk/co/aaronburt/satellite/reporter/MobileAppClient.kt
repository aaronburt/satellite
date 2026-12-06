package uk.co.aaronburt.satellite.reporter

import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.DeviceInfo
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.Reading
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.UpdateOutcome
import uk.co.aaronburt.satellite.discovery.HomeAssistantStateBuilder
import uk.co.aaronburt.satellite.model.HomeAssistantRegistration
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.TlsSettings

/**
 * Talks to Home Assistant's mobile app integration: registers this phone as a device, creates
 * its sensors, and keeps their states up to date. Every call goes through [JsonPoster], so mutual
 * TLS applies to all of them.
 *
 * It holds no state of its own. The caller keeps the [HomeAssistantRegistration] and decides what
 * to do when a call fails; this only reports what Home Assistant said.
 */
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

    /** Sends every reading, creating the entities Home Assistant does not know yet. */
    suspend fun sync(registration: HomeAssistantRegistration, readings: List<Reading>, tls: TlsSettings): SyncResult {
        val update = hook(registration, HomeAssistantMobileApp.updateStatesBody(readings), tls)
        return when {
            update.code == HTTP_NOT_FOUND || update.code == HTTP_GONE -> SyncResult.RegistrationGone
            !update.ok -> SyncResult.Failed(update)
            else -> when (val outcome = HomeAssistantMobileApp.parseUpdate(update.body)) {
                UpdateOutcome.Accepted -> SyncResult.Delivered
                UpdateOutcome.RegistrationGone -> SyncResult.RegistrationGone
                is UpdateOutcome.Partial -> registerMissing(registration, readings, outcome, tls)
            }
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
