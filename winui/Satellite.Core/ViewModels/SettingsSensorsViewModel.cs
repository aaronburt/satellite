using System.Collections.ObjectModel;
using System.Text.Json.Nodes;
using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;
using Satellite.Core.Settings;

namespace Satellite.Core.ViewModels;

/// <summary>Settings, Sensors: what is shared, screen pictures and warning limits.</summary>
public sealed partial class SettingsSensorsViewModel : ObservableObject
{
    private const string DisplaysPath = "screen_thumbnail_displays";
    private const string HiddenAppsPath = "screen_thumbnail_hidden_apps";
    private static readonly TimeSpan IcueCheckEvery = TimeSpan.FromSeconds(3);

    private readonly AppSession session;
    private readonly List<ISettingRow> rows = [];

    public ToggleRow Summary { get; }

    public IReadOnlyList<SensorSettingsGroup> Groups { get; }

    public IReadOnlyList<WarningLimitRow> Limits { get; }

    public NumberRow PictureSize { get; }

    public ObservableCollection<DisplayChoice> Displays { get; } = [];

    [ObservableProperty]
    public partial string DisplaysText { get; private set; } = "Main display";

    [ObservableProperty]
    public partial bool PicturesOn { get; private set; }

    [ObservableProperty]
    public partial bool HasPictures { get; private set; }

    /// <summary>What is still missing for iCUE colours, or empty.</summary>
    [ObservableProperty]
    public partial string IcueProblem { get; private set; } = "";

    public SettingsSensorsViewModel(AppSession session)
    {
        this.session = session;
        var config = session.Config;
        Summary = Row(new ToggleRow(config, "expose.device_summary", "Device summary", "Adds one Home Assistant entity that holds every reading that is on"));
        Groups = [.. SensorCatalog.Groups.Select(g => new SensorSettingsGroup(g,
            [.. SensorCatalog.In(g.Risk).Where(s => session.Supports(s.Capability)).Select(SensorRow)]))];
        Limits = [.. WarningLimit.All.Where(l => session.Supports(l.Key)).Select(l => Row(new WarningLimitRow(config, l)))];
        PictureSize = Row(new NumberRow(config, "screen_thumbnail_size", 64, 400, whenUnset: 200));
        HasPictures = session.Supports("screen_thumbnail");
        config.Changed += Refresh;
        Refresh();
    }

    public string HiddenApps => string.Join(Environment.NewLine, session.Config.GetStrings(HiddenAppsPath));

