package uk.co.aaronburt.satellite.reporter

import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uk.co.aaronburt.satellite.common.coroutines.DispatchersProvider
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.tls.SystemKeys

/** How [HomeAssistantControlButtons.add] ended. */
sealed interface ControlButtonsResult {

    /** The buttons are in Home Assistant: [created] new ones, [alreadyThere] left as they were. */
    data class Done(val created: Int, val alreadyThere: Int) : ControlButtonsResult

    /** Neither *Find my phone* nor *Locate phone* is switched on, so a button would do nothing. */
    data object NoControlsEnabled : ControlButtonsResult

    /** There is no Home Assistant address or token to use. */
    data object NotConfigured : ControlButtonsResult

    /** Home Assistant could not be reached, or the connection failed part-way; [detail] says where and why. */
    data class Unreachable(val detail: String? = null) : ControlButtonsResult

    /** Home Assistant answered a question with an error other than "not an administrator". */
    data class Refused(val detail: String) : ControlButtonsResult

    /** The client certificate (from the device's store or a file) could not be used, so no connection was made. */
    data object CertificateUnavailable : ControlButtonsResult

    /** The token was refused, or belongs to a user who may not create helpers (only administrators may). */
    data object NotAllowed : ControlButtonsResult

    /** Home Assistant has no device for this phone yet: it appears after the first report. */
    data object DeviceNotFound : ControlButtonsResult

    /** `notify.[service]` does not exist, so a button could not reach the phone. */
    data class NotifyUnavailable(val service: String) : ControlButtonsResult

    /** Home Assistant refused to create a button; [created] were made before that. */
    data class Failed(val created: Int, val detail: String? = null) : ControlButtonsResult
}

/** Adds the buttons. An interface so screens can be tested without a Home Assistant. */
interface ControlButtonsInstaller {
    suspend fun add(): ControlButtonsResult
}

/**
 * Adds one-tap **Ring**, **Stop ringing** and **Locate** buttons to this phone's device in Home
 * Assistant.
 *
 * The mobile app integration cannot create buttons, so this creates *template button helpers*, the
 * same thing a person makes under Settings, Devices & services, Helpers, and attaches them to the
 * phone's device. Each presses `notify.mobile_app_<phone>` with the message the app already
 * understands ([HomeAssistantPush]). It asks Home Assistant for what it needs over the websocket
 * API (the device, the notify services, the helpers that exist) and creates them through the config
 * flow, all with the long-lived token, so the token's user must be an administrator.
 *
 * Safe to repeat: a helper whose name already exists is left alone. Removing the buttons is done in
 * Home Assistant, by deleting the helpers.
 */
