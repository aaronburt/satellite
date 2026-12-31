# Troubleshooting

Start by identifying the app, version, transport, and affected device ID. Verify
traffic at the broker or webhook receiver as well as the app's displayed status.

On desktop, open **Diagnostics** in the web UI first. It shows connection and
delivery attempts, the last successful telemetry write, reconnects, scheduled
retries, and the latest five failures with suggested fixes. **Test broker
connection** checks saved MQTT settings without disconnecting the running agent.
**Send test snapshot** sends the latest readings to the enabled, saved telemetry
webhook. Tests have separate results and do not increase live reporting counters.
Save settings before testing from Diagnostics; the test buttons in Settings can
still test edits before saving.

**Copy diagnostic report** copies connection statistics and fixed error messages
without server addresses, credentials or sensor readings. Counters and failures
are kept in memory and reset on restart or changes to the relevant connection
settings. A connected broker or successful write does not prove Home Assistant
processed the data; check the broker topics and Home Assistant too.

## Cannot connect to the broker

1. Confirm the broker is running and reachable from the device. `localhost` on a
   phone refers to the phone. The standard Android emulator reaches the host
   through `10.0.2.2`; a physical phone needs the broker's LAN address.
2. Check the port, TLS selection, username, password, and broker access rules.
   Desktop accepts broker URLs such as `tcp://broker.example:1883` or
   `tls://broker.example:8883`. Android has separate host, port, and TLS fields.
3. Check the broker logs for authentication, authorization, or duplicate client-ID
   errors. Give each desktop installation a distinct node/client ID.
4. Check name resolution from the same environment that runs the app. An agent
   sandbox may have different network permissions from an ordinary terminal.

