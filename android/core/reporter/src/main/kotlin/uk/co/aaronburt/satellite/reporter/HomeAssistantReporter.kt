package uk.co.aaronburt.satellite.reporter

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import uk.co.aaronburt.satellite.common.coroutines.ApplicationScope
import uk.co.aaronburt.satellite.common.coroutines.DispatchersProvider
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp
import uk.co.aaronburt.satellite.model.HomeAssistantSettings
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
import uk.co.aaronburt.satellite.tls.SystemKeys
import uk.co.aaronburt.satellite.update.NoUpdateStates
import uk.co.aaronburt.satellite.update.UpdateStatesSource

/**
 * Reports device state to Home Assistant through its mobile app integration, the way the official
 * companion apps do. The first report registers this phone (the long-lived access token is used for
 * that once and for nothing else), which gives Home Assistant a **device**; every sensor is then
 * created under it with a stable unique id, so entities are grouped, can be renamed or assigned to
 * areas, keep their history, and survive Home Assistant restarts. After that, all states travel in
 * one request to the registration's webhook.
 *
 * The registration is stored (the webhook id encrypted) and reused. If Home Assistant says it no longer
 * exists, or the instance URL changed, the app registers again. Honours the same update
 * mode/interval and mutual-TLS settings as the other reporters. Controls and the update entity are
 * not reported: use MQTT for those, since only MQTT lets Home Assistant send commands back.
 *
 * A report that fails is retried per [WebhookDeliveryPolicy]. A new report, stop() or changed
 * settings cancels any retry in progress.
 */
@Singleton
@Suppress("LongParameterList") // Hilt-injected collaborators
class HomeAssistantReporter @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val telemetry: DeviceStateReader,
    private val status: ReporterStatus,
    private val dispatchers: DispatchersProvider,
    @ApplicationContext private val context: Context,
    @ApplicationScope private val appScope: CoroutineScope,
    private val updateStates: UpdateStatesSource = NoUpdateStates,
    systemKeys: SystemKeys = SystemKeys.Unavailable
) {

    /** Shared with forwarded notifications, so one lock keeps them and the sensors on one registration. */
    internal val session =
        MobileAppSession(settingsRepository, MobileAppClient(JsonPoster(dispatchers, systemKeys)), context)

    private var settingsJob: Job? = null
    private var periodicJob: Job? = null
    private var modeJob: Job? = null
    private var retryJob: Job? = null

    /** Source of retry jitter in [0,1). Tests pin it. */
    internal var jitter: () -> Double = { Random.nextDouble() }
    internal var clock: () -> Long = { System.currentTimeMillis() }

    private val changeWatcher = StateChangeWatcher(
        context = context,
        scope = appScope,
        isActive = { true },
        onChanged = { publish() },
    )

    fun start() {
        if (periodicJob?.isActive == true) return

        settingsJob = appScope.launch {
            // A changed URL, token or certificate all mean "send again now".
            combine(settingsRepository.homeAssistantSettings, settingsRepository.tlsSettings) { ha, tls ->
                ha to tls
            }.collect { publish() }
        }

        periodicJob = appScope.launch {
            settingsRepository.updateInterval.collectLatest { interval ->
                while (true) {
                    delay(interval.seconds * MILLIS_PER_SECOND)
                    publish()
                }
            }
        }

        modeJob = appScope.launch {
            settingsRepository.updateMode.collect { mode ->
                if (mode == UpdateMode.EVENT_DRIVEN) changeWatcher.register() else changeWatcher.unregister()
            }
        }
    }

    fun stop() {
        settingsJob?.cancel()
        settingsJob = null
        periodicJob?.cancel()
        periodicJob = null
        modeJob?.cancel()
        modeJob = null
        retryJob?.cancel()
        retryJob = null
        changeWatcher.unregister()
    }

    /** Sends every entity now. True only if Home Assistant accepted all of them. */
    suspend fun refresh() = publish()

    private suspend fun publish(): Boolean {
        // Newest snapshot wins: whatever is being retried is now stale.
        retryJob?.cancel()
        retryJob = null

        val settings = usableSettings() ?: return false
        val readings = readings()
        if (readings.isEmpty()) return false

        val capturedAt = clock()
        val failure = session.deliver(settings, readings) ?: run {
            status.markPublished()
            return true
        }
        if (failure.retryable) {
            retryJob = appScope.launch { retry(readings, capturedAt, failure) }
        }
        return false
    }

    private suspend fun usableSettings(): HomeAssistantSettings? =
        settingsRepository.homeAssistantSettings.first()?.takeIf { it.url.isNotBlank() && it.accessToken.isNotBlank() }

    private suspend fun readings(): List<HomeAssistantMobileApp.Reading> {
        val enabledControls = settingsRepository.enabledControls.first()
        val activeKeys = EntityCatalog.activeKeys(enabledControls)
        val states = runCatching { telemetry.read() + updateStates.read() }
            .getOrDefault(emptyMap())
            .filterKeys { it in activeKeys }
        return HomeAssistantMobileApp.readings(
            specs = EntityCatalog.all.filter { EntityCatalog.isExposed(it, enabledControls) },
            states = states,
        )
    }

    /** Resends the same snapshot, with the original values, until the policy gives up. */
    private suspend fun retry(readings: List<HomeAssistantMobileApp.Reading>, capturedAt: Long, first: PostResult) {
        var failure = first
        for (attempt in 2..WebhookDeliveryPolicy.MAX_ATTEMPTS) {
            delay(WebhookDeliveryPolicy.delayMillis(attempt, failure.retryAfterMillis, jitter()))
            if (clock() - capturedAt > WebhookDeliveryPolicy.MAX_AGE_MILLIS) return
            val current = usableSettings() ?: return

            failure = session.deliver(current, readings) ?: run {
                status.markPublished()
                return
            }
            if (!failure.retryable) return
        }
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
    }
}
