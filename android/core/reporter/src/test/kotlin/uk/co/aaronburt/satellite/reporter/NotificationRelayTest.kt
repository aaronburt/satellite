package uk.co.aaronburt.satellite.reporter

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.NotificationAction
import uk.co.aaronburt.satellite.model.NotificationEvent
import uk.co.aaronburt.satellite.model.NotificationSettings
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.reporter.NotificationRelay.Outcome
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.settle

/** The relay's rules and delivery loop, with the three destinations replaced by recording fakes. */
class NotificationRelayTest {

    private val own = "uk.co.aaronburt.satellite"
    private val chat = "com.example.chat"

    private val settings = FakeSettingsRepository(
        notifications = NotificationSettings(enabled = true, packages = setOf(chat, own)),
    )

    private class RecordingSender(var results: MutableList<Delivery> = mutableListOf()) : NotificationSender {
        val sent = mutableListOf<NotificationEvent>()
        var failWith: Exception? = null

        override suspend fun send(event: NotificationEvent): Delivery {
            sent += event
            failWith?.let { throw it }
            return results.removeFirstOrNull() ?: Delivery.Sent
        }
    }

    private val mqtt = RecordingSender()
    private val webhook = RecordingSender()
    private val homeAssistant = RecordingSender()
    private var now = 1_000_000L

    private fun TestScope.relay(): NotificationRelay = NotificationRelay(
        settingsRepository = settings,
        senders = {
            when (it) {
                Transport.MQTT -> mqtt
                Transport.WEBHOOK -> webhook
                Transport.HOME_ASSISTANT -> homeAssistant
            }
        },
        ownPackage = own,
        appScope = backgroundScope,
    ).also {
        it.jitter = { 0.0 }
        it.clock = { testScheduler.currentTime + EPOCH }
        settle()
    }

    private var counter = 0

    @Suppress("LongParameterList") // a fixture with a default for every field
    private fun message(
        text: String = "message ${counter++}",
        packageName: String = chat,
        key: String = "key$counter",
        ongoing: Boolean = false,
        groupSummary: Boolean = false,
        title: String = "Anna"
    ) = NotificationEvent(
        action = NotificationAction.POSTED,
        key = key,
        packageName = packageName,
        appName = "Chat",
        title = title,
        text = text,
        postedAtMillis = now++,
        ongoing = ongoing,
        groupSummary = groupSummary,
    )

    // --- what is sent where ---

    @Test
    fun `a picked app's notification goes to the selected transport only`() = runTest {
        val relay = relay()

        assertEquals(Outcome.QUEUED, relay.submit(message("hello")))
        settle()
        assertEquals(listOf("hello"), mqtt.sent.map { it.text })
        assertTrue(webhook.sent.isEmpty() && homeAssistant.sent.isEmpty())

        settings.transportState.value = Transport.WEBHOOK
        relay.submit(message("to the webhook"))
        settle()
        settings.transportState.value = Transport.HOME_ASSISTANT
        relay.submit(message("to Home Assistant"))
        settle()

        assertEquals(listOf("to the webhook"), webhook.sent.map { it.text })
        assertEquals(listOf("to Home Assistant"), homeAssistant.sent.map { it.text })
        assertEquals(1, mqtt.sent.size)
    }

    @Test
    fun `forwarding is off until switched on`() = runTest {
        settings.notificationsState.value = NotificationSettings(enabled = false, packages = setOf(chat))
        val relay = relay()

        assertEquals(Outcome.DISABLED, relay.submit(message()))
        assertFalse(relay.wants(chat))
        settle()
        assertTrue(mqtt.sent.isEmpty())

        settings.saveNotificationsEnabled(true)
        settle()
        assertTrue(relay.wants(chat))
        assertEquals(Outcome.QUEUED, relay.submit(message()))
    }

    @Test
    fun `an app that was not picked is never sent and never read`() = runTest {
        val relay = relay()

        assertFalse(relay.wants("com.example.mail"))
        assertEquals(Outcome.NOT_SELECTED, relay.submit(message(packageName = "com.example.mail")))
        settle()

        assertTrue(mqtt.sent.isEmpty())
    }

    @Test
    fun `choices made while running apply at once`() = runTest {
        val relay = relay()
        assertEquals(Outcome.NOT_SELECTED, relay.submit(message(packageName = "com.example.mail")))

        settings.setNotificationAppSelected("com.example.mail", true)
        settle()
        assertTrue(relay.wants("com.example.mail"))
        assertEquals(Outcome.QUEUED, relay.submit(message(packageName = "com.example.mail")))

        settings.setNotificationAppSelected("com.example.mail", false)
        settle()
        assertFalse(relay.wants("com.example.mail"))
    }

    @Test
    fun `switching reporting off stops forwarding without changing the choice`() = runTest {
        val relay = relay()

        settings.reportingState.value = false
        settle()

        assertFalse(relay.wants(chat))
        assertEquals(Outcome.DISABLED, relay.submit(message()))
        assertEquals(setOf(chat, own), settings.notificationsState.value.packages)

        settings.reportingState.value = true
        settle()
        assertTrue(relay.wants(chat))
    }

    @Test
    fun `this app's own notifications are never wanted, even if picked`() = runTest {
        val relay = relay()

        assertFalse(relay.wants(own))
        assertEquals(Outcome.OWN_APP, relay.submit(message(packageName = own)))
    }

