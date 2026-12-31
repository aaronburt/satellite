namespace Satellite.Core.Settings;

/// <summary>How much a reading says about the person.</summary>
public enum PrivacyRisk
{
    Low,
    Moderate,
    High,
    Critical,
}

/// <summary>One switch in the agent's <c>expose</c> settings that shares a reading.</summary>
/// <param name="Key">Its name in the config.</param>
/// <param name="Title">Its name in Settings.</param>
/// <param name="Note">A second line in Settings, or empty.</param>
/// <param name="Shares">What exactly is shared, for the Privacy page.</param>
/// <param name="Capability">The platform feature it needs.</param>
public sealed record SensorSwitch(string Key, PrivacyRisk Risk, string Title, string Note, string Shares, string Capability)
{
    public string Path => "expose." + Key;
}

/// <summary>A group of sensors that carry the same privacy risk.</summary>
public sealed record SensorRiskGroup(PrivacyRisk Risk, string Title, string Description, string Contents)
{
    public string RiskLabel => $"{Risk} risk";
}

/// <summary>
/// Every sensor switch, in the order Settings and Privacy list them. A test
/// compares this with a real agent, so a switch added there can't be missed here.
/// </summary>
public static class SensorCatalog
{
    public static IReadOnlyList<SensorRiskGroup> Groups { get; } =
    [
        new(PrivacyRisk.Low, "Hardware and system", "Health counters that do not identify you",
            "Processor, memory, graphics, storage, network, uptime, battery, theme, restart"),
        new(PrivacyRisk.Moderate, "Network and devices around it", "Network identity, audio output and display state",
            "IP address, Wi-Fi, audio output, display power, fullscreen"),
        new(PrivacyRisk.High, "Presence and app activity", "Shows when you are here and what you are running",
            "Presence, session lock, media, active app, iCUE colours"),
        new(PrivacyRisk.Critical, "Sensitive content", "Window titles, microphone, webcam and your screen",
            "Window title, microphone, webcam, screen pictures"),
    ];

    public static IReadOnlyList<SensorSwitch> Sensors { get; } =
    [
        new("cpu", PrivacyRisk.Low, "Processor load", "", "Processor usage.", "cpu"),
        new("memory", PrivacyRisk.Low, "Memory", "", "Used and total memory, and usage percentage.", "memory"),
        new("gpu", PrivacyRisk.Low, "Graphics", "", "Graphics card name, load, memory, temperature, power and fan readings when available.", "gpu"),
        new("nvidia_nvml", PrivacyRisk.Low, "NVIDIA temperatures and power", "Uses about 25 MB more memory", "An extra source of graphics readings. Needs Graphics.", "gpu"),
        new("storage", PrivacyRisk.Low, "Storage drives", "", "Drive letters, used and total space.", "storage"),
        new("network", PrivacyRisk.Low, "Network traffic", "", "Receive and transmit rates.", "network"),
        new("uptime", PrivacyRisk.Low, "Uptime", "", "When this computer started.", "uptime"),
        new("battery", PrivacyRisk.Low, "Battery", "", "Battery level and whether it is plugged in.", "battery"),
        new("system_theme", PrivacyRisk.Low, "System theme", "", "Light or dark theme.", "system_theme"),
        new("update_pending", PrivacyRisk.Low, "Pending restart", "", "Whether Windows Update needs a restart.", "update_pending"),

        new("local_ip", PrivacyRisk.Moderate, "Local IP address", "", "Local network address.", "local_ip"),
        new("wifi", PrivacyRisk.Moderate, "Wi-Fi", "", "Network name and signal strength.", "wifi"),
        new("audio_output", PrivacyRisk.Moderate, "Audio output", "", "Name of the current speakers or headphones. No audio is recorded.", "audio_output"),
        new("display_state", PrivacyRisk.Moderate, "Display power", "Also lets Home Assistant put the displays to sleep", "Whether the display is on.", "display_state"),
        new("fullscreen", PrivacyRisk.Moderate, "Fullscreen", "", "Whether a fullscreen app is active.", "fullscreen"),

        new("user_presence", PrivacyRisk.High, "Presence", "", "How long the computer has been idle and whether someone is active.", "user_presence"),
        new("icue_rgb", PrivacyRisk.High, "iCUE colours", "Read only. Needs Corsair’s SDK.", "Device names and LED colours.", "icue_rgb"),
        new("session_lock", PrivacyRisk.High, "Session lock", "", "Whether the session is locked.", "session_lock"),
        new("media_control", PrivacyRisk.High, "Media details", "Track, artist and playback state", "Playback status, title, artist, album and app.", "media_control"),
        new("active_window", PrivacyRisk.High, "Active application", "", "Program name of the app in front.", "active_window"),

        new("window_title", PrivacyRisk.Critical, "Window title", "May contain document names or page titles", "May contain document names or page titles.", "active_window"),
        new("microphone", PrivacyRisk.Critical, "Microphone in use", "No audio is recorded", "Whether a microphone is in use. No audio is recorded.", "microphone"),
        new("webcam", PrivacyRisk.Critical, "Webcam in use", "No camera image", "Whether the camera is on, and which app uses it. No camera image.", "webcam"),
        new("screen_thumbnail", PrivacyRisk.Critical, "Screen pictures", "A small picture with every update. Never saved to disk.", "A small picture of each chosen display, with hidden apps blacked out.", "screen_thumbnail"),
    ];

    /// <summary>Switches in <c>expose</c> that are not readings: commands, notifications and the summary.</summary>
    public static IReadOnlyList<string> OtherSwitches { get; } =
        ["device_summary", "media_commands", "remote_lock", "notifications"];

    public static IReadOnlyList<string> MediaPermissionKeys { get; } =
        ["play_pause", "stop", "next", "previous", "mute", "volume_up", "volume_down"];

    public static IEnumerable<SensorSwitch> In(PrivacyRisk risk) => Sensors.Where(s => s.Risk == risk);
}
