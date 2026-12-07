package uk.co.aaronburt.satellite.discovery

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.discovery.HomeAssistantMobileApp.UpdateOutcome
import uk.co.aaronburt.satellite.model.LocationFix
import uk.co.aaronburt.satellite.model.UnlockFailure

class HomeAssistantMobileAppTest {

    private val info = HomeAssistantMobileApp.DeviceInfo(
        deviceId = "abcd1234",
        deviceName = "Pixel 8",
        appVersion = "0.52",
        manufacturer = "Google",
        model = "Pixel 8",
        osVersion = "15",
    )

    private fun spec(key: String) = EntityCatalog.all.single { it.key == key }

    private fun readings(vararg pairs: Pair<String, String>) =
        HomeAssistantMobileApp.readings(EntityCatalog.all, pairs.toMap())

    private fun registerBody(key: String, value: String) = JSONObject(
        HomeAssistantMobileApp.registerSensorBody(HomeAssistantMobileApp.Reading(spec(key), value)),
    )

    // --- addresses ---

    @Test
    fun `addresses tolerate trailing slashes and a pasted api suffix`() {
        for (base in listOf("https://ha.local:8123", "https://ha.local:8123/", " https://ha.local:8123/api ")) {
            assertEquals(
                "https://ha.local:8123/api/mobile_app/registrations",
                HomeAssistantMobileApp.registrationsUrl(base),
            )
            assertEquals("https://ha.local:8123/api/webhook/abc", HomeAssistantMobileApp.webhookUrl(base, "abc"))
        }
    }

    @Test
    fun `a reverse proxy path prefix is kept`() {
        assertEquals(
            "https://example.com/ha/api/webhook/abc",
            HomeAssistantMobileApp.webhookUrl("https://example.com/ha/", "abc"),
        )
    }

    // --- registration ---

    @Test
    fun `the registration identifies the app and the phone and asks for no encryption`() {
        val body = JSONObject(HomeAssistantMobileApp.registrationBody(info))

        assertEquals("abcd1234", body.getString("device_id"))
        assertEquals("uk.co.aaronburt.satellite", body.getString("app_id"))
        assertEquals("Satellite", body.getString("app_name"))
        assertEquals("0.52", body.getString("app_version"))
        assertEquals("Pixel 8", body.getString("device_name"))
        assertEquals("Google", body.getString("manufacturer"))
        assertEquals("Android", body.getString("os_name"))
        assertEquals("15", body.getString("os_version"))
        assertFalse(body.getBoolean("supports_encryption"))
    }

    @Test
    fun `a registration reply gives the webhook id and an optional cloudhook`() {
        val plain = HomeAssistantMobileApp.parseRegistration("""{"webhook_id":"abc123"}""")!!
        assertEquals("abc123", plain.webhookId)
        assertNull(plain.cloudhookUrl)

        val cloud = HomeAssistantMobileApp.parseRegistration(
            """{"webhook_id":"abc123","cloudhook_url":"https://hooks.nabu.casa/xyz","remote_ui_url":"https://x"}""",
        )!!
        assertEquals("https://hooks.nabu.casa/xyz", cloud.cloudhookUrl)
    }

    @Test
    fun `a reply without a webhook id is not a registration`() {
        assertNull(HomeAssistantMobileApp.parseRegistration(""))
        assertNull(HomeAssistantMobileApp.parseRegistration("not json"))
        assertNull(HomeAssistantMobileApp.parseRegistration("""{"webhook_id":""}"""))
        assertNull(HomeAssistantMobileApp.parseRegistration("""{"other":1}"""))
    }

    @Test
    fun `updating the registration only sends what can change`() {
        val body = JSONObject(HomeAssistantMobileApp.updateRegistrationBody(info))

        assertEquals("update_registration", body.getString("type"))
        val data = body.getJSONObject("data")
        assertEquals("Pixel 8", data.getString("device_name"))
        assertEquals("0.52", data.getString("app_version"))
        assertFalse("the device id is what ties entities to the device", data.has("device_id"))
    }

    // --- registering sensors ---

