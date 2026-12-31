using System.Diagnostics;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Satellite.Core.Agent;
using Satellite.Core.Settings;
using Satellite.Core.ViewModels;

namespace Satellite.Core.Tests;

/// <summary>
/// Checks the app's idea of the API against the agent itself. Build it with
/// "go build -o satellite ." in windows/ and set SATELLITE_AGENT_PATH to the result.
/// </summary>
public sealed partial class RealAgentTests(RealAgent agent) : IClassFixture<RealAgent>
{
    private static CancellationToken Cancel => TestContext.Current.CancellationToken;

    private async Task<AppSession> SessionAsync()
    {
        Assert.SkipWhen(agent.Address is null, "SATELLITE_AGENT_PATH is not set");
        var session = new AppSession(new AgentClient(agent.Address!));
        await session.LoadAsync();
        await session.RefreshAsync(cancel: Cancel);
        return session;
    }

    [Fact]
    public async Task Every_switch_the_agent_has_is_known_to_the_app()
    {
        var session = await SessionAsync();
        var config = await session.Client.GetConfigAsync(Cancel);
        var expose = config["expose"]!.AsObject();
        // The two optional blocks are only there once they are set.
        var known = SensorCatalog.Sensors.Select(s => s.Key).Concat(SensorCatalog.OtherSwitches).ToHashSet();
        Assert.Empty(expose.Select(p => p.Key).Except(known).Except(["media_permissions"]));

        // The agent drops names it does not have, so each must survive a save.
        foreach (var key in known)
        {
            await session.Config.SaveAsync([new("expose." + key, JsonValue.Create(true))]);
        }
        var saved = (await session.Client.GetConfigAsync(Cancel))["expose"]!.AsObject();
        Assert.All(known, key => Assert.True(saved[key]?.GetValue<bool>(), key));
    }

    [Fact]
    public async Task Capabilities_have_the_names_the_app_asks_for()
    {
        var session = await SessionAsync();
        Assert.All(SensorCatalog.Sensors, s => Assert.True(session.Capabilities.ContainsKey(s.Capability), s.Capability));
    }

    [Fact]
    public async Task Privacy_lists_each_sensor_by_the_same_name()
    {
        var session = await SessionAsync();
        var keys = session.Status!.Privacy.Permissions.Select(p => p.Key).ToList();
        Assert.All(SensorCatalog.Sensors, s => Assert.Contains(s.Key, keys));
        Assert.Contains(session.Status.Privacy.Outputs, o => o.Name == "MQTT");
    }

    [Fact]
    public async Task Status_fills_the_pages()
    {
        var session = await SessionAsync();
        await session.Config.SaveAsync([new("expose.memory", JsonValue.Create(true))]);
        var page = new SensorsViewModel(session);
        for (var i = 0; i < 100 && page.Graphs.All(g => g.Id != "memory" || g.History.Count == 0); i++)
        {
            await Task.Delay(100, Cancel);
            await session.RefreshAsync(cancel: Cancel);
        }
        var memory = page.Graphs.Single(g => g.Id == "memory");
        Assert.Equal("Memory", memory.Label);
        Assert.EndsWith("%", memory.Value);
        Assert.Contains("last reading", page.Summary);

        var diagnostics = new DiagnosticsViewModel(session);
        Assert.Equal(Diagnose.Kinds.Select(k => k.Key).Order(), session.Status!.Connections.Keys.Order());
        Assert.All(diagnostics.Connections, c => Assert.NotEqual("Unknown", c.StatusLabel));
    }

    [Fact]
    public async Task Warning_limits_and_media_permissions_are_saved_as_sent()
    {
        var session = await SessionAsync();
        foreach (var limit in WarningLimit.All)
        {
            await session.Config.SaveAsync([new(limit.Path, WarningLimit.ToJson(true, limit.DefaultWarning, limit.DefaultCritical))]);
        }
        session.Config.Set("expose.media_permissions.stop", JsonValue.Create(false));
        await session.Config.FlushAsync();
        var saved = await session.Client.GetConfigAsync(Cancel);
        Assert.All(WarningLimit.All, l => Assert.Equal(l.DefaultWarning, saved["sensor_thresholds"]![l.Key]!["warning"]!.GetValue<double>()));
        Assert.All(SensorCatalog.MediaPermissionKeys, key =>
            Assert.Equal(key != "stop", saved["expose"]!["media_permissions"]![key]!.GetValue<bool>()));
    }

    [Theory]
    [InlineData("cpu", 95, 80)]
    [InlineData("battery", 10, 20)]
    public async Task The_agent_refuses_the_limits_the_app_refuses(string key, double warning, double critical)
    {
        var session = await SessionAsync();
        var limit = WarningLimit.All.Single(l => l.Key == key);
        Assert.NotNull(limit.Problem(warning, critical));
        await Assert.ThrowsAsync<AgentException>(() =>
            session.Config.SaveAsync([new(limit.Path, WarningLimit.ToJson(true, warning, critical))]));
    }

