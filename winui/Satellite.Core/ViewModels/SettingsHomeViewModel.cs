using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;

namespace Satellite.Core.ViewModels;

/// <summary>The first Settings page: this computer's name, version and updates.</summary>
public sealed partial class SettingsHomeViewModel : ObservableObject
{
    private readonly AppSession session;

    [ObservableProperty]
    public partial string DeviceName { get; private set; } = "";

    [ObservableProperty]
    public partial string VersionText { get; private set; } = "";

    [ObservableProperty]
    public partial bool IsChecking { get; private set; }

    public SettingsHomeViewModel(AppSession session)
    {
        this.session = session;
        session.Config.Changed += Update;
        session.StatusChanged += Update;
        Update();
    }

    public async Task CheckForUpdatesAsync()
    {
        if (IsChecking)
        {
            return;
        }
        IsChecking = true;
        await session.TryAsync(async () =>
        {
            var status = await session.Client.CheckForUpdatesAsync();
            session.Notify(status.Available ? NoticeKind.Info : NoticeKind.Success, status.Available
                ? $"The installer for {status.LatestVersion} is open. Follow its steps to finish."
                : $"Satellite is up to date ({status.CurrentVersion}).");
        }, "Could not check for updates.");
        IsChecking = false;
        await session.RefreshAsync();
    }

    private void Update()
    {
        DeviceName = session.Config.GetString("node_id");
        VersionText = session.Status?.UpdateStatus switch
        {
            null => "",
            { Available: true } u => $"Satellite {u.CurrentVersion}, {u.LatestVersion} is available",
            { LatestVersion: { Length: > 0 } } u => $"Satellite {u.CurrentVersion}, up to date",
            { } u => $"Satellite {u.CurrentVersion}",
        };
    }
}
