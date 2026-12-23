# MQTT and webhook reference

Both apps use MQTT 5 clients. Configure them and Home Assistant to use the same
broker, with discovery enabled in Home Assistant. The topic layouts differ by
app; the tables below describe the current implementation.

## Windows and Linux

Broker addresses support TCP (`tcp://host:1883`), TLS (`ssl://host:8883`),
WebSocket (`ws://host:1884/mqtt`) and secure WebSocket
(`wss://host:8884/mqtt`). Use the port and WebSocket path configured on your
broker; these examples are not universal defaults. WebSocket URLs without a
port use 80 for `ws` and 443 for `wss`. Include any reverse proxy path and query
parameters in the URL. Both the live client and connection test use the same
transport settings. TLS and secure WebSocket verify certificates by default;
a private certificate authority is either trusted by the operating system or
added with the [mutual TLS](#mutual-tls-windows-and-linux) CA file.
Username and password settings apply to MQTT authentication for all transports.

`<base>` is `<topic_prefix>/<node_id>`. The default prefix is `satellite`; the
default node ID comes from the lowercased hostname with spaces replaced by `-`.

| Purpose | Topic | QoS | Retained |
| --- | --- | --- | --- |
| Availability / Last Will | `<base>/status` | 1 | Yes |
| JSON telemetry snapshot | `<base>/state` | 0 | No |
| Device commands | `<base>/command` | 1 subscription | Publish commands without retain |
| Device notifications | `<base>/notify` | 1 subscription | Publish notifications without retain |
| Broadcast notifications | `<topic_prefix>/all/notify` | 1 subscription | Publish notifications without retain |
| Screen thumbnail (opt-in, Windows) | `<base>/screen_thumbnail` | 0 | No |
| Selected display thumbnail (opt-in, Windows) | `<base>/screen_thumbnail_display_<number>` | 0 | No |
| Per-entity discovery | `homeassistant/<component>/<node_id>/<unique_id>/config` | 1 | Yes |

Discovery topic node/unique-ID segments are sanitized for Home Assistant.
Discovery is sent when the agent connects. Disabled/unsupported discovery items
are cleared with an empty retained payload. State is published on significant
changes or a heartbeat (default 60 seconds), checked on each collection tick
(default 5 seconds). Availability payloads are `online` and `offline`.

The screen thumbnail payload is raw JPEG bytes (200px by default, at most 400px, on the longest
side, once per telemetry collection tick) for the Home Assistant `image` entity. It is only sent
when `expose.screen_thumbnail` is on, and is off by default.

An empty or omitted `screen_thumbnail_displays` keeps the existing primary
monitor topic and image entity. A selection such as `[1, 2, 3]` instead creates
one `image` entity per display, with unique IDs
`<node_id>_screen_thumbnail_display_1`, etc. Each display publishes its own raw
JPEG to the corresponding numbered topic. Size and hidden-program settings
apply to every selected display. Unselected image discovery entries are cleared
on connection, including after a saved selection changes. A disconnected
selected display keeps its discovery entry but sends no new images until it
reconnects. The agent's device availability remains shared across these images.

Commands accept plain text (`lock`) or JSON (`{"action":"lock"}` or
`{"command":"lock"}`). Canonical actions and their required settings:

| Actions | Setting in `expose` |
| --- | --- |
| `lock` | `remote_lock` |
| `display_sleep` | `display_state` |
| `media_play_pause`, `media_play`, `media_pause`, `media_next`, `media_prev`, `media_stop` | `media_control` |
| `volume_mute`, `volume_up`, `volume_down` | `media_control` |

Notifications require `expose.notifications`. Their payload is:

```json
{
  "title": "Laundry",
  "message": "The washing machine has finished.",
  "url": "https://example.com/dashboard",
  "silent": true
}
```

`message` must be nonempty. `title`, `url`, and `silent` are optional. Omitting the
title uses the hostname (or node ID if the hostname is unavailable).

The runtime routing and discovery definitions are in
[`client.go`](../windows/internal/mqtt/client.go) and
[`discovery.go`](../windows/internal/mqtt/discovery.go).

### iCUE RGB state (Windows x64)

With `expose.icue_rgb` enabled and the optional iCUE SDK installed, desktop state
messages can include:

```json
{
  "rgb": {
    "status": "connected",
    "devices": [
      {
        "id": "sha256-of-sdk-device-id",
        "model": "Keyboard",
        "type": 1,
        "average_rgb": [255, 64, 0],
        "leds": [{"id": 1, "r": 255, "g": 64, "b": 0, "a": 255}]
      }
    ]
  }
}
```

IDs are hashed SDK identifiers, not raw serial numbers. LED IDs and device type
values follow Corsair's SDK. `average_rgb` is the rounded mean of all returned
LED colours, including black LEDs and ignoring alpha. Devices and LEDs are
sorted by ID. A successful connection with no readable RGB devices has an empty
`devices` array. Connection or read failures also have empty arrays; status can
be `connecting`, `sdk_missing`, `icue_unavailable`, `access_denied`,
`disconnected`, `connection_failed`, or `read_failed`. `partial` means only the
successfully read devices are included. Unsupported platforms can report
`unsupported` in local or webhook snapshots if the setting was enabled manually;
MQTT omits RGB when the platform does not support it.

The data uses the existing non-retained state topic and collection interval.
Home Assistant discovers a device-count sensor with `status` and `devices`
attributes for compatibility. Each readable physical RGB device also gets its
own Corsair device with `via_device` pointing to `satellite_<node_id>` and one
read-only **Average colour** sensor. Its state is the average RGB as `#RRGGBB`;
attributes contain the selected device's `id`, `model`, `type`, `average_rgb`,
`leds`, and `led_count`. Individual LEDs are attributes, not separate entities.

Per-device discovery is published at QoS 1 with retain on
`homeassistant/sensor/<sanitized_node_id>_icue_rgb/<sanitized_node_id>_icue_rgb_<device_id>/config`.
The unique ID is `<node_id>_icue_rgb_<device_id>`, and the device identifier is
`satellite_<node_id>_icue_rgb_<device_id>`. The hashed SDK ID, rather than array
position or model name, determines identity. These entries are sent on the first
readable sample and after reconnecting; colour changes only update state.

Each colour sensor requires both agent availability and a readable matching
device in the latest `connected` or `partial` RGB snapshot. Missing devices,
SDK failures, and privacy pause make the sensor unavailable; missing-device
updates clear its colour and LED attributes. Temporary failures keep retained
discovery so reconnecting hardware reuses the entity. When RGB is disabled or
unsupported, Satellite subscribes to its own per-device discovery namespace
and clears retained entries, including those from previous agent runs. Broker
ACLs must allow that subscription and discovery publishing.

RGB is omitted while disabled or privacy-paused. It is also included
in enabled desktop telemetry webhooks and local JSON snapshots. See
[SDK setup](../windows/README.md#icue-rgb).

## Android

`<base>` is `satellite/<device_id>`, where the app persists its generated device
ID. The prefix is fixed in the current Android implementation.

| Purpose | Topic | QoS | Retained / expiry |
| --- | --- | --- | --- |
| Availability / Last Will | `<base>/availability` | 1 | Retained; no message expiry |
| Scalar entity state | `<base>/state/<key>` | 1 | Retained; 1 hour |
| Device commands | `<base>/cmd/<action>` | 1 subscription | Publish commands without retain |
| Device discovery | `homeassistant/device/satellite_<device_id>/config` | 1 | Retained; 7 days |
| Home Assistant birth | `homeassistant/status` | 0 subscription | `online` triggers discovery and state refresh |
| Forwarded notification | `<base>/event/notification` | 1 | Not retained; 5 minute expiry |
| Wrong unlock attempt | `<base>/event/unlock_failed` | 1 | Not retained; 5 minute expiry |

Sensor states are strings such as `87`, `ON`, or `wifi`. Read-only entities are
included by the catalog; controllable entities are added only after opt-in.

| Command suffix | Payload | Required enabled entity |
| --- | --- | --- |
| `volume` | Integer from `0` to `100` | `volume_media` |
| `mute` | `ON` or `OFF` (case-insensitive) | `mic_muted` |
| `refresh` | `PRESS` (case-insensitive) | `refresh_discovery` |
| `ring` | `ON` or `OFF` (case-insensitive) | `find_phone` |
| `locate` | `PRESS` (case-insensitive) | `locate_phone` |
| `lock` | `PRESS` (case-insensitive) | `lock_phone` |

After accepting a command, the app republishes observed state. Acceptance does
not guarantee Android applied the change; OEM restrictions can refuse it.

**Refresh discovery.** Enabling `refresh_discovery` on the Entities screen adds
a Home Assistant button (`button` platform, `config` category, command topic
only) and a diagnostic `refresh_result` sensor (`ok`, `partial`, `failed`).
Both are removed again when the control is turned off, and presses are ignored
while it is off. A press republishes the discovery payload and every active
state once, over the existing subscriptions, then publishes the result:
`ok` when the broker accepted everything, `partial` when only discovery or
only the states were accepted, `failed` when neither was. Presses that arrive
while a refresh is running, or within two seconds of it finishing, are dropped
rather than queued. While the broker is unreachable no press can arrive, so a
`failed` result only appears for broker rejections.

**Find my phone.** Two opt-in controls, both off by default and both usable over
MQTT or the Home Assistant transport; see [Find my phone](#find-my-phone-android).

The authoritative definitions are
[`Topics.kt`](../android/core/discovery/src/main/kotlin/uk/co/aaronburt/satellite/discovery/Topics.kt),
[`EntityCatalog.kt`](../android/core/discovery/src/main/kotlin/uk/co/aaronburt/satellite/discovery/EntityCatalog.kt),
and [`SatelliteCommand.kt`](../android/core/reporter/src/main/kotlin/uk/co/aaronburt/satellite/reporter/SatelliteCommand.kt).
Retained `online` is republished on every connect, including automatic
reconnects (fixed after v0.26.0; see [troubleshooting](troubleshooting.md)).

### Identity, expiry, and cleanup (Android)

**Stable identity.** The device ID is generated once and persisted; Home
Assistant keys the device on `satellite_android_<device_id>`. Renaming the
device only changes `device.name` in the next discovery payload, so the device
and its entity IDs survive renames. Clearing app data or reinstalling creates a
new ID, and therefore a new Home Assistant device.

**Broker expiry vs Home Assistant registry.** Retained state expires on the
broker after 1 hour and discovery after 7 days (MQTT 5 message expiry, verified
against HiveMQ in `HiveMqttClientTest`). Expiry only stops the broker from
replaying the message to new subscribers; Home Assistant keeps the device in
its registry. Only an empty retained message on the discovery topic removes the
device from Home Assistant. Brokers without MQTT 5 ignore expiry and keep
messages until they are deleted.

| Scenario | What the app does |
| --- | --- |
| Control disabled | Clears the control's retained state and republishes discovery without it. If offline, the state is cleared on the next connect. |
| Device renamed | Republishes discovery under the same ID; nothing is left behind. |
| Device removed on purpose | `SatelliteReporter.removeFromHomeAssistant()` publishes empty retained messages to the discovery, every state, and the availability topic, touching only this device's topics. |
| App reinstalled / data cleared | The old device stays in Home Assistant until its retained topics expire. Remove it in Home Assistant (Settings → Devices → device → Delete) or clear its topics manually, below. |

To clear a replaced installation by hand, using the old device ID:

```sh
mosquitto_pub -h <broker> -r -n -t homeassistant/device/satellite_<old_id>/config
mosquitto_pub -h <broker> -r -n -t satellite/<old_id>/availability
# and, for each state key, satellite/<old_id>/state/<key>
```

## Telemetry webhooks

Desktop log-event webhooks use a separate single delivery worker with space for
64 waiting events. When that queue is full, new webhook deliveries are dropped
without blocking telemetry collection. Local log listeners still receive every
event. Accepted events retain their original destination and credentials and
are attempted in queue order, without retries.

Both apps send JSON with `Content-Type: application/json` and optionally
`Authorization: Bearer <token>`. HTTP 2xx responses count as success. A webhook
delivers telemetry only; MQTT discovery and remote commands need MQTT.

Desktop can send MQTT and a webhook simultaneously. Android chooses MQTT,
webhook or the Home Assistant API in Settings (**Send to endpoint**).

| Field | Desktop | Android |
| --- | --- | --- |
| `device_id` | Node ID | Persisted device ID |
| `device_name` | Hostname | Configured display name |
| `app_version` | Agent version | APK version |
| `timestamp` | Unix milliseconds | Unix milliseconds |
| `platform` | `windows` or `linux` | Omitted |
| `manufacturer`, `model`, `android_version` | Omitted | Device metadata |
| `state` | Snapshot with JSON numbers, booleans, strings, and nested values | Map of entity keys to strings |

For example, a desktop body can include:

```json
{
  "device_id": "office-pc",
  "device_name": "OFFICE-PC",
  "platform": "windows",
  "app_version": "0.26.1",
  "timestamp": 1792800000000,
  "state": { "cpu_percent": 12.5, "memory_percent": 48.1, "timestamp": 1792800000 }
}
```

Desktop's inner `state.timestamp` is in seconds. Android's state values remain
strings, including values that look numeric. A receiver must handle these schema
differences rather than assuming every body is identical.

### Delivery recovery

Both apps use the same bounded, in-memory policy: **only the newest snapshot
is kept**, and a failed POST is retried with the original body, including its
original `timestamp`. Nothing is written to disk, and nothing is replayed after
a restart.

| | Value |
| --- | --- |
| Retried | no response (offline, DNS, connection reset, timeout), 408, 425, 429, 5xx |
| Not retried | any other non-2xx (400, 401, 403, 404, 422, ...) and invalid URLs |
| Attempts | 5 per snapshot, including the first |
| Backoff | 2 s, 4 s, 8 s, ... capped at 60 s, with jitter (each wait is 50 to 100% of that) |
| Retry-After | used when longer than the backoff, capped at 5 minutes. Desktop accepts seconds or an HTTP date; Android accepts seconds |
| Expiry | a snapshot captured more than 5 minutes ago is dropped instead of retried |

Retries stop when the webhook is disabled or cleared, its URL changes, or the
app/reporter shuts down; a changed bearer token is used on the next retry.

Platform differences:

- **Desktop** runs one request at a time off the collection loop, so webhook
  work never delays MQTT. Snapshots that become due while a request or retry
  is pending replace one queued slot (newest wins) and are sent next, still
  after the current backoff wait.
- **Android** cancels a pending retry as soon as a newer publish happens
  (interval tick, event, settings change or manual refresh), then sends the new
  snapshot straight away.

Because a request can time out after the receiver has processed it, receivers
may occasionally see the **same snapshot twice**. Treat `device_id` +
`timestamp` as an idempotency key if duplicates matter.

## Home Assistant API transport (Android)

Choose **Home Assistant** in Settings to skip the broker and the webhook
automation. The app talks to Home Assistant's **mobile app integration**, the
same "Native App" API the official companion apps use, so the phone shows up as
a real **device** with its sensors grouped under it. You need the URL and a
[long-lived access token](https://www.home-assistant.io/docs/authentication/#your-account-profile)
from your profile page. The `mobile_app` integration must be loaded, which it is
by default (it is part of `default_config`).

How it works:

1. **Registration, once.** The first report calls
   `POST <url>/api/mobile_app/registrations` with `Authorization: Bearer <token>`
   and the device's id, name, model, OS and app version
   (`supports_encryption` is false; transport security is TLS). Home Assistant
   replies with a `webhook_id` (and a `cloudhook_url` for Home Assistant Cloud
   users). The app stores them, encrypted, and never needs the token again.
2. **Sensors.** Everything after that goes to `POST <url>/api/webhook/<webhook_id>`
   with no token (the webhook id is the credential). Each entity is created once
   with `register_sensor`, using its key as a stable `unique_id`, its unit, device
   class, state class, entity category and icon.
3. **States.** All states travel in a single `update_sensor_states` request. If
   Home Assistant answers `not_registered` for an entity (a sensor added in a later
   app version), the app registers it and carries on.
4. **Keeping in step.** A renamed device or an updated app is sent with
   `update_registration` once per run. If the instance URL changes the app
   registers with the new one.

What you get over the first version of this transport (which posted plain states
to `/api/states`):

- Entities belong to a **device**, can be renamed, put in areas, and keep their
  history, and they **survive Home Assistant restarts**.
- One request per report instead of one per entity.
- When the app registers for the first time it deletes the old
  `/api/states` entities (`sensor.<device>_<key>`) so the new ones can take
  their names. Nothing is lost that was not already vanishing on restart.

Things to know:

- Only read-only `sensor` and `binary_sensor` entities are reported. Controls
  (volume, microphone mute, refresh) and the update entity need MQTT, because
  the mobile app webhook cannot send commands back to this app. The exception is
  [Find my phone](#find-my-phone-android), which Home Assistant reaches through its
  local push channel.
- Enum sensors (charger type, network type, and so on) are reported as plain
  text sensors: the API cannot declare an enum's options.
- If the registration is removed in Home Assistant (delete the device under
  *Settings > Devices & services > Mobile App*) the app notices on its next
  report (`410`, `404` or an empty `200`) and registers again, so a new device
  appears. If you clear the app's data instead, Home Assistant keeps the old
  device; delete it there.
- With Home Assistant Cloud, the `cloudhook_url` is used as a fallback when the
  instance URL cannot be reached.
- The URL may be pasted with a trailing slash or `/api`. It follows the webhook
  rules: HTTPS, except `localhost`, `127.0.0.1` and `10.0.2.2`.
- Delivery follows the [recovery policy](#delivery-recovery) above: a failed report
  is retried with the original values, and a rejected request (for example `401`
  for a revoked token when registering) is not retried.
- Mutual TLS applies to every call, registration included.

## Find my phone (Android)

Two opt-in controls on the Entities screen, both **off by default**. While one is
off the app ignores its command, reads no location, and (on the Home Assistant
transport) holds no connection open for it.

| Control | Does | Needs |
| --- | --- | --- |
| **Find my phone** (`find_phone`) | Rings the phone, looping, on the **alarm** stream at full volume (silent and vibrate modes do not mute that stream), until it is stopped | nothing; optionally *Do Not Disturb access* |
| **Locate phone** (`locate_phone`) | Reads the phone's position once and reports it to Home Assistant | precise location, *Allow all the time*, and the device Location switch on |

**Stopping.** From Home Assistant, from the **Stop** button of the notification the
phone shows while it rings (reachable on the lock screen), by switching the control
off, or by pausing reporting. A forgotten ring ends by itself after **10 minutes**.
Ringing again while it rings restarts that time. The alarm volume and Do Not
Disturb setting are put back when it stops. With *Do Not Disturb access* granted
(Permissions tab, Special access) the app lifts Do Not Disturb while ringing, so
"total silence" cannot mute the alarm; without it the alarm still rings in every
mode that lets alarms through.

**Locating.** All enabled providers (GPS, network, fused) are asked at once, and
the most accurate fix within 30 s wins; a fix within 30 m ends the wait early. If
nothing is measured in time, a position the system remembers from the last half
hour is used and keeps its own timestamp. Otherwise the result says why: the
`locate_result` value is one of `ok`, `permission_denied`,
`background_location_needed`, `location_off` or `timed_out`. The location is read
only when asked, never on the periodic update.

### Over MQTT

| Entity | Platform | Topic |
| --- | --- | --- |
| Find my phone | `switch` | command `<base>/cmd/ring` (`ON`/`OFF`), state `<base>/state/find_phone` (`ON`/`OFF`, also follows stops made on the phone) |
| Locate phone | `button` | command `<base>/cmd/locate` (`PRESS`) |
| Location | `device_tracker` | `json_attributes_topic` `<base>/state/location`, retained |
| Locate result | `sensor` (`enum`) | `<base>/state/locate_result`, retained |

The tracker and result sensor exist only while *Locate phone* is on, and their
retained values are cleared when it is turned off. The position is **retained on
your broker** so Home Assistant still has the last known position after it
restarts. The payload is the JSON object a Home Assistant MQTT `device_tracker`
reads, and Home Assistant works out the zone itself:

```json
{"latitude":51.5007,"longitude":-0.1246,"gps_accuracy":8.5,"altitude":12.0,
 "speed":1.5,"bearing":90.0,"fix_time":1700000000000,"provider":"gps"}
```

`altitude`, `speed`, `bearing` and `gps_accuracy` are left out when the provider
gave none. `fix_time` is when the position was measured, in Unix milliseconds.

### Over the Home Assistant transport

The mobile app webhook cannot send commands to the phone, so Home Assistant
reaches it through the mobile app integration's **local push channel**, the
channel the official companion apps use when they have no Google push service:

1. The registration (and, for phones registered earlier, the next
   `update_registration`) carries `app_data.push_websocket_channel: true`. That
   makes the phone a `notify.mobile_app_<phone>` target.
2. While *Find my phone* or *Locate phone* is on, the app opens
   `<url>/api/websocket` (`wss://` for HTTPS, with the same mutual TLS settings),
   authenticates with the long-lived token and subscribes with
   `mobile_app/push_notification_channel` and `support_confirm`. Each push is
   confirmed with `mobile_app/push_notification_confirm`. A dropped connection is
   reopened after 2 s, doubling to 5 minutes. The foreground service keeps it alive.
3. Satellite reads the **message** of each notification sent to the phone as a
   command, case-insensitively, and shows nothing:

| `message` | Does | Needs |
| --- | --- | --- |
| `ring_phone` | starts the alarm | *Find my phone* on |
| `stop_ringing` | stops it | *Find my phone* on |
| `request_location_update` | reports the position (the same message the official apps use) | *Locate phone* on |

```yaml
action: notify.mobile_app_pixel_8
data:
  message: ring_phone
```

4. The position goes back through the webhook's **`update_location`**, which moves
   the phone's device tracker (`gps`, `gps_accuracy`, and `altitude`, `speed`,
   `course`, `vertical_accuracy` when known). If no position could be read the
   app fires a `satellite_locate_failed` event with `data.reason` (the same values
   as `locate_result`), which an automation can notify on.

#### Ring, Stop and Locate buttons

The mobile app integration can only create sensors, so Home Assistant cannot show real
buttons for the phone by itself. Satellite can add them for you: on the Entities screen,
with the Home Assistant transport selected and *Find my phone* or *Locate phone* on, a
**Buttons in Home Assistant** card has an **Add buttons to Home Assistant** button.
It creates up to three **template button helpers** (Settings, Devices & services,
Helpers) attached to the phone's device:

| Helper (`<device name> …`) | Needs | Presses |
| --- | --- | --- |
| `Ring` | *Find my phone* on | `notify.mobile_app_<phone>` with `ring_phone` |
| `Stop ringing` | *Find my phone* on | the same service with `stop_ringing` |
| `Locate` | *Locate phone* on | the same service with `request_location_update` |

They show on the device page next to its sensors and can go on any dashboard
(`button.pixel_8_ring`, and so on). How it works:

- The app asks Home Assistant's websocket API for the phone's device, the list of services
  (the phone's `notify.mobile_app_<phone>` must exist) and the helpers that exist, then
  creates each missing one through the helper config flow
  (`/api/config/config_entries/flow`). It uses the long-lived token, so **the token's user must
  be an administrator**; without that Home Assistant refuses and the card says so.
- It only runs when you tap the button, and it is safe to tap again: a helper whose name
  exists is left alone. Only the buttons for the controls that are on are made.
- The helpers belong to Home Assistant from then on. To remove them, delete them there (or turn
  the control off: the phone then ignores the presses). Renaming the phone makes the next run
  create new ones for the new name, so delete the old ones.
- There is no state to show: a button press is a one-way notification, so (as above) the ring
  state is not reported back.

Limits of this path: the phone must be online with the app's service running (no
Google push fallback, so a phone whose app was killed or has no connection cannot
be reached), the ring state is not reported back to Home Assistant (there is no
switch to read), and the **webhook transport** has no way to receive commands, so
neither control does anything there.

## Device admin: anti-theft (Android)

An opt-in **switch on the Permissions tab**, off by default. Switching it on opens
Android's own *Activate device admin* screen, where you confirm; switching it off
(here, or in Settings, Security, Device admin apps) removes it at once. The app asks
for exactly two of the policies Android offers (`force-lock` and `watch-login`) and
nothing else: it cannot wipe the phone, reset or change the PIN, or read what is
typed, and it is not a device owner.

While it is on:

- **Uninstall protection.** Android refuses to uninstall Satellite until device
  admin has been switched off, so a thief cannot simply remove it. (A factory reset still removes everything; that is not
  something an app can prevent.)
- **Lock phone.** The `lock_phone` control (opt-in on the Entities screen, like
  the Find my phone ones) locks the screen from Home Assistant. The phone then needs
  its PIN, pattern, password or biometrics.
- **Wrong unlock attempts are reported.** Each wrong PIN, pattern or password on
  the lock screen is sent to Home Assistant, with how many wrong tries there have
  been since the last good unlock and when. Reporting needs *reporting* to be on;
  there is nothing to switch separately.

If the user switches device admin off in Settings, Lock phone stops working and no
unlock attempts are reported; Home Assistant is told when a lock was asked for but
could not happen.

### Lock phone over MQTT

| Entity | Platform | Topic |
| --- | --- | --- |
| Lock phone | `button` | command `<base>/cmd/lock` (`PRESS`) |
| Lock result | `sensor` (`enum`) | `<base>/state/lock_result`, retained: `locked` or `not_admin` (device admin is off) |

The result sensor exists only while *Lock phone* is on and is cleared when it is
turned off.

### Lock phone over the Home Assistant transport

Through the same local push channel as Find my phone (the channel is opened while
*Lock phone* is on too). The notification `message` **`lock_phone`** locks the phone:

```yaml
action: notify.mobile_app_pixel_8
data:
  message: lock_phone
```

If the phone could not be locked, the app fires a **`satellite_lock_failed`** event
with `data.reason` set to `not_admin`. The webhook transport cannot receive
commands, so Lock phone does nothing there; unlock reports still work.

### Unlock attempt reports

Sent to whichever transport is selected, whenever device admin is on.

| Transport | Delivered as |
| --- | --- |
| MQTT | `<base>/event/unlock_failed`, QoS 1, not retained: `{"failed_attempts":3,"timestamp":1792800000000}` |
| Webhook | the telemetry envelope with `"event": "unlock_failed"` and `"failed_attempts": 3` in place of `state` |
| Home Assistant | a **`satellite_unlock_failed`** event; `data` has `failed_attempts`, `timestamp`, `device_id`, `device_name` |

`failed_attempts` counts wrong tries since the last successful unlock and
`timestamp` is when this one happened (Unix milliseconds). Delivery uses the same
retry rules as notifications (up to 5 tries, nothing older than 5 minutes), because
a late alarm is not worth raising. Example automation:

```yaml
triggers:
  - trigger: event
    event_type: satellite_unlock_failed
conditions:
  - "{{ trigger.event.data.failed_attempts >= 3 }}"
actions:
  - action: notify.mobile_app_my_other_phone
    data:
      message: "Someone is trying to unlock {{ trigger.event.data.device_name }}"
```

## Call log (Android)

An opt-in **Report calls** switch on the Permissions tab (off by default). Turning it
on asks Android for the call log permission (`READ_CALL_LOG`); the switch shows on
only while the permission is held, so taking the permission away in Android's
settings switches it off. The app does not read the call log at all while it is off.

Each call is reported once, when it ends (that is when Android writes it), to
whichever transport is selected:

| Transport | Delivered as |
| --- | --- |
| MQTT | `<base>/event/call`, QoS 1, not retained |
| Webhook | the telemetry envelope with `"event": "call"` in place of `state`, and the call's fields beside it |
| Home Assistant | a **`satellite_call`** event; `data` has the call's fields plus `device_id` and `device_name` |

The fields:

| Field | |
| --- | --- |
| `id` | the call log's row id; rises with every call |
| `type` | `incoming`, `outgoing`, `missed`, `voicemail`, `rejected`, `blocked`, `answered_elsewhere` or `other` |
| `number` | the other party's number; empty for a private caller |
| `name` | the contact name the phone has for it; empty if it is not in the contacts |
| `duration` | seconds connected; 0 when the call never connected |
| `timestamp` | when the call started, Unix milliseconds |

```json
{"id": 118, "type": "missed", "number": "+441234567890", "name": "Mum", "duration": 0, "timestamp": 1792800000000}
```

Delivery uses the same retry rules as notifications (up to 5 tries, nothing older than
5 minutes). Switching the feature on reports calls from then on, never the history already
in the log. Calls that end while the app is not running are reported when it next starts
(at most the newest 20).

While it is on, two sensors join the phone's device on every transport:

| Entity | Platform | State |
| --- | --- | --- |
| Missed calls | `sensor` | how many missed calls the user has not looked at yet; the phone clears them when the call log is opened |
| Last call | `sensor` (`enum`) | the `type` of the newest call, or `none` |

The sensors hold no numbers or names (Home Assistant keeps every sensor state in its
database); those are in the events. They are removed again when the switch goes off. Example
automation:

```yaml
triggers:
  - trigger: event
    event_type: satellite_call
conditions:
  - "{{ trigger.event.data.type == 'missed' }}"
actions:
  - action: notify.notify
    data:
      message: "Missed call from {{ trigger.event.data.name or trigger.event.data.number }}"
```

Not included: answering, ending or placing calls, and SMS (reading or sending text
messages needs separate permissions that this app does not ask for).

## Mutual TLS (Android)

Settings has a **Mutual TLS** section, used by every encrypted connection the
app makes: MQTT with TLS on, an HTTPS webhook, and the Home Assistant API.

- **Client certificate**: import a PKCS#12 file (`.p12` / `.pfx`) containing the
  certificate and its private key, and enter its password. The file is opened
  when you save, so a wrong password, a file without a private key, or an
  expired certificate is reported straight away rather than at connect time.
- **Choose from device**: instead of importing a file, pick a client
  certificate that is already installed in Android's credential store (for
  example one a work profile, MDM or the system *Install a certificate* screen
  put there). Android shows its own chooser and asks you to let Satellite use
  it. Satellite stores only the certificate's alias and a description, never the
  private key, which stays in the system store and is used at connection time.
  Choosing a device certificate replaces an imported file and the other way
  round. If the certificate is later removed, or you revoke Satellite's access,
  Settings says so and connections fail with a clear message (MQTT shows it as
  the connection error; HTTP posts stop) instead of silently connecting without
  it; choose it again or remove it.
- **Trusted CA certificate**: optionally import a PEM or DER `.pem` / `.crt`
  file (a bundle of several is fine). It is trusted **in addition to** the
  system roots, so a private CA or a self-signed server certificate works
  without disabling any verification. Hostname verification stays on.
- The certificate, its password, and the access token are encrypted at rest
  with an Android Keystore key. If that key is lost (for example after
  restoring a backup to another phone) the certificate reads as absent and must
  be imported again. The CA certificate is public and stored as is.
- Changing the certificates reconnects MQTT and re-sends to the HTTP endpoints.
  Plain-TCP MQTT and `http://` URLs never use a client certificate.

Create a client certificate for a typical reverse proxy or broker with, for
example:

```sh
openssl req -newkey rsa:2048 -nodes -keyout phone.key -out phone.csr -subj "/CN=my-phone"
openssl x509 -req -in phone.csr -CA ca.pem -CAkey ca.key -CAcreateserial -days 365 -out phone.pem
openssl pkcs12 -export -inkey phone.key -in phone.pem -name my-phone -out phone.p12
```

Older Android versions cannot read PKCS#12 files that use newer ciphers; if the
import fails with "not a PKCS#12 file" for a file you know is valid, re-export
it with `-keypbe PBE-SHA1-3DES -certpbe PBE-SHA1-3DES -macalg sha1`.

## Home Assistant mobile app transport (Windows and Linux)

The desktop agent can report straight to Home Assistant without a broker, through the
**mobile app integration** that the official companion apps and the Android app use.
It registers as a real **device** with its sensors grouped under it, with stable unique
ids, so entities can be renamed, put in areas, keep their history and survive Home
Assistant restarts. Turn it on in Settings under **Home Assistant (mobile app, no MQTT
needed)** or with the `home_assistant` object (`enabled`, `url`, `access_token`). You need
the URL and a
[long-lived access token](https://www.home-assistant.io/docs/authentication/#your-account-profile);
the Mobile App integration is part of `default_config`.

It runs **alongside** whatever else is configured. Use it **or** MQTT discovery for Home
Assistant, not both, or every sensor appears twice; a webhook or MQTT without discovery is
fine next to it.

How it works (the same protocol as [Android](#home-assistant-api-transport-android)):

1. **Registration, once.** `POST <url>/api/mobile_app/registrations` with the token, the
   node ID as `device_id`, the host name as device name, the app version and OS.
   Home Assistant replies with a `webhook_id` (and a `cloudhook_url` for Home Assistant
   Cloud). They are saved in `home_assistant.json` next to `config.json`, readable only by
   your user, and the token is never needed again. Settings saves cannot lose the file.
2. **Sensors.** Each enabled reading is created once with `register_sensor` using its key as
   unique id. All states then travel in one `update_sensor_states` request to
   `<url>/api/webhook/<webhook_id>`, which needs no token. Home Assistant answering
   `not_registered` for a sensor (one you switched on later) makes the agent register it.
3. **Keeping in step.** The first report of each run sends `update_registration` and
   registers every sensor again, so a changed unit or name reaches Home Assistant.
4. **Recovery.** If Home Assistant no longer has the registration (device deleted, `404`,
   `410` or an empty `200`), the agent registers again once. A URL change registers with the new
   instance; a trailing slash or `/api` does not. A cloudhook is the fallback when the
   instance itself cannot be reached.

Reports are sent when a reading changes noticeably, when the heartbeat (default 60 s) is due,
or when you change settings or switch a sensor on. A failed report is retried with the
[webhook recovery policy](#delivery-recovery) (a revoked token or a rejected entity is not
retried), and only the newest snapshot is kept. Every call applies the
[mutual TLS](#mutual-tls-windows-and-linux) settings, registration included. The **Diagnostics**
tab shows its health and can test the token and integration without registering anything
(`POST /api/test-home-assistant`).

| Entity | Unique id | Notes |
| --- | --- | --- |
| CPU, memory | `cpu`, `memory_percent`, `memory_used` | |
| Network | `network_rx`, `network_tx` | kB/s |
| Last boot | `last_boot` | timestamp; only changes after a reboot |
| Presence | `user_idle`, `user_active` | |
| Session | `session_locked` | `lock` class: ON means unlocked |
| Devices | `microphone`, `webcam`, `fullscreen`, `display_state`, `audio_output` | |
| Theme, IP, Wi-Fi | `system_theme`, `local_ip`, `wifi_ssid`, `wifi_signal` | |
| Battery | `battery`, `power_plugged` | only on computers with a battery |
| Active window | `active_window`, `window_title` | |
| Reboot | `update_pending` | |
| Media | `media_status` | state plus title, artist, album and app as attributes |
| Drives | `drive_<mount>_pct`, `drive_<mount>_free` | one pair per drive, e.g. `drive_c_pct`; free space in GB |
| GPUs | `gpu_<n>_usage`, `_mem_pct`, `_mem_used`, `_temp`, `_power` | |

Only sensors you have switched on, that the computer supports and that have a value are
sent; nothing is ever reported as `unavailable` or `unknown`, which Home Assistant reserves.
During a [privacy pause](../windows/README.md#quick-privacy-pause) the sensitive sensors
stop updating and keep their last value in Home Assistant. These need **MQTT** because the
mobile app API cannot create them: the media player, screen thumbnails, the device summary,
and the lock, display sleep and media buttons. Commands do work without MQTT, see below.

### Remote commands from Home Assistant

While Home Assistant is set up, this computer is registered, and at least one command is
switched on (Remote lock, Display power, or Media commands), the agent keeps Home Assistant's
websocket open (`/api/websocket`, signed in with the access token) and subscribes to the
mobile app's local push channel. Nothing listens on this computer, so no port has to be
opened. Anything sent to `notify.mobile_app_<this computer>` then arrives as a command: the
**message** is the action name.

| Message | Does | Needs |
| --- | --- | --- |
| `lock` | Locks the session | Remote lock |
| `display_sleep` | Turns the displays off | Display power |
| `media_play_pause`, `media_play`, `media_pause`, `media_next`, `media_prev`, `media_stop` | Playback | Media commands |
| `volume_mute`, `volume_up`, `volume_down` | Volume | Media commands |

```yaml
action: notify.mobile_app_desk_pc
data:
  message: media_next
```

- Only these exact names are commands. A notification with any other text (or an alias
  such as `next` or `stop`) is ignored, so an ordinary notification can never run something.
- The same switches, per-command media permissions and lock cool-down apply as over MQTT.
  A command whose switch is off is ignored and logged.
- The channel reconnects by itself (2 s, 4 s, ... up to 5 minutes). A refused access token, or a
  registration removed in Home Assistant, is not retried until you change the settings.
- This computer tells Home Assistant it supports local push (`app_data.push_websocket_channel`)
  when it registers, and on every start for registrations made before commands existed.
- The **Home Assistant commands** card on the Diagnostics tab shows whether the channel is
  connected. Mutual TLS settings apply to the websocket as well.

#### One-tap buttons

The mobile app integration cannot create buttons, so **Add buttons to Home Assistant** (in the
Home Assistant card) creates *template button helpers*, the same thing you make under Settings,
Devices & services, Helpers, and attaches them to this computer's device. Each one calls
`notify.mobile_app_<this computer>` with the action name above. One button is made for every
command that is switched on and supported: Lock, Sleep displays, Play/pause, Next track, Previous
track, Stop, Mute, Volume up and Volume down, named `<computer name> <button>`.

- It uses the **saved** URL and token, and the token's user must be an **administrator**, because
  only administrators can create helpers. (The same token is also the one used to register.)
- It is safe to repeat: a helper whose name already exists is left alone, so run it again after
  switching on more commands. Switching a command off later does not remove its button (it would
  just do nothing); delete helpers in Home Assistant to remove them.
- Before creating anything it checks, over the websocket, that this computer's device exists
  (it appears after the first report), that `notify.mobile_app_<computer>` exists and which helpers
  are already there, and it says which of these is wrong. If a button fails part-way, the half-made
  helper flow is closed and the buttons already made are kept.
- `POST /api/home-assistant/buttons` does the same for scripts, see the [HTTP API](http-api.md).

The status pill and the tray now summarise **every output that is switched on** (MQTT,
Home Assistant, telemetry webhook), so a computer that reports only to Home Assistant is no
longer shown as disconnected from a broker it does not use.

## Mutual TLS (Windows and Linux)

The **Secure connection (mutual TLS)** card in Settings, or the `tls` object in
the configuration, makes the desktop agent present a client certificate to
servers that ask for one. It is shared by every encrypted connection to your own
servers: MQTT over `ssl://` or `wss://`, the telemetry webhook and the log
webhook. Plain `tcp://` / `ws://` brokers and `http://` URLs never use it, and
update checks against GitHub are not affected.

| Setting | Meaning |
| --- | --- |
| `tls.pkcs12_file`, `tls.pkcs12_password` | A PKCS#12 bundle (`.p12` / `.pfx`) holding the certificate, its private key and any intermediates |
| `tls.client_cert_file`, `tls.client_key_file` | Alternatively, a PEM certificate (with its chain) and an **unencrypted** PEM private key |
| `tls.store_thumbprint` | **Windows only.** The SHA-1 thumbprint of a certificate in your Personal certificate store (Current User), chosen from a list in Settings |
| `tls.ca_file` | Optional PEM file of extra trusted authorities, for a private CA or a self-signed server |

Choose **one** source: a store certificate (Windows), a bundle, or a PEM pair, never two; a certificate needs its key. The
CA file is trusted in addition to the system roots and never replaces them, and
hostname verification stays on. Use full paths.

- **Windows certificate store.** On Windows, **Certificate from the Windows certificate store** in
  the mutual TLS card lists the certificates in your Personal store. The private key stays in
  Windows (it can be non-exportable, or in a TPM) and the agent only asks Windows to sign, the way
  a browser does, so no key file is needed. Only certificates that have their private key, may be
  used for client sign-in and have not expired can be chosen. The thumbprint is saved, so a
  renewed certificate has to be chosen again. Intermediate certificates that Windows can chain to
  a trusted root are sent along. The agent never shows a prompt: a key that needs a PIN (a smart
  card) cannot be used and is reported as such. Keys must be CNG keys (the default for
  certificates imported or enrolled on current Windows); older CryptoAPI-only keys are not supported.
- Files are read each time a connection is made, so a renewed certificate is
  picked up on the next reconnect or request without restarting the agent.
- A setting that cannot be used (missing file, wrong password, key that does not
  match, password-protected PEM key, CA file with no certificates) is an error:
  the connection fails with a message that starts "TLS settings" instead of
  quietly connecting without the certificate. Settings are only checked when the
  connection actually uses TLS.
- **Check certificate files** (`POST /api/test-tls`) loads the files and reports the
  subject, issuer and expiry, without connecting anywhere. Test buttons for the
  broker and the webhooks use the **saved** certificate settings, so save before
  testing them.
- The PKCS#12 password is stored in `config.json` like the other secrets, is
  never returned by `GET /api/config`, and a blank password field keeps the saved
  one while the file is unchanged. Put the files where only the agent's user can
  read them.
- Exported configurations contain the file paths and the password (encrypt the
  export with a passphrase); the files themselves are not included.

Create a PEM pair for a typical broker or reverse proxy as shown for Android
above, or convert an existing bundle:

```sh
openssl pkcs12 -export -inkey desktop.key -in desktop.pem -name my-desktop -out desktop.p12
```

## Notification forwarding (Android)

Android can forward the notifications of apps you choose over whichever transport is
selected. It is **off by default**, and switching it on forwards nothing until you also
pick apps, so granting access sends nothing by itself.

Set it up under **Settings > Notification forwarding**:

1. Turn on **Forward notifications**.
2. Grant **Notification access**. It is a special access Android keeps in system settings,
   not a runtime permission, so the app can only open that screen: use the button here or
   on the **Permissions** tab, which shows whether it is on. Android blocks the toggle for
   apps installed from outside the Play Store until you open Satellite's App info, tap the
   menu and choose **Allow restricted settings**.
3. Pick apps. The list shows apps with a launcher icon, with their icons, searchable by
   name or application id, with an **All apps / Selected** filter. **Select shown** is
   offered only while a search is typed, so one tap cannot pick everything.

Only the picked apps' notifications are read. For any other app the listener looks at
the package name and nothing else.

What is sent, and what is not:

| Sent | Not sent |
| --- | --- |
| Title and text of a notification when it is posted | Ongoing notifications (music, navigation, running services) |
| That it was removed (without its content) | Group summaries (the "5 new messages" line over the messages themselves) |
| The app, its application id, and when | Notifications with neither title nor text |
| | Satellite's own notifications |
| | The same title and text from the same app again within 10 seconds |

A removal is only sent for a notification that was sent when it was posted during the
current run. Nothing about a notification is written to disk, and notifications that were
already showing when forwarding started are not replayed. Content longer than 256
characters (title) or 2,048 (text) is cut. With reporting switched off, or on a transport
that is not configured, nothing is sent.

Every notification carries these fields:

| Field | Value |
| --- | --- |
| `event_type` | `posted` or `removed` |
| `package` | application id, e.g. `com.whatsapp` |
| `app` | the app's name, or its application id if Android will not say |
| `key` | Android's key for the notification; the same on post and removal |
| `posted_at` | when it was posted, Unix milliseconds |
| `title`, `text` | only on `posted` |
| `sender`, `conversation`, `group`, `can_reply` | only on a `posted` **chat message**, see below |

### Text messages, RCS and chat apps

Apps cannot read each other's messages, and Google Messages' RCS store is not open to
third-party apps, so the way to get SMS, RCS and chat messages into Home Assistant is the
notification they show. **Pick the messaging app** (Google Messages, WhatsApp, Signal, ...) in
the list above; there is no separate permission for it.

Chat apps post message notifications in a form that says who wrote the newest message and
which conversation it is in. When a picked app does, the event gains:

| Field | Value |
| --- | --- |
| `sender` | who wrote the newest message, as the app shows them (falls back to the title) |
| `conversation` | the group's name, or the sender in a one-to-one chat |
| `group` | the conversation has more than two people |
| `can_reply` | the notification has a reply button, so a reply can be sent through it |

`text` is the newest message. An app that only labels its notification as a message gets
`sender` and `conversation` from its title, with `group` false. These fields are in the event only,
never in the per-app sensor, whose attributes Home Assistant keeps in its database. Only the
messages in notifications that are showing can be seen: there is no history, and a message that
was read on the phone before forwarding started is not replayed.

**MQTT** publishes those fields plus `timestamp` (when it happened: the post time, or the
removal time) to `satellite/<device_id>/event/notification`, QoS 1, not retained, so a
subscriber that connects later is not told about old notifications:

```json
{"event_type":"posted","package":"com.whatsapp","app":"WhatsApp","key":"0|com.whatsapp|7|null|10123","posted_at":1792800000000,"title":"Anna","text":"Dinner at 7?","timestamp":1792800000000}
```

No Home Assistant discovery entity is created for it; use an
[MQTT trigger](https://www.home-assistant.io/docs/automation/trigger/#mqtt-trigger) on
that topic and read `trigger.payload_json`.

**Webhook** bodies use the telemetry envelope. `event` replaces `state`, so a receiver
tells the two apart by whether `event` is present, and `timestamp` is when the event
happened:

```json
{
  "device_id": "a1b2c3d4",
  "device_name": "Pixel 8",
  "manufacturer": "Google",
  "model": "Pixel 8",
  "app_version": "0.54",
  "android_version": "16",
  "timestamp": 1792800000000,
  "event": "notification",
  "notification": {
    "event_type": "posted",
    "package": "com.whatsapp",
    "app": "WhatsApp",
    "key": "0|com.whatsapp|7|null|10123",
    "posted_at": 1792800000000,
    "title": "Anna",
    "text": "Dinner at 7?"
  }
}
```

**Home Assistant** (mobile app integration) gets both of these for a posted notification:

- a sensor per app, **"<app> notification"** (unique id `notification_<package>`, with
  dots as underscores). Its state is the title (or the text if there is none, cut to
  255 characters) and its attributes are `package`, `app`, `title`, `text`, `key` and
  `posted_at`. It is created the first time that app posts something, so only picked
  apps ever appear.
- a `satellite_notification` **event**, which is what automations should trigger on: a
  sensor set to the same text twice does not change, an event always fires. Its data
  is `action` (`posted` or `removed`), `device_id`, `device_name`, `package`, `app`,
  `key`, `posted_at`, `timestamp` and, for `posted`, `title` and `text`.

```yaml
trigger:
  - platform: event
    event_type: satellite_notification
    event_data:
      action: posted
      package: com.whatsapp
action:
  - service: notify.notify
    data:
      message: "{{ trigger.event.data.title }}: {{ trigger.event.data.text }}"
```

A removal only fires the event: "last notification" does not stop being the last one
when it is dismissed.

Delivery follows the [recovery policy](#delivery-recovery): up to 5 attempts, none for
anything older than 5 minutes, and a refusal such as `401` is final. Unlike telemetry,
every notification is its own delivery, so they are sent one at a time, in order, and
the queue keeps the newest 50 if the destination is unreachable for long. MQTT retries
while the broker is unreachable. Over the Home Assistant API the sensor is updated first
and the event fired last, so a retry cannot fire an event twice.
