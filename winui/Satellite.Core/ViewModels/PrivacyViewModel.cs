using System.Collections.ObjectModel;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization.Metadata;
using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;
using Satellite.Core.Settings;

namespace Satellite.Core.ViewModels;

/// <summary>The Privacy page: the pause, where data goes, and what is shared.</summary>
public sealed partial class PrivacyViewModel : ObservableObject
{
    private static readonly JsonSerializerOptions Readable = new()
    {
        WriteIndented = true,
        // The text is only shown and copied, so "é" can stay "é".
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        TypeInfoResolver = AgentJson.Default,
    };

    private readonly AppSession session;

    [ObservableProperty]
    public partial bool IsPaused { get; private set; }

    [ObservableProperty]
    public partial string PauseTitle { get; private set; } = "Privacy pause is off";

    /// <summary>Exactly what Satellite would send right now.</summary>
    [ObservableProperty]
    public partial string Json { get; private set; } = "";

    public ObservableCollection<PrivacyOutputViewModel> Outputs { get; } = [];

    public IReadOnlyList<PrivacyGroupViewModel> Groups { get; } =
        [.. SensorCatalog.Groups.Select(g => new PrivacyGroupViewModel(g))];

    public PrivacyViewModel(AppSession session)
    {
        this.session = session;
        session.StatusChanged += Update;
        Update();
    }

    public Task PauseAsync(int minutes) => session.PausePrivacyAsync(minutes);

    public Task ResumeAsync() => session.PausePrivacyAsync(0);

    private void Update()
    {
        if (session.Status is not { } status)
        {
            return;
        }
        IsPaused = status.PrivacyPause.Paused;
        PauseTitle = IsPaused
            ? $"Paused, {Text.Countdown(status.PrivacyPause.RemainingSeconds)} left"
            : "Privacy pause is off";
        Json = status.Telemetry.ValueKind == JsonValueKind.Object
            ? JsonSerializer.Serialize(status.Telemetry, (JsonTypeInfo<JsonElement>)Readable.GetTypeInfo(typeof(JsonElement)))
            : "{}";
        Outputs.Sync(status.Privacy.Outputs, (row, o) => row.Name == o.Name, o => new PrivacyOutputViewModel(o.Name), (row, o) => row.Update(o));

        var permissions = status.Privacy.Permissions.ToDictionary(p => p.Key);
        foreach (var group in Groups)
        {
            group.Update(permissions);
        }
    }
}

public sealed partial class PrivacyOutputViewModel(string name) : ObservableObject
{
    public string Name { get; } = name;

    /// <summary>What goes there, in one line.</summary>
    [ObservableProperty]
    public partial string Data { get; private set; } = "";

    [ObservableProperty]
    public partial string Host { get; private set; } = "";

    [ObservableProperty]
    public partial bool IsOn { get; private set; }

    internal void Update(PrivacyOutput output)
    {
        Data = output.Name switch
        {
            "MQTT" => "Readings, discovery details and availability. Screen pictures go separately as images.",
            "Home Assistant (mobile app)" => "One device with a sensor for each reading",
            "Telemetry webhook" => "Readings with device name, platform and app version",
            "JSON API" => "The current readings, on request",
            "Log webhook" => "Log events, separate from readings",
            _ => output.Data,
        };
        Host = output.Host;
        IsOn = output.Enabled;
    }
}

public sealed partial class PrivacyGroupViewModel(SensorRiskGroup group) : ObservableObject
{
    public PrivacyRisk Risk => group.Risk;

    public string Title => group.Title;

    public string Contents => group.Contents;

    public string RiskLabel => group.RiskLabel;

    public IReadOnlyList<PrivacyItemViewModel> Items { get; } =
        [.. SensorCatalog.In(group.Risk).Select(s => new PrivacyItemViewModel(s))];

    /// <summary>Such as "3 of 4 on".</summary>
    [ObservableProperty]
    public partial string OnCount { get; private set; } = "";

    [ObservableProperty]
    public partial Tone CountTone { get; private set; }

    internal void Update(IReadOnlyDictionary<string, PrivacyPermission> permissions)
    {
        foreach (var item in Items)
        {
            item.Update(permissions.GetValueOrDefault(item.Key));
        }
        var on = Items.Count(i => i.IsOn);
        OnCount = $"{on} of {Items.Count(i => i.IsSupported)} on";
        CountTone = on == 0 ? Tone.Neutral : group.Risk switch
        {
            PrivacyRisk.Critical => Tone.Critical,
            PrivacyRisk.High => Tone.Caution,
            _ => Tone.Good,
        };
    }
}

public sealed partial class PrivacyItemViewModel(SensorSwitch sensor) : ObservableObject
{
    public string Key => sensor.Key;

    public string Title => sensor.Title;

    public string Shares => sensor.Shares;

    [ObservableProperty]
    public partial bool IsOn { get; private set; }

    [ObservableProperty]
    public partial bool IsSupported { get; private set; } = true;

    /// <summary>On, Off, Paused, or Not available when this computer can't read it.</summary>
    [ObservableProperty]
    public partial string State { get; private set; } = "Off";

    internal void Update(PrivacyPermission? permission)
    {
        IsSupported = permission is { Supported: true };
        IsOn = permission is { Supported: true, Enabled: true };
        State = !IsSupported ? "Not available" : !IsOn ? "Off" : permission!.Paused ? "Paused" : "On";
    }
}