    @Test
    fun `a registered sensor carries a stable unique id, its unit, device class and current state`() {
        val body = registerBody("battery", "87")

        assertEquals("register_sensor", body.getString("type"))
        val data = body.getJSONObject("data")
        assertEquals("sensor", data.getString("type"))
        assertEquals("battery", data.getString("unique_id"))
        assertEquals("Battery", data.getString("name"))
        assertEquals(87, data.getInt("state"))
        assertEquals("%", data.getString("unit_of_measurement"))
        assertEquals("battery", data.getString("device_class"))
        assertEquals("measurement", data.getString("state_class"))
        assertEquals("mdi:battery", data.getString("icon"))
    }

    @Test
    fun `storage is registered in gigabytes and sent as a number`() {
        val data = registerBody("storage_free", "181.39").getJSONObject("data")

        assertEquals("GB", data.getString("unit_of_measurement"))
        assertEquals("data_size", data.getString("device_class"))
        assertEquals(181.39, data.getDouble("state"), 0.0)
    }

    @Test
    fun `last boot is registered as a timestamp and sent as text`() {
        val data = registerBody("last_boot", "2026-12-04T08:12:31Z").getJSONObject("data")

        assertEquals("timestamp", data.getString("device_class"))
        assertEquals("2026-12-04T08:12:31Z", data.getString("state"))
        assertFalse(data.has("unit_of_measurement"))
        assertFalse(data.has("state_class"))
    }

    @Test
    fun `the name is just the entity's, because Home Assistant prefixes the device name`() {
        assertEquals("Battery", registerBody("battery", "87").getJSONObject("data").getString("name"))
    }

    @Test
    fun `unique ids are the entity keys and never repeat`() {
        val ids = EntityCatalog.all.filter(HomeAssistantMobileApp::supports).map(HomeAssistantMobileApp::uniqueId)

        assertEquals(ids.toSet().size, ids.size)
        assertTrue("battery" in ids)
    }

    @Test
    fun `enum sensors are registered as plain text because options cannot be declared`() {
        val data = registerBody("charger_type", "usb").getJSONObject("data")

        assertEquals("usb", data.getString("state"))
        assertFalse(data.has("device_class"))
    }

    @Test
    fun `binary sensors report real booleans`() {
        assertTrue(registerBody("charging", "ON").getJSONObject("data").getBoolean("state"))
        assertFalse(registerBody("charging", "off").getJSONObject("data").getBoolean("state"))
        assertEquals("binary_sensor", registerBody("charging", "ON").getJSONObject("data").getString("type"))
    }

    @Test
    fun `numbers with a unit are sent as numbers and other text as text`() {
        assertEquals(36.6, registerBody("battery_temperature", "36.6").getJSONObject("data").getDouble("state"), 0.0)
        assertEquals(
            "not a number",
            registerBody("battery_temperature", "not a number").getJSONObject("data").getString("state"),
        )
    }

    @Test
    fun `an over-long state is cut to Home Assistant's 255 character limit`() {
        val state = registerBody("wifi_ssid", "x".repeat(400)).getJSONObject("data").getString("state")

        assertEquals(255, state.length)
    }

    @Test
    fun `an entity category is passed on so diagnostics stay off the main dashboard`() {
        val diagnostic = EntityCatalog.all.first { HomeAssistantMobileApp.supports(it) && it.entityCategory != null }
        val data = JSONObject(
            HomeAssistantMobileApp.registerSensorBody(HomeAssistantMobileApp.Reading(diagnostic, "1")),
        ).getJSONObject("data")

        assertEquals(diagnostic.entityCategory, data.getString("entity_category"))
    }

    // --- updating states ---

    @Test
    fun `all states go in one request, by unique id`() {
        val body = JSONObject(
            HomeAssistantMobileApp.updateStatesBody(readings("battery" to "50", "charging" to "ON")),
        )

        assertEquals("update_sensor_states", body.getString("type"))
        val data: JSONArray = body.getJSONArray("data")
        val byId = (0 until data.length()).associate {
            data.getJSONObject(it).getString("unique_id") to
                data.getJSONObject(it)
        }
        assertEquals(setOf("battery", "charging"), byId.keys)
        assertEquals(50, byId.getValue("battery").getInt("state"))
        assertEquals("sensor", byId.getValue("battery").getString("type"))
        assertTrue(byId.getValue("charging").getBoolean("state"))
    }

