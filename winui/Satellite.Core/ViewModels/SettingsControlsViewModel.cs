using CommunityToolkit.Mvvm.ComponentModel;

namespace Satellite.Core.ViewModels;

/// <summary>Settings, Remote controls: what may act on this computer.</summary>
public sealed class SettingsControlsViewModel : ObservableObject
{
    private readonly List<ISettingRow> rows = [];

    public SettingsControlsViewModel(AppSession session)
    {
        var config = session.Config;
        ToggleRow Permission(string key, string title) => Row(new ToggleRow(config, "expose.media_permissions." + key, title,
            enabledWhen: () => config.GetBool("expose.media_commands")));

        Lock = Row(new ToggleRow(config, "expose.remote_lock", "Lock this computer", "Lets Home Assistant lock the session"));
        LockWait = Row(new NumberRow(config, "lock_cooldown_sec", 0, int.MaxValue));
        Notifications = Row(new ToggleRow(config, "expose.notifications", "Show notifications", "Lets Home Assistant show Windows notifications here"));
        Media =
        [
            Row(new ToggleRow(config, "expose.media_commands", "Allow media commands")),
            Permission("play_pause", "Play and pause"),
            Permission("stop", "Stop"),
            Permission("next", "Next track"),
            Permission("previous", "Previous track"),
            Permission("mute", "Mute and unmute"),
            Permission("volume_up", "Volume up"),
            Permission("volume_down", "Volume down"),
        ];
        config.Changed += () => rows.ForEach(r => r.Refresh());
    }

    public ToggleRow Lock { get; }

    public NumberRow LockWait { get; }

    public ToggleRow Notifications { get; }

    public IReadOnlyList<ToggleRow> Media { get; }

    private T Row<T>(T row) where T : ISettingRow
    {
        rows.Add(row);
        return row;
    }
}
