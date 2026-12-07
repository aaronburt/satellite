package uk.co.aaronburt.satellite.feature.settings

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.MainDispatcherRule

class CallLogViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val settings = FakeSettingsRepository()

    // Built on first use: made before the rule installs the test Main dispatcher, it would launch onto the real one.
    private val viewModel by lazy { CallLogViewModel(settings) }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `call reporting is off until the user turns it on`() = runTest {
        backgroundScope.launch { viewModel.enabled.collect { } }
        runCurrent()

        assertFalse(viewModel.enabled.value)
        assertTrue(settings.controlsState.value.isEmpty())
    }

    @Test
    fun `turning it on records the choice and the switch follows`() = runTest {
        backgroundScope.launch { viewModel.enabled.collect { } }

        viewModel.setEnabled(true)
        runCurrent()

        assertTrue(viewModel.enabled.value)
        assertEquals(setOf(EntityCatalog.FEATURE_CALL_LOG), settings.controlsState.value)
    }

    @Test
    fun `turning it off removes only its own choice`() = runTest {
        settings.controlsState.value = setOf(EntityCatalog.FEATURE_CALL_LOG, EntityCatalog.CONTROL_FIND_PHONE)
        backgroundScope.launch { viewModel.enabled.collect { } }
        runCurrent()
        assertTrue(viewModel.enabled.value)

        viewModel.setEnabled(false)
        runCurrent()

        assertFalse(viewModel.enabled.value)
        assertEquals(setOf(EntityCatalog.CONTROL_FIND_PHONE), settings.controlsState.value)
    }

    @Test
    fun `another control being on does not look like call reporting being on`() = runTest {
        settings.controlsState.value = setOf(EntityCatalog.CONTROL_LOCK_PHONE)
        backgroundScope.launch { viewModel.enabled.collect { } }
        runCurrent()

        assertFalse(viewModel.enabled.value)
    }
}
