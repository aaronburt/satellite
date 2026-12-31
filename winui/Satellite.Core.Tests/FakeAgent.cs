using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Satellite.Core.Agent;
using Satellite.Core.ViewModels;

namespace Satellite.Core.Tests;

/// <summary>
/// Stands in for the agent. It keeps a config and merges partial saves into it
/// as the agent does, and records what it was sent.
/// </summary>
internal sealed class FakeAgent : HttpMessageHandler
{
    private readonly Lock gate = new();
    private readonly Dictionary<string, Func<HttpRequestMessage, string, HttpResponseMessage>> routes = [];

    public JsonObject Config { get; } = (JsonObject)JsonNode.Parse("""
        {
          "node_id": "desktop",
          "mqtt": { "broker": "tcp://10.0.0.2:1883", "username": "sat", "password": "", "topic_prefix": "satellite", "insecure_tls": false },
          "expose": { "cpu": true, "memory": true, "gpu": false, "nvidia_nvml": false, "microphone": true, "media_control": true, "screen_thumbnail": true },
          "sensor_thresholds": { "cpu": { "enabled": false, "warning": 0, "critical": 0 }, "battery": { "enabled": true, "warning": 25, "critical": 5 } },
          "interval_sec": 5,
          "webui_port": 0, "bind_address": "127.0.0.1", "api_key": "",
          "webhook": { "enabled": false, "url": "", "min_level": "info" },
          "tls": {}, "home_assistant": { "enabled": false, "url": "" }, "telemetry_webhook": { "enabled": false, "url": "" }
        }
        """)!;

    public JsonObject Status { get; set; } = Samples.Status();

    public List<(string Path, JsonObject Body)> Posts { get; } = [];

    public List<Uri> Requests { get; } = [];

    public string? Token { get; set; } = "secret";

    /// <summary>When set, saving a config fails with this message.</summary>
    public string? RefuseSaves { get; set; }

    public bool Unreachable { get; set; }

    /// <summary>When set, a save waits for it, to test what happens in the meantime.</summary>
    public TaskCompletionSource? HoldSaves { get; set; }

    public JsonObject? SaveReplyExtra { get; set; }

    public IReadOnlyList<JsonObject> Saves => [.. Posts.Where(p => p.Path == "/api/config").Select(p => p.Body)];

    public FakeAgent On(string path, HttpStatusCode code, string body, string type = "application/json")
    {
        routes[path] = (_, _) => Reply(code, body, type);
        return this;
    }

    public AppSession NewSession(TimeProvider? time = null) =>
        new(new AgentClient(new AgentAddress("127.0.0.1", 5000, "secret"), this), time);

    public async Task<AppSession> LoadedSessionAsync(TimeProvider? time = null)
    {
        var session = NewSession(time);
        await session.LoadAsync();
        await session.RefreshAsync();
        return session;
    }

    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancel)
    {
        cancel.ThrowIfCancellationRequested();
        var body = request.Content is null ? "" : await request.Content.ReadAsStringAsync(cancel);
        var path = request.RequestUri!.AbsolutePath;
        lock (gate)
        {
            Requests.Add(request.RequestUri);
            if (request.Method == HttpMethod.Post)
            {
                Posts.Add((path, body.Length > 0 ? (JsonObject)JsonNode.Parse(body)! : []));
            }
        }
        if (Unreachable)
        {
            throw new HttpRequestException("connection refused");
        }
        if (!request.Headers.TryGetValues("X-API-Token", out var sent) || sent.Single() != Token)
        {
            return Reply(HttpStatusCode.Unauthorized, """{"error":"Unauthorized"}""");
        }
        if (routes.TryGetValue(path, out var route))
        {
            return route(request, body);
        }
        switch (path)
        {
            case "/api/status":
                return Reply(HttpStatusCode.OK, Status.ToJsonString());
            case "/api/capabilities":
                return Reply(HttpStatusCode.OK, """{"os":"windows","cpu":true,"battery":false,"icue_rgb":false,"screen_thumbnail":true}""");
            case "/api/config" when request.Method == HttpMethod.Get:
                return Reply(HttpStatusCode.OK, Config.ToJsonString());
            case "/api/config":
                if (HoldSaves is { } hold)
                {
                    await hold.Task.WaitAsync(cancel);
                }
                if (RefuseSaves is { } reason)
                {
                    return Reply(HttpStatusCode.BadRequest, new JsonObject { ["success"] = false, ["error"] = reason }.ToJsonString());
                }
                Merge(Config, (JsonObject)JsonNode.Parse(body)!);
                var reply = (JsonObject?)SaveReplyExtra?.DeepClone() ?? [];
                reply["success"] = true;
                return Reply(HttpStatusCode.OK, reply.ToJsonString());
            default:
                return Reply(HttpStatusCode.OK, """{"success":true}""");
        }
    }

    public static HttpResponseMessage Reply(HttpStatusCode code, string body, string type = "application/json") =>
        new(code) { Content = new StringContent(body, Encoding.UTF8, type) };

    private static void Merge(JsonObject target, JsonObject patch)
    {
        foreach (var (key, value) in patch)
        {
            if (value is JsonObject child && target[key] is JsonObject existing)
            {
                Merge(existing, child);
            }
            else if (value?.GetValueKind() == JsonValueKind.String && key is "password" && value.GetValue<string>().Length == 0)
            {
                // Blank keeps the saved secret.
            }
            else
            {
                target[key] = value?.DeepClone();
            }
        }
        // The agent never sends secrets back.
        if (target.ContainsKey("broker"))
        {
            target["password"] = "";
        }
    }
}

