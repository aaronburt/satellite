using System.Collections.Concurrent;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json.Nodes;

namespace Satellite.Desktop.Tests;

/// <summary>Plays the agent, with the readings of the design.</summary>
internal sealed class SampleAgent : IDisposable
{
    private const string Token = "test-token";
    private readonly HttpListener listener = new();
    private readonly int port = FreePort();

    public SampleAgent()
    {
        listener.Prefixes.Add($"http://127.0.0.1:{port}/");
        listener.Start();
        _ = ServeAsync();
    }

    public string Url => $"http://127.0.0.1:{port}/?token={Token}";

    /// <summary>Everything the app changed or started, as "path body".</summary>
    public ConcurrentQueue<string> Posts { get; } = [];

    public void Dispose() => listener.Close();

    private static int FreePort()
    {
        using var probe = new TcpListener(IPAddress.Loopback, 0);
        probe.Start();
        return ((IPEndPoint)probe.LocalEndpoint).Port;
    }

    private async Task ServeAsync()
    {
        while (listener.IsListening)
        {
            HttpListenerContext context;
            try
            {
                context = await listener.GetContextAsync();
            }
            catch (Exception ex) when (ex is HttpListenerException or ObjectDisposedException)
            {
                return;
            }
            _ = Task.Run(() => AnswerAsync(context));
        }
    }

    private async Task AnswerAsync(HttpListenerContext context)
    {
        try
        {
            var path = context.Request.Url!.AbsolutePath;
            if (context.Request.Headers["X-API-Token"] != Token)
            {
                context.Response.StatusCode = 401;
            }
            else if (path == "/api/logs/stream")
            {
                await StreamLogsAsync(context.Response);
            }
            else if (path == "/api/screen-thumbnail")
            {
                await SendAsync(context.Response, "image/jpeg", Picture());
            }
            else
            {
                if (context.Request.HttpMethod == "POST")
                {
                    using var reader = new StreamReader(context.Request.InputStream);
                    Posts.Enqueue($"{path} {await reader.ReadToEndAsync()}");
                }
                var body = path switch
                {
                    "/api/status" => Status().ToJsonString(),
                    "/api/config" when context.Request.HttpMethod == "GET" => Config,
                    "/api/capabilities" => """{"os":"windows"}""",
                    "/api/displays" => """[{"id":1,"name":"Display 1","width":2560,"height":1440,"primary":true},{"id":2,"name":"Display 2","width":1920,"height":1080}]""",
                    "/api/tls/store-certificates" => """{"supported":true,"certificates":[]}""",
                    "/api/icue-sdk" => """{"supported":true,"available":true,"status":"available"}""",
                    _ => """{"success":true}""",
                };
                await SendAsync(context.Response, "application/json", Encoding.UTF8.GetBytes(body));
            }
            context.Response.Close();
        }
        catch (Exception ex) when (ex is HttpListenerException or ObjectDisposedException or IOException)
        {
            // The app went away in the middle of a reply.
        }
    }

    private static async Task SendAsync(HttpListenerResponse response, string type, byte[] body)
    {
        response.ContentType = type;
        response.ContentLength64 = body.Length;
        await response.OutputStream.WriteAsync(body);
    }

    private async Task StreamLogsAsync(HttpListenerResponse response)
    {
        response.ContentType = "text/event-stream";
        response.SendChunked = true;
        (string Time, string Level, string Category, string Message)[] events =
        [
            ("08:03:55", "INFO", "system", "Satellite agent v0.60 started on desktop"),
            ("08:03:56", "INFO", "api", "HTTP server listening on 127.0.0.1:52144"),
            ("08:03:58", "WARN", "mqtt", "MQTT connection error: network is unreachable"),
            ("08:04:07", "ERROR", "action", "Action lock failed: access denied"),
            ("08:04:12", "INFO", "mqtt", "Connected to MQTT broker: tcp://192.168.1.50:1883"),
            ("09:41:17", "WARN", "mqtt", "Ignoring remote command \"media_stop\": not enabled in settings"),
            ("10:12:40", "INFO", "action", "Executing action: media_play_pause"),
            ("10:21:28", "WARN", "webhook", "Telemetry webhook failed: context deadline exceeded"),
        ];
        foreach (var e in events)
        {
            var json = new JsonObject { ["time"] = $"2026-12-31T{e.Time}Z", ["level"] = e.Level, ["category"] = e.Category, ["message"] = e.Message };
            await response.OutputStream.WriteAsync(Encoding.UTF8.GetBytes($"data: {json.ToJsonString()}\n\n"));
            await response.OutputStream.FlushAsync();
        }
        while (listener.IsListening)
        {
            await Task.Delay(1000);
            await response.OutputStream.WriteAsync(": \n\n"u8.ToArray());
            await response.OutputStream.FlushAsync();
        }
    }

