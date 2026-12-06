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

/**
 * This install's registration with Home Assistant's mobile app integration. The
 * webhook id acts as a password for posting sensor data, so it is kept secret.
 *
 * @property url the instance URL it was registered against; a different URL means a different
 * Home Assistant, so the app registers again.
 * @property webhookId the registration's webhook id.
 * @property cloudhookUrl Home Assistant Cloud's public URL for the webhook, when the instance
 * has one, used if the instance URL cannot be reached.
 */
data class HomeAssistantRegistration(val url: String, val webhookId: String, val cloudhookUrl: String? = null) {
    override fun toString(): String = "HomeAssistantRegistration(url=$url, webhookId=***)"
}
