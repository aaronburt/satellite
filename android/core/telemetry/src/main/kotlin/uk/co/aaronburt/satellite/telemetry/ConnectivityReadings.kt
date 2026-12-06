package uk.co.aaronburt.satellite.telemetry

/**
 * Decides the published value of the permission-dependent network sensors.
 *
 * These sensors are always published so Home Assistant never keeps a stale
 * retained value: a real reading, or one of the placeholder states below that
 * say *why* there is no reading.
 *
 * The placeholders deliberately avoid the words `unavailable` and `unknown`:
 * Home Assistant reserves both as entity states, so publishing them would grey
 * the entity out and hide the reason.
 */
object ConnectivityReadings {

    /** Not on Wi-Fi (mobile data, ethernet, or offline). */
    const val DISCONNECTED = "disconnected"

    /** The user has not granted (or has revoked) the permission this reading needs. */
    const val PERMISSION_DENIED = "permission_denied"

    /** Permission is granted but the device's Location switch is off, which hides the Wi-Fi name. */
    const val LOCATION_OFF = "location_off"

    /** Precise location is granted but Android hides the Wi-Fi name until "Allow all the time" is too. */
    const val BACKGROUND_LOCATION_NEEDED = "background_location_needed"

    /** Permission is granted but Android or the OEM hid the value (or there is no SIM). */
    const val NOT_AVAILABLE = "not_available"

    private val placeholders = setOf(
        DISCONNECTED,
        PERMISSION_DENIED,
        LOCATION_OFF,
        BACKGROUND_LOCATION_NEEDED,
        NOT_AVAILABLE,
    )

    /** True when [value] is one of the placeholder states rather than a real reading. */
    fun isPlaceholder(value: String?): Boolean = value == null || value in placeholders

    /**
     * The Wi-Fi network name. Checks the active network first, because
     * WifiManager keeps reporting the last SSID for a while after Wi-Fi drops.
     *
     * Android only hands the SSID to an app that holds precise location, with the
     * device's Location switch on, and that is either on screen or holds
     * background location. When it still comes back redacted the likely cause is
     * reported rather than a bare "unavailable".
     *
     * @param permitted precise location is granted.
     * @param locationEnabled the device's Location switch is on.
     * @param backgroundAllowed background location is granted, or not needed on this Android version.
     */
    fun wifiSsid(
        onWifi: Boolean,
        permitted: Boolean,
        locationEnabled: Boolean,
        backgroundAllowed: Boolean,
        rawSsid: String?
    ): String = when {
        !onWifi -> DISCONNECTED
        !permitted -> PERMISSION_DENIED
        !locationEnabled -> LOCATION_OFF
        else -> cleanSsid(rawSsid) ?: if (backgroundAllowed) NOT_AVAILABLE else BACKGROUND_LOCATION_NEEDED
    }

    /** The mobile carrier name. */
    fun carrier(permitted: Boolean, operatorName: String?): String = when {
        !permitted -> PERMISSION_DENIED
        operatorName.isNullOrBlank() -> NOT_AVAILABLE
        else -> operatorName
    }

    /**
     * Strips Android's quotes (some versions and Robolectric quote twice) and
     * drops the redacted "<unknown ssid>" value.
     */
    internal fun cleanSsid(raw: String?): String? {
        var ssid = raw?.trim() ?: return null
        while (ssid.length >= 2 && ssid.startsWith('"') && ssid.endsWith('"')) {
            ssid = ssid.substring(1, ssid.length - 1)
        }
        return ssid.takeUnless { it.isBlank() || it == UNKNOWN_SSID }
    }

    private const val UNKNOWN_SSID = "<unknown ssid>"
}
