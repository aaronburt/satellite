package uk.co.aaronburt.satellite.discovery

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.model.CallLogSummary
import uk.co.aaronburt.satellite.model.CallType
import uk.co.aaronburt.satellite.model.LocateResult
import uk.co.aaronburt.satellite.model.LockResult

class DiscoveryPayloadBuilderTest {

    private val payload = DiscoveryPayloadBuilder.build(
        deviceId = "abcd1234",
        deviceName = "Satellite-1A2B",
        manufacturer = "Google",
        model = "Pixel 8",
        appVersion = "0.1.0",
        androidVersion = "16",
    )

    private val json = JSONObject(payload)

    @Test
    fun `writes topics out in full, without the root abbreviation Home Assistant rejects`() {
        assertFalse(json.has("~"))
        assertEquals("satellite/abcd1234/availability", json.getString("availability_topic"))
        assertFalse("no abbreviated topics", payload.contains("\"~/"))
    }

    @Test
    fun `includes required device and origin blocks`() {
        val device = json.getJSONObject("device")
        assertEquals("Satellite-1A2B", device.getString("name"))
        assertEquals("Google", device.getString("manufacturer"))
        assertEquals("Pixel 8", device.getString("model"))
        assertEquals("satellite_android_abcd1234", device.getJSONArray("identifiers").getString(0))

        assertEquals("Satellite", json.getJSONObject("origin").getString("name"))
    }

    @Test
    fun `emits every catalog entity as a component`() {
        val components = json.getJSONObject("components")
        assertEquals(EntityCatalog.entities.size, components.length())

        EntityCatalog.entities.forEach { spec ->
            val component = components.getJSONObject(spec.key)
            assertEquals(spec.platform, component.getString("platform"))
            assertEquals("abcd1234_${spec.key}", component.getString("unique_id"))
            assertEquals("satellite/abcd1234/state/${spec.key}", component.getString("state_topic"))
        }
    }

    @Test
    fun `enum entities carry their options`() {
        val chargerType = json.getJSONObject("components").getJSONObject("charger_type")
        assertEquals("enum", chargerType.getString("device_class"))
        assertTrue(chargerType.getJSONArray("options").length() > 0)
    }

    @Test
    fun `controls are not exposed by default`() {
        val components = json.getJSONObject("components")
        EntityCatalog.controlEntities.forEach { spec ->
            assertTrue(
                "expected ${spec.key} to be hidden by default",
                !components.has(spec.key),
            )
        }
    }

    @Test
    fun `enabled control carries its command topic and range`() {
        val payload = DiscoveryPayloadBuilder.build(
            deviceId = "abcd1234",
            deviceName = "Satellite-1A2B",
            manufacturer = "Google",
            model = "Pixel 8",
            appVersion = "0.1.0",
            androidVersion = "16",
            enabledControls = setOf("volume_media", "mic_muted"),
        )
        val components = JSONObject(payload).getJSONObject("components")

        val volume = components.getJSONObject("volume_media")
        assertEquals("number", volume.getString("platform"))
        assertEquals("satellite/abcd1234/cmd/volume", volume.getString("command_topic"))
        assertEquals("satellite/abcd1234/state/volume_media", volume.getString("state_topic"))
        assertEquals(0, volume.getInt("min"))
        assertEquals(100, volume.getInt("max"))

        val mic = components.getJSONObject("mic_muted")
        assertEquals("switch", mic.getString("platform"))
        assertEquals("satellite/abcd1234/cmd/mute", mic.getString("command_topic"))
    }

    @Test
    fun `disabled control can be removed with a platform-only stub`() {
        val payload = DiscoveryPayloadBuilder.build(
            deviceId = "abcd1234",
            deviceName = "Satellite-1A2B",
            manufacturer = "Google",
            model = "Pixel 8",
            appVersion = "0.1.0",
            androidVersion = "16",
            stubControls = setOf("mic_muted"),
        )
        val components = JSONObject(payload).getJSONObject("components")

        val stub = components.getJSONObject("mic_muted")
        assertEquals("switch", stub.getString("platform"))
        assertEquals(1, stub.length())
    }

    @Test
    fun `a retired sensor is stubbed so Home Assistant removes it`() {
        val payload = DiscoveryPayloadBuilder.build(
            deviceId = "abcd1234",
            deviceName = "Satellite-1A2B",
            manufacturer = "Google",
            model = "Pixel 8",
            appVersion = "0.1.0",
            androidVersion = "16",
            stubControls = EntityCatalog.retiredSensorKeys,
        )
        val components = JSONObject(payload).getJSONObject("components")

        val stub = components.getJSONObject("uptime")
        assertEquals("sensor", stub.getString("platform"))
        assertEquals(1, stub.length())
        assertTrue(components.has("last_boot"))
    }

