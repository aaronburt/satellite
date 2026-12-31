# Desktop HTTP API

The Windows and Linux Go agent exposes a local HTTP API for status,
configuration, actions, connection tests, updates, and logs. The Android app
does not expose these HTTP endpoints. Routes and handlers are implemented in
[`server.go`](../windows/internal/webui/server.go).

## Connect and authenticate

1. On Windows, select **Open in Browser** in the Satellite tray menu to open
   the authenticated URL. **Open Satellite** uses the same API in a dedicated
   window. Alternatively, start `satellite.exe --debug`. On Linux, start
   `./satellite --debug`, or ask a running agent for the URL over its
   [local socket](#the-local-socket-on-linux); `--headless` alone does not open
   the management API over TCP.
2. Use the address printed in debug output or opened by the tray menu, for
   example `http://127.0.0.1:12345/?token=YOUR_WEB_UI_TOKEN`. The default bind
   address is `127.0.0.1`, and port `0` selects an available port. Replace the
   example port with the actual port from your running agent.
3. Send the URL's `token` value as the `X-API-Token` header on every `/api/*`
   request. These routes are available only while WebUI is enabled. If the
   listener remains running with WebUI disabled, they return HTTP 404.

The token is temporary. Stopping the HTTP server or restarting Satellite
invalidates it; reopen the WebUI to obtain the current address and token.
The API also accepts `?token=YOUR_WEB_UI_TOKEN`, which is useful for browser
clients such as `EventSource`. Prefer the header for scripts so the token stays
out of request URLs. Keep tokens and token-bearing URLs out of shared logs.

| Endpoint family | Header | Query alternative | Availability |
| --- | --- | --- | --- |
| `/api/*` | `X-API-Token: <WebUI token>` | `token=<WebUI token>` | WebUI enabled |
| `/json` | `X-API-Key: <configured API key>` | `api_key=<configured API key>` | JSON endpoint enabled |

The `/json` API key is a separate, persistent configuration value. It does not
authenticate `/api/*`. The default loopback listener is reachable only from the
same machine; a LAN bind changes who can connect to these management endpoints.

### The local socket on Linux

On Linux the agent also serves `/api/*` on a Unix socket while it runs, with or
without `--headless`. The [GNOME app](../gnome/README.md) uses it. The socket is
`$XDG_RUNTIME_DIR/satellite/agent.sock`; without that variable, which a login session
and its systemd services have, there is no socket. Its folder has mode `0700` and the
socket `0600`, so only the user who runs the agent, and root, can connect. That is the authentication: no token is needed,
and it works while the WebUI is off. The web page and `/json` are not served there.

```sh
curl --silent --show-error --fail-with-body \
  --unix-socket "$XDG_RUNTIME_DIR/satellite/agent.sock" http://localhost/api/status
```

One endpoint exists only on the socket. `POST /api/web-ui` with `{"enabled":true}`
switches the WebUI on and returns its `url`, token included.
`{"enabled":false}` switches it off again.

If the socket cannot be made, the agent logs a warning and keeps reporting. When two
agents run at once, the first one keeps the socket.

### PowerShell quick start

Replace both placeholders with values from your current WebUI URL:

```powershell
$base = 'http://127.0.0.1:12345'
$headers = @{ 'X-API-Token' = 'YOUR_WEB_UI_TOKEN' }

$status = Invoke-RestMethod -Uri "$base/api/status" -Headers $headers
$status.mqtt_status
$status.telemetry

Invoke-RestMethod -Uri "$base/api/capabilities" -Headers $headers
Invoke-RestMethod -Uri "$base/api/config" -Headers $headers
```

With curl on Linux/macOS:

```sh
SATELLITE_URL='http://127.0.0.1:12345'
SATELLITE_TOKEN='YOUR_WEB_UI_TOKEN'
curl --silent --show-error --fail-with-body \
  -H "X-API-Token: $SATELLITE_TOKEN" "$SATELLITE_URL/api/status"
```

## Endpoint overview

Use the following HTTP methods. JSON request bodies should use
`Content-Type: application/json`. `/api/*` request bodies are limited to 1 MiB.

| Method | Path | Request body | Result |
| --- | --- | --- | --- |
| GET | `/api/status` | None | MQTT status, last telemetry snapshot, the list of enabled sensors, update status |
| GET | `/api/diagnostics` | None | MQTT, Home Assistant, Home Assistant commands (the websocket that receives remote commands) and telemetry webhook connection diagnostics |
| POST | `/api/diagnostics/test` | `{"transport":"mqtt"}`, `{"transport":"home_assistant"}` or `{"transport":"telemetry_webhook"}` | Test the saved connection and return a credential-free result |
| GET | `/api/screen-thumbnail` | None | Latest screen thumbnail as a JPEG (only while the screen thumbnail sensor is on) |
| GET | `/api/displays` | None | Connected displays, with number, device name, primary flag, position, and resolution |
| GET | `/api/capabilities` | None | OS name and supported-feature booleans |
| GET | `/api/config` | None | Current configuration, with selected secrets blanked |
| POST | `/api/config` | Partial configuration object | Save and apply configuration |
| POST | `/api/config/export` | `{"passphrase":"optional passphrase"}` or `{}` | Download a `.satconfig` file |
| POST | `/api/config/import` | JSON import object or multipart form | Import and apply configuration |
| POST | `/api/privacy/pause` | `{"duration_seconds":900}` | Start, replace or (with `0`) end the privacy pause |
| POST | `/api/action` | `{"action":"test_toast"}` | Execute a local action |
| POST | `/api/test-connection` | MQTT settings object | Test a broker connection |
| POST | `/api/test-webhook` | Log webhook settings object | Send a test log event |
| POST | `/api/test-telemetry-webhook` | Telemetry webhook settings object | Send a live telemetry snapshot |
| POST | `/api/test-home-assistant` | `home_assistant` settings object | Check the URL, token and Mobile App integration; registers nothing |
| POST | `/api/home-assistant/buttons` | None | Add one-tap command buttons to this computer's device in Home Assistant, using the saved URL and token (an administrator's). Returns `success`, `code`, `message`, `created` and `already_there`; a failure to reach or use Home Assistant is a normal 200 reply with `success: false` |
| POST | `/api/test-tls` | `tls` settings object | Load the client certificate and CA files and report subject and expiry; connects nowhere |
| GET | `/api/tls/store-certificates` | None | The certificates in the Windows certificate store (Current User, Personal) that the mutual TLS picker offers: `{"supported": bool, "certificates": [...]}`. `supported` is false, with an empty list, on Linux |
| GET | `/api/update` | None | Current update-check status |
| POST | `/api/update/check` | None | Check GitHub for a release now |
| GET | `/api/logs/stream` | None | Server-sent event stream of new logs |
| POST | `/api/web-ui` | `{"enabled":true}` | Switch the WebUI on or off and return its URL; only on the [local socket](#the-local-socket-on-linux) |
| GET | `/json` | None | Last telemetry snapshot; uses `X-API-Key` |

Every `/api/*` endpoint accepts only the methods listed for it; anything
else returns HTTP 405. `/api/status`, `/api/capabilities`,
`/api/displays`, `/api/screen-thumbnail` and `/api/logs/stream` also send `Allow: GET`. `HEAD` is not supported and
returns 405. The WebUI-enabled check (404) and token check (401) run
before the method check.

## Status and capabilities

`GET /api/status` returns an object with:

| Field | Meaning |
| --- | --- |
| `mqtt_status` | `Disconnected`, `Connecting`, or `Connected` |
| `connections` | The same MQTT and telemetry webhook diagnostics returned by `/api/diagnostics` |
| `telemetry` | Last collected snapshot; fields depend on enabled sensors and platform support |
| `sensors` | Every sensor that is switched on and supported here, each with a ready-to-show reading (see below). Empty list when none are on |
| `update_status` | Update-check status, or `null` if no checker is configured |
| `privacy_pause` | Quick privacy pause status: `paused`, `until` (RFC 3339 timestamp; zero time when no deadline is set), and `remaining_seconds` (rounded up) |

Snapshot fields, including `cpu_percent`, `memory_percent`, `has_battery`, and
the Unix-seconds `timestamp`, are defined in
[`types.go`](../windows/internal/telemetry/types.go). This endpoint reads the
last snapshot rather than triggering a fresh collection.

On Windows x64, enabling `expose.icue_rgb` adds an optional `rgb` object with
iCUE connection status, devices, and per-LED RGBA values. The Sensors list adds
an `icue_rgb` card with connection and device counts. See the
[RGB payload reference](mqtt-and-webhooks.md#icue-rgb-state-windows-x64).

`GET /api/icue-sdk` uses the same web UI authentication and reports `supported`,
`available`, and `status` (`ready`, `missing`, `unavailable`, or `unsupported`).
It checks local DLL locations and required SDK exports without changing config,
connecting to iCUE, or downloading anything. `unavailable` means a DLL was found
but could not be loaded as the expected SDK. The Settings checkbox uses this
endpoint for user-managed SDK setup and retries while waiting for installation.

During a privacy pause, High and Critical privacy readings are
omitted from `telemetry`, `/json`, and `sensors`; screen-thumbnail requests return
404. Configured sensor switches remain unchanged. On Windows, the tray menu and
tooltip show the countdown. The pause ends automatically at its deadline, on early
resume, or when Satellite exits.

`POST /api/privacy/pause` starts a pause on any platform, from the moment of the
request, replacing one that is already running. `duration_seconds` is required: a
whole number from 1 to 86400 (24 hours), or `0` to resume now. Anything else
returns HTTP 400 and leaves the current pause alone. The reply is
`{"success": true, "privacy_pause": {...}}`, with the same `privacy_pause` object
as `/api/status`:

```json
{
  "success": true,
  "privacy_pause": {
    "paused": true,
    "until": "2026-12-31T12:15:00Z",
    "remaining_seconds": 900
  }
}
```

Each entry of `sensors` has `id`, `group`, `label`, `value`, `state` and
optionally `detail`, `percent` (draws a gauge), `level` (`mid` or `high`, for
colouring the gauge), and, for the screen preview, `image` and `frame_ts`
(Unix seconds of the latest frame, absent until one is captured). Numbered
display previews also include `display` and have IDs such as
`screen_thumbnail_display_2`. A disconnected display stays listed as waiting,
with the value `Display unavailable` and no `frame_ts`. `state` is
`ok`, `active`, `warn`, `idle` or `waiting`; `waiting` means the sensor is on but
has no reading yet. A GPU or drive gets one entry per adapter or volume (ids
`gpu0`, `disk:C:`). The list is built in
[`sensors.go`](../windows/internal/webui/sensors.go), so what the web UI shows
and what you read here always agree.

`GET /api/screen-thumbnail` returns the latest frame as `image/jpeg`, or 404
when the sensor is off, unsupported, or nothing has been captured yet. Add
`thumb=1` to `/api/status` while you are showing the preview: the agent only
captures the screen for the preview for about 15 seconds after the last such
request (it keeps capturing for MQTT regardless).

With numbered displays selected, use `/api/screen-thumbnail?display=2` for
Display 2. The default (omitted `display`, or `display=0`) is available only in
primary-display compatibility mode. A valid but unselected or disconnected
display returns 404; a malformed number or a number outside 0–64 returns 400.
`GET /api/displays` lists connected Windows displays as objects with `id`,
`name`, `device`, `primary`, `x`, `y`, `width`, and `height`. Positions can be
negative. Unsupported platforms return an empty list; enumeration failures
return 503. Like all management routes, this endpoint requires the WebUI token.
Save `screen_thumbnail_displays: [1, 2, 3]` through `/api/config` to choose
displays, or `[]` to keep the existing primary-screen image. Duplicate numbers
are removed and selections are sorted; invalid numbers are rejected.

`GET /api/capabilities` returns `os` and feature flags such as `cpu`, `battery`,
`media_control`, and `notifications`. These describe platform support, not
whether each feature is enabled in configuration. The complete fields are in
[`capabilities.go`](../windows/internal/capabilities/capabilities.go).

### Connection diagnostics

`GET /api/diagnostics` returns `mqtt` and `telemetry_webhook` objects. Each has
`status`, `since`, `attempts`, `reconnects`, `publishes`, `failures`, and
`recent_errors` (the latest five failures, oldest first). Optional timestamps are
`last_attempt`, `last_connected`, `last_disconnected`, `last_published`, and
`next_retry`. Timestamps use RFC 3339. `current_error`, when present, has `at`,
`operation`, `code`, `message`, and `hint`; history entries have the same shape.
Messages and hints use fixed descriptions and omit raw network errors, server
addresses, credentials, and telemetry values.

MQTT status is `disabled`, `connecting`, `connected`, or `disconnected`.
Webhook status is `disabled`, `unconfigured`, `waiting`, `sending`, `retrying`,
`healthy`, or `failed`. `unavailable` means the server has no webhook tracker.
Attempts count MQTT connection attempts or webhook HTTP delivery attempts.
Publishes count successful **telemetry state** writes, excluding discovery,
availability, thumbnails, and manual tests. MQTT uses QoS 0, so these writes have
no broker acknowledgement and do not prove Home Assistant received them. A
successful webhook delivery requires HTTP 2xx and does not prove downstream
processing. Suppressed, unchanged snapshots do not increment counters.

Counters and history stay in memory. MQTT resets its diagnostics when MQTT
settings or the node ID change; webhook diagnostics reset when its URL, bearer
token, or enabled state changes. Restarting Satellite resets both. Recovery
clears the active error for that operation and retains the bounded history.
`next_retry` only describes an already scheduled retry. A failed webhook without
one can still be attempted again by the normal reporting loop.

`POST /api/diagnostics/test` uses saved settings. MQTT tests connect and
authenticate with an independent temporary client ID, without publishing or
testing topic access. Webhook tests send the last collected telemetry snapshot
to the enabled, saved URL. They do not change live reporting counters. Results
have `success`, `message`, and `duration_ms`; failures also have `code` and
`hint`. Network failures return HTTP 200 with `success: false`; invalid or
unconfigured test requests return HTTP 400. These endpoints use the same web UI
authentication and availability checks as the other management routes. The GET
endpoint sends `Allow: GET` on HTTP 405; the test endpoint sends `Allow: POST`.

## Read and save configuration

`GET /api/config` returns the configuration model from
[`config.go`](../windows/internal/config/config.go). The saved MQTT password,
telemetry webhook bearer token, log webhook secret, PKCS#12 password
(`tls.pkcs12_password`) and Home Assistant access token
(`home_assistant.access_token`) are returned as empty strings. The `/json` API key remains present, so treat the response as sensitive.

`POST /api/config` accepts a partial object. Omitted fields retain their saved
values, including omitted fields inside nested objects. Empty strings for the
secrets listed above also retain their saved values, so an empty string
never clears a secret. A blank `tls.pkcs12_password` is kept only while
`tls.pkcs12_file` is unchanged, and a blank `home_assistant.access_token` only while
`home_assistant.url` points at the same instance, so a secret never follows a different file
or server.

To clear a saved secret, list it in `clear_secrets`. The allowed names are
`mqtt.password`, `telemetry_webhook.bearer_token`, `webhook.secret`, and
`tls.pkcs12_password`, and `home_assistant.access_token`;
listing a name twice is harmless. `clear_secrets` can be combined with other
changes in the same request:

```sh
curl --silent --show-error --fail-with-body -X POST \
  -H "X-API-Token: $SATELLITE_TOKEN" -H 'Content-Type: application/json' \
  -d '{"clear_secrets":["mqtt.password","webhook.secret"]}' \
  "$SATELLITE_URL/api/config"
```

The whole request is checked before anything is saved. It is rejected with
`400` and nothing changes when `clear_secrets` is not a list of strings, names
an unknown secret, or names a secret that the same request also sets to a
non-empty value. Error messages name the field but never include secret values.

For example, enable background update checks and set the MQTT heartbeat:

```powershell
$body = @{ check_updates = $true; heartbeat_sec = 90 } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "$base/api/config" -Headers $headers `
    -ContentType 'application/json' -Body $body
```

The normal response is `{"success":true}`. Saving also reapplies the running
settings and restarts MQTT. A new `interval_sec` takes effect immediately: the
next collection runs one full new interval after the save.

Changing `bind_address`, `port`, or `webui_port` can move the listener. For a port
change, supply the same desired value for both `port` and `webui_port`. A move
adds a `listen` object to the response, for example:

```json
{
  "success": true,
  "listen": { "moved": true, "host": "127.0.0.1", "port": 12346 }
}
```

Use the returned host and port for subsequent requests. A listener move retains
the current token. Invalid or unavailable listen settings return HTTP 400.

## Export and import configuration

Exports include credentials. Supply a nonempty `passphrase` to encrypt the
export; `{}` produces an unencrypted export. The response is an
`application/octet-stream` attachment named `satellite-config-<node_id>.satconfig`.

```powershell
$exportBody = @{ passphrase = 'YOUR_EXPORT_PASSPHRASE' } | ConvertTo-Json
Invoke-WebRequest -Method Post -Uri "$base/api/config/export" -Headers $headers `
    -ContentType 'application/json' -Body $exportBody -OutFile './device.satconfig'
```

Import the exported file as a JSON string in `content`:

```powershell
$importBody = @{
    content = Get-Content -LiteralPath './device.satconfig' -Raw
    passphrase = 'YOUR_EXPORT_PASSPHRASE'
    reset_node_id = $false
} | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "$base/api/config/import" -Headers $headers `
    -ContentType 'application/json' -Body $importBody
```

Alternatively, send a multipart form with `file`, optional `passphrase`, and
optional `reset_node_id` fields. `reset_node_id` defaults to `true`, adapting the
imported node/client identity to the current machine. Set it to `false` to keep
the imported identity, as in the example.

Successful imports return `success`, `source_app_version`, `is_newer_version`,
and `node_id`, plus `listen` if the listener moved. They save and apply the
imported configuration, including restarting MQTT. A missing or incorrect
encryption passphrase returns HTTP 422; invalid import data returns HTTP 400.

## Execute an action

`POST /api/action` accepts an action name in a JSON object:

```powershell
Invoke-RestMethod -Method Post -Uri "$base/api/action" -Headers $headers `
    -ContentType 'application/json' -Body '{"action":"test_toast"}'
```

`test_toast` queues a desktop test notification and returns `{"success":true}`;
that response confirms the request was accepted, not that the OS displayed it.
Other canonical action names are `lock`, `display_sleep`, `media_play_pause`,
`media_play`, `media_pause`, `media_next`, `media_prev`, `media_stop`,
`volume_mute`, `volume_up`, and `volume_down`. They act on the machine running
Satellite, and support depends on its OS and desktop session.

The authenticated HTTP action handler calls the action registry directly; it
does not check the MQTT `expose` switches. Unknown or failed actions return
HTTP 400 with `{"success":false,"error":"..."}`. See
[`actions.go`](../windows/internal/actions/actions.go) for action aliases.

## Test MQTT and webhooks

These endpoints perform a test without saving the supplied settings:

| Path | Example JSON body |
| --- | --- |
| `/api/test-connection` | `{"broker":"tcp://127.0.0.1:1883","username":"satellite","password":"YOUR_BROKER_PASSWORD","client_id":"satellite-api-test","topic_prefix":"satellite","insecure_tls":false}` |
| `/api/test-webhook` | `{"url":"https://example.com/logs","secret":"YOUR_LOG_SECRET"}` |
| `/api/test-telemetry-webhook` | `{"url":"https://example.com/telemetry","bearer_token":"YOUR_WEBHOOK_TOKEN"}` |

For example, test an MQTT connection:

```powershell
$mqttBody = @{
    broker = 'tcp://127.0.0.1:1883'
    username = 'satellite'
    password = 'YOUR_BROKER_PASSWORD'
    client_id = 'satellite-api-test'
    topic_prefix = 'satellite'
    insecure_tls = $false
} | ConvertTo-Json
$result = Invoke-RestMethod -Method Post -Uri "$base/api/test-connection" `
    -Headers $headers -ContentType 'application/json' -Body $mqttBody
if (-not $result.success) { throw $result.error }
```

A blank MQTT password reuses the saved password only when the supplied broker
and username match the saved configuration. For webhook tests, a blank URL
uses the saved URL; a blank secret/token reuses the saved value only when the
resolved URL matches the saved URL. Sending `{}` therefore tests a saved
webhook destination. The telemetry test collects and sends a fresh snapshot.

Tests return HTTP 200 for both success and a connection/delivery failure:
inspect the JSON `success` boolean and `error` string. Invalid JSON returns
HTTP 400. Test webhook requests send real HTTP requests to the chosen destination.

## Check for updates

`GET /api/update` returns cached update information. `POST /api/update/check`
performs a new GitHub release check and returns its result:

```powershell
Invoke-RestMethod -Uri "$base/api/update" -Headers $headers
Invoke-RestMethod -Method Post -Uri "$base/api/update/check" -Headers $headers
```

The normal status fields are `checked_at` (RFC 3339 timestamp), `available`,
`current_version`, `latest_version`, `release_url`, and optional `error`.
On Windows, a manual check downloads an available release installer, verifies its
size and GitHub SHA-256 digest, and opens it for the user to finish updating.
Missing installer assets or digests fail without launching anything. Background
checks only do this when `auto_update` and `check_updates` are enabled.
Linux users install updates manually. A failed check or installation attempt returns
HTTP 500 with the status object and its `error` field. Without a configured
checker, GET returns `available: false` and `current_version`; POST returns
HTTP 503. See [`updater.go`](../windows/internal/updater/updater.go).

## Stream logs

`GET /api/logs/stream` returns `Content-Type: text/event-stream`. Each new log
event is a JSON object in an SSE `data:` line with `timestamp` (Unix seconds),
`time` (RFC 3339), `node_id`, `level`, `category`, and `message`. Comment lines
keep the connection alive. The stream sends new events; it has no replay, and
a slow client can miss events.

Use curl's unbuffered mode in PowerShell (press Ctrl+C to stop):

```powershell
curl.exe --no-buffer --header "X-API-Token: $($headers['X-API-Token'])" "$base/api/logs/stream"
```

On Linux/macOS:

```sh
curl --no-buffer -H "X-API-Token: $SATELLITE_TOKEN" \
  "$SATELLITE_URL/api/logs/stream"
```

Browser `EventSource` clients can use
`/api/logs/stream?token=YOUR_WEB_UI_TOKEN` because they cannot set a custom
authentication header.

## Read the separate JSON snapshot endpoint

Enable **JSON endpoint** in WebUI settings (`json_enabled: true`) and obtain its
configured `api_key`. This endpoint can remain available when WebUI is disabled:

```powershell
$jsonHeaders = @{ 'X-API-Key' = 'YOUR_CONFIGURED_API_KEY' }
Invoke-RestMethod -Uri "$base/json" -Headers $jsonHeaders
```

`GET /json` returns the snapshot directly, without the `mqtt_status` or
`update_status` wrapper from `/api/status`. `/json/` is also accepted. The
snapshot is the last collected value. A disabled endpoint returns HTTP 404;
an invalid or missing API key returns HTTP 401. The `api_key` query parameter
is also accepted and takes precedence over the header when nonempty.

## Go client example

This standalone program reads status and configuration using the standard
library. Save it as `api-example.go`. Using the PowerShell quick-start variables,
run it with:

```powershell
$env:SATELLITE_URL = $base
$env:SATELLITE_TOKEN = $headers['X-API-Token']
go run ./api-example.go
```

On Linux/macOS, export the curl example's variables with
`export SATELLITE_URL SATELLITE_TOKEN`, then run `go run ./api-example.go`.
The program prints configuration, including the `/json` API key when configured.

```go
package main

import (
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"strings"
	"time"
)

func callAPI(client *http.Client, method, endpoint, token string, body io.Reader) ([]byte, error) {
	req, err := http.NewRequest(method, endpoint, body)
	if err != nil {
		return nil, err
	}
	req.Header.Set("X-API-Token", token)
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("%s: %s", resp.Status, data)
	}
	return data, nil
}

func main() {
	base := strings.TrimRight(os.Getenv("SATELLITE_URL"), "/")
	token := os.Getenv("SATELLITE_TOKEN")
	if base == "" || token == "" {
		log.Fatal("Set SATELLITE_URL and SATELLITE_TOKEN from the current WebUI URL")
	}
	client := &http.Client{Timeout: 15 * time.Second}
	for _, path := range []string{"/api/status", "/api/config"} {
		data, err := callAPI(client, http.MethodGet, base+path, token, nil)
		if err != nil {
			log.Fatal(err)
		}
		fmt.Printf("%s: %s\n", path, data)
	}
}
```

To save a setting instead, make this call inside `main` using the same client:

```go
body := strings.NewReader(`{"check_updates":true}`)
data, err := callAPI(client, http.MethodPost, base+"/api/config", token, body)
if err != nil {
	log.Fatal(err)
}
fmt.Println(string(data))
```

`callAPI` checks HTTP errors. When using it for the connection-test endpoints,
also decode the response JSON and check `success`, even when HTTP is 200.

## Errors and limits

| HTTP status | Meaning |
| --- | --- |
| 200 | Successful request, or a completed connection/webhook test whose JSON may report failure |
| 400 | Invalid JSON/settings/import data, or an unknown/failed action |
| 401 | Missing or invalid WebUI token or `/json` API key |
| 404 | WebUI/API disabled, JSON endpoint disabled, or unknown route |
| 405 | Unsupported method for the endpoint |
| 422 | Configuration import requires a passphrase, or decryption failed |
| 500 | Configuration save/export failure, unavailable action registry, or failed update check |
| 503 | Update checker unavailable for a manual check |

Most operation errors return `{"success":false,"error":"..."}`. Authentication
errors return an `error` field without `success`. Update-check failures use the
update-status object. Some method and routing errors are plain text, so inspect
the HTTP status and content type before decoding every response as JSON.
Oversized bodies are capped at 1 MiB; handlers that report a JSON decode failure
return HTTP 400 rather than a uniform HTTP 413.

See [troubleshooting](troubleshooting.md#desktop-web-ui-or-json-cannot-be-opened)
for listener and authentication problems.
