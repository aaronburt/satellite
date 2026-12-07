package uk.co.aaronburt.satellite.reporter

import android.content.Context
import android.os.Build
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
import uk.co.aaronburt.satellite.calllog.CallLogStates
import uk.co.aaronburt.satellite.calllog.NoCallLogStates
import uk.co.aaronburt.satellite.common.coroutines.ApplicationScope
import uk.co.aaronburt.satellite.common.coroutines.DispatchersProvider
import uk.co.aaronburt.satellite.datastore.SettingsRepository
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.discovery.WebhookPayloadBuilder
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
import uk.co.aaronburt.satellite.tls.SystemKeys
import uk.co.aaronburt.satellite.update.NoUpdateStates
import uk.co.aaronburt.satellite.update.UpdateStatesSource

/**
 * Reports device state by HTTP POSTing a JSON snapshot to a webhook endpoint.
 * Honours the same update mode/interval settings as the MQTT reporter.
 *
 * Failed posts are retried in the background per [WebhookDeliveryPolicy].
 * A new publish, stop(), clearing the webhook or changing its URL cancels
 * any retry in progress.
 */
@Singleton
@Suppress("LongParameterList") // Hilt-injected collaborators
class WebhookReporter @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val telemetry: DeviceStateReader,
    private val status: ReporterStatus,
    private val dispatchers: DispatchersProvider,
    @ApplicationContext private val context: Context,
    @ApplicationScope private val appScope: CoroutineScope,
    private val updateStates: UpdateStatesSource = NoUpdateStates,
    systemKeys: SystemKeys = SystemKeys.Unavailable,
    private val callStates: CallLogStates = NoCallLogStates
) {

    /** Shared with forwarded notifications, which go to the same endpoint over the same TLS settings. */
    internal val poster = JsonPoster(dispatchers, systemKeys)

    private var settingsJob: Job? = null
    private var periodicJob: Job? = null
    private var modeJob: Job? = null
    private var callJob: Job? = null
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
            combine(settingsRepository.webhookSettings, settingsRepository.tlsSettings) { webhook, tls ->
                webhook to tls
            }.collect { publish() }
        }

        // The timer restarts whenever the interval setting changes, and the
        // very first wait already uses the saved interval.
        periodicJob = appScope.launch {
            settingsRepository.updateInterval.collectLatest { interval ->
                while (true) {
                    delay(interval.seconds * 1000)
                    publish()
                }
            }
        }

        modeJob = appScope.launch {
            settingsRepository.updateMode.collect { mode ->
                if (mode == UpdateMode.EVENT_DRIVEN) changeWatcher.register() else changeWatcher.unregister()
            }
        }

        // A call that just ended moves the missed-call count and the last-call sensor; say so straight away.
        callJob = appScope.launch { callStates.changes.collect { publish() } }
    }

    fun stop() {
        settingsJob?.cancel()
        settingsJob = null
        periodicJob?.cancel()
        periodicJob = null
        modeJob?.cancel()
        modeJob = null
        callJob?.cancel()
        callJob = null
        retryJob?.cancel()
        retryJob = null
        changeWatcher.unregister()
    }

    suspend fun refresh() = publish()

    private suspend fun publish(): Boolean {
        // Newest snapshot wins: whatever is being retried is now stale.
        retryJob?.cancel()
        retryJob = null

        val settings = settingsRepository.webhookSettings.first()
        if (settings == null || settings.url.isBlank()) return false

        val activeKeys = EntityCatalog.activeKeys(settingsRepository.enabledControls.first())
        val states = runCatching { telemetry.read() + updateStates.read() + callStates.read() }
            .getOrDefault(emptyMap())
            .filterKeys { it in activeKeys }
        val capturedAt = clock()
        val payload = WebhookPayloadBuilder.build(
            deviceId = settingsRepository.deviceId(),
            deviceName = settingsRepository.deviceName(),
            manufacturer = Build.MANUFACTURER ?: "unknown",
            model = Build.MODEL ?: "Android",
            appVersion = appVersion(),
            androidVersion = Build.VERSION.RELEASE ?: "unknown",
            states = states,
            timestampEpochMillis = capturedAt,
        )

        val result = poster.post(
            settings.url,
            payload,
            settings.bearerToken,
            settingsRepository.tlsSettings.first(),
        )
        if (result.ok) {
            status.markPublished()
        } else if (result.retryable) {
            retryJob = appScope.launch { retry(settings.url, payload, capturedAt, result) }
        }
        return result.ok
    }

    /** Retries [payload] unchanged (original timestamp) until the policy gives up. */
    private suspend fun retry(url: String, payload: String, capturedAt: Long, first: PostResult) {
        var last = first
        for (attempt in 2..WebhookDeliveryPolicy.MAX_ATTEMPTS) {
            delay(WebhookDeliveryPolicy.delayMillis(attempt, last.retryAfterMillis, jitter()))
            if (clock() - capturedAt > WebhookDeliveryPolicy.MAX_AGE_MILLIS) return
            val current = settingsRepository.webhookSettings.first()
            if (current == null || current.url != url) return
            last = poster.post(url, payload, current.bearerToken, settingsRepository.tlsSettings.first())
            if (last.ok) {
                status.markPublished()
                return
            }
            if (!last.retryable) return
        }
    }

    private fun appVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "unknown"
}