    @Test
    fun `storage is published in gigabytes and last boot as a timestamp`() {
        val components = json.getJSONObject("components")

        val storage = components.getJSONObject("storage_free")
        assertEquals("data_size", storage.getString("device_class"))
        assertEquals("GB", storage.getString("unit_of_measurement"))
        assertEquals("measurement", storage.getString("state_class"))

        val boot = components.getJSONObject("last_boot")
        assertEquals("timestamp", boot.getString("device_class"))
        assertFalse(boot.has("unit_of_measurement"))
        assertFalse(boot.has("state_class"))
        assertFalse(components.has("uptime"))
    }

    private fun build(enabled: Set<String> = emptySet(), stubs: Set<String> = emptySet()) = JSONObject(
        DiscoveryPayloadBuilder.build(
            deviceId = "abcd1234",
            deviceName = "Satellite-1A2B",
            manufacturer = "Google",
            model = "Pixel",
            appVersion = "1.0",
            androidVersion = "15",
            enabledControls = enabled,
            stubControls = stubs,
        ),
    ).getJSONObject("components")

    @Test
    fun `refresh button has a command topic and no state topic`() {
        val button = build(setOf(EntityCatalog.CONTROL_REFRESH)).getJSONObject(EntityCatalog.CONTROL_REFRESH)

        assertEquals("button", button.getString("platform"))
        assertEquals("satellite/abcd1234/cmd/refresh", button.getString("command_topic"))
        assertFalse("Home Assistant rejects a state topic on a button", button.has("state_topic"))
    }

    @Test
    fun `refresh result sensor appears and disappears with the refresh button`() {
        val enabled = build(setOf(EntityCatalog.CONTROL_REFRESH))
        val result = enabled.getJSONObject(EntityCatalog.REFRESH_RESULT)
        assertEquals("satellite/abcd1234/state/refresh_result", result.getString("state_topic"))
        assertEquals(EntityCatalog.refreshOutcomes.size, result.getJSONArray("options").length())

        val disabled = build()
        assertFalse(disabled.has(EntityCatalog.CONTROL_REFRESH))
        assertFalse(disabled.has(EntityCatalog.REFRESH_RESULT))
    }

    @Test
    fun `refresh entities can be removed with platform-only stubs`() {
        val components = build(
            stubs = setOf(EntityCatalog.CONTROL_REFRESH, EntityCatalog.REFRESH_RESULT),
        )

        assertEquals(1, components.getJSONObject(EntityCatalog.CONTROL_REFRESH).length())
        assertEquals(1, components.getJSONObject(EntityCatalog.REFRESH_RESULT).length())
    }

    // --- find my phone ---

    private fun componentsWith(vararg controls: String) = JSONObject(
        DiscoveryPayloadBuilder.build(
            deviceId = "abcd1234",
            deviceName = "Satellite-1A2B",
            manufacturer = "Google",
            model = "Pixel 8",
            appVersion = "0.1.0",
            androidVersion = "16",
            enabledControls = controls.toSet(),
        ),
    ).getJSONObject("components")

    @Test
    fun `find my phone and locate phone are not exposed until enabled`() {
        val components = json.getJSONObject("components")

        listOf(
            EntityCatalog.CONTROL_FIND_PHONE,
            EntityCatalog.CONTROL_LOCATE,
            EntityCatalog.LOCATION,
            EntityCatalog.LOCATE_RESULT,
        ).forEach { assertFalse("$it must be opt-in", components.has(it)) }
    }

    @Test
    fun `find my phone is a switch with a state topic and a ring command topic`() {
        val ring = componentsWith(EntityCatalog.CONTROL_FIND_PHONE).getJSONObject(EntityCatalog.CONTROL_FIND_PHONE)

        assertEquals("switch", ring.getString("platform"))
        assertEquals("satellite/abcd1234/cmd/ring", ring.getString("command_topic"))
        assertEquals("satellite/abcd1234/state/find_phone", ring.getString("state_topic"))
    }

    @Test
    fun `locate phone is a button, which must not have a state topic`() {
        val components = componentsWith(EntityCatalog.CONTROL_LOCATE)
        val button = components.getJSONObject(EntityCatalog.CONTROL_LOCATE)

        assertEquals("button", button.getString("platform"))
        assertEquals("satellite/abcd1234/cmd/locate", button.getString("command_topic"))
        assertFalse(button.has("state_topic"))
    }

    @Test
    fun `locate phone brings a tracker that reads its position from json attributes and no state topic`() {
        val components = componentsWith(EntityCatalog.CONTROL_LOCATE)
        val tracker = components.getJSONObject(EntityCatalog.LOCATION)

        assertEquals("device_tracker", tracker.getString("platform"))
        assertEquals("satellite/abcd1234/state/location", tracker.getString("json_attributes_topic"))
        assertFalse("the state topic is deprecated for trackers", tracker.has("state_topic"))
        assertEquals("abcd1234_location", tracker.getString("unique_id"))
    }

