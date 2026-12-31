using Microsoft.UI.Dispatching;
using Satellite.Core.Agent;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop;

/// <summary>
/// The app's connection to the agent and what its pages show. It asks for new
/// readings only while something is on screen.
/// </summary>
public sealed class AppHost
{
    private static readonly TimeSpan Slow = TimeSpan.FromSeconds(2);
    // A countdown on screen should not skip seconds.
    private static readonly TimeSpan Quick = TimeSpan.FromSeconds(1);

    private readonly DispatcherQueueTimer timer;
    private bool windowShown;
    private bool flyoutShown;
    private bool busy;

    public AppHost(AgentAddress address)
    {
        Session = new AppSession(new AgentClient(address));
        Shell = new ShellViewModel(Session);
        Flyout = new FlyoutViewModel(Session, Shell);
        timer = DispatcherQueue.GetForCurrentThread().CreateTimer();
        timer.Tick += async (_, _) => await UpdateAsync();
        Session.StatusChanged += SetPace;
    }

    public AppSession Session { get; }

    public ShellViewModel Shell { get; }

    public FlyoutViewModel Flyout { get; }

    /// <summary>What the pages show, or null until the agent has sent its settings.</summary>
    public Pages? Pages { get; private set; }

    /// <summary>True while the Sensors page is open, which shows pictures of the screen.</summary>
    public bool WantsScreenPictures { get; set; }

    /// <summary>Raised once <see cref="Pages"/> is there.</summary>
    public event Action? Loaded;

    /// <summary>The agent sends its address with every request. It is new after a restart.</summary>
    public void Connect(AgentAddress address)
    {
        if (Session.Reconnect(address))
        {
            Pages?.Logs.Restart();
            _ = Session.TryAsync(() => Session.Config.LoadAsync(), "Could not load the settings.");
        }
    }

    public void ShowWindow() => Show(ref windowShown, true);

    public void HideWindow() => Show(ref windowShown, false);

    public void ShowFlyout() => Show(ref flyoutShown, true);

    public void HideFlyout() => Show(ref flyoutShown, false);

    private void Show(ref bool part, bool shown)
    {
        part = shown;
        if (!windowShown && !flyoutShown)
        {
            timer.Stop();
            return;
        }
        SetPace();
        timer.Start();
        if (shown)
        {
            _ = UpdateAsync();
        }
    }

    private void SetPace()
    {
        var pace = Session.Status is { PrivacyPause.Paused: true } ? Quick : Slow;
        if (timer.Interval != pace)
        {
            timer.Interval = pace;
        }
    }

    private async Task UpdateAsync()
    {
        if (busy)
        {
            return;
        }
        busy = true;
        try
        {
            await Session.RefreshAsync(wantScreenPictures: windowShown && WantsScreenPictures);
            if (Pages is null && Session.Link == AgentLink.Online)
            {
                await Session.LoadAsync();
                Pages = new Pages(Session);
                Pages.Logs.IsFollowing = true;
                Loaded?.Invoke();
            }
        }
        catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
        {
            // The next tick tries again, and the banner says what is wrong.
        }
        finally
        {
            busy = false;
        }
    }
}

/// <summary>What each page shows. They live as long as the app, so coming back to a page keeps an unsaved form.</summary>
public sealed class Pages(AppSession session)
{
    public SensorsViewModel Sensors { get; } = new(session);

    public PrivacyViewModel Privacy { get; } = new(session);

    public DiagnosticsViewModel Diagnostics { get; } = new(session);

    public LogFollower Logs { get; } = new(session);

    public SettingsHomeViewModel Settings { get; } = new(session);

    public SettingsReportingViewModel Reporting { get; } = new(session);

    public SettingsSensorsViewModel SensorSettings { get; } = new(session);

    public SettingsControlsViewModel Controls { get; } = new(session);

    public SettingsAccessViewModel Access { get; } = new(session);

    public SettingsMaintenanceViewModel Maintenance { get; } = new(session);
}

/// <summary>Keeps the log stream open while someone wants to follow it.</summary>
public sealed class LogFollower(AppSession session)
{
    private CancellationTokenSource? following;

    public LogsViewModel View { get; } = new(session);

    public bool IsFollowing
    {
        get => following is not null;
        set
        {
            if (value == IsFollowing)
            {
                return;
            }
            following?.Cancel();
            following = value ? new CancellationTokenSource() : null;
            if (following is not null)
            {
                _ = View.FollowAsync(following.Token);
            }
        }
    }

    /// <summary>Follows the agent at its new address.</summary>
    public void Restart()
    {
        if (IsFollowing)
        {
            IsFollowing = false;
            IsFollowing = true;
        }
    }
}
