using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Satellite.Core.Agent;

namespace Satellite.Core.Settings;

/// <summary>
/// The agent's saved settings, and the changes on their way to it. Settings are
/// named by their path in the config, such as <c>expose.cpu</c>. Only what
/// changed is sent, so a setting this app does not know is never touched.
/// </summary>
public sealed class ConfigStore(AgentClient client, TimeProvider? time = null)
{
    /// <summary>
    /// How long a switch waits before it is saved. The agent reconnects to MQTT
    /// on every save, so flipping five switches in a row should be one save.
    /// </summary>
    public static readonly TimeSpan SaveDelay = TimeSpan.FromMilliseconds(600);

    // Settings the agent leaves out of its reply while they are unset, with the
    // value it then uses.
    private const string MediaCommands = "expose.media_commands";
    private const string MediaPermissions = "expose.media_permissions";
    private const string LockCooldown = "lock_cooldown_sec";
    private const int DefaultLockCooldown = 60;

    private readonly TimeProvider clock = time ?? TimeProvider.System;
    private readonly SemaphoreSlim saving = new(1, 1);
    private Dictionary<string, JsonNode?> pending = [];
    private JsonObject saved = [];
    private int generation;

    /// <summary>Raised after the values changed: loaded, edited, saved, or put back after a failed save.</summary>
    public event Action? Changed;

    /// <summary>Raised when a switch could not be saved. The old value is back by then.</summary>
    public event Action<string>? SaveFailed;

    public bool IsLoaded { get; private set; }

    public async Task LoadAsync(CancellationToken cancel = default)
    {
        var loaded = await client.GetConfigAsync(cancel);
        saved = loaded;
        IsLoaded = true;
        Changed?.Invoke();
    }

    public bool GetBool(string path) => Read(path) switch
    {
        { } node when node.GetValueKind() is JsonValueKind.True => true,
        // Older configs have one switch for media readings and media commands.
        null when path == MediaCommands => GetBool("expose.media_control"),
        // No list of permissions means every media command is allowed.
        null when path.StartsWith(MediaPermissions + ".", StringComparison.Ordinal) && Read(MediaPermissions) is null => true,
        _ => false,
    };

    public string GetString(string path) =>
        Read(path) is { } node && node.GetValueKind() == JsonValueKind.String ? node.GetValue<string>() : "";

    public double GetNumber(string path) => Read(path) switch
    {
        { } node when node.GetValueKind() == JsonValueKind.Number =>
            double.Parse(node.ToJsonString(), CultureInfo.InvariantCulture),
        null when path == LockCooldown => DefaultLockCooldown,
        _ => 0,
    };

    public IReadOnlyList<string> GetStrings(string path) =>
        Read(path) is JsonArray list
            ? [.. list.Where(n => n?.GetValueKind() == JsonValueKind.String).Select(n => n!.GetValue<string>())]
            : [];

    public IReadOnlyList<int> GetIntegers(string path) =>
        Read(path) is JsonArray list
            ? [.. list.Where(n => n?.GetValueKind() == JsonValueKind.Number).Select(n => int.Parse(n!.ToJsonString(), CultureInfo.InvariantCulture))]
            : [];

    /// <summary>
    /// Changes one setting now and saves it shortly after, together with any
    /// other change made in the meantime.
    /// </summary>
    public void Set(string path, JsonNode? value) => Set([new(path, value)]);

    public void Set(IReadOnlyCollection<KeyValuePair<string, JsonNode?>> changes)
    {
        foreach (var (path, value) in changes)
        {
            if (path.StartsWith(MediaPermissions + ".", StringComparison.Ordinal))
            {
                SetMediaPermission(path[(MediaPermissions.Length + 1)..], value);
            }
            else
            {
                pending[path] = value;
            }
        }
        Changed?.Invoke();
        _ = SaveSoonAsync(++generation);
    }

    /// <summary>Saves waiting switches now. Call it before the window closes.</summary>
    public async Task FlushAsync()
    {
        generation++;
        try
        {
            await SaveAsync([]);
        }
        catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
        {
            // SaveAsync already put the values back.
            SaveFailed?.Invoke(ex.Message);
        }
    }