    @Test
    fun `entities without a reading, or with no usable state, are skipped`() {
        val list = readings("battery" to "50", "charging" to "unknown")

        assertEquals(listOf("battery"), list.map { it.spec.key })
    }

    @Test
    fun `controls and update entities are never reported`() {
        val everything = EntityCatalog.all.associate { it.key to "1" }
        val keys = HomeAssistantMobileApp.readings(EntityCatalog.all, everything).map { it.spec }

        assertTrue(keys.none { it.isControl })
        assertTrue(keys.none { it.platform == "update" || it.platform == "number" || it.platform == "switch" })
        assertTrue(keys.isNotEmpty())
    }

    // --- replies to updates ---

    @Test
    fun `a reply with only successes is accepted`() {
        assertEquals(
            UpdateOutcome.Accepted,
            HomeAssistantMobileApp.parseUpdate("""{"battery":{"success":true},"charging":{"success":true}}"""),
        )
        assertEquals(UpdateOutcome.Accepted, HomeAssistantMobileApp.parseUpdate("{}"))
    }

    @Test
    fun `entities Home Assistant does not know yet are reported so they can be registered`() {
        val outcome = HomeAssistantMobileApp.parseUpdate(
            """{"battery":{"success":true},""" +
                """"wifi_ssid":{"success":false,"error":{"code":"not_registered","message":"x"}}}""",
        )

        assertEquals(UpdateOutcome.Partial(notRegistered = setOf("wifi_ssid"), rejected = emptySet()), outcome)
    }

    @Test
    fun `an entity refused for another reason is rejected, not re-registered`() {
        val outcome = HomeAssistantMobileApp.parseUpdate(
            """{"battery":{"success":false,"error":{"code":"invalid_format","message":"x"}}}""",
        )

        assertEquals(UpdateOutcome.Partial(notRegistered = emptySet(), rejected = setOf("battery")), outcome)
    }

    @Test
    fun `an empty or unreadable reply means the registration is gone`() {
        assertEquals(UpdateOutcome.RegistrationGone, HomeAssistantMobileApp.parseUpdate(""))
        assertEquals(UpdateOutcome.RegistrationGone, HomeAssistantMobileApp.parseUpdate("  "))
        assertEquals(UpdateOutcome.RegistrationGone, HomeAssistantMobileApp.parseUpdate("<html>"))
    }

    // --- find my phone ---

    private fun fix(
        accuracy: Float? = 12.4f,
        altitude: Double? = null,
        vertical: Float? = null,
        speed: Float? = null,
        bearing: Float? = null
    ) = LocationFix(
        latitude = 51.5007,
        longitude = -0.1246,
        accuracyMeters = accuracy,
        altitudeMeters = altitude,
        verticalAccuracyMeters = vertical,
        speedMetersPerSecond = speed,
        bearingDegrees = bearing,
        timeMillis = 1_700_000_000_000,
        provider = "gps",
    )

    @Test
    fun `the registration and its update tell Home Assistant this phone listens for pushed commands`() {
        val registration = JSONObject(HomeAssistantMobileApp.registrationBody(info))
        val update = JSONObject(HomeAssistantMobileApp.updateRegistrationBody(info)).getJSONObject("data")

        assertTrue(registration.getJSONObject("app_data").getBoolean("push_websocket_channel"))
        assertTrue(
            "a registration made before local push existed learns about it on its next update",
            update.getJSONObject("app_data").getBoolean("push_websocket_channel"),
        )
    }

