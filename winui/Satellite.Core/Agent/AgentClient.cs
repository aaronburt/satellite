using System.Net;
using System.Net.Http.Headers;
using System.Runtime.CompilerServices;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization.Metadata;

namespace Satellite.Core.Agent;

/// <summary>The agent answered, but refused the request. The message is the agent's own.</summary>
public class AgentException(string message) : Exception(message);

/// <summary>The token no longer works: the agent restarted or its web server was switched off.</summary>
public sealed class AgentSessionEndedException() : AgentException("Satellite was restarted. Open it again from the tray icon.");

/// <summary>The agent could not be reached at all.</summary>
public sealed class AgentUnreachableException(Exception inner)
    : Exception("Satellite is not answering. It may have been closed.", inner);

/// <summary>
/// Talks to the agent's local HTTP API. Every call throws one of the exceptions
/// above, or <see cref="OperationCanceledException"/>, and nothing else.
/// </summary>
public sealed class AgentClient : IDisposable
{
    // The slowest call is adding buttons to Home Assistant, which the agent
    // itself gives 45 seconds. An update check may download an installer.
    private static readonly TimeSpan DefaultTimeout = TimeSpan.FromSeconds(60);
    private static readonly TimeSpan UpdateTimeout = TimeSpan.FromMinutes(10);

    private readonly HttpClient http;
    private volatile AgentAddress address;

    public AgentClient(AgentAddress address, HttpMessageHandler? handler = null)
    {
        this.address = address;
        // The agent is on this computer, so a system proxy must never see the token.
        http = new HttpClient(handler ?? new SocketsHttpHandler { UseProxy = false, AllowAutoRedirect = false })
        {
            Timeout = Timeout.InfiniteTimeSpan,
        };
    }

    public AgentAddress Address => address;

    /// <summary>Points the client at a new address, for example after a save moved the listener.</summary>
    public void MoveTo(AgentAddress next) => address = next;

    public Task<AgentStatus> GetStatusAsync(bool wantScreenPictures, CancellationToken cancel = default) =>
        GetAsync(wantScreenPictures ? "/api/status?thumb=1" : "/api/status", AgentJson.Default.AgentStatus, cancel);

    public Task<JsonObject> GetConfigAsync(CancellationToken cancel = default) =>
        GetAsync("/api/config", AgentJson.Default.JsonObject, cancel);

    public Task<AgentReply> SaveConfigAsync(JsonObject changes, CancellationToken cancel = default) =>
        PostAsync("/api/config", changes, cancel);

    /// <summary>Which features this platform supports, by config key. The "os" entry is left out.</summary>
    public async Task<IReadOnlyDictionary<string, bool>> GetCapabilitiesAsync(CancellationToken cancel = default)
    {
        var raw = await GetAsync("/api/capabilities", AgentJson.Default.JsonObject, cancel).ConfigureAwait(false);
        var result = new Dictionary<string, bool>();
        foreach (var (key, value) in raw)
        {
            if (value?.GetValueKind() is JsonValueKind.True or JsonValueKind.False)
            {
                result[key] = value.GetValue<bool>();
            }
        }
        return result;
    }

    public async Task<PrivacyPause> PausePrivacyAsync(TimeSpan duration, CancellationToken cancel = default)
    {
        var reply = await PostAsync("/api/privacy/pause",
            new JsonObject { ["duration_seconds"] = (long)duration.TotalSeconds }, cancel).ConfigureAwait(false);
        return reply.PrivacyPause ?? new PrivacyPause();
    }

    public Task RunActionAsync(string action, CancellationToken cancel = default) =>
        PostAsync("/api/action", new JsonObject { ["action"] = action }, cancel);

    /// <summary>Runs one of the "test these settings" endpoints. A failed test throws with the reason.</summary>
    public Task<AgentReply> TestAsync(string endpoint, JsonObject settings, CancellationToken cancel = default) =>
        PostAsync(endpoint, settings, cancel);

