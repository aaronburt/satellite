# Privacy statement

Last reviewed: 7 November 2026. Applies to Satellite for Windows, Linux, and Android.

I do not collect or share your device data through Satellite. The apps do not send
your readings, credentials, configuration, or logs to me. There is no Satellite
account, developer collection server, advertising, usage analytics, or automatic
crash reporting built into the apps.

You choose whether to report information and which MQTT broker or webhook receives
it. Satellite does not send a second copy to its developer.

## Where your information goes

Satellite reads device state to show it locally and report it to destinations you
configure. The word "telemetry" in the app means these device readings.

- **MQTT:** readings, device discovery information, and online/offline status go
  to the broker you enter. Home Assistant and other clients with access to the
  relevant topics can receive them.
- **Webhooks:** readings go to the URL you enter. Desktop also has a separate,
  optional log webhook. Logs can include device names, connection details,
  notification contents, and remote commands. Both desktop webhooks are off by
  default. Android uses one of MQTT, a webhook or the Home Assistant API; desktop can
  use MQTT, a webhook and the Home Assistant API together.
- **Home Assistant (desktop):** with the mobile app transport on, readings go to the
  Home Assistant address you enter, as sensors of one registered device. Your
  long-lived access token is sent once, to register; afterwards only the
  registration's private webhook id is used.
- **Test buttons:** testing a connection or webhook contacts the destination you
  specify. A telemetry test sends real device readings.

Choosing a hosted broker or webhook means sharing information with its operator.
Its access controls, storage, and any onward sharing are outside Satellite's
control. Use TLS/HTTPS where available: unencrypted connections can expose
readings and credentials to others on the network.

## What you control and what can be shared

**Windows and Linux:** no broker or webhook destination is configured initially.
CPU, memory, and network counters are enabled locally by default. Other sensor
and remote-control switches are off. Depending on the switches and platform,
readings can include storage and GPU statistics, battery state, local IP and
Wi-Fi name, presence and idle time, session and display state, process names,
exact window titles, media titles and artists, microphone/webcam usage, and
(on Windows) a low-resolution screen thumbnail and opt-in iCUE RGB device colours.
Snapshots also include a timestamp and whether a battery is present. MQTT
discovery includes the configured device ID and app version. The default ID is
based on your hostname; desktop telemetry webhooks include your actual hostname
even if you change that ID.

**Android:** no broker or webhook is configured initially, but reporting is on by
default and starts sending once a working destination is saved. Read-only
sensors are reported as a group, without individual sensor switches: battery and
charging, power and screen state, the time of the last boot, free storage, network type, ringer mode,
and software versions. Wi-Fi name and carrier name require permission; without
it, the app sends a status placeholder. Reports also identify the installation
using a locally generated random ID, device name, manufacturer, and model.
Optional media-volume and microphone-mute controls, including their reported
states, are off until enabled. You can pause reporting and revoke permissions.

**Android notification forwarding** is off by default and needs two things from
you: switching it on, and granting Android's Notification access in system
settings. It then forwards only the apps you pick. For those apps the title and
text of each notification are sent, when it is posted, to the destination you
chose, and a removal is reported without content. Notifications from any other app
are not read. Ongoing notifications, group summaries, empty notifications and
Satellite's own are skipped. Nothing about a notification is stored on the phone.
Notification text can contain private messages, codes and account details, so
pick apps with care and use TLS/HTTPS. Turning the switch off, un-picking an app,
or removing Notification access in system settings stops it at once.

The microphone and webcam features do not record or upload audio or video.

The Windows tray's **Quick Privacy Pause** temporarily stops the High and
Critical privacy groups: presence/idle time, session lock, media details, active
process, window titles, microphone/webcam usage, iCUE RGB colours, and all screen thumbnails. Choose
5, 15, 30, or 60 minutes; the tray shows a countdown and can resume early. Saved
sensor choices are preserved. The deadline includes time asleep; restarting
Satellite ends the pause. Sensitive readings are filtered from MQTT, telemetry
webhooks and their retries/tests, and local snapshot/preview endpoints. Cached
previews are cleared. Other telemetry and enabled remote commands continue.
Requests already sent and copies held by destinations, browsers or the dedicated UI client cannot be
retracted.

The dedicated Windows UI uses Microsoft Edge WebView2 with a separate local
browser profile under the user's local cache directory (`Satellite/WebView2`).
That profile can retain browser storage and cached UI content between window
sessions. The window loads the same authenticated local HTTP interface as a
browser; closing it leaves the background agent running.

The optional Windows iCUE RGB sensor reads supported devices' LED colours,
device models, and hashed device identifiers. It does not publish raw serial
numbers or change lighting. Readings go to the same enabled telemetry outputs
as other sensors. Screen-reactive RGB effects can reveal screen or application
activity, so RGB readings are included in privacy pause.