internal static class Samples
{
    public const long Taken = 1_798_712_517; // 2026-12-31T10:21:57Z

    public static JsonObject Sensor(string id, string group, string label, string value, double? percent = null, string detail = "", string state = "ok")
    {
        var sensor = new JsonObject { ["id"] = id, ["group"] = group, ["label"] = label, ["value"] = value, ["state"] = state };
        if (percent is { } p)
        {
            sensor["percent"] = p;
        }
        if (detail.Length > 0)
        {
            sensor["detail"] = detail;
        }
        return sensor;
    }

    public static JsonObject Status(params JsonObject[] sensors) => new()
    {
        ["reporting_status"] = "connected",
        ["connections"] = new JsonObject
        {
            ["mqtt"] = Connection("connected"),
            ["telemetry_webhook"] = Connection("disabled"),
            ["home_assistant"] = Connection("disabled"),
            ["home_assistant_commands"] = Connection("disabled"),
        },
        ["telemetry"] = new JsonObject { ["timestamp"] = Taken, ["cpu_percent"] = 23.4, ["network_rx_kbs"] = 2150.4, ["network_tx_kbs"] = 48.2 },
        ["sensors"] = new JsonArray([.. sensors]),
        ["update_status"] = new JsonObject { ["available"] = false, ["current_version"] = "0.60", ["latest_version"] = "0.60", ["release_url"] = "https://example.com/r" },
        ["privacy_pause"] = new JsonObject { ["paused"] = false, ["until"] = "0001-01-01T00:00:00Z", ["remaining_seconds"] = 0 },
        ["privacy"] = new JsonObject
        {
            ["permissions"] = new JsonArray(),
            ["outputs"] = new JsonArray(new JsonObject { ["name"] = "MQTT", ["enabled"] = true, ["host"] = "10.0.0.2", ["data"] = "Telemetry" }),
        },
    };

    public static JsonObject Connection(string status, string since = "2026-12-31T08:00:00Z") => new()
    {
        ["status"] = status,
        ["since"] = since,
        ["attempts"] = 2,
        ["reconnects"] = 1,
        ["publishes"] = 1284,
        ["failures"] = 1,
        ["recent_errors"] = new JsonArray(),
    };
}

/// <summary>A clock that only moves when told to, and that is always in UTC.</summary>
internal sealed class TestClock(DateTimeOffset now) : TimeProvider
{
    private readonly List<TestTimer> timers = [];

    public TestClock() : this(DateTimeOffset.FromUnixTimeSeconds(Samples.Taken))
    {
    }

    public override DateTimeOffset GetUtcNow() => now;

    public override TimeZoneInfo LocalTimeZone => TimeZoneInfo.Utc;

    public void Advance(TimeSpan by)
    {
        now += by;
        foreach (var timer in timers.ToList())
        {
            timer.FireIfDue(now);
        }
    }

    public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan dueTime, TimeSpan period)
    {
        var timer = new TestTimer(callback, state, now + dueTime, timers);
        timers.Add(timer);
        return timer;
    }

    private sealed class TestTimer(TimerCallback callback, object? state, DateTimeOffset due, List<TestTimer> owner) : ITimer
    {
        public void FireIfDue(DateTimeOffset now)
        {
            if (now >= due && owner.Remove(this))
            {
                callback(state);
            }
        }

        public bool Change(TimeSpan dueTime, TimeSpan period) => true;

        public void Dispose() => owner.Remove(this);

        public ValueTask DisposeAsync()
        {
            Dispose();
            return ValueTask.CompletedTask;
        }
    }
}

internal static class Eventually
{
    /// <summary>Waits for something that happens on its own shortly.</summary>
    public static async Task TrueAsync(Func<bool> condition, string what)
    {
        for (var i = 0; i < 500; i++)
        {
            if (condition())
            {
                return;
            }
            await Task.Delay(10, TestContext.Current.CancellationToken);
        }
        Assert.Fail($"Timed out waiting for: {what}");
    }
}
