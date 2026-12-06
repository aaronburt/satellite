package uk.co.aaronburt.satellite.model

/**
 * Direct Home Assistant connection.
 *
 * @property url base URL of the instance, e.g. `https://homeassistant.local:8123`.
 * A trailing slash or `/api` suffix is tolerated.
 * @property accessToken long-lived access token created on the Home Assistant
 * profile page. Sent as `Authorization: Bearer <token>`.
 */
data class HomeAssistantSettings(val url: String, val accessToken: String) {
    // Keep the token out of logs and crash reports.
    override fun toString(): String = "HomeAssistantSettings(url=$url, accessToken=***)"
}
