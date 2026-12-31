using System.Collections.ObjectModel;
using System.Globalization;
using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;

namespace Satellite.Core.ViewModels;

public enum LogLevelFilter
{
    All,
    WarningsAndErrors,
    Errors,
}

/// <summary>The Logs page. Events are kept in memory while the app is open, and never saved.</summary>
public sealed partial class LogsViewModel(AppSession session) : ObservableObject
{
    public const int Capacity = 500;

    private static readonly TimeSpan Reconnect = TimeSpan.FromSeconds(3);

    // Newest first, like the page.
    private readonly LinkedList<LogRow> all = [];

    public ObservableCollection<LogRow> Shown { get; } = [];

    [ObservableProperty]
    public partial LogLevelFilter Level { get; set; }

    [ObservableProperty]
    public partial string Search { get; set; } = "";

    [ObservableProperty]
    public partial string Summary { get; private set; } = "No events yet. New ones appear here as they happen.";

    [ObservableProperty]
    public partial bool IsEmpty { get; private set; } = true;

    /// <summary>Reads the agent's log stream until cancelled, reconnecting when it drops.</summary>
    public async Task FollowAsync(CancellationToken cancel)
    {
        while (!cancel.IsCancellationRequested)
        {
            try
            {
                await foreach (var entry in session.Client.StreamLogsAsync(cancel))
                {
                    Add(entry);
                }
            }
            catch (AgentSessionEndedException)
            {
                // The status poll shows the banner. A new address starts this again.
                return;
            }
            catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
            {
            }
            catch (OperationCanceledException)
            {
                return;
            }
            try
            {
                await Task.Delay(Reconnect, session.Time, cancel);
            }
            catch (OperationCanceledException)
            {
                return;
            }
        }
    }

    public void Clear()
    {
        all.Clear();
        Shown.Clear();
        UpdateSummary();
    }

    /// <summary>The rows on screen as text, oldest first so it reads like a log file.</summary>
    public string BuildText() =>
        string.Join(Environment.NewLine, Shown.Reverse().Select(r => $"[{r.FullTime}] [{r.Level}] ({r.Source}) {r.Message}"));

    internal void Add(LogEvent entry)
    {
        var row = new LogRow(entry, session);
        all.AddFirst(row);
        if (all.Count > Capacity)
        {
            var dropped = all.Last!.Value;
            all.RemoveLast();
            // The oldest event is also the last one shown, if it is shown.
            if (Shown.Count > 0 && ReferenceEquals(Shown[^1], dropped))
            {
                Shown.RemoveAt(Shown.Count - 1);
            }
        }
        if (Matches(row))
        {
            Shown.Insert(0, row);
        }
        UpdateSummary();
    }

    partial void OnLevelChanged(LogLevelFilter value) => Refilter();

    partial void OnSearchChanged(string value) => Refilter();

    private void Refilter()
    {
        Shown.Clear();
        foreach (var row in all.Where(Matches))
        {
            Shown.Add(row);
        }
        UpdateSummary();
    }

    private bool Matches(LogRow row)
    {
        var level = Level switch
        {
            LogLevelFilter.WarningsAndErrors => row.Tone is Tone.Caution or Tone.Critical,
            LogLevelFilter.Errors => row.Tone is Tone.Critical,
            _ => true,
        };
        var text = Search.Trim();
        return level && (text.Length == 0
            || row.Message.Contains(text, StringComparison.OrdinalIgnoreCase)
            || row.Source.Contains(text, StringComparison.OrdinalIgnoreCase)
            || row.Level.Contains(text, StringComparison.OrdinalIgnoreCase));
    }

    private void UpdateSummary()
    {
        IsEmpty = Shown.Count == 0;
        Summary = all.Count == 0 ? "No events yet. New ones appear here as they happen."
            : Shown.Count == all.Count ? $"{Text.Count(all.Count, "event")}, newest first. Kept in memory only."
            : $"{Shown.Count} of {Text.Count(all.Count, "event")} shown. Kept in memory only.";
    }
}

public sealed class LogRow
{
    public LogRow(LogEvent entry, AppSession session)
    {
        FullTime = entry.Time;
        Time = DateTimeOffset.TryParse(entry.Time, CultureInfo.InvariantCulture, DateTimeStyles.None, out var at)
            ? session.LocalTime(at)
            : entry.Time;
        (Level, Tone) = entry.Level.ToUpperInvariant() switch
        {
            "ERROR" => ("Error", Tone.Critical),
            "WARN" or "WARNING" => ("Warning", Tone.Caution),
            "INFO" => ("Info", Tone.Neutral),
            "" => ("Info", Tone.Neutral),
            var other => (other, Tone.Neutral),
        };
        Source = entry.Category;
        Message = entry.Message;
    }

    public string FullTime { get; }

    public string Time { get; }

    public string Level { get; }

    public Tone Tone { get; }

    public string Source { get; }

    public string Message { get; }

    /// <summary>What a screen reader says for the row.</summary>
    public override string ToString() => $"{Time}, {Level}, {Source}: {Message}";
}
