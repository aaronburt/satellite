using System.Collections.ObjectModel;
using System.Globalization;
using System.Text.Json.Nodes;
using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;

namespace Satellite.Core.ViewModels;

/// <summary>Settings, Reporting: where readings and log events go.</summary>
public sealed partial class SettingsReportingViewModel : ObservableObject
{
    private readonly AppSession session;

    // MQTT
    public TextField Broker { get; } = new("mqtt.broker");
    public TextField DeviceId { get; } = new("node_id");
    public TextField Username { get; } = new("mqtt.username");
    public SecretField Password { get; } = new("mqtt.password");
    public TextField TopicPrefix { get; } = new("mqtt.topic_prefix");
    public NumberField Interval { get; } = new("interval_sec", 1, 86400, whenEmpty: 5);
    public SwitchField SkipCertificateChecks { get; } = new("mqtt.insecure_tls");
    public SettingsForm Mqtt { get; }

    // Home Assistant mobile app
    public SwitchField HomeAssistantOn { get; } = new("home_assistant.enabled");
    public TextField HomeAssistantUrl { get; } = new("home_assistant.url");
    public SecretField HomeAssistantToken { get; } = new("home_assistant.access_token");
    public SettingsForm HomeAssistant { get; }

    // Telemetry webhook
    public SwitchField WebhookOn { get; } = new("telemetry_webhook.enabled");
    public TextField WebhookUrl { get; } = new("telemetry_webhook.url");
    public SecretField WebhookToken { get; } = new("telemetry_webhook.bearer_token");
    public NumberField WebhookInterval { get; } = new("telemetry_webhook.min_interval_sec", 0, 86400, whenEmpty: 0);
    public SettingsForm Webhook { get; }

    // Log webhook
    public SwitchField LogsOn { get; } = new("webhook.enabled");
    public TextField LogsUrl { get; } = new("webhook.url");
    public SecretField LogsSecret { get; } = new("webhook.secret");
    public TextField LogsLevel { get; } = new("webhook.min_level");
    public SettingsForm Logs { get; }

    // Mutual TLS
    public TextField StoreThumbprint { get; } = new("tls.store_thumbprint");
    public TextField Pkcs12File { get; } = new("tls.pkcs12_file");
    public SecretField Pkcs12Password { get; } = new("tls.pkcs12_password");
    public TextField CertificateFile { get; } = new("tls.client_cert_file");
    public TextField KeyFile { get; } = new("tls.client_key_file");
    public TextField AuthorityFile { get; } = new("tls.ca_file");
    public SettingsForm Certificate { get; }

    public IReadOnlyList<LogLevelChoice> LogLevels { get; } =
        [new("debug", "Everything"), new("info", "Info and above"), new("warn", "Warnings and errors"), new("error", "Errors only")];

    public ObservableCollection<CertificateChoice> StoreChoices { get; } = [];

    [ObservableProperty]
    public partial bool HasStore { get; private set; }

    [ObservableProperty]
    public partial string StoreNote { get; private set; } = "";

    [ObservableProperty]
    public partial CertificateChoice? StoreChoice { get; set; }

    [ObservableProperty]
    public partial LogLevelChoice? LogLevel { get; set; }

    public StatusPill MqttStatus { get; } = new();
    public StatusPill HomeAssistantStatus { get; } = new();
    public StatusPill WebhookStatus { get; } = new();
    public StatusPill LogsStatus { get; } = new();
    public StatusPill CertificateStatus { get; } = new();