    /// <summary>
    /// Saves a form's values now, along with any waiting switches. On failure
    /// nothing was saved, the switches go back, and the agent's reason is thrown.
    /// </summary>
    public async Task<AgentReply> SaveAsync(IReadOnlyCollection<KeyValuePair<string, JsonNode?>> values)
    {
        await saving.WaitAsync();
        var sending = pending;
        pending = [];
        try
        {
            foreach (var (path, value) in values)
            {
                sending[path] = value;
            }
            if (sending.Count == 0)
            {
                return new AgentReply { Success = true };
            }
            inFlight = sending;
            var reply = await client.SaveConfigAsync(BuildPatch(sending));
            if (reply.Listen is { Moved: true } listen)
            {
                client.MoveTo(client.Address.MovedTo(listen));
            }
            // The agent tidies some values and makes an API key when one is
            // needed, so read back what it really saved.
            saved = await ReloadOrMergeAsync(sending);
            return reply;
        }
        finally
        {
            inFlight = null;
            saving.Release();
            Changed?.Invoke();
        }
    }

    private Dictionary<string, JsonNode?>? inFlight;

    private async Task<JsonObject> ReloadOrMergeAsync(Dictionary<string, JsonNode?> sent)
    {
        try
        {
            return await client.GetConfigAsync();
        }
        catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
        {
            // The save itself worked. Keep what was sent until the next load.
            var merged = (JsonObject)saved.DeepClone();
            Merge(merged, BuildPatch(sent));
            return merged;
        }
    }

    private async Task SaveSoonAsync(int mine)
    {
        await Task.Delay(SaveDelay, clock);
        if (mine == generation)
        {
            await FlushAsync();
        }
    }

    private void SetMediaPermission(string key, JsonNode? value)
    {
        // The agent reads a missing list as "all allowed" but a list with
        // missing entries as "not allowed", so always send every entry.
        var all = new JsonObject();
        foreach (var name in SensorCatalog.MediaPermissionKeys)
        {
            all[name] = GetBool($"{MediaPermissions}.{name}");
        }
        all[key] = value;
        pending[MediaPermissions] = all;
    }

    // The newest value wins: an edit that waits, then one being saved, then the
    // saved config.
    private JsonNode? Read(string path)
    {
        foreach (var edits in new[] { pending, inFlight })
        {
            if (edits is null)
            {
                continue;
            }
            // Longest first: an edit can replace a whole object, such as one
            // sensor's limits.
            for (var prefix = path; prefix.Length > 0; prefix = prefix.Contains('.') ? prefix[..prefix.LastIndexOf('.')] : "")
            {
                if (edits.TryGetValue(prefix, out var value))
                {
                    return prefix.Length == path.Length ? value : Walk(value, path[(prefix.Length + 1)..]);
                }
            }
        }
        return Walk(saved, path);
    }

    private static JsonNode? Walk(JsonNode? node, string path)
    {
        foreach (var part in path.Split('.'))
        {
            node = node is JsonObject parent && parent.TryGetPropertyValue(part, out var child) ? child : null;
        }
        return node;
    }

    internal static JsonObject BuildPatch(IReadOnlyDictionary<string, JsonNode?> changes)
    {
        var patch = new JsonObject();
        foreach (var (path, value) in changes)
        {
            var parts = path.Split('.');
            var parent = patch;
            foreach (var part in parts[..^1])
            {
                if (parent[part] is not JsonObject next)
                {
                    parent[part] = next = [];
                }
                parent = next;
            }
            parent[parts[^1]] = value?.DeepClone();
        }
        return patch;
    }

    private static void Merge(JsonObject target, JsonObject patch)
    {
        foreach (var (key, value) in patch)
        {
            if (value is JsonObject child && target[key] is JsonObject existing)
            {
                Merge(existing, child);
            }
            else
            {
                target[key] = value?.DeepClone();
            }
        }
    }
}
