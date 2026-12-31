using Satellite.Core.Settings;

namespace Satellite.Core.ViewModels;

public enum AppPage
{
    Sensors,
    Privacy,
    Diagnostics,
    Logs,
    Settings,
    SettingsReporting,
    SettingsSensors,
    SettingsControls,
    SettingsAccess,
    SettingsMaintenance,
}

/// <summary>One thing the search box can take the person to.</summary>
public sealed record SearchHit(string Title, string Where, AppPage Page)
{
    public override string ToString() => Title;
}

/// <summary>Finds pages, sensors and settings by name.</summary>
public static class SearchIndex
{
    private const int MostHits = 8;

    // The extra words are what someone might type for it.
    private static readonly (SearchHit Hit, string Words)[] Entries =
    [
        (new("Sensors", "Page", AppPage.Sensors), "readings home dashboard"),
        (new("Privacy", "Page", AppPage.Privacy), "sharing data json"),
        (new("Diagnostics", "Page", AppPage.Diagnostics), "problems errors connection report"),
        (new("Logs", "Page", AppPage.Logs), "events history"),
        (new("MQTT", "Settings, Reporting", AppPage.SettingsReporting), "broker username password topic prefix device id interval"),
        (new("Home Assistant (mobile app)", "Settings, Reporting", AppPage.SettingsReporting), "token url buttons ha"),
        (new("Telemetry webhook", "Settings, Reporting", AppPage.SettingsReporting), "url bearer http post"),
        (new("Log webhook", "Settings, Reporting", AppPage.SettingsReporting), "discord slack url secret"),
        (new("Client certificate", "Settings, Reporting", AppPage.SettingsReporting), "mutual tls mtls pfx p12 pem"),
        (new("Privacy pause", "Privacy", AppPage.Privacy), "stop resume"),
        (new("Warning limits", "Settings, Sensors", AppPage.SettingsSensors), "threshold critical highlight"),
        (new("Hidden apps", "Settings, Sensors", AppPage.SettingsSensors), "screen black out blur browser"),
        (new("Device summary", "Settings, Sensors", AppPage.SettingsSensors), "entity"),
        .. SensorCatalog.Sensors.Select(s => (new SearchHit(s.Title, "Settings, Sensors", AppPage.SettingsSensors), s.Key.Replace('_', ' '))),
        (new("Lock this computer", "Settings, Remote controls", AppPage.SettingsControls), "remote command cooldown wait"),
        (new("Show notifications", "Settings, Remote controls", AppPage.SettingsControls), "toast"),
        (new("Media and volume", "Settings, Remote controls", AppPage.SettingsControls), "play pause next previous mute stop commands"),
        (new("Open in a browser", "Settings, Local access", AppPage.SettingsAccess), "web page"),
        (new("JSON endpoint", "Settings, Local access", AppPage.SettingsAccess), "api key port listen address"),
        (new("Updates", "Settings, Maintenance", AppPage.SettingsMaintenance), "version installer github"),
        (new("Export and import settings", "Settings, Maintenance", AppPage.SettingsMaintenance), "backup restore satconfig passphrase"),
    ];

    /// <summary>The best matches first: names that start with the text, then names that hold it, then related words.</summary>
    public static IReadOnlyList<SearchHit> Find(string text)
    {
        text = text.Trim();
        if (text.Length == 0)
        {
            return [];
        }
        return [.. Entries
            .Select(e => (e.Hit, Rank: Rank(e.Hit, e.Words, text)))
            .Where(e => e.Rank > 0)
            .OrderByDescending(e => e.Rank)
            .Select(e => e.Hit)
            .Take(MostHits)];
    }

    private static int Rank(SearchHit hit, string words, string text) =>
        hit.Title.StartsWith(text, StringComparison.OrdinalIgnoreCase) ? 3
        : hit.Title.Contains(text, StringComparison.OrdinalIgnoreCase) ? 2
        : words.Split(' ').Any(w => w.StartsWith(text, StringComparison.OrdinalIgnoreCase)) || words.Contains(text, StringComparison.OrdinalIgnoreCase) ? 1
        : 0;
}
