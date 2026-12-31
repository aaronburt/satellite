using System.Net;

namespace Satellite.Core.Agent;

/// <summary>
/// Where the agent's local API is, and the token it accepts. The agent hands
/// over one URL that holds both, such as <c>http://127.0.0.1:52144/?token=abc</c>.
/// </summary>
public sealed record AgentAddress(string Host, int Port, string Token)
{
    /// <summary>The API's root, without the token.</summary>
    public Uri BaseUri => new UriBuilder(Uri.UriSchemeHttp, Host, Port).Uri;

    /// <summary>The address of the same settings page in a browser.</summary>
    public Uri BrowserUri => new UriBuilder(BaseUri) { Query = "token=" + Uri.EscapeDataString(Token) }.Uri;

    /// <summary>
    /// Reads the URL the agent passed. Only a plain HTTP address of a numeric
    /// host or localhost, with a port and a token, is accepted: the same rule
    /// the agent applies before it sends one.
    /// </summary>
    public static bool TryParse(string? text, out AgentAddress address)
    {
        address = null!;
        if (!Uri.TryCreate(text, UriKind.Absolute, out var uri)
            || uri.Scheme != Uri.UriSchemeHttp
            || uri.UserInfo.Length > 0
            || uri.AbsolutePath != "/"
            || !HasExplicitPort(uri))
        {
            return false;
        }
        var host = uri.IdnHost.Trim('[', ']');
        if (host != "localhost" && !IPAddress.TryParse(host, out _))
        {
            return false;
        }
        foreach (var pair in uri.Query.TrimStart('?').Split('&'))
        {
            if (pair.StartsWith("token=", StringComparison.Ordinal) && pair.Length > "token=".Length)
            {
                address = new AgentAddress(host, uri.Port, Uri.UnescapeDataString(pair["token=".Length..]));
                return true;
            }
        }
        return false;
    }

    /// <summary>
    /// The address after a save moved the listener. A blank host means the
    /// agent listens on every address, so the current one still works.
    /// </summary>
    public AgentAddress MovedTo(ListenResult listen) =>
        this with { Host = string.IsNullOrEmpty(listen.Host) ? Host : listen.Host, Port = listen.Port };

    // The token must not end up in a log or an error message by accident.
    public override string ToString() => BaseUri.ToString();

    private static bool HasExplicitPort(Uri uri) =>
        !uri.IsDefaultPort || uri.OriginalString.Contains(uri.IdnHost + ":80", StringComparison.Ordinal)
        || uri.OriginalString.Contains("]:80", StringComparison.Ordinal);
}