    @Test
    fun `a location update carries the position as a gps pair with its accuracy`() {
        val body = JSONObject(HomeAssistantMobileApp.updateLocationBody(fix()))

        assertEquals("update_location", body.getString("type"))
        val data = body.getJSONObject("data")
        assertEquals(51.5007, data.getJSONArray("gps").getDouble(0), 0.0)
        assertEquals(-0.1246, data.getJSONArray("gps").getDouble(1), 0.0)
        assertEquals(12.4, data.getDouble("gps_accuracy"), 0.001)
    }

    @Test
    fun `readings the provider did not give are left out, not reported as zero`() {
        val data = JSONObject(HomeAssistantMobileApp.updateLocationBody(fix())).getJSONObject("data")

        listOf("altitude", "speed", "course", "vertical_accuracy").forEach { assertFalse(it, data.has(it)) }
    }

    @Test
    fun `speed, course and vertical accuracy are whole numbers, as Home Assistant requires`() {
        val data = JSONObject(
            HomeAssistantMobileApp.updateLocationBody(
                fix(altitude = 35.5, vertical = 3.6f, speed = 1.6f, bearing = 270.4f),
            ),
        ).getJSONObject("data")

        assertEquals(35.5, data.getDouble("altitude"), 0.0)
        assertEquals(4, data.get("vertical_accuracy"))
        assertEquals(2, data.get("speed"))
        assertEquals(270, data.get("course"))
    }

    @Test
    fun `negative readings, which Home Assistant refuses, are dropped`() {
        val data = JSONObject(
            HomeAssistantMobileApp.updateLocationBody(fix(speed = -1f, bearing = -1f, vertical = -1f)),
        ).getJSONObject("data")

        listOf("speed", "course", "vertical_accuracy").forEach { assertFalse(it, data.has(it)) }
    }

    @Test
    fun `a fix with no accuracy is reported as very inaccurate, never as perfect`() {
        val data = JSONObject(HomeAssistantMobileApp.updateLocationBody(fix(accuracy = null))).getJSONObject("data")

        assertTrue(data.getDouble("gps_accuracy") >= 10_000)
    }

    @Test
    fun `a failed location is an event an automation can trigger on`() {
        val body = JSONObject(HomeAssistantMobileApp.locateFailedEventBody(info, "permission_denied"))

        assertEquals("fire_event", body.getString("type"))
        val data = body.getJSONObject("data")
        assertEquals("satellite_locate_failed", data.getString("event_type"))
        assertEquals("permission_denied", data.getJSONObject("event_data").getString("reason"))
        assertEquals("abcd1234", data.getJSONObject("event_data").getString("device_id"))
    }

    @Test
    fun `a lock that could not happen is an event an automation can trigger on`() {
        val body = JSONObject(HomeAssistantMobileApp.lockFailedEventBody(info, "not_admin"))

        assertEquals("fire_event", body.getString("type"))
        val data = body.getJSONObject("data")
        assertEquals("satellite_lock_failed", data.getString("event_type"))
        assertEquals("not_admin", data.getJSONObject("event_data").getString("reason"))
        assertEquals("abcd1234", data.getJSONObject("event_data").getString("device_id"))
    }

    @Test
    fun `a wrong unlock attempt is an event carrying the count and the time`() {
        val body = JSONObject(HomeAssistantMobileApp.unlockFailedEventBody(info, UnlockFailure(4, 1_792_800_000_000L)))

        assertEquals("fire_event", body.getString("type"))
        val data = body.getJSONObject("data")
        assertEquals("satellite_unlock_failed", data.getString("event_type"))
        val eventData = data.getJSONObject("event_data")
        assertEquals(4, eventData.getInt("failed_attempts"))
        assertEquals(1_792_800_000_000L, eventData.getLong("timestamp"))
        assertEquals("abcd1234", eventData.getString("device_id"))
        assertEquals("Pixel 8", eventData.getString("device_name"))
    }

    @Test
    fun `the lock and unlock events are distinct from the locate event`() {
        assertEquals(
            3,
            setOf(
                HomeAssistantMobileApp.LOCATE_FAILED_EVENT,
                HomeAssistantMobileApp.LOCK_FAILED_EVENT,
                HomeAssistantMobileApp.UNLOCK_FAILED_EVENT,
            ).size,
        )
    }
}
