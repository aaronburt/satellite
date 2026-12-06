package uk.co.aaronburt.satellite.discovery

import org.json.JSONObject
import uk.co.aaronburt.satellite.model.LocationFix

/**
 * The position of the phone as MQTT carries it: the JSON object a Home Assistant `device_tracker`
 * reads from its `json_attributes_topic`. `latitude`, `longitude` and `gps_accuracy` are the ones
 * Home Assistant understands; Home Assistant works out the zone itself, so a tracker shows `home`
 * when the phone is at home. The rest stays on the entity as attributes.
 *
 * | field | |
 * | --- | --- |
 * | `latitude`, `longitude` | degrees |
 * | `gps_accuracy` | metres; left out when the provider gave none |
 * | `altitude` | metres |
 * | `speed` | metres per second |
 * | `bearing` | degrees |
 * | `fix_time` | when the position was measured, Unix milliseconds |
 * | `provider` | `gps`, `network`, … |
 */
object LocationPayload {

    fun mqtt(fix: LocationFix): String = JSONObject().apply {
        put("latitude", fix.latitude)
        put("longitude", fix.longitude)
        fix.accuracyMeters?.let { put("gps_accuracy", it.toDouble()) }
        fix.altitudeMeters?.let { put("altitude", it) }
        fix.speedMetersPerSecond?.let { put("speed", it.toDouble()) }
        fix.bearingDegrees?.let { put("bearing", it.toDouble()) }
        put("fix_time", fix.timeMillis)
        put("provider", fix.provider)
    }.toString()
}
