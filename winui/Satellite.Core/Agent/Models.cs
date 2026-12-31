using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace Satellite.Core.Agent;

// The shapes the agent sends. They follow docs/http-api.md; a field the agent
// leaves out keeps its default here, so an older or newer agent still loads.
// The properties have "set" and not "init" for that reason: the JSON source
// generator overwrites the default of a missing "init" property with null.

public sealed record AgentStatus
{
    /// <summary>connected, connecting, disconnected, or none when no output is set up.</summary>
    public string ReportingStatus { get; set; } = "none";
    public Dictionary<string, ConnectionDiagnostics> Connections { get; set; } = [];
    public JsonElement Telemetry { get; set; }
    public IReadOnlyList<Sensor> Sensors { get; set; } = [];
    public UpdateStatus? UpdateStatus { get; set; }
    public PrivacyPause PrivacyPause { get; set; } = new();
    public PrivacyOverview Privacy { get; set; } = new();
}

public sealed record Sensor
{
    public string Id { get; set; } = "";
    public string Group { get; set; } = "";
    public string Label { get; set; } = "";
    public string Value { get; set; } = "";
    public string Detail { get; set; } = "";
    /// <summary>ok, active, warn, idle or waiting.</summary>
    public string State { get; set; } = "ok";
    public double? Percent { get; set; }
    /// <summary>mid, high or empty.</summary>
    public string Level { get; set; } = "";
    /// <summary>warning or critical once a limit the person set is passed.</summary>
    public string Threshold { get; set; } = "";
    public string ThresholdMessage { get; set; } = "";
    public bool Image { get; set; }
    public long FrameTs { get; set; }
    public int Display { get; set; }
}

public sealed record PrivacyPause
{
    public bool Paused { get; set; }
    public DateTimeOffset Until { get; set; }
    public int RemainingSeconds { get; set; }
}

public sealed record PrivacyOverview
{
    public IReadOnlyList<PrivacyPermission> Permissions { get; set; } = [];
    public IReadOnlyList<PrivacyOutput> Outputs { get; set; } = [];
}

public sealed record PrivacyPermission
{
    public string Key { get; set; } = "";
    public bool Enabled { get; set; }
    public bool Supported { get; set; }
    public bool Paused { get; set; }
}

public sealed record PrivacyOutput
{
    public string Name { get; set; } = "";
    public bool Enabled { get; set; }
    public string Host { get; set; } = "";
    public string Data { get; set; } = "";
}

public sealed record ConnectionDiagnostics
{
    public string Status { get; set; } = "unavailable";
    public DateTimeOffset Since { get; set; }
    public long Attempts { get; set; }
    public long Reconnects { get; set; }
    public long Publishes { get; set; }
    public long Failures { get; set; }
    public DateTimeOffset? LastConnected { get; set; }
    public DateTimeOffset? LastDisconnected { get; set; }
    public DateTimeOffset? LastPublished { get; set; }
    public DateTimeOffset? NextRetry { get; set; }
    public DiagnosticEvent? CurrentError { get; set; }
    public IReadOnlyList<DiagnosticEvent> RecentErrors { get; set; } = [];
}

public sealed record DiagnosticEvent
{
    public DateTimeOffset At { get; set; }
    public string Operation { get; set; } = "";
    public string Code { get; set; } = "";
    public string Message { get; set; } = "";
    public string Hint { get; set; } = "";
}

public sealed record DiagnosticTestResult
{
    public bool Success { get; set; }
    public string Message { get; set; } = "";
    public string Hint { get; set; } = "";
    public string Error { get; set; } = "";
    public long DurationMs { get; set; }
}

public sealed record UpdateStatus
{
    public bool Available { get; set; }
    public string CurrentVersion { get; set; } = "";
    public string LatestVersion { get; set; } = "";
    public string ReleaseUrl { get; set; } = "";
    public string Error { get; set; } = "";
}

public sealed record ListenResult
{
    public bool Moved { get; set; }
    public string Host { get; set; } = "";
    public int Port { get; set; }
}

/// <summary>The reply shared by saves, imports, pauses and tests.</summary>
public sealed record AgentReply
{
    public bool Success { get; set; }
    public string Error { get; set; } = "";
    public string Message { get; set; } = "";
    public ListenResult? Listen { get; set; }
    public PrivacyPause? PrivacyPause { get; set; }
    public CertificateInfo? Info { get; set; }
    public string NodeId { get; set; } = "";
    public string SourceAppVersion { get; set; } = "";
    public bool IsNewerVersion { get; set; }
}

public sealed record CertificateInfo
{
    public bool HasClientCert { get; set; }
    public string Subject { get; set; } = "";
    public DateTimeOffset NotAfter { get; set; }
    public bool Expired { get; set; }
    [JsonPropertyName("extra_cas")]
    public int ExtraCas { get; set; }
}

public sealed record StoreCertificates
{
    public bool Supported { get; set; }
    public IReadOnlyList<StoreCertificate> Certificates { get; set; } = [];
    public string Error { get; set; } = "";
}

public sealed record StoreCertificate
{
    public string Thumbprint { get; set; } = "";
    public string Subject { get; set; } = "";
    public string Issuer { get; set; } = "";
    public DateTimeOffset NotAfter { get; set; }
    public bool Expired { get; set; }
    public bool HasPrivateKey { get; set; }
    public bool ClientAuth { get; set; }
}

public sealed record DisplayInfo
{
    public int Id { get; set; }
    public string Name { get; set; } = "";
    public bool Primary { get; set; }
    public int Width { get; set; }
    public int Height { get; set; }
}

public sealed record IcueSdkStatus
{
    public bool Supported { get; set; }
    public bool Available { get; set; }
    public string Status { get; set; } = "";
}

public sealed record LogEvent
{
    public string Time { get; set; } = "";
    public string Level { get; set; } = "";
    public string Category { get; set; } = "";
    public string Message { get; set; } = "";
}

public sealed record ExportedConfig(string FileName, byte[] Content);

[JsonSourceGenerationOptions(PropertyNamingPolicy = JsonKnownNamingPolicy.SnakeCaseLower)]
[JsonSerializable(typeof(AgentStatus))]
[JsonSerializable(typeof(AgentReply))]
[JsonSerializable(typeof(DiagnosticTestResult))]
[JsonSerializable(typeof(UpdateStatus))]
[JsonSerializable(typeof(StoreCertificates))]
[JsonSerializable(typeof(IReadOnlyList<DisplayInfo>))]
[JsonSerializable(typeof(IcueSdkStatus))]
[JsonSerializable(typeof(LogEvent))]
[JsonSerializable(typeof(Dictionary<string, bool?>))]
[JsonSerializable(typeof(Dictionary<string, ConnectionDiagnostics>))]
[JsonSerializable(typeof(JsonObject))]
[JsonSerializable(typeof(JsonElement))]
internal sealed partial class AgentJson : JsonSerializerContext;
