using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;

namespace Satellite.Core.ViewModels;

/// <summary>How a status or reading should stand out.</summary>
public enum Tone
{
    Neutral,
    Good,
    Caution,
    Critical,
}

/// <summary>The frame around the pages: reporting status, problem badge and banners.</summary>
public sealed partial class ShellViewModel : ObservableObject
{
    private readonly AppSession session;
    private string dismissedVersion = "";

    [ObservableProperty]
    public partial string ReportingText { get; private set; } = "Connecting to Satellite";

    [ObservableProperty]
    public partial Tone ReportingTone { get; private set; } = Tone.Neutral;

    /// <summary>How many connections need attention, for the badge on Diagnostics.</summary>
    [ObservableProperty]
    public partial int ProblemCount { get; private set; }

    /// <summary>Why the pages may be out of date, or empty.</summary>
    [ObservableProperty]
    public partial string LinkProblem { get; private set; } = "";

    /// <summary>The newer version on offer, or empty.</summary>
    [ObservableProperty]
    public partial string UpdateVersion { get; private set; } = "";

    public string ReleaseUrl { get; private set; } = "";

    public ShellViewModel(AppSession session)
    {
        this.session = session;
        session.StatusChanged += Update;
        Update();
    }

    public void DismissUpdate()
    {
        dismissedVersion = UpdateVersion;
        UpdateVersion = "";
    }

    private void Update()
    {
        LinkProblem = session.Link switch
        {
            AgentLink.Unreachable => "Satellite is not answering, so what you see may be out of date. Trying again.",
            AgentLink.Ended => "Satellite was restarted. Close this window and open it again from the tray icon.",
            _ => "",
        };
        if (session.Link is AgentLink.Unreachable or AgentLink.Ended)
        {
            ReportingText = "Satellite is not answering";
            ReportingTone = Tone.Critical;
            return;
        }
        if (session.Status is not { } status)
        {
            return;
        }
        (ReportingText, ReportingTone) = Reporting(status);
        ProblemCount = Diagnose.Kinds.Count(kind =>
            status.Connections.TryGetValue(kind.Key, out var c) && Diagnose.NeedsAttention(c));

        var update = status.UpdateStatus;
        UpdateVersion = update is { Available: true } && update.LatestVersion != dismissedVersion ? update.LatestVersion : "";
        ReleaseUrl = update?.ReleaseUrl ?? "";
    }

    internal static (string Text, Tone Tone) Reporting(AgentStatus status) => status.ReportingStatus switch
    {
        "connected" => ("Reporting to " + string.Join(" and ", ActiveOutputs(status)), Tone.Good),
        "connecting" => ("Connecting", Tone.Caution),
        "none" => ("Nothing set up to report to", Tone.Neutral),
        _ => ("Not reporting", Tone.Critical),
    };

    private static IReadOnlyList<string> ActiveOutputs(AgentStatus status)
    {
        List<string> names = [];
        foreach (var kind in Diagnose.Kinds)
        {
            if (kind.ShortName.Length > 0 && status.Connections.TryGetValue(kind.Key, out var c) && Diagnose.IsOn(c))
            {
                names.Add(kind.ShortName);
            }
        }
        return names.Count > 0 ? names : ["your outputs"];
    }
}
