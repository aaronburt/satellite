using System.Net;
using System.Text.Json.Nodes;
using CommunityToolkit.Mvvm.ComponentModel;

namespace Satellite.Core.ViewModels;

/// <summary>Settings, Local access: the browser page, the JSON endpoint and where they listen.</summary>
public sealed partial class SettingsAccessViewModel : ObservableObject
{
    private readonly AppSession session;

    public ToggleRow JsonEndpoint { get; }

    public TextField ListenAddress { get; } = new("bind_address");

    public NumberField Port { get; } = new("port", 0, 65535, whenEmpty: 0);

    public TextField ApiKey { get; } = new("api_key");

    public SettingsForm Form { get; }

    /// <summary>Such as "127.0.0.1, automatic port".</summary>
    [ObservableProperty]
    public partial string Summary { get; private set; } = "";

    /// <summary>True when the address on screen lets other computers in.</summary>
    [ObservableProperty]
    public partial bool IsOpenToNetwork { get; private set; }

    public SettingsAccessViewModel(AppSession session)
    {
        this.session = session;
        JsonEndpoint = new ToggleRow(session.Config, "json_enabled", "JSON endpoint", "Serves the current readings at /json to anyone with the key");
        Form = new SettingsForm(session, ListenAddress, Port, ApiKey)
        {
            // The agent keeps the port under two names and prefers "port", so a
            // change to 0 only counts when both are sent.
            Extra = () => Port.IsEdited ? [new("webui_port", Port.ToJson())] : [],
        };
        ListenAddress.PropertyChanged += (_, _) => UpdateWarning();
        session.Config.Changed += Update;
        Update();
    }

    /// <summary>The browser page, with the token that opens it.</summary>
    public Uri BrowserUri => session.Client.Address.BrowserUri;

    private void Update()
    {
        JsonEndpoint.Refresh();
        var port = session.Config.GetNumber("port");
        var address = session.Config.GetString("bind_address") is { Length: > 0 } saved ? saved : "127.0.0.1";
        Summary = $"{address}, {(port > 0 ? $"port {port:0}" : "automatic port")}";
        UpdateWarning();
    }

    private void UpdateWarning() => IsOpenToNetwork = !IsThisComputerOnly(ListenAddress.Value);

    internal static bool IsThisComputerOnly(string address)
    {
        address = address.Trim().Trim('[', ']');
        return address.Length == 0 || address.Equals("localhost", StringComparison.OrdinalIgnoreCase)
            // Text that is not an address yet is not a warning yet. Save refuses it.
            || !IPAddress.TryParse(address, out var ip) || IPAddress.IsLoopback(ip);
    }
}