The Windows screen thumbnail is off by default. When you turn it on, Satellite
sends a picture of your main screen with each telemetry update (every 5 seconds
by default), 200 pixels on its longest side by default (adjustable, never above 400), to your MQTT broker. The screen is scaled down by Windows
as it is copied, so no full-size screenshot is held in memory, and thumbnails are
never written to disk or retained by the broker. Ordinary text is unreadable at
that size, but large headings may be guessable and the picture shows the general
kind of thing on your screen.
Nothing is captured while the PC is locked. If you have Satellite's local web UI
open on its Sensors tab, the latest thumbnail is also shown there; it is kept in
memory only, shared only with that page, which needs the web UI's access token, and dropped
when you turn the thumbnail off. If NVIDIA sensors are on, Windows'
Desktop Duplication and the graphics card shrink the screen instead; the
full-size frame stays in video memory only while it is shrunk and is never
copied to normal memory or disk.
On Android, the location permission is used to read the Wi-Fi network name.
It is also used for the optional "Locate phone" control: only if you switch that
on, and only when Home Assistant asks, the app reads the phone's position once
and sends it to your Home Assistant (over MQTT, where it is retained on your
broker until you turn the control off, or through the Home Assistant API). It
never reads or sends location on its own schedule, and the position is not stored
on the phone.
On the Home Assistant transport, the optional "Add buttons to Home Assistant" action, only when you
tap it, uses your access token to create up to three button helpers in your Home Assistant
(Ring, Stop ringing, Locate); it sends nothing anywhere else.
On Android there is an optional anti-theft switch, "Device admin", off by default
and confirmed on Android's own screen. While it is on, Android will not let the app
be uninstalled until you switch it off, the app can lock the screen when Home
Assistant asks (if you enabled "Lock phone"), and it tells your Home Assistant, over
your chosen transport, each time a wrong PIN, pattern or password is entered, with
the number of wrong tries and the time. It cannot see what was typed, and it does
not ask for the ability to wipe the phone or change its password.
On Android there is an optional "Report calls" switch on the Permissions tab, off by default. Turning it
on asks Android for the call log permission. While it is on, the app watches the phone's call log and, each
time a call ends, tells your Home Assistant, over your chosen transport, the other party's number and
contact name (if the phone has one), whether the call was answered, missed or rejected, how long it lasted
and when it started. It also adds two sensors, the number of unread missed calls and the type of the last call,
which hold no numbers or names. Calls already in the log when you switch it on are not reported, and nothing
is stored on the phone beyond the position it has reached in the log. Turning the switch off, or taking the
permission away in Android's settings, stops all of this.

The desktop web interface is served by the app and listens on your own computer
by default. The separate JSON endpoint is off by default. Changing the listening
address can make these interfaces reachable from other devices; access requires
the relevant token or API key. On Linux, the app also offers the same management
features to other programs that run under your own user account, through a private
socket that other users of the computer and the network cannot reach.

Enabling remote controls or notifications also gives clients allowed to publish
to the relevant MQTT topics the ability to trigger those features. On Windows,
notifications containing a web link can open that link automatically in your
default browser. This includes enabled MQTT notifications and notifications
triggered by manual or enabled automatic update checks.

## Update checks and GitHub

Satellite does not poll GitHub for updates by default.

- **Windows and Linux:** automatic checks are off unless you enable them. A
  manual check still contacts GitHub while automatic checks are off. On Windows,
  a manual check also downloads and opens an available installer. Background
  downloads and installer launches require the separate auto-update setting,
  which defaults to off. The installer requires user interaction to finish.
- **Android:** checking starts from the Check for updates button in Settings.
  If a newer version is found, that action also downloads its APK. Installation
  requires a separate confirmation. There is no scheduled background check.

Checks request release information from GitHub. GitHub and services handling
downloads or opened web links receive ordinary connection information, including
your connection's IP address and request headers. The desktop update request
identifies Satellite and its version; Android identifies itself as
`SatelliteAndroid`. Release checks do not include your sensor readings,
credentials, or installation ID.

## Local storage and deletion

Desktop settings are saved in `satellite/config.json` under your operating
system's user configuration directory. This includes credentials in plaintext,
such as the Home Assistant access token and the password of a mutual TLS
certificate bundle (the certificate files themselves stay where you keep them). The
Home Assistant registration is saved beside it in `home_assistant.json`.
Exported settings also contain credentials; exports are encrypted only if you
provide a passphrase.

Android keeps settings in app-private storage and encrypts saved broker passwords,
webhook tokens, Home Assistant access tokens, the webhook ids of Home Assistant
mobile app registrations, and imported client certificates (with their passwords)
using Android Keystore. A client certificate chosen from the
device's credential store is kept there: Satellite saves only its alias and a
description, and the private key never leaves the system. Older plaintext secrets are migrated
on opening the settings store. Android app backup is disabled. Downloaded update
APKs are also kept in app-private storage.

Satellite does not keep a persistent history of sensor readings on disk. It
holds current readings and pending webhook deliveries in memory. Brokers, Home
Assistant, and webhook receivers can retain their own copies, including retained
MQTT messages and history. Pausing reporting or uninstalling Satellite does not
erase those copies.

To remove local settings, stop the desktop agent and delete its configuration
directory, or clear Android's app storage/uninstall the app. Delete any exports
and destination-side records separately.

If you choose to send me a bug report, logs, or screenshots, I receive what you
submit through that channel. That is a separate, deliberate action; check its
contents before sharing.

## Checking this statement

The [implementation review](docs/privacy-review.md) links these claims to the
source code and records what was checked and the limits of that verification.
Report privacy-related vulnerabilities through the [security policy](SECURITY.md).