    public void SaveHiddenApps(string text)
    {
        var apps = text.Split(['\r', '\n', ','], StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .Distinct(StringComparer.OrdinalIgnoreCase);
        session.Config.Set(HiddenAppsPath, new JsonArray([.. apps.Select(a => (JsonNode)JsonValue.Create(a))]));
    }

    /// <summary>Turns on the readings that say nothing about the person. NVIDIA's stay as they are, since they cost memory.</summary>
    public void TurnOnHardware() => SetAll(
        Groups.Where(g => g.Risk == PrivacyRisk.Low).SelectMany(g => g.Rows).Where(r => r.Path != "expose.nvidia_nvml"), true);

    public void TurnAllOff() => SetAll(Groups.SelectMany(g => g.Rows).Append(Summary), false);

    public async Task LoadDisplaysAsync()
    {
        IReadOnlyList<DisplayInfo> connected = [];
        if (HasPictures)
        {
            await session.TryAsync(async () => connected = await session.Client.GetDisplaysAsync(), "Could not list the displays.");
        }
        List<DisplayChoice> choices = [new(0, "Main display")];
        choices.AddRange(connected.Select(d => new DisplayChoice(d.Id, $"{d.Name}, {d.Width} x {d.Height}")));
        // A chosen display that is unplugged stays in the list, so it can be unchosen.
        choices.AddRange(session.Config.GetIntegers(DisplaysPath).Except(connected.Select(d => d.Id))
            .Select(id => new DisplayChoice(id, $"Display {id}, not connected")));
        Displays.Clear();
        foreach (var choice in choices)
        {
            Displays.Add(choice);
        }
        RefreshDisplays();
    }

    /// <summary>
    /// Chooses or unchooses a display. "Main display" follows whichever display
    /// Windows calls the main one, so it can't be combined with numbered ones.
    /// </summary>
    public void ChooseDisplay(int id, bool chosen)
    {
        var now = session.Config.GetIntegers(DisplaysPath);
        IEnumerable<int> next = id == 0 ? [] : chosen ? now.Append(id).Distinct().Order() : now.Where(d => d != id);
        session.Config.Set(DisplaysPath, new JsonArray([.. next.Select(d => (JsonNode)JsonValue.Create(d))]));
    }

    /// <summary>
    /// Checks for Corsair's SDK while iCUE colours are on, until it is there.
    /// Run it while the page is open.
    /// </summary>
    public async Task WatchIcueAsync(CancellationToken cancel)
    {
        while (!cancel.IsCancellationRequested)
        {
            if (!session.Config.GetBool("expose.icue_rgb"))
            {
                IcueProblem = "";
            }
            else
            {
                try
                {
                    var sdk = await session.Client.GetIcueSdkAsync(cancel);
                    IcueProblem = sdk switch
                    {
                        { Available: true } => "",
                        { Supported: false } => "iCUE colours need 64-bit Windows on an Intel or AMD processor.",
                        { Status: "unavailable" } => "Corsair’s SDK was found but could not be loaded. Check that it is the 64-bit version and that the Microsoft Visual C++ 2015-2022 runtime is installed.",
                        _ => "Corsair’s SDK is not installed yet.",
                    };
                }
                catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
                {
                    // The window already says when Satellite can't be reached.
                }
                catch (OperationCanceledException)
                {
                    return;
                }
            }
            try
            {
                await Task.Delay(IcueCheckEvery, session.Time, cancel);
            }
            catch (OperationCanceledException)
            {
                return;
            }
        }
    }

    private void Refresh()
    {
        foreach (var row in rows)
        {
            row.Refresh();
        }
        PicturesOn = HasPictures && session.Config.GetBool("expose.screen_thumbnail");
        OnPropertyChanged(nameof(HiddenApps));
        RefreshDisplays();
    }

    private void RefreshDisplays()
    {
        var chosen = session.Config.GetIntegers(DisplaysPath);
        foreach (var display in Displays)
        {
            display.IsChosen = display.Id == 0 ? chosen.Count == 0 : chosen.Contains(display.Id);
        }
        DisplaysText = chosen.Count switch
        {
            0 => "Main display",
            1 => $"Display {chosen[0]}",
            _ => $"Displays {string.Join(", ", chosen)}",
        };
    }

    private void SetAll(IEnumerable<ToggleRow> switches, bool on) =>
        session.Config.Set([.. switches.Where(r => r.IsOn != on)
            .Select(r => KeyValuePair.Create(r.Path, (JsonNode?)JsonValue.Create(on)))]);

    private ToggleRow SensorRow(SensorSwitch sensor) => Row(new ToggleRow(session.Config, sensor.Path, sensor.Title, sensor.Note,
        sensor.Key == "nvidia_nvml" ? () => session.Config.GetBool("expose.gpu") : null));

    private T Row<T>(T row) where T : ISettingRow
    {
        rows.Add(row);
        return row;
    }
}

public sealed record SensorSettingsGroup(SensorRiskGroup Group, IReadOnlyList<ToggleRow> Rows)
{
    public PrivacyRisk Risk => Group.Risk;

    public string Title => Group.Title;

    public string Description => Group.Description;

    public string RiskLabel => Group.RiskLabel;
}

public sealed partial class DisplayChoice(int id, string name) : ObservableObject
{
    public int Id { get; } = id;

    public string Name { get; } = name;

    [ObservableProperty]
    public partial bool IsChosen { get; set; }
}
