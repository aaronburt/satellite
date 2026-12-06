package uk.co.aaronburt.satellite.feature.settings.notifications

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uk.co.aaronburt.satellite.model.NotificationSettings
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.MainDispatcherRule

class NotificationsViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val settings = FakeSettingsRepository()
    private var vm: NotificationsViewModel? = null
    private var access = false
    private var loads = 0

    private val installed = mutableListOf(
        InstalledApp("com.whatsapp", "WhatsApp"),
        InstalledApp("com.google.android.gm", "Gmail"),
        InstalledApp("org.signal", "Signal"),
    )
    private var gate: CompletableDeferred<Unit>? = null

    @After
    fun tearDown() {
        vm?.viewModelScope?.cancel()
    }

    private fun TestScope.viewModel(): NotificationsViewModel = NotificationsViewModel(
        settingsRepository = settings,
        apps = InstalledAppsSource {
            loads++
            gate?.await()
            installed.toList()
        },
        accessGranted = { access },
    ).also {
        vm = it
        backgroundScope.launch { it.uiState.collect {} }
        runCurrent()
    }

    private fun NotificationsViewModel.labels() = uiState.value.rows.map { it.app.label }

    @Test
    fun `starts off, with nothing picked, listing the apps`() = runTest {
        val vm = viewModel()

        val state = vm.uiState.value
        assertFalse(state.enabled)
        assertFalse(state.loading)
        assertEquals(0, state.selectedCount)
        assertEquals(listOf("Gmail", "Signal", "WhatsApp"), vm.labels())
        assertTrue(state.rows.none { it.selected })
    }

    @Test
    fun `shows that apps are loading until they are read`() = runTest {
        gate = CompletableDeferred()
        val vm = viewModel()

        assertTrue(vm.uiState.value.loading)
        assertTrue(vm.uiState.value.rows.isEmpty())

        gate!!.complete(Unit)
        runCurrent()
        assertFalse(vm.uiState.value.loading)
        assertEquals(3, vm.uiState.value.rows.size)
    }

    @Test
    fun `the switch is saved`() = runTest {
        val vm = viewModel()

        vm.onEnabledChange(true)
        runCurrent()

        assertTrue(settings.notificationsState.value.enabled)
        assertTrue(vm.uiState.value.enabled)

        vm.onEnabledChange(false)
        runCurrent()
        assertFalse(settings.notificationsState.value.enabled)
    }

    @Test
    fun `ticking an app saves it at once and counts it`() = runTest {
        val vm = viewModel()

        vm.onAppToggle("org.signal", true)
        vm.onAppToggle("com.whatsapp", true)
        runCurrent()

        assertEquals(setOf("org.signal", "com.whatsapp"), settings.notificationsState.value.packages)
        assertEquals(2, vm.uiState.value.selectedCount)
        assertEquals(
            setOf("org.signal", "com.whatsapp"),
            vm.uiState.value.rows.filter {
                it.selected
            }.map { it.app.packageName }.toSet()
        )

        vm.onAppToggle("org.signal", false)
        runCurrent()
        assertEquals(setOf("com.whatsapp"), settings.notificationsState.value.packages)
    }

    @Test
    fun `an existing choice is shown when the screen opens`() = runTest {
        settings.notificationsState.value = NotificationSettings(true, setOf("org.signal"))
        val vm = viewModel()

        assertTrue(vm.uiState.value.enabled)
        assertEquals(1, vm.uiState.value.selectedCount)
        assertTrue(vm.uiState.value.rows.single { it.app.label == "Signal" }.selected)
    }

    @Test
    fun `searching narrows the list and keeps the picked count`() = runTest {
        val vm = viewModel()
        vm.onAppToggle("org.signal", true)
        runCurrent()

        vm.onQueryChange("mail")
        runCurrent()

        assertEquals(listOf("Gmail"), vm.labels())
        assertEquals("the count is of all picked apps, not just the ones shown", 1, vm.uiState.value.selectedCount)
        assertEquals("mail", vm.uiState.value.query)

        vm.onQueryChange("")
        runCurrent()
        assertEquals(3, vm.uiState.value.rows.size)
    }

    @Test
    fun `the selected filter lists only picked apps`() = runTest {
        val vm = viewModel()
        vm.onAppToggle("org.signal", true)
        runCurrent()

        vm.onFilterChange(AppFilter.SELECTED)
        runCurrent()

        assertEquals(listOf("Signal"), vm.labels())
        assertEquals(AppFilter.SELECTED, vm.uiState.value.filter)
    }

    @Test
    fun `select shown picks what the search shows, and only while searching`() = runTest {
        val vm = viewModel()

        vm.onSelectShown()
        runCurrent()
        assertTrue("without a search it must not pick every app", settings.notificationsState.value.packages.isEmpty())
        assertFalse(vm.uiState.value.canSelectShown)

        vm.onQueryChange("g")
        runCurrent()
        assertTrue(vm.uiState.value.canSelectShown)
        vm.onSelectShown()
        runCurrent()

        assertEquals(
            "Gmail and Signal contain a g; WhatsApp does not",
            setOf("com.google.android.gm", "org.signal"),
            settings.notificationsState.value.packages,
        )
        assertFalse("nothing left to select", vm.uiState.value.canSelectShown)
    }

    @Test
    fun `select shown keeps what was already picked`() = runTest {
        settings.notificationsState.value = NotificationSettings(false, setOf("com.whatsapp"))
        val vm = viewModel()

        vm.onQueryChange("signal")
        runCurrent()
        vm.onSelectShown()
        runCurrent()

        assertEquals(setOf("com.whatsapp", "org.signal"), settings.notificationsState.value.packages)
    }

    @Test
    fun `clear all un-picks everything but leaves the switch alone`() = runTest {
        settings.notificationsState.value = NotificationSettings(true, setOf("com.whatsapp", "org.signal"))
        val vm = viewModel()

        vm.onClearSelection()
        runCurrent()

        assertEquals(NotificationSettings(enabled = true, packages = emptySet()), settings.notificationsState.value)
        assertEquals(0, vm.uiState.value.selectedCount)
    }

    @Test
    fun `an app picked earlier and since uninstalled stays listed so it can be un-picked`() = runTest {
        settings.notificationsState.value = NotificationSettings(true, setOf("com.removed"))
        val vm = viewModel()

        val row = vm.uiState.value.rows.single { it.app.packageName == "com.removed" }
        assertFalse(row.app.installed)
        assertTrue(row.selected)

        vm.onAppToggle("com.removed", false)
        runCurrent()
        assertTrue(vm.uiState.value.rows.none { it.app.packageName == "com.removed" })
    }

    @Test
    fun `access is checked on opening and again on request`() = runTest {
        val vm = viewModel()
        assertFalse(vm.uiState.value.accessGranted)

        access = true
        vm.refreshAccess()
        runCurrent()

        assertTrue(vm.uiState.value.accessGranted)
    }

    @Test
    fun `it says access is needed only when forwarding is on without it`() = runTest {
        val vm = viewModel()
        assertFalse("off, so nothing to warn about", vm.uiState.value.needsAccess)

        vm.onEnabledChange(true)
        runCurrent()
        assertTrue(vm.uiState.value.needsAccess)

        access = true
        vm.refreshAccess()
        runCurrent()
        assertFalse(vm.uiState.value.needsAccess)
    }

    @Test
    fun `apps can be read again`() = runTest {
        val vm = viewModel()
        assertEquals(1, loads)

        installed += InstalledApp("com.new.app", "Newly installed")
        vm.reloadApps()
        runCurrent()

        assertEquals(2, loads)
        assertTrue("Newly installed" in vm.labels())
    }
}
