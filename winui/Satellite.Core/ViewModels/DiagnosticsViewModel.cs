using System.Collections.ObjectModel;
using System.Text.Json;
using System.Text.Json.Nodes;
using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;

namespace Satellite.Core.ViewModels;

/// <summary>The Diagnostics page: each connection, what went wrong, and a test.</summary>
public sealed partial class DiagnosticsViewModel : ObservableObject
{
    private static readonly JsonSerializerOptions Readable = new() { WriteIndented = true, TypeInfoResolver = AgentJson.Default };

    private readonly AppSession session;

    public IReadOnlyList<ConnectionViewModel> Connections { get; }

    /// <summary>The connection to look at first, or null when all is well.</summary>
    [ObservableProperty]
    public partial ConnectionViewModel? Problem { get; private set; }

    [ObservableProperty]
    public partial string ProblemTitle { get; private set; } = "";

    [ObservableProperty]
    public partial string ProblemText { get; private set; } = "";

    public DiagnosticsViewModel(AppSession session)
    {
        this.session = session;
        Connections = [.. Diagnose.Kinds.Select(k => new ConnectionViewModel(k, session))];
        session.StatusChanged += Update;
        Update();
    }

    /// <summary>
    /// A report to paste into a bug report. It holds no server names, passwords
    /// or readings: the agent leaves them out of its diagnostics.
    /// </summary>
    public string BuildReport()
    {
        var status = session.Status;
        var report = new JsonObject
        {
            ["version"] = status?.UpdateStatus?.CurrentVersion ?? "",
            ["captured_at"] = session.Time.GetUtcNow().ToString("O"),
            ["reporting_status"] = status?.ReportingStatus ?? "",
            ["connections"] = JsonSerializer.SerializeToNode(status?.Connections ?? [], AgentJson.Default.DictionaryStringConnectionDiagnostics),
        };
        return report.ToJsonString(Readable);
    }

    private void Update()
    {
        if (session.Status is not { } status)
        {
            return;
        }
        foreach (var row in Connections)
        {
            row.Update(status.Connections.GetValueOrDefault(row.Key) ?? new ConnectionDiagnostics(),
                status.Privacy.Outputs.FirstOrDefault(o => o.Name == row.OutputName));
        }
        var worst = Connections.Where(c => c.NeedsAttention).OrderByDescending(c => c.StatusTone).FirstOrDefault();
        ProblemTitle = worst is null ? "" : $"{worst.Title} is not getting through";
        ProblemText = worst?.ProblemText ?? "";
        Problem = worst;
    }
}

public sealed record DiagnosticFact(string Label, string Value);

public sealed record DiagnosticFailure(string Time, string Text);

public sealed partial class ConnectionViewModel(ConnectionKind kind, AppSession session) : ObservableObject
{
    private DateTimeOffset since;

    public string Key => kind.Key;

    public string Title => kind.Title;

    internal string OutputName => kind.OutputName;

    public string Note => kind.Note;

    public string TestLabel => kind.TestLabel;

    [ObservableProperty]
    public partial string Subtitle { get; private set; } = kind.OffText;

    [ObservableProperty]
    public partial string StatusLabel { get; private set; } = "Off";

    [ObservableProperty]
    public partial Tone StatusTone { get; private set; }

    [ObservableProperty]
    public partial bool IsOn { get; private set; }

    [ObservableProperty]
    public partial bool NeedsAttention { get; private set; }

    [ObservableProperty]
    public partial string ProblemText { get; private set; } = "";

    [ObservableProperty]
    public partial IReadOnlyList<DiagnosticFact> Facts { get; private set; } = [];

    [ObservableProperty]
    public partial IReadOnlyList<DiagnosticFailure> Failures { get; private set; } = [];

    [ObservableProperty]
    public partial bool HasFailures { get; private set; }

    [ObservableProperty]
    public partial bool CanTest { get; private set; }

    [ObservableProperty]
    public partial bool IsTesting { get; private set; }