    public SettingsReportingViewModel(AppSession session)
    {
        this.session = session;
        Mqtt = new(session, Broker, DeviceId, Username, Password, TopicPrefix, Interval, SkipCertificateChecks);
        HomeAssistant = new(session, HomeAssistantOn, HomeAssistantUrl, HomeAssistantToken);
        Webhook = new(session, WebhookOn, WebhookUrl, WebhookToken, WebhookInterval);
        Logs = new(session, LogsOn, LogsUrl, LogsSecret, LogsLevel);
        Certificate = new(session, StoreThumbprint, Pkcs12File, Pkcs12Password, CertificateFile, KeyFile, AuthorityFile);

        // Windows' own store and certificate files can't be used together, so
        // choosing one clears the other, as the agent requires.
        foreach (var file in new[] { Pkcs12File, CertificateFile, KeyFile })
        {
            file.PropertyChanged += (_, _) =>
            {
                if (file.Value.Trim().Length > 0)
                {
                    StoreThumbprint.Value = "";
                }
            };
        }
        StoreThumbprint.PropertyChanged += (_, _) => SelectStoreChoice();
        LogsLevel.PropertyChanged += (_, _) => SelectLogLevel();
        session.Config.Changed += UpdateSettings;
        session.StatusChanged += UpdateStatus;
        UpdateSettings();
        UpdateStatus();
    }

    /// <summary>Reads the certificates in the Windows store.</summary>
    public async Task LoadStoreAsync()
    {
        var store = new StoreCertificates();
        await session.TryAsync(async () => store = await session.Client.GetStoreCertificatesAsync(), "Could not read the Windows certificate store.");
        HasStore = store.Supported;
        StoreNote = store.Error.Length > 0 ? "Could not read the store. " + Text.Sentence(store.Error)
            : store.Certificates.Count == 0 ? "The Windows store has no certificates."
            : "";
        StoreChoices.Clear();
        StoreChoices.Add(new CertificateChoice("", "None: use a file", true));
        foreach (var c in store.Certificates)
        {
            StoreChoices.Add(CertificateChoice.From(c));
        }
        SelectStoreChoice();
    }

    public Task TestMqttAsync() => Mqtt.TestAsync("/api/test-connection", () => new JsonObject
    {
        ["broker"] = Broker.Value.Trim(),
        ["username"] = Username.Value.Trim(),
        ["password"] = Password.Value,
        ["insecure_tls"] = SkipCertificateChecks.Value,
    }, "Connecting to the broker", _ => "Connected");

    public Task TestHomeAssistantAsync() => HomeAssistant.TestAsync("/api/test-home-assistant", () => new JsonObject
    {
        ["url"] = HomeAssistantUrl.Value.Trim(),
        ["access_token"] = HomeAssistantToken.Value,
    }, "Checking Home Assistant", _ => "Home Assistant accepted the token. Nothing was registered.");

    public Task AddButtonsAsync() => HomeAssistant.TestAsync("/api/home-assistant/buttons", () => [],
        "Adding buttons", reply => reply.Message);

    public Task TestWebhookAsync() => Webhook.TestAsync("/api/test-telemetry-webhook", () => new JsonObject
    {
        ["url"] = WebhookUrl.Value.Trim(),
        ["bearer_token"] = WebhookToken.Value,
    }, "Sending", _ => "The server accepted the snapshot");

    public Task TestLogsAsync() => Logs.TestAsync("/api/test-webhook", () => new JsonObject
    {
        ["url"] = LogsUrl.Value.Trim(),
        ["secret"] = LogsSecret.Value,
    }, "Sending", _ => "The server accepted the event");

    public Task TestCertificateAsync() => Certificate.TestAsync("/api/test-tls", () => new JsonObject
    {
        ["store_thumbprint"] = StoreThumbprint.Value.Trim(),
        ["pkcs12_file"] = Pkcs12File.Value.Trim(),
        ["pkcs12_password"] = Pkcs12Password.Value,
        ["client_cert_file"] = CertificateFile.Value.Trim(),
        ["client_key_file"] = KeyFile.Value.Trim(),
        ["ca_file"] = AuthorityFile.Value.Trim(),
    }, "Checking", reply => Describe(reply.Info));

    private static string Describe(CertificateInfo? info)
    {
        var text = info is not { HasClientCert: true }
            ? "No client certificate is set."
            : $"{Text.CommonName(info.Subject)} {(info.Expired ? "expired" : "is valid until")} {info.NotAfter.LocalDateTime.ToString("d", CultureInfo.CurrentCulture)}.";
        return info is { ExtraCas: > 0 } ? $"{text} {Text.Count(info.ExtraCas, "extra authority", "extra authorities")} loaded." : text;
    }

