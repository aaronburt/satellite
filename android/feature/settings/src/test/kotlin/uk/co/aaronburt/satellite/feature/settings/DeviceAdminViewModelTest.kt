package uk.co.aaronburt.satellite.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import uk.co.aaronburt.satellite.testing.FakeDeviceAdmin

@RunWith(RobolectricTestRunner::class)
class DeviceAdminViewModelTest {

    private val admin = FakeDeviceAdmin(granted = false)
    private val viewModel = DeviceAdminViewModel(admin)

    @Test
    fun `starts off, as it is until the user agrees on the system screen`() {
        assertFalse(viewModel.active.value)
    }

    @Test
    fun `asking to switch it on does not switch it on, the system screen decides`() {
        val intent = viewModel.enableIntent("why")

        assertEquals("why", intent.getStringExtra("why"))
        assertFalse(viewModel.active.value)
    }

    @Test
    fun `it follows the system once the user comes back from that screen`() {
        admin.granted = true
        viewModel.refresh()

        assertTrue(viewModel.active.value)
    }

    @Test
    fun `switching it off removes the admin and shows off at once`() {
        admin.granted = true
        viewModel.refresh()

        viewModel.disable()

        assertEquals(1, admin.disableCount)
        assertFalse(viewModel.active.value)
    }
}
