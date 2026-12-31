using Satellite.Core.Agent;
using Satellite.Core.Settings;

namespace Satellite.Core.ViewModels;

public enum NoticeKind
{
    Info,
    Success,
    Error,
}

/// <summary>A short message that appears at the top of the window and goes away again.</summary>
public sealed record Notice(NoticeKind Kind, string Text);

public enum AgentLink
{
    /// <summary>No reply yet.</summary>
    Starting,
    Online,
    /// <summary>The last request did not get through. The app keeps trying.</summary>
    Unreachable,
    /// <summary>The token no longer works. Only opening the app from the tray again helps.</summary>
    Ended,
}

/// <summary>
/// What every page shares: the connection to the agent, its latest status and
/// its settings. Everything here runs on the thread that created it.
/// </summary>
public sealed class AppSession
{
    private int newestRequest;

    public AppSession(AgentClient client, TimeProvider? time = null)
    {
        Client = client;
        Config = new ConfigStore(client, time);
        Time = time ?? TimeProvider.System;
        // Switches save on their own, so nothing else would say that one failed.
        Config.SaveFailed += reason => Notify(NoticeKind.Error, $"Not saved. {Text.Sentence(reason)}");
    }

    public AgentClient Client { get; }

    public ConfigStore Config { get; }

    public TimeProvider Time { get; }

    public AgentStatus? Status { get; private set; }

    public AgentLink Link { get; private set; } = AgentLink.Starting;

    /// <summary>What this computer supports. Empty until loaded, which reads as "supported".</summary>
    public IReadOnlyDictionary<string, bool> Capabilities { get; private set; } = new Dictionary<string, bool>();

    /// <summary>Raised after each status reply, and when the link to the agent changes.</summary>
    public event Action? StatusChanged;

    public event Action<Notice>? Noticed;

    public bool Supports(string capability) => !Capabilities.TryGetValue(capability, out var on) || on;

    public void Notify(NoticeKind kind, string text) => Noticed?.Invoke(new Notice(kind, text));

    /// <summary>Loads the settings and what this computer supports.</summary>
    public async Task LoadAsync()
    {
        Capabilities = await Client.GetCapabilitiesAsync();
        await Config.LoadAsync();
    }

    /// <summary>
    /// Points the app at the agent again after it handed over a new address.
    /// Returns whether anything changed.
    /// </summary>
    public bool Reconnect(AgentAddress address)
    {
        if (address == Client.Address && Link != AgentLink.Ended)
        {
            return false;
        }
        Client.MoveTo(address);
        Link = AgentLink.Starting;
        StatusChanged?.Invoke();
        return true;
    }

    /// <summary>Asks for the current status. A slow, older reply never replaces a newer one.</summary>
    public async Task RefreshAsync(bool wantScreenPictures = false, CancellationToken cancel = default)
    {
        var mine = ++newestRequest;
        AgentStatus? status = null;
        var link = AgentLink.Online;
        try
        {
            status = await Client.GetStatusAsync(wantScreenPictures, cancel);
        }
        catch (AgentSessionEndedException)
        {
            link = AgentLink.Ended;
        }
        catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
        {
            link = AgentLink.Unreachable;
        }
        if (mine != newestRequest)
        {
            return;
        }
        Status = status ?? Status;
        Link = link;
        StatusChanged?.Invoke();
    }

    /// <summary>Pauses the sensitive sensors, or resumes them when <paramref name="minutes"/> is 0.</summary>
    public async Task PausePrivacyAsync(int minutes)
    {
        if (await TryAsync(() => Client.PausePrivacyAsync(TimeSpan.FromMinutes(minutes)), "Could not change the privacy pause."))
        {
            await RefreshAsync();
        }
    }

    /// <summary>Runs a quick action, such as "lock". Says so only if <paramref name="done"/> is given.</summary>
    public async Task RunActionAsync(string action, string? done = null)
    {
        if (await TryAsync(() => Client.RunActionAsync(action), "That did not work.") && done is not null)
        {
            Notify(NoticeKind.Success, done);
        }
    }

    /// <summary>Runs a call and shows a notice if it fails.</summary>
    public async Task<bool> TryAsync(Func<Task> call, string failure)
    {
        try
        {
            await call();
            return true;
        }
        catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
        {
            Notify(NoticeKind.Error, $"{failure} {Text.Sentence(ex.Message)}");
            return false;
        }
    }

    public string LocalTime(DateTimeOffset at) =>
        TimeZoneInfo.ConvertTime(at, Time.LocalTimeZone).ToString("T", System.Globalization.CultureInfo.CurrentCulture);

    /// <summary>The time alone for today, and the date too for any other day.</summary>
    public string LocalMoment(DateTimeOffset at)
    {
        var local = TimeZoneInfo.ConvertTime(at, Time.LocalTimeZone);
        return local.ToString(local.Date == Time.GetLocalNow().Date ? "T" : "g", System.Globalization.CultureInfo.CurrentCulture);
    }
}