    [ObservableProperty]
    public partial string TestResult { get; private set; } = "";

    [ObservableProperty]
    public partial Tone TestTone { get; private set; }

    /// <summary>Tests the saved settings. The live connection is not touched.</summary>
    public async Task TestAsync()
    {
        if (!CanTest)
        {
            return;
        }
        var tested = since;
        IsTesting = true;
        CanTest = false;
        TestResult = "Testing";
        TestTone = Tone.Neutral;
        try
        {
            var result = await session.Client.TestSavedConnectionAsync(Key);
            if (tested != since)
            {
                TestResult = "The connection settings changed during the test. Run it again.";
                return;
            }
            var text = result.Message.Length > 0 ? result.Message : result.Error;
            TestTone = result.Success ? Tone.Good : Tone.Critical;
            TestResult = $"{text} {result.Hint}".Trim();
        }
        catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
        {
            TestTone = Tone.Critical;
            TestResult = ex.Message;
        }
        finally
        {
            IsTesting = false;
            CanTest = IsOn && TestLabel.Length > 0;
        }
        await session.RefreshAsync();
    }

    internal void Update(ConnectionDiagnostics c, PrivacyOutput? output)
    {
        if (since != c.Since)
        {
            // The agent starts counting again when the settings change, so an
            // old test result no longer says anything about this connection.
            since = c.Since;
            if (!IsTesting)
            {
                TestResult = "";
            }
        }
        IsOn = Diagnose.IsOn(c);
        StatusLabel = Diagnose.Label(Key, c);
        StatusTone = Diagnose.ToneOf(c);
        Subtitle = IsOn ? output?.Host ?? kind.Note : kind.OffText;
        NeedsAttention = Diagnose.NeedsAttention(c);
        ProblemText = !NeedsAttention ? "" : string.Join(' ', new[]
        {
            c.CurrentError?.Message ?? "",
            c.CurrentError?.Hint ?? "",
            c.NextRetry is { } next ? $"Next try at {session.LocalTime(next)}." : "",
        }.Where(t => t.Length > 0));
        CanTest = IsOn && !IsTesting && TestLabel.Length > 0;

        var facts = FactsFor(c);
        if (!facts.SequenceEqual(Facts))
        {
            Facts = facts;
        }
        List<DiagnosticFailure> failures =
            [.. c.RecentErrors.Reverse().Select(e => new DiagnosticFailure(session.LocalMoment(e.At), $"{e.Message} {e.Hint}".Trim()))];
        if (!failures.SequenceEqual(Failures))
        {
            Failures = failures;
        }
        HasFailures = failures.Count > 0;
    }

    private List<DiagnosticFact> FactsFor(ConnectionDiagnostics c)
    {
        string At(DateTimeOffset? at) => at is { } time ? session.LocalMoment(time) : "Never";
        static string N(long n) => n.ToString("N0", System.Globalization.CultureInfo.CurrentCulture);

        return Key switch
        {
            "mqtt" =>
            [
                new("Telemetry updates sent", N(c.Publishes)), new("Last update sent", At(c.LastPublished)),
                new("Connection attempts", N(c.Attempts)), new("Reconnects", N(c.Reconnects)),
                new("Failures", N(c.Failures)), new("Last connected", At(c.LastConnected)),
            ],
            "home_assistant_commands" =>
            [
                new("Connection attempts", N(c.Attempts)), new("Reconnects", N(c.Reconnects)),
                new("Failures", N(c.Failures)), new("Last connected", At(c.LastConnected)),
            ],
            "home_assistant" =>
            [
                new("Reports delivered", N(c.Publishes)), new("Last delivered", At(c.LastPublished)),
                new("Delivery attempts", N(c.Attempts)), new("Failures", N(c.Failures)),
            ],
            _ =>
            [
                new("Snapshots accepted", N(c.Publishes)), new("Last accepted", At(c.LastPublished)),
                new("Delivery attempts", N(c.Attempts)), new("Failures", N(c.Failures)),
            ],
        };
    }
}
