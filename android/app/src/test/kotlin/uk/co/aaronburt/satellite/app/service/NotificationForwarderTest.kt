package uk.co.aaronburt.satellite.app.service

import android.app.Application
import android.app.Notification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uk.co.aaronburt.satellite.model.NotificationAction
import uk.co.aaronburt.satellite.model.NotificationEvent
import uk.co.aaronburt.satellite.reporter.NotificationIntake
import uk.co.aaronburt.satellite.reporter.NotificationRelay.Outcome

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NotificationForwarderTest {

    private val context = RuntimeEnvironment.getApplication()

    private class Intake(val picked: Set<String>) : NotificationIntake {
        val asked = mutableListOf<String>()
        val submitted = mutableListOf<NotificationEvent>()

        override fun wants(packageName: String): Boolean {
            asked += packageName
            return packageName in picked
        }

        override fun submit(event: NotificationEvent): Outcome {
            submitted += event
            return Outcome.QUEUED
        }
    }

    private val labelled = mutableListOf<String>()
    private val intake = Intake(picked = setOf("com.example.chat"))
    private val forwarder = NotificationForwarder(
        intake,
        appLabel = {
            labelled += it
            "Label of $it"
        },
        nowMillis = { 9_000L },
    )

    /** A notification whose content cannot be read: any attempt to look at it fails the test. */
    private val unreadable = object : Notification() {
        init {
            extras = object : android.os.Bundle() {
                override fun getCharSequence(key: String?): CharSequence = error("content of an unpicked app was read")
            }
        }
    }

    private val readable = Notification.Builder(context, "c")
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("Anna")
        .setContentText("Dinner at 7?")
        .build()

    @Test
    fun `a picked app's notification is mapped and handed on`() {
        val outcome = forwarder.posted("com.example.chat", "k", 1_000L, readable)

        assertEquals(Outcome.QUEUED, outcome)
        val event = intake.submitted.single()
        assertEquals(NotificationAction.POSTED, event.action)
        assertEquals("Label of com.example.chat", event.appName)
        assertEquals("Anna", event.title)
        assertEquals("Dinner at 7?", event.text)
    }

    @Test
    fun `an app that was not picked is not read, labelled or sent`() {
        assertNull(forwarder.posted("com.example.mail", "k", 1_000L, unreadable))
        assertNull(forwarder.removed("com.example.mail", "k", 1_000L, unreadable))

        assertTrue(intake.submitted.isEmpty())
        assertTrue(labelled.isEmpty())
        assertEquals(listOf("com.example.mail", "com.example.mail"), intake.asked)
    }

    @Test
    fun `a removal is stamped with the time it was seen`() {
        forwarder.removed("com.example.chat", "k", 1_000L, readable)

        val event = intake.submitted.single()
        assertEquals(NotificationAction.REMOVED, event.action)
        assertEquals(1_000L, event.postedAtMillis)
        assertEquals(9_000L, event.timestampMillis)
        assertEquals("", event.text)
    }
}
