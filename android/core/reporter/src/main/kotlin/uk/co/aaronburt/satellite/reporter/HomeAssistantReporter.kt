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
import uk.co.aaronburt.satellite.discovery.HomeAssistantStateBuilder
import uk.co.aaronburt.satellite.discovery.HomeAssistantStateBuilder.StatePost
import uk.co.aaronburt.satellite.model.UpdateMode
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
import uk.co.aaronburt.satellite.tls.SystemKeys
import uk.co.aaronburt.satellite.update.NoUpdateStates
import uk.co.aaronburt.satellite.update.UpdateStatesSource

/**
 * Reports device state straight to Home Assistant's REST API, authenticated with
 * a long-lived access token: one `POST /api/states/<entity_id>` per entity.
 * Honours the same update mode/interval settings as the other reporters and
 * the same mutual-TLS settings as the webhook.
 *
 * Entities are created by the first post and are not tied to a device or
 * config entry, so Home Assistant forgets them on restart until the next post
 * (at most one interval). Use MQTT for entities that survive restarts, for
 * device grouping, and for controls.
 *
 * Posts that fail are retried per [WebhookDeliveryPolicy], resending only the
 * entities that did not get through. A new publish, stop() or changed settings
 * cancels any retry in progress.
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

    private val poster = JsonPoster(dispatchers, systemKeys)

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

        val settings = settingsRepository.homeAssistantSettings.first()
        if (settings == null || settings.url.isBlank() || settings.accessToken.isBlank()) return false

        val enabledControls = settingsRepository.enabledControls.first()
        val activeKeys = EntityCatalog.activeKeys(enabledControls)
        val states = runCatching { telemetry.read() + updateStates.read() }
            .getOrDefault(emptyMap())
            .filterKeys { it in activeKeys }
        val capturedAt = clock()
        val posts = HomeAssistantStateBuilder.build(
            deviceId = settingsRepository.deviceId(),
            deviceName = settingsRepository.deviceName(),
            specs = EntityCatalog.all.filter { EntityCatalog.isExposed(it, enabledControls) },
            states = states,
        )
        if (posts.isEmpty()) return false

        val failures = send(posts, settings.url, settings.accessToken)
        if (failures.isEmpty()) {
            status.markPublished()
            return true
        }
        if (failures.any { it.second.retryable }) {
            retryJob = appScope.launch { retry(failures, capturedAt) }
        }
        return false
    }

    /**
     * Posts every entity and returns the ones that did not go through. An
     * unreachable server aborts the round, so a dead connection costs one
     * timeout rather than one per entity.
     */
    private suspend fun send(
        posts: List<StatePost>,
        baseUrl: String,
        token: String
    ): List<Pair<StatePost, PostResult>> {
        val tls = settingsRepository.tlsSettings.first()
        val failures = mutableListOf<Pair<StatePost, PostResult>>()
        var unreachable: PostResult? = null
        for (post in posts) {
            // No response at all: don't try the rest, they will fail the same way.
            val result = unreachable ?: poster.post(
                HomeAssistantStateBuilder.statesUrl(baseUrl, post.entityId),
                post.body,
                token,
                tls,
            )
            if (!result.ok) failures += post to result
            if (result.code == null) unreachable = result
        }
        return failures
    }

    /** Resends only what failed, with the original values, until the policy gives up. */
    private suspend fun retry(first: List<Pair<StatePost, PostResult>>, capturedAt: Long) {
        // Permanent failures (e.g. a rejected entity) will not improve by waiting, and
        // they mean this snapshot never fully arrives, so it is never marked published.
        var failures = first.filter { it.second.retryable }
        var permanent = first.size - failures.size
        for (attempt in 2..WebhookDeliveryPolicy.MAX_ATTEMPTS) {
            val retryAfter = failures.maxOf { it.second.retryAfterMillis }
            delay(WebhookDeliveryPolicy.delayMillis(attempt, retryAfter, jitter()))
            if (clock() - capturedAt > WebhookDeliveryPolicy.MAX_AGE_MILLIS) return
            val current = settingsRepository.homeAssistantSettings.first()
            if (current == null || current.url.isBlank() || current.accessToken.isBlank()) return

            failures = send(failures.map { it.first }, current.url, current.accessToken)
            if (failures.isEmpty()) {
                if (permanent == 0) status.markPublished()
                return
            }
            val stillRetryable = failures.filter { it.second.retryable }
            permanent += failures.size - stillRetryable.size
            failures = stillRetryable
            if (failures.isEmpty()) return
        }
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
    }
}
