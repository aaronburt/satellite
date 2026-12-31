using Satellite.Core.Agent;

namespace Satellite.Core.ViewModels;

/// <summary>One connection the agent keeps, as Diagnostics lists it.</summary>
/// <param name="Key">Its name in the API.</param>
/// <param name="ShortName">Its name in "Reporting to ...", or empty if nothing is reported over it.</param>
/// <param name="OutputName">Its name among the privacy outputs, which carry the server's name.</param>
/// <param name="TestLabel">The test button, or empty if there is nothing to test.</param>
public sealed record ConnectionKind(
    string Key, string Title, string ShortName, string OutputName, string OffText, string Note, string TestLabel);

internal static class Diagnose
{
    public static IReadOnlyList<ConnectionKind> Kinds { get; } =
    [
        new("mqtt", "MQTT broker", "MQTT", "MQTT", "Not set up",
            "The broker does not confirm each update. Check Home Assistant to confirm they arrived.", "Test connection"),
        new("telemetry_webhook", "Telemetry webhook", "a webhook", "Telemetry webhook", "Not set up",
            "The test sends your latest readings to the saved address.", "Send test snapshot"),
        new("home_assistant", "Home Assistant (mobile app)", "Home Assistant", "Home Assistant (mobile app)", "Not set up",
            "Home Assistant confirms each update, so a delivered report has reached it.", "Test connection"),
        new("home_assistant_commands", "Home Assistant commands", "", "", "Starts once Home Assistant is set up",
            "Receives lock, display and media commands from Home Assistant.", ""),
    ];

    public static bool IsOn(ConnectionDiagnostics c) => c.Status is not ("disabled" or "unavailable" or "unconfigured");

    public static bool NeedsAttention(ConnectionDiagnostics c) =>
        IsOn(c) && (c.CurrentError is not null || c.Status is "failed" or "disconnected" or "retrying");

    public static string Label(string key, ConnectionDiagnostics c) => c.Status switch
    {
        "disabled" => "Off",
        "unavailable" => "Unavailable",
        "unconfigured" => "Needs setup",
        "waiting" when key == "home_assistant_commands" => "Waiting for registration",
        "waiting" => "Waiting for first report",
        "connecting" => "Connecting",
        "connected" when c.CurrentError is not null => "Connected, with a problem",
        "connected" => "Connected",
        "disconnected" => "Disconnected",
        "retrying" => "Waiting to retry",
        "sending" => "Sending",
        "failed" => "Delivery failed",
        "healthy" => "Delivering",
        _ => "Unknown",
    };

    public static Tone ToneOf(ConnectionDiagnostics c) => c.Status switch
    {
        _ when !IsOn(c) => Tone.Neutral,
        "failed" or "disconnected" => Tone.Critical,
        "connected" or "healthy" when c.CurrentError is null => Tone.Good,
        _ => Tone.Caution,
    };
}
