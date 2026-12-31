using System.Collections.ObjectModel;
using System.Globalization;
using System.Text.Json;
using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;

namespace Satellite.Core.ViewModels;

/// <summary>The Sensors page: every reading that is on, as the agent words it.</summary>
public sealed partial class SensorsViewModel : ObservableObject
{
    private const string ScreenGroup = "Screen";
    private static readonly string[] RightGroups = ["Session", "Media & devices"];
    private static readonly string[] GroupOrder = ["System", "Network", "Session", "Media & devices"];

    private readonly AppSession session;

    /// <summary>Processor, memory, each graphics card and network traffic, with their recent history.</summary>
    public ObservableCollection<SensorGraphViewModel> Graphs { get; } = [];

    public ObservableCollection<SensorGroupViewModel> LeftGroups { get; } = [];

    public ObservableCollection<SensorGroupViewModel> RightColumnGroups { get; } = [];

    public ObservableCollection<ScreenPictureViewModel> Pictures { get; } = [];

    [ObservableProperty]
    public partial string Summary { get; private set; } = "Waiting for the first reading";

    [ObservableProperty]
    public partial bool IsPaused { get; private set; }

    [ObservableProperty]
    public partial string PauseText { get; private set; } = "";

    /// <summary>The reading that passed a limit, or how many did. Empty when none has.</summary>
    [ObservableProperty]
    public partial string WarningTitle { get; private set; } = "";

    [ObservableProperty]
    public partial string WarningText { get; private set; } = "";

    [ObservableProperty]
    public partial bool IsWarningCritical { get; private set; }

    /// <summary>True once the agent answered and no sensor is switched on.</summary>
    [ObservableProperty]
    public partial bool IsEmpty { get; private set; }

    [ObservableProperty]
    public partial bool HasPictures { get; private set; }

    public SensorsViewModel(AppSession session)
    {
        this.session = session;
        session.StatusChanged += Update;
        Update();
    }

    public Task PauseAsync(int minutes) => session.PausePrivacyAsync(minutes);

    private void Update()
    {
        if (session.Status is not { } status)
        {
            return;
        }
        var telemetry = new TelemetryNumbers(status.Telemetry);
        var graphs = status.Sensors.Where(SensorGraphViewModel.HasGraph).ToList();
        var pictures = status.Sensors.Where(s => s.Image).ToList();
        var rows = status.Sensors.Except(graphs).Except(pictures).ToList();

        Graphs.Sync(graphs, (row, s) => row.Id == s.Id, s => new SensorGraphViewModel(s.Id), (row, s) => row.Update(s, telemetry));
        SyncGroups(LeftGroups, rows.Where(s => !RightGroups.Contains(s.Group)));
        SyncGroups(RightColumnGroups, rows.Where(s => RightGroups.Contains(s.Group)));
        Pictures.Sync(pictures, (row, s) => row.Id == s.Id, s => new ScreenPictureViewModel(s.Id, session.Client), (row, s) => row.Update(s));
        HasPictures = Pictures.Count > 0;

        IsPaused = status.PrivacyPause.Paused;
        PauseText = IsPaused ? $"Sensitive sensors paused, {Text.Countdown(status.PrivacyPause.RemainingSeconds)} left" : "";
        IsEmpty = status.Sensors.Count == 0 && !IsPaused;
        Summary = telemetry.Timestamp > 0
            ? $"{Text.Count(status.Sensors.Count, "sensor")}, last reading {session.LocalTime(DateTimeOffset.FromUnixTimeSeconds(telemetry.Timestamp))}"
            : "Waiting for the first reading";
        UpdateWarning(status.Sensors);
    }

    private void UpdateWarning(IReadOnlyList<Sensor> sensors)
    {
        var passed = sensors.Where(s => s.Threshold.Length > 0).ToList();
        IsWarningCritical = passed.Any(s => s.Threshold == "critical");
        WarningTitle = passed.Count switch
        {
            0 => "",
            1 => $"{passed[0].Label} is at {passed[0].Value}",
            _ => $"{passed.Count} readings passed a limit",
        };
        WarningText = passed.Count switch
        {
            0 => "",
            1 => Text.Sentence(passed[0].ThresholdMessage),
            _ => string.Join(", ", passed.Select(s => $"{s.Label} {s.Value}")),
        };
    }