    public async Task<DiagnosticTestResult> TestSavedConnectionAsync(string transport, CancellationToken cancel = default)
    {
        using var response = await SendAsync(HttpMethod.Post, "/api/diagnostics/test",
            JsonBody(new JsonObject { ["transport"] = transport }), DefaultTimeout, cancel).ConfigureAwait(false);
        return await ReadAsync(response, AgentJson.Default.DiagnosticTestResult, cancel).ConfigureAwait(false);
    }

    /// <summary>Asks GitHub for a newer version now. On Windows this also opens the installer if there is one.</summary>
    public async Task<UpdateStatus> CheckForUpdatesAsync(CancellationToken cancel = default)
    {
        using var response = await SendAsync(HttpMethod.Post, "/api/update/check", null, UpdateTimeout, cancel).ConfigureAwait(false);
        var status = await ReadAsync(response, AgentJson.Default.UpdateStatus, cancel).ConfigureAwait(false);
        return status.Error.Length > 0 ? throw new AgentException(status.Error) : status;
    }

    public Task<IReadOnlyList<DisplayInfo>> GetDisplaysAsync(CancellationToken cancel = default) =>
        GetAsync("/api/displays", AgentJson.Default.IReadOnlyListDisplayInfo, cancel);

    public Task<StoreCertificates> GetStoreCertificatesAsync(CancellationToken cancel = default) =>
        GetAsync("/api/tls/store-certificates", AgentJson.Default.StoreCertificates, cancel);

    public Task<IcueSdkStatus> GetIcueSdkAsync(CancellationToken cancel = default) =>
        GetAsync("/api/icue-sdk", AgentJson.Default.IcueSdkStatus, cancel);

    /// <summary>The latest screen picture, or null when there is none to show.</summary>
    public async Task<byte[]?> GetScreenPictureAsync(int display, CancellationToken cancel = default)
    {
        var path = display > 0 ? $"/api/screen-thumbnail?display={display}" : "/api/screen-thumbnail";
        using var response = await SendAsync(HttpMethod.Get, path, null, DefaultTimeout, cancel).ConfigureAwait(false);
        if (response.StatusCode == HttpStatusCode.NotFound)
        {
            return null;
        }
        await ThrowIfRefusedAsync(response, cancel).ConfigureAwait(false);
        return await Guard(() => response.Content.ReadAsByteArrayAsync(cancel), cancel).ConfigureAwait(false);
    }

    public async Task<ExportedConfig> ExportConfigAsync(string passphrase, CancellationToken cancel = default)
    {
        using var response = await SendAsync(HttpMethod.Post, "/api/config/export",
            JsonBody(new JsonObject { ["passphrase"] = passphrase }), DefaultTimeout, cancel).ConfigureAwait(false);
        await ThrowIfRefusedAsync(response, cancel).ConfigureAwait(false);
        var content = await Guard(() => response.Content.ReadAsByteArrayAsync(cancel), cancel).ConfigureAwait(false);
        var name = response.Content.Headers.ContentDisposition?.FileName?.Trim('"');
        return new ExportedConfig(string.IsNullOrEmpty(name) ? "satellite-config.satconfig" : name, content);
    }

    public Task<AgentReply> ImportConfigAsync(byte[] file, string passphrase, bool useThisComputersName, CancellationToken cancel = default) =>
        PostAsync("/api/config/import", new JsonObject
        {
            ["content"] = Encoding.UTF8.GetString(file),
            ["passphrase"] = passphrase,
            ["reset_node_id"] = useThisComputersName,
        }, cancel);

    /// <summary>
    /// New log events as they happen, until the agent closes the stream or
    /// <paramref name="cancel"/> is set. There is no replay of older events.
    /// </summary>
    public async IAsyncEnumerable<LogEvent> StreamLogsAsync([EnumeratorCancellation] CancellationToken cancel = default)
    {
        using var response = await SendAsync(HttpMethod.Get, "/api/logs/stream", null, DefaultTimeout, cancel).ConfigureAwait(false);
        await ThrowIfRefusedAsync(response, cancel).ConfigureAwait(false);
        using var stream = await Guard(() => response.Content.ReadAsStreamAsync(cancel), cancel).ConfigureAwait(false);
        using var reader = new StreamReader(stream, Encoding.UTF8);
        while (await Guard(() => reader.ReadLineAsync(cancel).AsTask(), cancel).ConfigureAwait(false) is { } line)
        {
            // Lines that start with ":" only keep the connection open.
            if (line.StartsWith("data:", StringComparison.Ordinal)
                && TryParse(line["data:".Length..], out var entry))
            {
                yield return entry;
            }
        }
    }

