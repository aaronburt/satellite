using System.Collections.ObjectModel;
using System.Globalization;
using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;

namespace Satellite.Core.ViewModels;

/// <summary>The panel above the tray icon: key readings, privacy pause and quick actions.</summary>
public sealed partial class FlyoutViewModel : ObservableObject
{
    private const int MostReadings = 4;

    private readonly AppSession session;

    public ObservableCollection<FlyoutReading> Readings { get; } = [];

    [ObservableProperty]
    public partial bool IsPaused { get; private set; }

    [ObservableProperty]
    public partial string PauseText { get; private set; } = "Stop sensitive sensors for a while";

    public ShellViewModel Shell { get; }

    public FlyoutViewModel(AppSession session, ShellViewModel shell)
    {
        this.session = session;
        Shell = shell;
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
        IsPaused = status.PrivacyPause.Paused;
        PauseText = IsPaused
            ? $"Paused, {Text.Countdown(status.PrivacyPause.RemainingSeconds)} left"
            : "Stop sensitive sensors for a while";

        // The first of each kind, so four drives do not push out the processor.
        List<Sensor> picked = [];
        foreach (var kind in new[] { "cpu", "memory", "gpu", "disk:", "battery" })
        {
            if (status.Sensors.FirstOrDefault(s => s.Id.StartsWith(kind, StringComparison.Ordinal) && s.Percent is not null) is { } sensor)
            {
                picked.Add(sensor);
            }
        }
        Readings.Sync([.. picked.Take(MostReadings)], (row, s) => row.Id == s.Id, s => new FlyoutReading(s.Id), (row, s) => row.Update(s));
    }
}

public sealed partial class FlyoutReading(string id) : ObservableObject
{
    public string Id { get; } = id;

    [ObservableProperty]
    public partial string Label { get; private set; } = "";

    [ObservableProperty]
    public partial string Value { get; private set; } = "";

    [ObservableProperty]
    public partial Tone Tone { get; private set; }

    internal void Update(Sensor s)
    {
        // Card names such as "NVIDIA GeForce RTX 4070" do not fit here.
        Label = Id.StartsWith("gpu", StringComparison.Ordinal) ? "Graphics" : s.Label;
        Value = Math.Round(s.Percent ?? 0).ToString("0", CultureInfo.CurrentCulture) + "%";
        Tone = Tones.Value(s);
    }
}