    [Fact]
    public async Task Privacy_pause_starts_and_ends()
    {
        var session = await SessionAsync();
        var page = new PrivacyViewModel(session);
        await page.PauseAsync(5);
        Assert.True(page.IsPaused);
        Assert.Matches(CountdownPattern(), page.PauseTitle);
        await page.ResumeAsync();
        Assert.False(page.IsPaused);
    }

    [Fact]
    public async Task Settings_survive_an_export_and_import()
    {
        var session = await SessionAsync();
        var page = new SettingsMaintenanceViewModel(session) { ExportPassphrase = "pass", UseThisComputersName = false };
        await session.Config.SaveAsync([new("node_id", JsonValue.Create("before"))]);
        var file = await page.ExportAsync();
        await session.Config.SaveAsync([new("node_id", JsonValue.Create("after"))]);

        page.ChooseImport(file!.FileName, file.Content);
        page.ImportPassphrase = "wrong";
        await page.ImportAsync();
        Assert.Equal(Tone.Critical, page.ImportTone);
        page.ImportPassphrase = "pass";
        await page.ImportAsync();
        Assert.Equal((Tone.Good, "before"), (page.ImportTone, session.Config.GetString("node_id")));
    }

    [Fact]
    public async Task Log_events_arrive_as_they_happen()
    {
        var session = await SessionAsync();
        var page = new LogsViewModel(session);
        using var stop = CancellationTokenSource.CreateLinkedTokenSource(Cancel);
        var following = page.FollowAsync(stop.Token);
        for (var i = 0; i < 50 && page.Shown.Count == 0; i++)
        {
            await session.Client.TestAsync("/api/test-webhook", new JsonObject { ["url"] = "http://127.0.0.1:1/" }, Cancel)
                .ContinueWith(_ => { }, TaskScheduler.Default);
            await session.Config.SaveAsync([new("interval_sec", JsonValue.Create(1 + (i % 2)))]);
            await Task.Delay(100, Cancel);
        }
        Assert.NotEmpty(page.Shown);
        Assert.All(page.Shown, r => Assert.NotEqual("", r.Message));
        await stop.CancelAsync();
        await following;
    }

    [Fact]
    public async Task A_wrong_token_ends_the_session()
    {
        var good = await SessionAsync();
        var session = new AppSession(new AgentClient(good.Client.Address with { Token = "wrong" }));
        await session.RefreshAsync(cancel: Cancel);
        Assert.Equal(AgentLink.Ended, session.Link);
    }

    [GeneratedRegex("^Paused, [45]:[0-5][0-9] left$")]
    private static partial Regex CountdownPattern();
}

/// <summary>Runs the agent with settings of its own in a temporary folder.</summary>
public sealed partial class RealAgent : IAsyncLifetime
{
    private readonly string folder = Directory.CreateTempSubdirectory("satellite-test-").FullName;
    private Process? process;

    public AgentAddress? Address { get; private set; }

    public async ValueTask InitializeAsync()
    {
        if (Environment.GetEnvironmentVariable("SATELLITE_AGENT_PATH") is not { Length: > 0 } path)
        {
            return;
        }
        Directory.CreateDirectory(Path.Combine(folder, "satellite"));
        // Tests must not depend on GitHub being reachable.
        await File.WriteAllTextAsync(Path.Combine(folder, "satellite", "config.json"), """{"node_id":"test","check_updates":false,"interval_sec":1}""");
        var start = new ProcessStartInfo(Path.GetFullPath(path), "--debug")
        {
            RedirectStandardOutput = true,
            UseShellExecute = false,
            WorkingDirectory = folder,
        };
        start.Environment["XDG_CONFIG_HOME"] = folder;
        start.Environment["APPDATA"] = folder;
        process = Process.Start(start)!;
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        while (Address is null)
        {
            var line = await process.StandardOutput.ReadLineAsync(timeout.Token)
                ?? throw new InvalidOperationException("The agent stopped before it printed its address.");
            if (UrlPattern().Match(line) is { Success: true } url && AgentAddress.TryParse(url.Value, out var address))
            {
                Address = address;
            }
        }
        // Keep reading, or the agent would block once the pipe is full.
        _ = process.StandardOutput.ReadToEndAsync(CancellationToken.None);
    }

    public async ValueTask DisposeAsync()
    {
        if (process is not null)
        {
            process.Kill();
            await process.WaitForExitAsync();
            process.Dispose();
        }
        try
        {
            Directory.Delete(folder, recursive: true);
        }
        catch (IOException)
        {
            // Windows can hold a file a little longer. The system clears its temp folder.
        }
    }

    [GeneratedRegex(@"http://\S+")]
    private static partial Regex UrlPattern();
}