    public void Dispose() => http.Dispose();

    private static bool TryParse(string json, out LogEvent entry)
    {
        entry = null!;
        try
        {
            entry = JsonSerializer.Deserialize(json, AgentJson.Default.LogEvent)!;
            return entry is not null;
        }
        catch (JsonException)
        {
            return false;
        }
    }

    private async Task<T> GetAsync<T>(string path, JsonTypeInfo<T> type, CancellationToken cancel)
    {
        using var response = await SendAsync(HttpMethod.Get, path, null, DefaultTimeout, cancel).ConfigureAwait(false);
        await ThrowIfRefusedAsync(response, cancel).ConfigureAwait(false);
        return await ReadAsync(response, type, cancel).ConfigureAwait(false);
    }

    private async Task<AgentReply> PostAsync(string path, JsonObject body, CancellationToken cancel)
    {
        using var response = await SendAsync(HttpMethod.Post, path, JsonBody(body), DefaultTimeout, cancel).ConfigureAwait(false);
        await ThrowIfRefusedAsync(response, cancel).ConfigureAwait(false);
        var reply = await ReadAsync(response, AgentJson.Default.AgentReply, cancel).ConfigureAwait(false);
        if (!reply.Success)
        {
            // Connection tests report a failure with HTTP 200.
            throw new AgentException(FirstText(reply.Error, reply.Message, "Satellite could not do that."));
        }
        return reply;
    }

    private static StringContent JsonBody(JsonObject body) =>
        new(body.ToJsonString(), Encoding.UTF8, "application/json");

    private async Task<HttpResponseMessage> SendAsync(HttpMethod method, string path, HttpContent? body, TimeSpan timeout, CancellationToken cancel)
    {
        var target = address;
        using var request = new HttpRequestMessage(method, new Uri(target.BaseUri, path)) { Content = body };
        request.Headers.Add("X-API-Token", target.Token);
        request.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("*/*"));
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancel);
        deadline.CancelAfter(timeout);
        var response = await Guard(
            () => http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token), cancel).ConfigureAwait(false);
        if (response.StatusCode == HttpStatusCode.Unauthorized)
        {
            response.Dispose();
            throw new AgentSessionEndedException();
        }
        return response;
    }

    private static async Task ThrowIfRefusedAsync(HttpResponseMessage response, CancellationToken cancel)
    {
        if (response.IsSuccessStatusCode)
        {
            return;
        }
        var error = "";
        if (response.Content.Headers.ContentType?.MediaType == "application/json")
        {
            error = (await ReadAsync(response, AgentJson.Default.AgentReply, cancel).ConfigureAwait(false)).Error;
        }
        throw new AgentException(FirstText(error, $"Satellite refused the request (HTTP {(int)response.StatusCode})."));
    }

    private static async Task<T> ReadAsync<T>(HttpResponseMessage response, JsonTypeInfo<T> type, CancellationToken cancel)
    {
        var bytes = await Guard(() => response.Content.ReadAsByteArrayAsync(cancel), cancel).ConfigureAwait(false);
        try
        {
            return JsonSerializer.Deserialize(bytes, type) ?? throw new JsonException("empty reply");
        }
        catch (JsonException)
        {
            throw new AgentException($"Satellite sent a reply this app does not understand (HTTP {(int)response.StatusCode}).");
        }
    }

    // Turns every way a local connection can fail into AgentUnreachableException,
    // but leaves the caller's own cancellation alone.
    private static async Task<T> Guard<T>(Func<Task<T>> call, CancellationToken cancel)
    {
        try
        {
            return await call().ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is HttpRequestException or IOException
            || (ex is OperationCanceledException && !cancel.IsCancellationRequested))
        {
            throw new AgentUnreachableException(ex);
        }
    }

    private static string FirstText(params string[] options) => options.First(o => !string.IsNullOrWhiteSpace(o));
}
