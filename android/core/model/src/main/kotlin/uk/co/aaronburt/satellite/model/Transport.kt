package uk.co.aaronburt.satellite.model

/**
 * How the app delivers state to the outside world.
 *
 * - [MQTT]: publish discovery + state to an MQTT broker (Home Assistant native).
 * - [WEBHOOK]: HTTP POST a JSON snapshot to a URL (e.g. a Home Assistant
 *   webhook trigger, or any custom endpoint).
 * - [HOME_ASSISTANT]: register with Home Assistant's mobile app integration, using a
 *   long-lived access token once, and report sensors to the device it creates. No
 *   broker and no webhook automation needed.
 */
enum class Transport {
    MQTT,
    WEBHOOK,
    HOME_ASSISTANT
}
