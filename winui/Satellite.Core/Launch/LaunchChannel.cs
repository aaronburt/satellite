using System.Text.Json;
using Satellite.Core.Agent;

namespace Satellite.Core.Launch;

/// <summary>What the agent asked the app to show.</summary>
public enum LaunchView
{
    Window,
    Flyout,
}

public sealed record LaunchRequest(AgentAddress Address, LaunchView View);

/// <summary>
/// The pipe between the agent and the app it started. The agent writes one JSON
/// value per line: a URL string opens the window, and an object such as
/// <c>{"url":"...","view":"flyout"}</c> can ask for the tray panel. The token
/// travels here, and never on the command line, where other programs can read it.
/// The app answers "ready" once, and "quit" when the person asks to stop Satellite.
/// The pipe closing means the agent has exited.
/// </summary>
public sealed class LaunchChannel(TextReader input, TextWriter output)
{
    private readonly Lock writing = new();

    /// <summary>The next valid request, or null once the agent has gone.</summary>
    public async Task<LaunchRequest?> ReadAsync(CancellationToken cancel = default)
    {
        while (true)
        {
            string? line;
            try
            {
                line = await input.ReadLineAsync(cancel).ConfigureAwait(false);
            }
            catch (IOException)
            {
                return null;
            }
            if (line is null)
            {
                return null;
            }
            if (TryParse(line, out var request))
            {
                return request;
            }
        }
    }

    public void SendReady() => Send("ready");

    public void SendQuit() => Send("quit");

    internal static bool TryParse(string line, out LaunchRequest request)
    {
        request = null!;
        try
        {
            using var doc = JsonDocument.Parse(line);
            var root = doc.RootElement;
            string? url = null;
            var view = LaunchView.Window;
            if (root.ValueKind == JsonValueKind.String)
            {
                url = root.GetString();
            }
            else if (root.ValueKind == JsonValueKind.Object)
            {
                url = root.TryGetProperty("url", out var u) && u.ValueKind == JsonValueKind.String ? u.GetString() : null;
                if (root.TryGetProperty("view", out var v) && v.ValueKind == JsonValueKind.String && v.GetString() == "flyout")
                {
                    view = LaunchView.Flyout;
                }
            }
            if (!AgentAddress.TryParse(url, out var address))
            {
                return false;
            }
            request = new LaunchRequest(address, view);
            return true;
        }
        catch (JsonException)
        {
            return false;
        }
    }

    private void Send(string word)
    {
        lock (writing)
        {
            try
            {
                // The agent compares whole lines, so always end them the same way.
                output.Write(word + "\n");
                output.Flush();
            }
            catch (IOException)
            {
                // The agent has gone; ReadAsync reports that.
            }
        }
    }
}