    partial void OnStoreChoiceChanged(CertificateChoice? value)
    {
        if (value is null || value.Thumbprint == StoreThumbprint.Value)
        {
            return;
        }
        StoreThumbprint.Value = value.Thumbprint;
        if (value.Thumbprint.Length > 0)
        {
            Pkcs12File.Value = CertificateFile.Value = KeyFile.Value = "";
            Pkcs12Password.Value = "";
        }
    }

    partial void OnLogLevelChanged(LogLevelChoice? value)
    {
        if (value is not null && LevelKey(LogsLevel.Value) != value.Key)
        {
            LogsLevel.Value = value.Key;
        }
    }

    private void SelectStoreChoice()
    {
        var wanted = StoreThumbprint.Value;
        if (StoreChoices.Count == 0)
        {
            return;
        }
        var choice = StoreChoices.FirstOrDefault(c => c.Thumbprint == wanted);
        if (choice is null)
        {
            StoreChoices.Add(choice = new CertificateChoice(wanted, $"{wanted}, not in the store", true));
        }
        StoreChoice = choice;
    }

    private void SelectLogLevel() => LogLevel = LogLevels.First(l => l.Key == LevelKey(LogsLevel.Value));

    // The agent treats a level it does not know as the lowest one.
    private static string LevelKey(string saved) => saved.ToLowerInvariant() switch
    {
        "" or "info" => "info",
        "warn" or "warning" => "warn",
        "error" => "error",
        _ => "debug",
    };

    private void UpdateSettings()
    {
        var config = session.Config;
        SelectLogLevel();
        LogsStatus.Set(config.GetBool("webhook.enabled") && config.GetString("webhook.url").Length > 0);
        var hasCertificate = new[] { "store_thumbprint", "pkcs12_file", "client_cert_file" }
            .Any(name => config.GetString("tls." + name).Length > 0);
        CertificateStatus.Set(hasCertificate ? "In use" : "None", hasCertificate ? Tone.Good : Tone.Neutral);
    }

    private void UpdateStatus()
    {
        void Show(StatusPill pill, string key)
        {
            var c = session.Status?.Connections.GetValueOrDefault(key) ?? new ConnectionDiagnostics { Status = "disabled" };
            pill.Set(Diagnose.Label(key, c), Diagnose.ToneOf(c));
        }
        Show(MqttStatus, "mqtt");
        Show(HomeAssistantStatus, "home_assistant");
        Show(WebhookStatus, "telemetry_webhook");
    }
}

public sealed record LogLevelChoice(string Key, string Name)
{
    public override string ToString() => Name;
}

/// <summary>A certificate in the Windows store, or "none".</summary>
public sealed record CertificateChoice(string Thumbprint, string Name, bool IsUsable)
{
    public override string ToString() => Name;

    internal static CertificateChoice From(StoreCertificate c)
    {
        var problem = !c.HasPrivateKey ? " (no private key)" : !c.ClientAuth ? " (not for signing in)" : c.Expired ? " (expired)" : "";
        var name = Text.CommonName(c.Subject) is { Length: > 0 } subject ? subject : c.Thumbprint;
        var until = c.NotAfter.LocalDateTime.ToString("d", CultureInfo.CurrentCulture);
        return new(c.Thumbprint, $"{name}, from {Text.CommonName(c.Issuer)}, until {until}{problem}", problem.Length == 0);
    }
}

/// <summary>The small coloured label at the end of a card.</summary>
public sealed partial class StatusPill : ObservableObject
{
    [ObservableProperty]
    public partial string Label { get; private set; } = "Off";

    [ObservableProperty]
    public partial Tone Tone { get; private set; }

    internal void Set(string label, Tone tone) => (Label, Tone) = (label, tone);

    internal void Set(bool on) => Set(on ? "On" : "Off", on ? Tone.Good : Tone.Neutral);
}