@Singleton
class HomeAssistantControlButtons @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val dispatchers: DispatchersProvider,
    systemKeys: SystemKeys
) : ControlButtonsInstaller {

    /** Opens the websocket. Tests replace it with a fake. */
    internal var connector: PushConnector = OkHttpPushConnector(systemKeys)

    internal var poster = JsonPoster(dispatchers, systemKeys)

    /**
     * Runs off the main thread: opening a connection reads the client certificate, and the system key
     * store refuses that on the main thread.
     */
    override suspend fun add(): ControlButtonsResult = withContext(dispatchers.io) { addNow() }

    private suspend fun addNow(): ControlButtonsResult {
        val settings = settingsRepository.homeAssistantSettings.first()
            ?.takeIf { it.url.isNotBlank() && it.accessToken.isNotBlank() }
        val buttons = HomeAssistantButtons.wanted(settingsRepository.enabledControls.first())
        return when {
            settings == null -> ControlButtonsResult.NotConfigured
            buttons.isEmpty() -> ControlButtonsResult.NoControlsEnabled
            else -> add(settings, buttons)
        }
    }

    private suspend fun add(settings: HomeAssistantSettings, buttons: List<HomeAssistantButtons.Button>) = try {
        val tls = settingsRepository.tlsSettings.first()
        val deviceName = settingsRepository.deviceName()
        val service = HomeAssistantButtons.notifyService(deviceName)
        val facts = gather(settings, tls, settingsRepository.deviceId(), service)

        val missing = buttons.filter { HomeAssistantButtons.title(deviceName, it) !in facts.existing }
        for ((created, button) in missing.withIndex()) {
            val title = HomeAssistantButtons.title(deviceName, button)
            create(settings, tls, HomeAssistantConfigFlow.buttonBody(title, service, button, facts.haDeviceId), created)
        }
        ControlButtonsResult.Done(created = missing.size, alreadyThere = buttons.size - missing.size)
    } catch (stop: ControlButtonsStop) {
        stop.result
    }

    private class Facts(val haDeviceId: String, val existing: Set<String>)

    /** Asks Home Assistant for the phone's device, whether its notify service exists, and which helpers exist. */
    private suspend fun gather(
        settings: HomeAssistantSettings,
        tls: TlsSettings,
        deviceId: String,
        service: String
    ): Facts {
        val step = AtomicReference("signing in")
        return withSocket(settings, tls, step) { connection ->
            step.set("asking for the device list")
            val registry = HomeAssistantSocket.ask(
                connection,
                HomeAssistantLookup.deviceRegistryRequest(REQUEST_DEVICES),
                REQUEST_DEVICES,
                step.get(),
            )
            val haDeviceId = HomeAssistantLookup.findDevice(registry, deviceId)
                ?: throw ControlButtonsStop(ControlButtonsResult.DeviceNotFound)

            step.set("asking for the service list")
            val services = HomeAssistantSocket.ask(
                connection,
                HomeAssistantLookup.servicesRequest(REQUEST_SERVICES),
                REQUEST_SERVICES,
                step.get(),
            )
            if (!HomeAssistantLookup.hasNotifyService(services, service)) {
                throw ControlButtonsStop(ControlButtonsResult.NotifyUnavailable("notify.$service"))
            }

            step.set("asking for the helper list")
            val entries = HomeAssistantSocket.ask(
                connection,
                HomeAssistantLookup.templateEntriesRequest(REQUEST_ENTRIES),
                REQUEST_ENTRIES,
                step.get(),
            )
            Facts(haDeviceId, HomeAssistantLookup.existingTitles(entries))
        }
    }

    /** Opens the websocket, signs in, runs [conversation], and always closes it again. */
    private suspend fun <T> withSocket(
        settings: HomeAssistantSettings,
        tls: TlsSettings,
        step: AtomicReference<String>,
        conversation: suspend (PushConnection) -> T
    ): T {
        val address = HomeAssistantPush.websocketUrl(settings.url)
        val connection =
            connector.connect(address, tls) ?: throw ControlButtonsStop(HomeAssistantSocket.refused(connector, address))
        try {
            return withTimeoutOrNull(SOCKET_TIMEOUT_MILLIS) {
                HomeAssistantSocket.authenticate(connection, settings.accessToken)
                conversation(connection)
            } ?: throw ControlButtonsStop(
                ControlButtonsResult.Unreachable("no answer from $address within 30 s while ${step.get()}"),
            )
        } finally {
            connection.close()
        }
    }

    /**
     * Runs the template helper's config flow: start, pick "button", submit the form. Returns normally
     * when the helper exists now; otherwise stops the attempt, reporting [createdBefore] as made so far.
     */
    private suspend fun create(
        settings: HomeAssistantSettings,
        tls: TlsSettings,
        formBody: String,
        createdBefore: Int
    ) {
        val token = settings.accessToken
        val flow = startFlow(settings, tls, createdBefore)

        val chosen = poster.post(flow, HomeAssistantConfigFlow.menuChoiceBody(), token, tls)
        if (!chosen.ok || HomeAssistantConfigFlow.step(chosen.body)?.type != STEP_FORM) {
            abandon(flow, settings, tls, failure(chosen, createdBefore))
        }

        val submitted = poster.post(flow, formBody, token, tls)
        if (!submitted.ok || HomeAssistantConfigFlow.step(submitted.body)?.type != STEP_CREATED) {
            abandon(flow, settings, tls, failure(submitted, createdBefore))
        }
    }

    /** Opens a config flow for the template helper and returns its address. */
    private suspend fun startFlow(settings: HomeAssistantSettings, tls: TlsSettings, createdBefore: Int): String {
        val url = HomeAssistantConfigFlow.url(settings.url)
        val started = poster.post(url, HomeAssistantConfigFlow.startBody(), settings.accessToken, tls)
        if (!started.ok) throw ControlButtonsStop(failure(started, createdBefore))
        val flowId =
            HomeAssistantConfigFlow.step(started.body)?.flowId ?: throw ControlButtonsStop(failed(createdBefore))
        return HomeAssistantConfigFlow.url(settings.url, flowId)
    }

    /** Closes a flow that did not finish, so it does not linger in Home Assistant, and ends the attempt. */
    private suspend fun abandon(
        flow: String,
        settings: HomeAssistantSettings,
        tls: TlsSettings,
        why: ControlButtonsResult
    ): Nothing {
        poster.delete(flow, settings.accessToken, tls)
        throw ControlButtonsStop(why)
    }

    /** Why a call that did not succeed ended the attempt. */
    private fun failure(result: PostResult, createdBefore: Int): ControlButtonsResult = when {
        result.code == HTTP_UNAUTHORIZED || result.code == HTTP_FORBIDDEN -> ControlButtonsResult.NotAllowed
        result.code == null -> ControlButtonsResult.Unreachable("the helper request got no answer")
        else -> failed(createdBefore, "HTTP ${result.code} ${result.body.take(MAX_DETAIL)}".trim())
    }

    private fun failed(createdBefore: Int, detail: String? = null) = ControlButtonsResult.Failed(createdBefore, detail)

    private companion object {
        const val REQUEST_DEVICES = 1
        const val REQUEST_SERVICES = 2
        const val REQUEST_ENTRIES = 3
        const val SOCKET_TIMEOUT_MILLIS = 30_000L
        const val MAX_DETAIL = 120
        const val STEP_FORM = "form"
        const val STEP_CREATED = "create_entry"
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
    }
}
