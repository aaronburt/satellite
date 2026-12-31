namespace Satellite.Core.ViewModels;

internal static class Text
{
    /// <summary>Makes an error from the agent read as a sentence: capital first letter, full stop.</summary>
    public static string Sentence(string text)
    {
        text = text.Trim();
        if (text.Length == 0)
        {
            return text;
        }
        text = char.ToUpperInvariant(text[0]) + text[1..];
        return text[^1] is '.' or '!' or '?' ? text : text + ".";
    }

    /// <summary>"3 sensors", "1 sensor".</summary>
    public static string Count(long count, string one, string? many = null) =>
        $"{count:N0} {(count == 1 ? one : many ?? one + "s")}";

    /// <summary>A pause's time left, such as 4:07 or 1:00:00.</summary>
    public static string Countdown(int seconds)
    {
        var left = TimeSpan.FromSeconds(Math.Max(0, seconds));
        return left.TotalHours >= 1 ? $"{(int)left.TotalHours}:{left:mm\\:ss}" : $"{left.Minutes}:{left:ss}";
    }

    /// <summary>The common name out of a certificate subject such as "CN=Aaron,O=Home".</summary>
    public static string CommonName(string subject)
    {
        var first = subject.Split(',')[0].Trim();
        return first.StartsWith("CN=", StringComparison.OrdinalIgnoreCase) ? first[3..] : first;
    }
}