    private static void SyncGroups(ObservableCollection<SensorGroupViewModel> target, IEnumerable<Sensor> sensors)
    {
        // A group this version does not know goes last instead of disappearing.
        var groups = sensors.Where(s => s.Group != ScreenGroup).GroupBy(s => s.Group)
            .OrderBy(g => Array.IndexOf(GroupOrder, g.Key) is var i and >= 0 ? i : int.MaxValue)
            .ToList();
        target.Sync(groups, (row, g) => row.Title == g.Key, g => new SensorGroupViewModel(g.Key), (row, g) => row.Update([.. g]));
    }
}

public sealed class SensorGroupViewModel(string title)
{
    public string Title { get; } = title;

    public ObservableCollection<SensorRowViewModel> Rows { get; } = [];

    internal void Update(IReadOnlyList<Sensor> sensors)
    {
        Rows.Sync(sensors, (row, s) => row.Id == s.Id, s => new SensorRowViewModel(s.Id), (row, s) => row.Update(s));
        for (var i = 0; i < Rows.Count; i++)
        {
            Rows[i].IsFirst = i == 0;
        }
    }
}

public sealed partial class SensorRowViewModel(string id) : ObservableObject
{
    public string Id { get; } = id;

    [ObservableProperty]
    public partial string Label { get; private set; } = "";

    [ObservableProperty]
    public partial string Value { get; private set; } = "";

    [ObservableProperty]
    public partial string Detail { get; private set; } = "";

    [ObservableProperty]
    public partial bool HasGauge { get; private set; }

    [ObservableProperty]
    public partial double Percent { get; private set; }

    [ObservableProperty]
    public partial Tone GaugeTone { get; private set; }

    [ObservableProperty]
    public partial Tone ValueTone { get; private set; }

    [ObservableProperty]
    public partial bool IsFirst { get; set; }

    internal void Update(Sensor s)
    {
        Label = s.Label;
        Value = s.Value;
        Detail = s.Detail;
        HasGauge = s.Percent is not null;
        Percent = s.Percent ?? 0;
        GaugeTone = Tones.Gauge(s);
        ValueTone = Tones.Value(s);
    }
}

internal static class Tones
{
    public static Tone Gauge(Sensor s) => s.Level switch
    {
        "high" => Tone.Critical,
        "mid" => Tone.Caution,
        _ => Tone.Neutral,
    };

    // Only a passed limit or something to notice colours the text. A bar that is
    // merely getting full does not.
    public static Tone Value(Sensor s) =>
        s.Threshold == "critical" ? Tone.Critical
        : s.Threshold == "warning" || s.State == "warn" ? Tone.Caution
        : Tone.Neutral;
}

/// <summary>A reading with a small graph of its recent past.</summary>
public sealed partial class SensorGraphViewModel(string id) : ObservableObject
{
    /// <summary>How many readings the graph holds.</summary>
    public const int Capacity = 20;

    // Below this, network traffic is drawn small instead of filling the graph.
    private const double QuietNetworkKbs = 100;

    private readonly List<(long At, double Value)> readings = [];

    public string Id { get; } = id;

    [ObservableProperty]
    public partial string Label { get; private set; } = "";

    [ObservableProperty]
    public partial string Value { get; private set; } = "";

    [ObservableProperty]
    public partial string Detail { get; private set; } = "";

    [ObservableProperty]
    public partial Tone ValueTone { get; private set; }

    /// <summary>The readings from oldest to newest, each from 0 (bottom) to 1 (top).</summary>
    [ObservableProperty]
    public partial IReadOnlyList<double> History { get; private set; } = [];

    public static bool HasGraph(Sensor s) =>
        s.Id is "cpu" or "memory" or "network" || (s.Id.StartsWith("gpu", StringComparison.Ordinal) && s.Percent is not null);

