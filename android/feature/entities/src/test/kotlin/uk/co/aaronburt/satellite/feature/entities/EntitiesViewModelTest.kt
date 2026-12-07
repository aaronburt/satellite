package uk.co.aaronburt.satellite.feature.entities

import android.media.AudioManager
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import uk.co.aaronburt.satellite.discovery.EntityCatalog
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_MIC_MUTE
import uk.co.aaronburt.satellite.discovery.EntityCatalog.CONTROL_VOLUME
import uk.co.aaronburt.satellite.model.Transport
import uk.co.aaronburt.satellite.reporter.ControlButtonsInstaller
import uk.co.aaronburt.satellite.reporter.ControlButtonsResult
import uk.co.aaronburt.satellite.telemetry.AudioControls
import uk.co.aaronburt.satellite.telemetry.DeviceStateReader
import uk.co.aaronburt.satellite.testing.FakeSettingsRepository
import uk.co.aaronburt.satellite.testing.MainDispatcherRule
import uk.co.aaronburt.satellite.testing.RefusingMicrophoneShadow
import uk.co.aaronburt.satellite.testing.TestDispatchers
import uk.co.aaronburt.satellite.testing.setBattery

/** Answers [add] with whatever the test hands it, and counts the calls. */
private class FakeInstaller : ControlButtonsInstaller {
    var calls = 0
    var answer = CompletableDeferred<ControlButtonsResult>(ControlButtonsResult.Done(created = 3, alreadyThere = 0))

    override suspend fun add(): ControlButtonsResult {
        calls++
        return answer.await()
    }
}

