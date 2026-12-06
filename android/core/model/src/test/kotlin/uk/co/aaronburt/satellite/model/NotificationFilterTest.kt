package uk.co.aaronburt.satellite.model

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationFilterTest {

    private val own = "uk.co.aaronburt.satellite"
    private val on = NotificationSettings(enabled = true, packages = setOf("com.example.chat", own))

    private fun verdict(event: NotificationEvent, settings: NotificationSettings = on) =
        NotificationFilter.evaluate(event, settings, own)

    @Test
    fun `a plain notification from a picked app is forwarded`() {
        assertEquals(NotificationVerdict.FORWARD, verdict(posted()))
    }

    @Test
    fun `nothing is forwarded while the switch is off`() {
        assertEquals(NotificationVerdict.DISABLED, verdict(posted(), on.copy(enabled = false)))
    }

    @Test
    fun `an app that was not picked is dropped`() {
        assertEquals(NotificationVerdict.NOT_SELECTED, verdict(posted(packageName = "com.example.mail")))
    }

    @Test
    fun `the choice is checked before anything about the notification itself`() {
        val ongoingFromAnotherApp = posted(packageName = "com.example.mail", ongoing = true)

        assertEquals(NotificationVerdict.NOT_SELECTED, verdict(ongoingFromAnotherApp))
        assertEquals(NotificationVerdict.DISABLED, verdict(ongoingFromAnotherApp, NotificationSettings()))
    }

    @Test
    fun `this app's own notifications are dropped even if it was picked`() {
        assertEquals(NotificationVerdict.OWN_APP, verdict(posted(packageName = own)))
    }

    @Test
    fun `ongoing notifications are dropped`() {
        assertEquals(NotificationVerdict.ONGOING, verdict(posted(ongoing = true)))
    }

    @Test
    fun `group summaries are dropped`() {
        assertEquals(NotificationVerdict.GROUP_SUMMARY, verdict(posted(groupSummary = true)))
    }

    @Test
    fun `a posted notification with neither title nor text is dropped`() {
        assertEquals(NotificationVerdict.EMPTY, verdict(posted(title = "", text = "")))
        assertEquals(NotificationVerdict.EMPTY, verdict(posted(title = "  ", text = "\n")))
    }

    @Test
    fun `a title alone, or text alone, is enough`() {
        assertEquals(NotificationVerdict.FORWARD, verdict(posted(title = "Anna", text = "")))
        assertEquals(NotificationVerdict.FORWARD, verdict(posted(title = "", text = "Dinner at 7?")))
    }

    @Test
    fun `a removal is forwarded without content to look at`() {
        assertEquals(NotificationVerdict.FORWARD, verdict(removed()))
    }

    @Test
    fun `removals of ongoing or summary notifications are dropped like their posts`() {
        assertEquals(NotificationVerdict.ONGOING, verdict(removed().copy(ongoing = true)))
        assertEquals(NotificationVerdict.GROUP_SUMMARY, verdict(removed().copy(groupSummary = true)))
        assertEquals(NotificationVerdict.NOT_SELECTED, verdict(removed(packageName = "com.example.mail")))
    }
}
