# Satellite for Android

An Android companion app that reports device state to Home Assistant over MQTT,
with device discovery, periodic or event-driven updates, and optional audio
controls. It can alternatively send telemetry to an HTTP webhook, or straight
to the Home Assistant API with a long-lived access token. Every encrypted
connection supports mutual TLS (a client certificate and a private CA).

[Documentation index](../docs/README.md) | [Architecture](../docs/architecture.md) |
[Protocol reference](../docs/mqtt-and-webhooks.md) | [Troubleshooting](../docs/troubleshooting.md) |
[Privacy](../PRIVACY.md)

## Install and configure

1. Download the `.apk` from a [Satellite release](https://github.com/aaronburt/satellite/releases)
   and install it. Android may ask you to allow installation from that source.
2. Open the app and choose MQTT, Webhook or Home Assistant in Settings. These
   are alternative transports; selecting another one stops the previous one.
3. For MQTT, enter the broker host, port, credentials, and TLS choice. Configure
   Home Assistant's MQTT integration to use the same broker. For a webhook,
   enter its URL and optional bearer token. For Home Assistant, enter its URL
   and a long-lived access token (this sends sensors only; controls need MQTT, except
   Find my phone, which also works here).
   To require a client certificate, import a `.p12` / `.pfx` file (or choose one
   already installed on the device) and, if your
   server uses a private CA, its certificate under Mutual TLS.
   See the [protocol reference](../docs/mqtt-and-webhooks.md#mutual-tls-android).
4. Set the device name, reporting mode, and interval. Enable reporting on the
   Status screen. Event-driven mode also keeps periodic reporting as a safety net.
5. Grant the permissions needed for the readings you want. In Entities, explicitly
   enable supported media-volume or microphone-mute controls if needed; controls
   are disabled by default.
6. Optional: **Find my phone**. Enable *Find my phone* and *Locate phone* in Entities
   to ring the phone and ask where it is from Home Assistant, over MQTT or the Home
   Assistant transport. Locating needs precise and "all the time" location, and
   Do Not Disturb access lets the alarm override Do Not Disturb. On the Home
   Assistant transport the Entities screen can also add one-tap Ring, Stop ringing and
   Locate buttons to the phone's device (needs an administrator's token). See
   [Find my phone](../docs/mqtt-and-webhooks.md#find-my-phone-android).
7. Optional: **Device admin** (anti-theft), a switch on the Permissions tab. While it is
   on, Android will not uninstall Satellite until you switch it off, *Lock phone* in
   Entities can lock the screen from Home Assistant, and wrong unlock attempts are
   reported to Home Assistant. Off by default; it only asks to lock the screen and
   watch unlock attempts, never to wipe the phone. See
   [Device admin](../docs/mqtt-and-webhooks.md#device-admin-anti-theft-android).
8. Optional: **Report calls**, a switch on the Permissions tab. It asks for the call log
   permission, then tells Home Assistant about each call (who, answered or missed, how
   long) and adds *Missed calls* and *Last call* sensors. Off by default; it reports
   calls from the moment you switch it on, never the history already in the log. See
   [Call log](../docs/mqtt-and-webhooks.md#call-log-android).
9. Optional: forward notifications from apps you pick, under Settings >
   Notification forwarding. It needs Notification access, which the Permissions tab
   links to, and is off until you turn it on. See
   [Notification forwarding](../docs/mqtt-and-webhooks.md#notification-forwarding-android).

On a physical phone, use the broker's LAN address rather than `localhost` or
`10.0.2.2`. The standard Android emulator uses `10.0.2.2` to reach the development
host. The foreground notification indicates reporting is running; pausing
reporting stops the service. A configured, enabled installation can restart
reporting after reboot.

The app includes an APK update flow using GitHub Releases. Updates must match the
installed application's ID and signing key. The application ID is
`uk.co.aaronburt.satellite`.

## Build from source

Use JDK 21 to match CI, the committed Gradle wrapper, and the Android SDK.
Set `ANDROID_HOME` or create an untracked `local.properties` with `sdk.dir`.
The app currently declares compile SDK 37, target SDK 36, and minimum SDK 26.
CI installs `platforms;android-37.2` and `build-tools;37.0.0`; consult
[`app/build.gradle.kts`](app/build.gradle.kts) and
[CI](../.github/workflows/android-ci.yml) when matching SDK packages.

Run from `android/` on Windows:

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat test lint
```

On Linux/macOS, substitute `./gradlew` for `.\gradlew.bat`.
The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

For a minified release build:

```powershell
.\gradlew.bat :app:assembleRelease
```

The APK is written under `app/build/outputs/apk/release/`. Without
`keystore.properties`, this build uses the local Android debug keystore, which
must already exist (a debug build creates it). Official releases use a separate
release key, so a development-signed APK cannot update an official installation.

## Testing and releases

See [Android testing](docs/testing.md) for JVM checks, device tests, and broker
integration prerequisites. The [Docker environment](docker/README.md) supplies a
local Mosquitto broker and Home Assistant for integration checks.

The shared [release workflow](../.github/workflows/release.yml) reads the version
from `windows/internal/config/config.go` and builds the signed APK alongside the
desktop artifacts. Local builds use the Android Gradle defaults unless version
properties are supplied. See [Contributing](../CONTRIBUTING.md) for versioning,
signing secrets, and release steps.

Dependency versions are maintained in [`libs.versions.toml`](gradle/libs.versions.toml).
The [development plan](docs/development-plan.md), [research](docs/research.md),
[sensor catalog](docs/sensors.md), and [handoff notes](TODO.md) retain historical
and proposed work; they are not the current feature reference.