@RunWith(RobolectricTestRunner::class)
class EntitiesViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val context = RuntimeEnvironment.getApplication()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val audio = AudioControls(context)
    private val settings = FakeSettingsRepository()
    private val installer = FakeInstaller()
    private var vm: EntitiesViewModel? = null

    @After
    fun tearDown() {
        vm?.viewModelScope?.cancel()
    }

    private fun TestScope.viewModel(): EntitiesViewModel {
        val created = EntitiesViewModel(
            DeviceStateReader(context, audio),
            audio,
            settings,
            TestDispatchers(main.dispatcher),
            installer,
        )
        vm = created
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { created.uiState.collect {} }
        runCurrent()
        return created
    }

    private fun EntitiesUiState.sensor(key: String) = sensors.firstOrNull { it.key == key }
    private fun EntitiesUiState.control(key: String) = controls.first { it.key == key }

    @Test
    fun `sensors show formatted live values, in catalog order, for what can be read`() = runTest {
        context.setBattery(level = 64, temperatureTenths = 315)
        val state = viewModel().uiState.value

        assertEquals(EntityRow("battery", "Battery", "64%"), state.sensor("battery"))
        assertEquals("31.5 °C", state.sensor("battery_temperature")?.value)
        assertEquals("Permission needed", state.sensor("carrier")?.value)
        val order = EntityCatalog.entities.map { it.key }
        assertEquals(state.sensors.map { it.key }, state.sensors.map { it.key }.sortedBy { order.indexOf(it) })
    }

    @Test
    fun `values refresh every 15 seconds`() = runTest {
        context.setBattery(level = 64)
        val vm = viewModel()

        context.setBattery(level = 63)
        advanceTimeBy(14_000)
        runCurrent()
        assertEquals("64%", vm.uiState.value.sensor("battery")?.value)

        advanceTimeBy(1_001)
        runCurrent()
        assertEquals("63%", vm.uiState.value.sensor("battery")?.value)
    }

    @Test
    fun `controls are listed, off by default, with their current values`() = runTest {
        shadowOf(audioManager).setStreamMaxVolume(10)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 7, 0)
        val state = viewModel().uiState.value

        assertEquals(EntityCatalog.controlEntities.map { it.key }, state.controls.map { it.key })
        assertEquals(ControlRow(CONTROL_VOLUME, "Media volume", "70%", enabled = false), state.control(CONTROL_VOLUME))
        assertEquals("Live", state.control(CONTROL_MIC_MUTE).value)
        assertTrue(state.control(CONTROL_MIC_MUTE).available)
    }

    @Test
    fun `turning the volume control on and off saves it`() = runTest {
        val vm = viewModel()

        vm.onControlToggled(CONTROL_VOLUME, true)
        runCurrent()
        assertEquals(setOf(CONTROL_VOLUME), settings.controlsState.value)
        assertTrue(vm.uiState.value.control(CONTROL_VOLUME).enabled)

        vm.onControlToggled(CONTROL_VOLUME, false)
        runCurrent()
        assertEquals(emptySet<String>(), settings.controlsState.value)
    }

    @Test
    fun `turning the microphone control on checks the device supports it first`() = runTest {
        val vm = viewModel()

        vm.onControlToggled(CONTROL_MIC_MUTE, true)
        runCurrent()

        assertEquals(setOf(CONTROL_MIC_MUTE), settings.controlsState.value)
        assertEquals(true, audio.microphoneMuteSupported.value)
        assertFalse("probing leaves the mic as it was", audioManager.isMicrophoneMute)
    }

    @Test
    @Config(shadows = [RefusingMicrophoneShadow::class])
    fun `the microphone control stays off, and is shown unavailable, where muting is refused`() = runTest {
        val vm = viewModel()

        vm.onControlToggled(CONTROL_MIC_MUTE, true)
        runCurrent()

        assertEquals(emptySet<String>(), settings.controlsState.value)
        assertFalse(vm.uiState.value.control(CONTROL_MIC_MUTE).available)
        assertTrue("volume is unaffected", vm.uiState.value.control(CONTROL_VOLUME).available)
    }

    @Test
    @Config(shadows = [RefusingMicrophoneShadow::class])
    fun `turning the microphone control off never needs the check`() = runTest {
        settings.controlsState.value = setOf(CONTROL_MIC_MUTE)
        val vm = viewModel()

        vm.onControlToggled(CONTROL_MIC_MUTE, false)
        runCurrent()

        assertEquals(emptySet<String>(), settings.controlsState.value)
        assertNull("not probed", audio.microphoneMuteSupported.value)
    }

    // --- buttons in Home Assistant ---

    @Test
    fun `the buttons card is hidden unless the Home Assistant transport has a control that uses it`() = runTest {
        val vm = viewModel()

        settings.transportState.value = Transport.HOME_ASSISTANT
        settings.controlsState.value = setOf(CONTROL_VOLUME)
        runCurrent()
        assertNull("no find my phone or locate control is on", vm.uiState.value.buttons)

        settings.controlsState.value = setOf(EntityCatalog.CONTROL_FIND_PHONE)
        runCurrent()
        assertEquals(ButtonsCard(), vm.uiState.value.buttons)

        settings.controlsState.value = setOf(EntityCatalog.CONTROL_LOCATE)
        runCurrent()
        assertEquals(ButtonsCard(), vm.uiState.value.buttons)

        settings.transportState.value = Transport.MQTT
        runCurrent()
        assertNull("MQTT has real entities, so it needs no buttons", vm.uiState.value.buttons)

        settings.transportState.value = Transport.WEBHOOK
        runCurrent()
        assertNull(vm.uiState.value.buttons)
    }

    @Test
    fun `adding the buttons shows progress, then what was added`() = runTest {
        settings.transportState.value = Transport.HOME_ASSISTANT
        settings.controlsState.value = setOf(EntityCatalog.CONTROL_FIND_PHONE)
        val vm = viewModel()

        vm.onAddButtons()
        runCurrent()
        assertEquals(ButtonsCard(busy = true), vm.uiState.value.buttons)

        installer.answer.complete(ControlButtonsResult.Done(created = 3, alreadyThere = 0))
        runCurrent()
        assertEquals(
            ButtonsCard(message = "Added 3 buttons to the phone's device in Home Assistant."),
            vm.uiState.value.buttons,
        )
    }

    @Test
    fun `a second tap while the buttons are being added does nothing`() = runTest {
        settings.transportState.value = Transport.HOME_ASSISTANT
        settings.controlsState.value = setOf(EntityCatalog.CONTROL_FIND_PHONE)
        val vm = viewModel()

        vm.onAddButtons()
        vm.onAddButtons()
        runCurrent()

        assertEquals(1, installer.calls)
    }

    @Test
    fun `a problem is shown as one, and the button can be tried again`() = runTest {
        settings.transportState.value = Transport.HOME_ASSISTANT
        settings.controlsState.value = setOf(EntityCatalog.CONTROL_LOCATE)
        installer.answer.complete(ControlButtonsResult.NotAllowed)
        val vm = viewModel()

        vm.onAddButtons()
        runCurrent()
        val card = vm.uiState.value.buttons!!
        assertTrue(card.failed)
        assertTrue(card.message!!.contains("administrator"))
        assertFalse(card.busy)

        installer.answer = CompletableDeferred<ControlButtonsResult>(ControlButtonsResult.Done(0, 1))
        vm.onAddButtons()
        runCurrent()
        assertEquals(2, installer.calls)
        assertFalse(vm.uiState.value.buttons!!.failed)
    }
}