    @Test
    fun `ongoing, group summary and empty notifications are dropped`() = runTest {
        val relay = relay()

        assertEquals(Outcome.ONGOING, relay.submit(message(ongoing = true)))
        assertEquals(Outcome.GROUP_SUMMARY, relay.submit(message(groupSummary = true)))
        assertEquals(Outcome.EMPTY, relay.submit(message(text = "", title = "")))
        settle()

        assertTrue(mqtt.sent.isEmpty())
    }

    @Test
    fun `a repeat within the window is sent once`() = runTest {
        val relay = relay()

        assertEquals(Outcome.QUEUED, relay.submit(message("same", key = "a")))
        assertEquals(Outcome.DUPLICATE, relay.submit(message("same", key = "b")))
        settle()

        assertEquals(1, mqtt.sent.size)
    }

    @Test
    fun `a notification and its removal are sent in that order, and a removal of something never sent is not`() =
        runTest {
            val relay = relay()
            val post = message("hello", key = "k")
            val removal = post.copy(action = NotificationAction.REMOVED, title = "", text = "", timestampMillis = now++)

            assertEquals(Outcome.DUPLICATE, relay.submit(removal.copy(key = "never-seen")))
            relay.submit(post)
            relay.submit(removal)
            settle()

            assertEquals(listOf(NotificationAction.POSTED, NotificationAction.REMOVED), mqtt.sent.map { it.action })
        }

    // --- retries ---

    @Test
    fun `a transient failure is retried with the original event until it works`() = runTest {
        mqtt.results = mutableListOf(Delivery.Retry(), Delivery.Retry())
        val relay = relay()

        relay.submit(message("hello"))
        settle(500)
        assertEquals("first attempt", 1, mqtt.sent.size)
        settle(1_000) // 1s after the first failure
        assertEquals(2, mqtt.sent.size)
        settle(2_000) // then 2s
        assertEquals(3, mqtt.sent.size)
        settle(60_000)
        assertEquals("sent, so no more attempts", 3, mqtt.sent.size)
        assertTrue(mqtt.sent.all { it == mqtt.sent.first() })
    }

    @Test
    fun `it gives up after five attempts`() = runTest {
        mqtt.results = MutableList(20) { Delivery.Retry() }
        val relay = relay()

        relay.submit(message("hello"))
        settle(10 * 60_000L)

        assertEquals(WebhookDeliveryPolicy.MAX_ATTEMPTS, mqtt.sent.size)
    }

    @Test
    fun `a refusal is final`() = runTest {
        mqtt.results = mutableListOf(Delivery.Dropped)
        val relay = relay()

        relay.submit(message("hello"))
        settle(10 * 60_000L)

        assertEquals(1, mqtt.sent.size)
    }

    @Test
    fun `a server's Retry-After is respected`() = runTest {
        mqtt.results = mutableListOf(Delivery.Retry(afterMillis = 30_000))
        val relay = relay()

        relay.submit(message("hello"))
        settle(29_000)
        assertEquals(1, mqtt.sent.size)
        settle(2_000)
        assertEquals(2, mqtt.sent.size)
    }

    @Test
    fun `a notification too old to matter is not retried`() = runTest {
        mqtt.results = MutableList(5) { Delivery.Retry(afterMillis = 4 * 60_000L) }
        val relay = relay()

        relay.submit(message("hello"))
        settle(10 * 60_000L)

        assertEquals("one retry after 4 minutes, then past the 5 minute limit", 2, mqtt.sent.size)
    }

    @Test
    fun `switching forwarding off stops a retry in progress`() = runTest {
        mqtt.results = MutableList(5) { Delivery.Retry() }
        val relay = relay()
        relay.submit(message("hello"))
        settle(500)

        settings.saveNotificationsEnabled(false)
        settle(60_000)

        assertEquals(1, mqtt.sent.size)
    }

    @Test
    fun `an event that fails does not stop the ones behind it`() = runTest {
        mqtt.failWith = IllegalStateException("boom")
        val relay = relay()
        relay.submit(message("first"))
        settle()

        mqtt.failWith = null
        relay.submit(message("second"))
        settle()

        assertEquals(listOf("first", "second"), mqtt.sent.map { it.text })
    }

    @Test
    fun `a retry in progress delays what is behind it, which stays in order`() = runTest {
        mqtt.results = mutableListOf(Delivery.Retry())
        val relay = relay()

        relay.submit(message("first"))
        relay.submit(message("second"))
        settle(10_000)

        assertEquals(listOf("first", "first", "second"), mqtt.sent.map { it.text })
    }

    @Test
    fun `a long backlog keeps the newest events and drops the oldest`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val blocked = mutableListOf<String>()
        val relay = NotificationRelay(
            settingsRepository = settings,
            senders = {
                NotificationSender { event ->
                    gate.await()
                    blocked += event.text
                    Delivery.Sent
                }
            },
            ownPackage = own,
            appScope = backgroundScope,
        )
        settle()

        relay.submit(message("m0"))
        settle() // the first is now in flight
        (1..59).forEach { relay.submit(message("m$it")) }
        gate.complete(Unit)
        settle()

        assertEquals("m0", blocked.first())
        assertEquals("m59", blocked.last())
        assertEquals(1 + NotificationRelay.MAX_QUEUED, blocked.size)
        assertEquals("m10", blocked[1])
    }

    private companion object {
        const val EPOCH = 1_800_000_000_000L
    }
}