    internal void Update(Sensor s, TelemetryNumbers telemetry)
    {
        Label = s.Label;
        Value = s.Value;
        Detail = s.Detail;
        ValueTone = Tones.Value(s);

        var reading = s.Percent;
        if (Id == "network")
        {
            reading = telemetry.NetworkRxKbs;
            if (telemetry.NetworkRxKbs is { } down && telemetry.NetworkTxKbs is { } up)
            {
                Value = Rate(down);
                Detail = $"Down, with {Rate(up)} up";
            }
        }
        // The page asks more often than the agent reads, so skip repeats.
        if (reading is { } value && s.State != "waiting" && (readings.Count == 0 || readings[^1].At != telemetry.Timestamp))
        {
            readings.Add((telemetry.Timestamp, value));
            if (readings.Count > Capacity)
            {
                readings.RemoveAt(0);
            }
            var top = Id == "network" ? Math.Max(QuietNetworkKbs, readings.Max(r => r.Value)) : 100;
            History = [.. readings.Select(r => Math.Clamp(r.Value / top, 0, 1))];
        }
        if (Detail.Length == 0 && readings.Count > 1)
        {
            Detail = $"Last {Span(readings[^1].At - readings[0].At)}";
        }
    }

    internal static string Rate(double kbs) => kbs >= 1024
        ? (kbs / 1024).ToString("0.0", CultureInfo.CurrentCulture) + " MB/s"
        : kbs.ToString("0.0", CultureInfo.CurrentCulture) + " kB/s";

    private static string Span(long seconds) =>
        seconds < 120 ? Text.Count(seconds, "second") : Text.Count(seconds / 60, "minute");
}

/// <summary>A small picture of one display. It only downloads a frame it has not shown yet.</summary>
public sealed partial class ScreenPictureViewModel(string id, AgentClient client) : ObservableObject
{
    private long shownFrame;
    private int display;

    public string Id { get; } = id;

    [ObservableProperty]
    public partial string Label { get; private set; } = "";

    [ObservableProperty]
    public partial string Detail { get; private set; } = "";

    [ObservableProperty]
    public partial byte[]? Jpeg { get; private set; }

    /// <summary>The download in progress. The page does not wait for it.</summary>
    internal Task Loading { get; private set; } = Task.CompletedTask;

    internal void Update(Sensor s)
    {
        Label = s.Id == "screen_thumbnail" ? "Main display" : s.Label.Replace("Screen thumbnail ", "", StringComparison.Ordinal);
        Detail = s.FrameTs > 0
            ? $"{s.Detail}. Apps on your hidden list are blacked out before the picture leaves this computer."
            : Text.Sentence(string.IsNullOrEmpty(s.Detail) ? s.Value : s.Detail);
        display = s.Display;
        if (s.FrameTs == 0)
        {
            shownFrame = 0;
            Jpeg = null;
        }
        else if (s.FrameTs != shownFrame)
        {
            shownFrame = s.FrameTs;
            Loading = LoadAsync(s.FrameTs);
        }
    }

    private async Task LoadAsync(long frame)
    {
        try
        {
            var jpeg = await client.GetScreenPictureAsync(display);
            // The picture may have been withdrawn, by a privacy pause for
            // example, while it was on its way. Then it must not appear.
            if (frame == shownFrame)
            {
                Jpeg = jpeg;
            }
        }
        catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
        {
            // The next reading asks again.
            if (frame == shownFrame)
            {
                shownFrame = 0;
            }
        }
    }
}

/// <summary>The few numbers the page needs from the raw snapshot.</summary>
internal readonly struct TelemetryNumbers(JsonElement telemetry)
{
    public long Timestamp => (long)(Number("timestamp") ?? 0);

    public double? NetworkRxKbs => Number("network_rx_kbs");

    public double? NetworkTxKbs => Number("network_tx_kbs");

    private double? Number(string name) =>
        telemetry.ValueKind == JsonValueKind.Object && telemetry.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number
            ? value.GetDouble()
            : null;
}