Desktop TLS verifies certificates by default. `insecure_tls` disables verification;
use the correct hostname and a certificate trusted by the client instead of
treating that setting as a general connectivity fix. For a private CA, add its
PEM file under **Secure connection (mutual TLS)**; the same card configures a
client certificate. Errors starting "TLS settings" mean a configured file could
not be used (see [mutual TLS](mqtt-and-webhooks.md#mutual-tls-windows-and-linux)).

## Home Assistant mobile app transport (desktop)

- **"Home Assistant refused the access token"**: the token is only used to register. Create a
  new long-lived token on your profile page and save it, then test again on the Diagnostics tab.
- **"Mobile App integration is not loaded"**: add the *Mobile App* integration, or restore
  `default_config`.
- **Every sensor appears twice**: MQTT discovery and the mobile app transport are both on.
  Switch one off. Delete the unwanted entities in Home Assistant by hand; Satellite cannot
  remove entities it did not create through this API.
- **A new device appears after deleting the old one**: expected. Deleting the device under
  *Settings > Devices & services > Mobile App* makes the agent register again. Deleting
  `home_assistant.json` has the same effect, and the old device stays until you remove it.
- Sensors that stay "unknown" at first fill in on the next report, within a heartbeat.

## Connected, but Home Assistant has no entities

- Confirm Home Assistant's MQTT integration uses the same broker and listens to
  the `homeassistant` discovery prefix.
- Check retained discovery messages using a broker client. Desktop sends
  per-entity configs; Android sends a single device config. See the
  [topic reference](mqtt-and-webhooks.md).
- On desktop, check sensor toggles and capability detection. Unsupported or
  disabled sensors are intentionally omitted/removed.
- For Android controls, enable the entity in the app first. MQTT commands are
  ignored while the corresponding control is disabled.
- Desktop sends discovery when it connects; restart the agent to resend it.
  Android also refreshes discovery on Home Assistant's `online` birth message.

## Android reconnects but remains unavailable

Builds from current `main` publish retained `online` on every successful
connect, including automatic reconnects, and keep retrying a broker that was
unreachable at start-up. The published v0.26.0 release predates that fix: on
it, a reconnect after a connection loss could leave the retained `offline` Last
Will in place. On v0.26.0, pause and resume reporting as a workaround, or
install a newer build.

To verify, watch `satellite/<device_id>/availability` with a broker client,
restart the broker or interrupt the network, then restore it. Availability
should return to `online` without touching the app. If it does not, check the
app version and the broker logs.

## Reporting appears successful but values do not arrive

On current `main`, the Android MQTT last-published timestamp and test result
update only when the broker accepted every publish. v0.26.0 could report
success after a rejected publish. Either way, acceptance by the broker is not
proof Home Assistant processed the values: check received state topics.
Webhook reporting updates its timestamp after an HTTP 2xx response.

For desktop, unchanged values can be suppressed until the next heartbeat. Check
`interval_sec`, `heartbeat_sec`, and the telemetry webhook's `min_interval_sec`.
A saved `interval_sec` applies to the running collection timer straight away;
the next collection follows one full new interval after the save.

## Desktop web UI or `/json` cannot be opened

See the [HTTP API reference](http-api.md) for endpoint paths, credentials, and
request examples.

- On Windows, use **Open Satellite** from the tray menu, or **Open in Browser**.
  On Linux, choose **Open in browser** in the [GNOME app](../gnome/README.md), or
  launch `./satellite --debug`. `--headless` does not enable the web UI.
- If the GNOME app says that Satellite isn't running while the agent is, the agent
  may be too old to have the local socket, or it could not make one. Look for
  "The Satellite desktop app cannot connect" in
  `journalctl --user -u satellite`.
- If the dedicated Windows window cannot start, use **Open in Browser** and
  check that the [Microsoft Edge WebView2 Runtime](https://developer.microsoft.com/en-us/microsoft-edge/webview2/)
  is installed. Satellite does not install it automatically.
- Use the URL Satellite provides. The default port is dynamic. A requested port
  that cannot be bound may fall back to an available port.
- An HTTP 401 on the web UI usually means the token is missing or expired.
  Reopen it from the tray or use the URL from the current debug session.
- `/json` must be enabled separately. It uses `X-API-Key: <api_key>` or the
  `api_key` query parameter, rather than the web UI's ephemeral token.
- The default bind address is `127.0.0.1`. A remote machine cannot reach that
  listener. Configuring a LAN bind also changes who can reach the HTTP service;
  retain authentication and restrict network access accordingly.

`/json` returns the last collected snapshot, not a fresh OS probe on each request.

## Android readings or controls are missing

Check the app's Permissions screen and grant the permission for the affected
reading. The Wi-Fi network and carrier sensors always publish a value, so
Home Assistant never shows a stale network name:

| Value | Meaning |
| --- | --- |
| `disconnected` | (Wi-Fi only) the phone is on mobile data, ethernet, or offline |
| `permission_denied` | the permission is not granted or was revoked |
| `location_off` | permission granted, but the phone's Location switch is off |
| `background_location_needed` | (Wi-Fi only) Android is hiding the name because the app is not allowed location "all the time" |
| `not_available` | permission granted, but Android/the OEM hid the value (or no SIM) |

These never read `unavailable` or `unknown`, because Home Assistant reserves
those two words for entities that are offline or have no value.

Android hides the Wi-Fi network name from any app that lacks **Precise
location** (Nearby Wi-Fi devices is not enough), on every Android version. It
also needs the phone's **Location** switch on and, because Satellite reports
while it is not on screen, **Location all the time** (Android 10+). Grant
those in Satellite's Permissions screen, then pick "Allow all the time" on the
page Android opens. The carrier sensor only needs Phone state.
The Wi-Fi name is refreshed on each report, so a change shows up within one
reporting interval.
Some OEMs restrict microphone muting; an unsupported control is disabled in the
UI. Use the observed device state to verify a command took effect.

If background reporting stops, check the foreground notification, reporting
switch, and device battery/background restrictions. Test backgrounding, network
changes, and reboot on the actual target device; see
[Android testing](../android/docs/testing.md).

## Android storage unit or uptime changed after updating

In this release the Android **Storage free** sensor is in
gigabytes (`GB`, two decimals) instead of bytes, and **Uptime** is replaced by
**Last boot**, a timestamp.

- Storage keeps its entity. Home Assistant converts the display unit
  (entity settings, then Display unit), so you can still view it in MB or GiB.
  Its earlier history is in bytes: Home Assistant may show a repair about the
  changed unit, and Developer tools, then Statistics, can fix the unit or clear
  the old statistics.
- Uptime is removed over MQTT automatically. With the Home Assistant API
  transport the old **Uptime** entity stays behind with its last value, because
  that integration cannot delete entities: delete it from the device page.
- Last boot only changes after a real reboot (or a clock correction over five
  seconds), so it does not write a new state every report.

## Desktop storage, uptime and Wi-Fi sensors changed after updating

The Windows and Linux agent now matches the Android sensors:

- **Uptime** is replaced by **Last boot**, a timestamp that only changes after a
  real reboot (or a clock correction over five seconds). Over MQTT the old
  **Uptime** entity is removed automatically. With the Home Assistant (mobile
  app) output it stays behind with its last value, because that integration
  cannot delete entities: delete it from the device page.
- Each drive gets a **Disk <drive> Free** sensor in gigabytes (`GB`, two
  decimals), next to the existing usage percentage.
- The **Wi-Fi network** sensor says `disconnected` when there is no connection
  or no wireless adapter, instead of an empty value that Home Assistant shows as
  unknown. The words `unavailable` and `unknown` are never published, because
  Home Assistant reserves them.

## Home Assistant commands do not reach the desktop agent

Open the **Home Assistant commands** card on the Diagnostics tab.

- **Off** means no command is switched on (Remote lock, Display power or Media
  commands) or Home Assistant is not enabled.
- **Waiting for registration** means the agent has not registered with Home Assistant yet,
  which happens with the first report. Check the Home Assistant card first.
- **Delivery failed** with an authorization problem: the access token was refused. Create a
  new long-lived token and save it; the agent reconnects within seconds.
- **Delivery failed** saying Home Assistant refused to send commands: the registration was
  removed in Home Assistant. It is registered again on the next report.
- **Connected**, but nothing happens: the notification `message` must be exactly an action
  name such as `lock` or `media_next` (see [the list](mqtt-and-webhooks.md#remote-commands-from-home-assistant)),
  and its switch must be on. A refused command is written to the log. The service is
  `notify.mobile_app_<device name>`, with the name lower-cased and spaces turned into `_`.

## "Add buttons to Home Assistant" does not work

The message under the button says what is wrong:

- **Refused the access token, or its user is not an administrator**: only administrators can
  create helpers. Create a long-lived token on an administrator's profile and save it.
- **No device for this computer yet**: the device appears after the first report. Wait a minute.
- **No `notify.mobile_app_...` service**: the button would not reach this computer. The name is
  the computer's name lower-cased with spaces and symbols turned into `_`; compare it with the
  services in Developer tools, Actions.
- **Switch on a command first**: buttons are only made for commands switched on in Settings.
- **Home Assistant would not create a button**: the buttons made before the failure are kept;
  press the button again to finish.

## A Windows store certificate cannot be used

Check the certificate with **Check certificate files** after choosing it. The message says which:

- **No certificate with thumbprint ...**: it was removed from your Personal store (Current User).
  Choose another one, or import it again.
- **Expired**: choose the renewed certificate.
- **Needs a PIN or another prompt**: the key is on a smart card or protected by a password. The
  agent runs in the background with nobody to answer, so it cannot use that key. Use a certificate
  whose key needs no prompt, or a `.p12` file.
- **No usable private key**: the certificate was imported without its key, or its key provider
  is gone. Certificates stored under the older CryptoAPI providers only are not supported.
- The server still refuses the connection: it must trust the certificate's issuer. Intermediate
  certificates are sent only if Windows can chain them to a trusted root.

## Android APK update will not install

An installed app needs an update with the same application ID and signing key.
Locally built APKs can be signed with a development key; GitHub release APKs use
the release key. Use a consistently signed build stream. Uninstalling to change
signing keys removes app data, so account for saved settings first.

## Development checks fail

Dependency downloads need network access and writable Go/Gradle caches. Desktop
integration tests also open loopback sockets, and some Windows tests call native
notification APIs. Permission errors or unavailable desktop services must be
distinguished from assertion failures in ordinary application logic.

Use the checks in [Contributing](../CONTRIBUTING.md) and report the exact failing
command and error. Include OS/app versions, transport, steps to reproduce, and
sanitized logs. Remove passwords, tokens, and token-bearing UI URLs. Report
security issues through the [private security process](../SECURITY.md).

## Android notifications are not forwarded

1. Settings > Notification forwarding: the switch is on and the app is ticked. Only
   apps with a launcher icon are listed.
2. Notification access shows **Granted** (also on the Permissions tab). If Android's
   switch is greyed out, open Satellite's App info, tap the menu and choose
   **Allow restricted settings**, then try again.
3. Reporting is on and the selected transport is configured. A notification is only
   sent while that transport works; it is retried for up to 5 minutes.
4. The notification is not one of the skipped kinds: ongoing (music, navigation),
   a group summary, empty, or a repeat of the same title and text within 10 seconds.
5. Some phones stop apps that run in the background. Allow Satellite to ignore
   battery optimisation (Permissions tab) so Android keeps the listener bound.
