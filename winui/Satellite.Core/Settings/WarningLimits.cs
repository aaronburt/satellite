using System.Text.Json.Nodes;

namespace Satellite.Core.Settings;

/// <summary>The limits that highlight one kind of reading.</summary>
public sealed record WarningLimit(string Key, string Title, double DefaultWarning, double DefaultCritical)
{
    public string Path => "sensor_thresholds." + Key;

    /// <summary>A low battery is the problem, not a high one.</summary>
    public bool LowIsBad => Key == "battery";

    public static IReadOnlyList<WarningLimit> All { get; } =
    [
        new("cpu", "Processor", 80, 95),
        new("memory", "Memory", 80, 95),
        new("gpu", "Graphics", 85, 95),
        new("storage", "Disk space used", 80, 95),
        new("battery", "Battery (at or below)", 20, 10),
    ];

    /// <summary>What is wrong with these limits, or null. The agent applies the same rules.</summary>
    public string? Problem(double warning, double critical)
    {
        if (!(warning is >= 0 and <= 100 && critical is >= 0 and <= 100))
        {
            return "Enter percentages from 0 to 100.";
        }
        if (LowIsBad ? critical >= warning : critical <= warning)
        {
            return LowIsBad
                ? "The critical limit must be below the warning limit."
                : "The critical limit must be above the warning limit.";
        }
        return null;
    }

    public static JsonObject ToJson(bool on, double warning, double critical) => new()
    {
        ["enabled"] = on,
        ["warning"] = warning,
        ["critical"] = critical,
    };
}