    @Test
    fun `the locate result sensor lists exactly the outcomes the app can report`() {
        val sensor = componentsWith(EntityCatalog.CONTROL_LOCATE).getJSONObject(EntityCatalog.LOCATE_RESULT)

        val options = List(sensor.getJSONArray("options").length()) { sensor.getJSONArray("options").getString(it) }
        assertEquals(LocateResult.wireValues, options)
        assertEquals("enum", sensor.getString("device_class"))
    }

    @Test
    fun `the tracker and result sensor follow the locate control, not the ring switch`() {
        val ringOnly = componentsWith(EntityCatalog.CONTROL_FIND_PHONE)

        assertFalse(ringOnly.has(EntityCatalog.LOCATION))
        assertFalse(ringOnly.has(EntityCatalog.LOCATE_RESULT))
        assertFalse(ringOnly.has(EntityCatalog.CONTROL_LOCATE))
    }

    @Test
    fun `lock phone is not exposed until enabled, and brings nothing with it before then`() {
        listOf(EntityCatalog.CONTROL_LOCK_PHONE, EntityCatalog.LOCK_RESULT).forEach {
            assertFalse("$it must be opt-in", json.getJSONObject("components").has(it))
        }
    }

    @Test
    fun `lock phone is a button with a lock command topic and no state topic`() {
        val button = componentsWith(EntityCatalog.CONTROL_LOCK_PHONE).getJSONObject(EntityCatalog.CONTROL_LOCK_PHONE)

        assertEquals("button", button.getString("platform"))
        assertEquals("satellite/abcd1234/cmd/lock", button.getString("command_topic"))
        assertFalse(button.has("state_topic"))
    }

    @Test
    fun `the lock result sensor lists exactly the outcomes the app can report and follows the lock control`() {
        val components = componentsWith(EntityCatalog.CONTROL_LOCK_PHONE)
        val sensor = components.getJSONObject(EntityCatalog.LOCK_RESULT)

        val options = List(sensor.getJSONArray("options").length()) { sensor.getJSONArray("options").getString(it) }
        assertEquals(LockResult.wireValues, options)
        assertFalse(componentsWith(EntityCatalog.CONTROL_LOCATE).has(EntityCatalog.LOCK_RESULT))
    }

    @Test
    fun `the call log sensors are not exposed until the user switches call reporting on`() {
        listOf(CallLogSummary.KEY_MISSED_CALLS, CallLogSummary.KEY_LAST_CALL).forEach {
            assertFalse("$it must be opt-in", json.getJSONObject("components").has(it))
        }
        assertFalse(
            "the switch itself is not an entity",
            componentsWith(EntityCatalog.FEATURE_CALL_LOG).has("call_log")
        )
    }

    @Test
    fun `switching call reporting on brings the missed count and the last call sensors`() {
        val components = componentsWith(EntityCatalog.FEATURE_CALL_LOG)

        val missed = components.getJSONObject(CallLogSummary.KEY_MISSED_CALLS)
        assertEquals("sensor", missed.getString("platform"))
        assertEquals("abcd1234_missed_calls", missed.getString("unique_id"))
        assertEquals("satellite/abcd1234/state/missed_calls", missed.getString("state_topic"))
        assertFalse("a count has no unit", missed.has("unit_of_measurement"))

        val last = components.getJSONObject(CallLogSummary.KEY_LAST_CALL)
        assertEquals("enum", last.getString("device_class"))
        val options = List(last.getJSONArray("options").length()) { last.getJSONArray("options").getString(it) }
        assertEquals(CallType.wireValues + CallLogSummary.NONE, options)
    }

    @Test
    fun `call sensors follow the call switch only, not a control`() {
        val others = componentsWith(EntityCatalog.CONTROL_FIND_PHONE, EntityCatalog.CONTROL_LOCK_PHONE)

        assertFalse(others.has(CallLogSummary.KEY_MISSED_CALLS))
        assertFalse(others.has(CallLogSummary.KEY_LAST_CALL))
    }

    @Test
    fun `the call log sensors are reported to the mobile app integration like any other sensor`() {
        val keys = EntityCatalog.activeKeys(setOf(EntityCatalog.FEATURE_CALL_LOG))
        val reported = HomeAssistantMobileApp.readings(
            EntityCatalog.all.filter { EntityCatalog.isExposed(it, setOf(EntityCatalog.FEATURE_CALL_LOG)) },
            CallLogSummary(2, CallType.MISSED).states(),
        ).map { it.spec.key }

        assertEquals(setOf("missed_calls", "last_call"), reported.toSet())
        assertTrue(keys.containsAll(reported))
    }

    @Test
    fun `an entity published as json attributes is never given a state topic`() {
        EntityCatalog.all.filter { it.jsonAttributes }.forEach { spec ->
            val component = componentsWith(spec.requires!!).getJSONObject(spec.key)
            assertFalse(component.has("state_topic"))
            assertTrue(component.has("json_attributes_topic"))
        }
    }
}