    private static byte[] Picture()
    {
        using var image = new Bitmap(320, 180);
        using (var g = Graphics.FromImage(image))
        {
            g.Clear(Color.FromArgb(0x23, 0x40, 0x5c));
            g.FillRectangle(Brushes.WhiteSmoke, 25, 22, 167, 113);
            g.FillRectangle(Brushes.Black, 167, 51, 127, 95);
        }
        using var buffer = new MemoryStream();
        image.Save(buffer, ImageFormat.Jpeg);
        return buffer.ToArray();
    }

    private int tick;

    private JsonObject Status()
    {
        var now = DateTimeOffset.UtcNow;
        var n = tick++;
        var cpu = 23.4 + (6 * Math.Sin(n));
        var rx = 2150 + (900 * Math.Sin(n * 1.3));
        static JsonObject S(string id, string group, string label, string value, double? percent = null, string? detail = null, string state = "ok", string level = "low")
        {
            var s = new JsonObject { ["id"] = id, ["group"] = group, ["label"] = label, ["value"] = value, ["state"] = state };
            if (percent is { } p)
            {
                s["percent"] = p;
                s["level"] = level;
            }
            if (detail is not null)
            {
                s["detail"] = detail;
            }
            return s;
        }
        static JsonObject P(string key, bool on = true) => new() { ["key"] = key, ["enabled"] = on, ["supported"] = true };
        static JsonObject O(string name, bool on, string host) => new() { ["name"] = name, ["enabled"] = on, ["host"] = host, ["data"] = "" };
        string At(double secondsAgo) => now.AddSeconds(-secondsAgo).ToString("O");

        var disk = S("disk:C:", "System", "Disk (C:)", "86%", 86, "412.3 / 476.9 GB", "warn", "mid");
        disk["threshold"] = "warning";
        disk["threshold_message"] = "Warning: at or above 80%";
        var screen = S("screen_thumbnail", "Screen", "Screen preview", "Live", detail: "Updated 4s ago");
        screen["image"] = true;
        screen["frame_ts"] = 1;

        return new JsonObject
        {
            ["reporting_status"] = "connected",
            ["connections"] = new JsonObject
            {
                ["mqtt"] = new JsonObject
                {
                    ["status"] = "connected", ["since"] = At(8000), ["attempts"] = 2, ["reconnects"] = 1, ["publishes"] = 1284, ["failures"] = 1,
                    ["last_published"] = At(2), ["last_connected"] = At(8000), ["recent_errors"] = new JsonArray(),
                },
                ["telemetry_webhook"] = new JsonObject
                {
                    ["status"] = "retrying", ["since"] = At(8000), ["attempts"] = 219, ["publishes"] = 212, ["failures"] = 7,
                    ["last_published"] = At(480), ["next_retry"] = At(-30),
                    ["current_error"] = new JsonObject { ["at"] = At(30), ["message"] = "The server did not respond in time.", ["hint"] = "Check the address, port, firewall and whether the server is running." },
                    ["recent_errors"] = new JsonArray(
                        new JsonObject { ["at"] = At(270), ["message"] = "The webhook server returned an error.", ["hint"] = "Check the receiver’s health and logs." },
                        new JsonObject { ["at"] = At(30), ["message"] = "The server did not respond in time.", ["hint"] = "Check the address, port, firewall and whether the server is running." }),
                },
                ["home_assistant"] = new JsonObject { ["status"] = "disabled" },
                ["home_assistant_commands"] = new JsonObject { ["status"] = "disabled" },
            },
            ["telemetry"] = new JsonObject { ["timestamp"] = now.ToUnixTimeSeconds(), ["cpu_percent"] = Math.Round(cpu, 1), ["network_rx_kbs"] = Math.Round(rx, 1), ["network_tx_kbs"] = 48.2, ["hostname"] = "desktop" },
            ["sensors"] = new JsonArray(
                S("cpu", "System", "Processor", $"{cpu:0.0}%", cpu), S("memory", "System", "Memory", "57%", 57, "18.2 / 31.9 GB"),
                S("gpu0", "System", "GeForce RTX 4070", "31.0%", 31, "58°C, 74 W, 3.8 / 12.0 GB"), disk,
                S("disk:D:", "System", "Disk (D:)", "34%", 34, "640.0 / 1862.0 GB"), S("battery", "System", "Battery", "82%", 82, "Plugged in"),
                S("uptime", "System", "Uptime", "3d 5h"), S("update_pending", "System", "Windows Update", "Up to date"),
                S("network", "Network", "Network traffic", "Down 2.1 MB/s", detail: "Up 48.2 kB/s"),
                S("local_ip", "Network", "IPv4 address", "192.168.1.42"), S("wifi", "Network", "Wi-Fi", "HomeNet-5G", detail: "Signal 78%"),
                S("user_presence", "Session", "User", "Active", detail: "Idle for 12s"), S("session_lock", "Session", "Session", "Unlocked"),
                S("display_state", "Session", "Display", "On"), S("fullscreen", "Session", "Fullscreen", "Windowed"),
                S("system_theme", "Session", "Theme", "Dark"), S("active_window", "Session", "Foreground app", "Code.exe"),
                S("media_control", "Media & devices", "Media player", "Midnight City", detail: "M83, playing in Spotify"),
                S("audio_output", "Media & devices", "Audio output", "Speakers (Realtek Audio)"),
                S("microphone", "Media & devices", "Microphone", "In use", state: "warn"), S("webcam", "Media & devices", "Webcam", "Not in use"),
                S("icue_rgb", "Media & devices", "iCUE RGB", "3 RGB devices", detail: "142 LEDs, read only"), screen),
            ["update_status"] = new JsonObject { ["available"] = false, ["current_version"] = "0.60", ["latest_version"] = "0.60", ["release_url"] = "" },
            ["privacy_pause"] = new JsonObject { ["paused"] = false, ["until"] = "0001-01-01T00:00:00Z", ["remaining_seconds"] = 0 },
            ["privacy"] = new JsonObject
            {
                ["permissions"] = new JsonArray(
                    P("cpu"), P("memory"), P("gpu"), P("nvidia_nvml"), P("storage"), P("network"), P("uptime"), P("battery"), P("system_theme"), P("update_pending"),
                    P("local_ip"), P("wifi"), P("audio_output"), P("display_state"), P("fullscreen"),
                    P("user_presence"), P("icue_rgb"), P("session_lock"), P("media_control"), P("active_window"),
                    P("window_title", false), P("microphone"), P("webcam"), P("screen_thumbnail")),
                ["outputs"] = new JsonArray(
                    O("MQTT", true, "192.168.1.50"), O("Home Assistant (mobile app)", false, "Not configured"), O("Telemetry webhook", true, "example.com"),
                    O("JSON API", false, "This device"), O("Log webhook", false, "Not configured")),
            },
        };
    }

    private const string Config = """
        {
          "node_id": "desktop", "interval_sec": 5, "lock_cooldown_sec": 60,
          "mqtt": { "broker": "tcp://192.168.1.50:1883", "username": "satellite", "password": "", "topic_prefix": "satellite" },
          "expose": {
            "cpu": true, "memory": true, "gpu": true, "storage": true, "network": true, "uptime": true, "battery": true, "system_theme": true, "update_pending": true,
            "local_ip": true, "wifi": true, "audio_output": true, "display_state": true, "fullscreen": true,
            "user_presence": true, "icue_rgb": true, "session_lock": true, "media_control": true, "active_window": true,
            "microphone": true, "webcam": true, "screen_thumbnail": true, "remote_lock": true, "notifications": true,
            "media_permissions": { "play_pause": true, "stop": false, "next": true, "previous": true, "mute": true, "volume_up": true, "volume_down": true }
          },
          "sensor_thresholds": { "storage": { "enabled": true, "warning": 80, "critical": 95 } },
          "check_updates": true, "bind_address": "127.0.0.1",
          "telemetry_webhook": { "enabled": true, "url": "https://example.com/hook" }, "webhook": { "min_level": "info" }, "home_assistant": {}, "tls": {}
        }
        """;
}
