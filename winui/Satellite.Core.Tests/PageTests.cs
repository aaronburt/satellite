using System.Net;
using System.Text.Json;
using System.Text.Json.Nodes;
using Satellite.Core.Agent;
using Satellite.Core.ViewModels;
using static Satellite.Core.Tests.Samples;

namespace Satellite.Core.Tests;

public class SensorsPageTests
{
    private readonly FakeAgent agent = new();
    private readonly TestClock clock = new();

    private static JsonObject[] Typical =>
    [
        Sensor("cpu", "System", "Processor", "23.4%", 23.4),
        Sensor("memory", "System", "Memory", "57%", 57, "18.2 / 31.9 GB"),
        Sensor("gpu0", "System", "GeForce RTX 4070", "31.0%", 31),
        Sensor("disk:C:", "System", "Disk (C:)", "86%", 86, "412.3 / 476.9 GB"),
        Sensor("network", "Network", "Network traffic", "Down 2.1 MB/s", detail: "Up 48.2 kB/s"),
        Sensor("local_ip", "Network", "IPv4 address", "192.168.1.42"),
        Sensor("user_presence", "Session", "User", "Active", state: "active"),
        Sensor("microphone", "Media & devices", "Microphone", "In use", state: "warn"),
    ];

    private async Task<(AppSession, SensorsViewModel)> PageAsync(params JsonObject[] sensors)
    {
        agent.Status = Status(sensors);
        var session = await agent.LoadedSessionAsync(clock);
        return (session, new SensorsViewModel(session));
    }

    [Fact]
    public async Task Readings_go_to_the_graphs_and_columns_of_the_design()
    {
        var (_, page) = await PageAsync(Typical);
        Assert.Equal(["cpu", "memory", "gpu0", "network"], page.Graphs.Select(g => g.Id));
        Assert.Equal(["System", "Network"], page.LeftGroups.Select(g => g.Title));
        Assert.Equal(["Session", "Media & devices"], page.RightColumnGroups.Select(g => g.Title));
        Assert.Equal(["disk:C:"], page.LeftGroups[0].Rows.Select(r => r.Id));
        Assert.StartsWith("8 sensors, last reading 10:21:57", page.Summary);
    }

    [Fact]
    public async Task Network_traffic_shows_the_download_speed_large()
    {
        var (_, page) = await PageAsync(Typical);
        var network = page.Graphs.Single(g => g.Id == "network");
        Assert.Equal("2.1 MB/s", network.Value);
        Assert.Equal("Down, with 48.2 kB/s up", network.Detail);
    }

    [Fact]
    public async Task A_sensor_group_from_a_newer_agent_is_still_shown()
    {
        var (_, page) = await PageAsync(Sensor("printer", "Printers", "Printer", "Ready"), Sensor("local_ip", "Network", "IPv4 address", "x"));
        Assert.Equal(["Network", "Printers"], page.LeftGroups.Select(g => g.Title));
    }

    [Fact]
    public async Task Rows_stay_the_same_objects_between_readings()
    {
        var (session, page) = await PageAsync(Typical);
        var disk = page.LeftGroups[0].Rows[0];
        var changed = Typical;
        changed[3]["value"] = "87%";
        agent.Status = Status([Sensor("uptime", "System", "Uptime", "3d 5h"), .. changed]);
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);

        Assert.Equal(["uptime", "disk:C:"], page.LeftGroups[0].Rows.Select(r => r.Id));
        Assert.Same(disk, page.LeftGroups[0].Rows[1]);
        Assert.Equal("87%", disk.Value);
        Assert.False(disk.IsFirst);
    }

    [Fact]
    public async Task The_graph_adds_a_point_per_reading_and_not_per_refresh()
    {
        var (session, page) = await PageAsync(Typical);
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        var cpu = page.Graphs[0];
        Assert.Equal(0.234, Assert.Single(cpu.History), 6);

        for (var i = 1; i <= SensorGraphViewModel.Capacity + 5; i++)
        {
            agent.Status["telemetry"]!["timestamp"] = Taken + (5 * i);
            agent.Status["sensors"]![0]!["percent"] = i;
            await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        }
        Assert.Equal(SensorGraphViewModel.Capacity, cpu.History.Count);
        Assert.Equal(0.25, cpu.History[^1]);
        Assert.Equal("Last 95 seconds", cpu.Detail);
    }

    [Fact]
    public async Task One_passed_limit_is_named_and_several_are_counted()
    {
        var disk = Sensor("disk:C:", "System", "Disk (C:)", "86%", 86, state: "warn");
        disk["threshold"] = "warning";
        disk["threshold_message"] = "Warning: at or above 80%";
        disk["level"] = "mid";
        var (session, page) = await PageAsync(disk);
        Assert.Equal("Disk (C:) is at 86%", page.WarningTitle);
        Assert.Equal("Warning: at or above 80%.", page.WarningText);
        Assert.False(page.IsWarningCritical);
        Assert.Equal(Tone.Caution, page.LeftGroups[0].Rows[0].ValueTone);

        var cpu = Sensor("cpu", "System", "Processor", "99.0%", 99, state: "warn");
        cpu["threshold"] = "critical";
        agent.Status = Status((JsonObject)disk.DeepClone(), cpu);
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        Assert.Equal("2 readings passed a limit", page.WarningTitle);
        Assert.True(page.IsWarningCritical);

        agent.Status = Status(Typical);
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        Assert.Equal("", page.WarningTitle);
    }

    [Fact]
    public async Task A_nearly_full_bar_alone_does_not_colour_the_text()
    {
        var battery = Sensor("battery", "System", "Battery", "12%", 12);
        battery["level"] = "high";
        var (_, page) = await PageAsync(battery);
        var row = page.LeftGroups[0].Rows[0];
        Assert.Equal((Tone.Critical, Tone.Neutral), (row.GaugeTone, row.ValueTone));
    }

    [Fact]
    public async Task A_screen_picture_is_fetched_once_per_frame_and_removed_when_withdrawn()
    {
        agent.On("/api/screen-thumbnail", HttpStatusCode.OK, "jpeg", "image/jpeg");
        var screen = Sensor("screen_thumbnail", "Screen", "Screen preview", "Live", detail: "Updated 4s ago");
        screen["image"] = true;
        screen["frame_ts"] = Taken;
        var (session, page) = await PageAsync(screen);
        var picture = page.Pictures.Single();
        await picture.Loading;
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        await picture.Loading;
        Assert.Equal("jpeg"u8.ToArray(), picture.Jpeg);
        Assert.Single(agent.Requests, r => r.AbsolutePath == "/api/screen-thumbnail");
        Assert.Empty(page.LeftGroups);

        screen = (JsonObject)screen.DeepClone();
        screen.Remove("frame_ts");
        agent.Status = Status(screen);
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        Assert.Null(picture.Jpeg);
    }

    [Fact]
    public async Task A_pause_shows_the_time_left_and_is_not_mistaken_for_no_sensors()
    {
        var (session, page) = await PageAsync();
        Assert.True(page.IsEmpty);
        agent.Status["privacy_pause"] = new JsonObject { ["paused"] = true, ["until"] = "2026-12-31T10:36:57Z", ["remaining_seconds"] = 247 };
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        Assert.False(page.IsEmpty);
        Assert.Equal("Sensitive sensors paused, 4:07 left", page.PauseText);
    }
}

public class ShellTests
{
    private readonly FakeAgent agent = new();

    [Theory]
    [InlineData("connected", "Reporting to MQTT", Tone.Good)]
    [InlineData("connecting", "Connecting", Tone.Caution)]
    [InlineData("disconnected", "Not reporting", Tone.Critical)]
    [InlineData("none", "Nothing set up to report to", Tone.Neutral)]
    public async Task Says_where_readings_go(string status, string text, Tone tone)
    {
        agent.Status["reporting_status"] = status;
        var shell = new ShellViewModel(await agent.LoadedSessionAsync());
        Assert.Equal((text, tone), (shell.ReportingText, shell.ReportingTone));
    }

    [Fact]
    public async Task Counts_the_connections_that_need_attention_and_not_the_ones_that_are_off()
    {
        var webhook = Connection("retrying");
        webhook["current_error"] = new JsonObject { ["message"] = "The server did not respond in time." };
        agent.Status["connections"]!["telemetry_webhook"] = webhook;
        var off = Connection("disabled");
        off["current_error"] = new JsonObject { ["message"] = "old" };
        agent.Status["connections"]!["home_assistant"] = off;
        var shell = new ShellViewModel(await agent.LoadedSessionAsync());
        Assert.Equal(1, shell.ProblemCount);
        Assert.Equal("Reporting to MQTT and a webhook", shell.ReportingText);
    }

    [Fact]
    public async Task Tells_a_restart_from_a_hiccup_and_recovers()
    {
        var session = await agent.LoadedSessionAsync();
        var shell = new ShellViewModel(session);
        var cancel = TestContext.Current.CancellationToken;
        Assert.Equal("", shell.LinkProblem);

        agent.Unreachable = true;
        await session.RefreshAsync(cancel: cancel);
        Assert.Contains("Trying again", shell.LinkProblem);
        Assert.Equal(Tone.Critical, shell.ReportingTone);
        Assert.NotNull(session.Status); // the last readings stay on screen

        agent.Unreachable = false;
        await session.RefreshAsync(cancel: cancel);
        Assert.Equal("", shell.LinkProblem);

        agent.Token = "new";
        await session.RefreshAsync(cancel: cancel);
        Assert.Contains("tray icon", shell.LinkProblem);
        Assert.True(session.Reconnect(new AgentAddress("127.0.0.1", 5001, "new")));
        await session.RefreshAsync(cancel: cancel);
        Assert.Equal("", shell.LinkProblem);
    }

    [Fact]
    public async Task A_dismissed_update_stays_away_until_there_is_a_newer_one()
    {
        var session = await agent.LoadedSessionAsync();
        var shell = new ShellViewModel(session);
        agent.Status["update_status"]!["available"] = true;
        agent.Status["update_status"]!["latest_version"] = "0.61";
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        Assert.Equal("0.61", shell.UpdateVersion);
        shell.DismissUpdate();
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        Assert.Equal("", shell.UpdateVersion);
        agent.Status["update_status"]!["latest_version"] = "0.62";
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        Assert.Equal("0.62", shell.UpdateVersion);
    }
}

public class SessionTests
{
    [Fact]
    public async Task A_switch_that_could_not_be_saved_goes_back_and_says_why()
    {
        var agent = new FakeAgent { RefuseSaves = "disk is full" };
        var session = await agent.LoadedSessionAsync();
        List<Notice> notices = [];
        session.Noticed += notices.Add;
        session.Config.Set("expose.cpu", JsonValue.Create(false));
        Assert.False(session.Config.GetBool("expose.cpu"));
        await session.Config.FlushAsync();
        Assert.True(session.Config.GetBool("expose.cpu"));
        Assert.Equal(new Notice(NoticeKind.Error, "Not saved. Disk is full."), notices.Single());
    }
}

public class PrivacyPageTests
{
    private static JsonObject Permission(string key, bool enabled, bool supported = true, bool paused = false) =>
        new() { ["key"] = key, ["enabled"] = enabled, ["supported"] = supported, ["paused"] = paused };

    [Fact]
    public async Task Counts_what_is_shared_without_counting_what_this_computer_cannot_read()
    {
        var agent = new FakeAgent();
        agent.Status["privacy"]!["permissions"] = new JsonArray(
            Permission("window_title", false), Permission("microphone", true, paused: true),
            Permission("webcam", true, supported: false), Permission("screen_thumbnail", true));
        var page = new PrivacyViewModel(await agent.LoadedSessionAsync());
        var group = page.Groups.Single(g => g.Title == "Sensitive content");
        Assert.Equal("2 of 3 on", group.OnCount);
        Assert.Equal(["Off", "Paused", "Not available", "On"], group.Items.Select(i => i.State));
        Assert.Equal(Tone.Critical, group.CountTone);
        Assert.Equal(Tone.Neutral, page.Groups[0].CountTone);
    }

    [Fact]
    public async Task Shows_the_exact_snapshot_with_readable_letters()
    {
        var agent = new FakeAgent();
        agent.Status["telemetry"]!["wifi_ssid"] = "Café <5G>";
        var page = new PrivacyViewModel(await agent.LoadedSessionAsync());
        Assert.Contains("Café <5G>", page.Json);
        Assert.True(JsonNode.DeepEquals(agent.Status["telemetry"], JsonNode.Parse(page.Json)));
    }

    [Fact]
    public async Task Pausing_asks_the_agent_and_then_shows_its_answer()
    {
        var agent = new FakeAgent();
        var session = await agent.LoadedSessionAsync();
        var page = new PrivacyViewModel(session);
        agent.Status["privacy_pause"] = new JsonObject { ["paused"] = true, ["until"] = "2026-12-31T10:36:57Z", ["remaining_seconds"] = 3600 };
        await page.PauseAsync(60);
        Assert.Equal(3600, agent.Posts.Single(p => p.Path == "/api/privacy/pause").Body["duration_seconds"]!.GetValue<int>());
        Assert.Equal("Paused, 1:00:00 left", page.PauseTitle);

        List<Notice> notices = [];
        session.Noticed += notices.Add;
        agent.On("/api/privacy/pause", HttpStatusCode.InternalServerError, """{"success":false,"error":"no"}""");
        await page.ResumeAsync();
        Assert.Equal(NoticeKind.Error, notices.Single().Kind);
        Assert.True(page.IsPaused);
    }
}

public class DiagnosticsPageTests
{
    private readonly FakeAgent agent = new();
    private readonly TestClock clock = new();

    private static JsonObject Failing()
    {
        var c = Connection("retrying");
        c["next_retry"] = "2026-12-31T10:22:30Z";
        c["current_error"] = new JsonObject { ["message"] = "The server did not respond in time.", ["hint"] = "Check the address." };
        c["recent_errors"] = new JsonArray(
            new JsonObject { ["at"] = "2026-12-30T10:17:25Z", ["message"] = "First." },
            new JsonObject { ["at"] = "2026-12-31T10:21:28Z", ["message"] = "Second.", ["hint"] = "Hint." });
        return c;
    }

    [Fact]
    public async Task Names_the_failing_connection_and_when_it_tries_again()
    {
        agent.Status["connections"]!["telemetry_webhook"] = Failing();
        var page = new DiagnosticsViewModel(await agent.LoadedSessionAsync(clock));
        Assert.Equal("Telemetry webhook is not getting through", page.ProblemTitle);
        Assert.StartsWith("The server did not respond in time. Check the address. Next try at 10:22:30", page.ProblemText);
        Assert.Equal(["Second. Hint.", "First."], page.Problem!.Failures.Select(f => f.Text));
        // Yesterday's failure needs its date.
        Assert.DoesNotContain("30", page.Problem.Failures[0].Time);
        Assert.Contains("30", page.Problem.Failures[1].Time);
        Assert.Contains(new DiagnosticFact("Telemetry updates sent", 1284.ToString("N0")), page.Connections[0].Facts);
    }

    [Fact]
    public async Task A_test_shows_its_result_until_the_settings_change()
    {
        agent.On("/api/diagnostics/test", HttpStatusCode.OK, """{"success":false,"message":"Refused.","hint":"Check the port.","duration_ms":4}""");
        var session = await agent.LoadedSessionAsync(clock);
        var mqtt = new DiagnosticsViewModel(session).Connections[0];
        Assert.True(mqtt.CanTest);
        await mqtt.TestAsync();
        Assert.Equal("mqtt", agent.Posts.Single().Body["transport"]!.GetValue<string>());
        Assert.Equal(("Refused. Check the port.", Tone.Critical, true), (mqtt.TestResult, mqtt.TestTone, mqtt.CanTest));

        agent.Status["connections"]!["mqtt"] = Connection("connected", since: "2026-12-31T10:30:00Z");
        await session.RefreshAsync(cancel: TestContext.Current.CancellationToken);
        Assert.Equal("", mqtt.TestResult);
    }

    [Fact]
    public async Task A_connection_that_is_off_offers_no_test()
    {
        var page = new DiagnosticsViewModel(await agent.LoadedSessionAsync(clock));
        Assert.All(page.Connections.Skip(1), c => Assert.False(c.CanTest));
        Assert.Null(page.Problem);
    }

    [Fact]
    public async Task The_report_leaves_out_readings_and_server_names()
    {
        agent.Status["connections"]!["telemetry_webhook"] = Failing();
        var page = new DiagnosticsViewModel(await agent.LoadedSessionAsync(clock));
        var report = page.BuildReport();
        Assert.DoesNotContain("10.0.0.2", report);
        Assert.DoesNotContain("cpu_percent", report);
        Assert.Equal("retrying", JsonNode.Parse(report)!["connections"]!["telemetry_webhook"]!["status"]!.GetValue<string>());
    }
}

public class LogsPageTests
{
    private static LogEvent Entry(string level, string message, string category = "mqtt") =>
        new() { Time = "2026-12-31T10:21:28Z", Level = level, Category = category, Message = message };

    private static LogsViewModel Page() => new(new FakeAgent().NewSession(new TestClock()));

    [Fact]
    public void Filters_by_level_and_text_and_keeps_filtering_new_events()
    {
        var page = Page();
        page.Add(Entry("INFO", "Connected"));
        page.Add(Entry("WARN", "Retry"));
        page.Add(Entry("ERROR", "Failed"));
        Assert.Equal(["Failed", "Retry", "Connected"], page.Shown.Select(r => r.Message));

        page.Level = LogLevelFilter.WarningsAndErrors;
        page.Search = "RETRY";
        Assert.Equal(["Retry"], page.Shown.Select(r => r.Message));
        page.Add(Entry("WARN", "retry again"));
        page.Add(Entry("INFO", "retry quietly"));
        Assert.Equal(["retry again", "Retry"], page.Shown.Select(r => r.Message));
        Assert.StartsWith("2 of 5 events shown", page.Summary);
    }

    [Fact]
    public void A_row_reads_as_a_sentence_for_screen_readers()
    {
        var page = Page();
        page.Add(Entry("WARN", "Retry"));
        Assert.EndsWith(", Warning, mqtt: Retry", page.Shown[0].ToString());
    }

    [Fact]
    public void Drops_the_oldest_event_from_the_page_as_well()
    {
        var page = Page();
        page.Search = "keep";
        for (var i = 0; i < LogsViewModel.Capacity; i++)
        {
            page.Add(Entry("INFO", i % 2 == 0 ? $"keep {i}" : "other"));
        }
        Assert.Equal("keep 0", page.Shown[^1].Message);
        page.Add(Entry("INFO", "keep last"));
        Assert.Equal("keep 2", page.Shown[^1].Message);
        page.Add(Entry("INFO", "keep more")); // this one pushes out "other"
        Assert.Equal("keep 2", page.Shown[^1].Message);
    }

    [Fact]
    public void Copies_what_is_shown_like_a_log_file()
    {
        var page = Page();
        page.Add(Entry("INFO", "one"));
        page.Add(Entry("ERROR", "two", "api"));
        Assert.Equal(
            $"[2026-12-31T10:21:28Z] [Info] (mqtt) one{Environment.NewLine}[2026-12-31T10:21:28Z] [Error] (api) two", page.BuildText());
        page.Clear();
        Assert.True(page.IsEmpty);
    }

    [Fact]
    public async Task Reconnects_when_the_stream_drops_but_gives_up_when_the_token_is_old()
    {
        var agent = new FakeAgent();
        var clock = new TestClock();
        agent.On("/api/logs/stream", HttpStatusCode.OK, "data: {\"level\":\"INFO\",\"message\":\"hi\"}\n\n", "text/event-stream");
        var page = new LogsViewModel(agent.NewSession(clock));
        var following = page.FollowAsync(TestContext.Current.CancellationToken);
        await Eventually.TrueAsync(() => page.Shown.Count == 1, "the first event");
        await Eventually.TrueAsync(() =>
        {
            clock.Advance(TimeSpan.FromSeconds(3));
            return page.Shown.Count >= 2;
        }, "the stream to reconnect");
        agent.Token = "changed";
        await Eventually.TrueAsync(() =>
        {
            clock.Advance(TimeSpan.FromSeconds(3));
            return following.IsCompletedSuccessfully;
        }, "following to stop");
    }
}

public class FlyoutTests
{
    [Fact]
    public async Task Shows_one_reading_of_each_kind()
    {
        var agent = new FakeAgent
        {
            Status = Status(
                Sensor("cpu", "System", "Processor", "23.4%", 23.4), Sensor("memory", "System", "Memory", "57%", 57),
                Sensor("gpu0", "System", "NVIDIA GeForce RTX 4070", "31.0%", 31), Sensor("gpu1", "System", "Intel UHD", "2.0%", 2),
                Sensor("disk:C:", "System", "Disk (C:)", "86%", 86), Sensor("disk:D:", "System", "Disk (D:)", "34%", 34)),
        };
        var session = await agent.LoadedSessionAsync();
        var flyout = new FlyoutViewModel(session, new ShellViewModel(session));
        Assert.Equal(["Processor 23%", "Memory 57%", "Graphics 31%", "Disk (C:) 86%"], flyout.Readings.Select(r => $"{r.Label} {r.Value}"));
    }
}

public class SearchTests
{
    [Theory]
    [InlineData("webcam", "Webcam in use", AppPage.SettingsSensors)]
    [InlineData("BROKER", "MQTT", AppPage.SettingsReporting)]
    [InlineData("nvml", "NVIDIA temperatures and power", AppPage.SettingsSensors)]
    [InlineData("backup", "Export and import settings", AppPage.SettingsMaintenance)]
    [InlineData("log", "Logs", AppPage.Logs)]
    public void Finds_settings_by_name_or_by_a_related_word(string text, string title, AppPage page)
    {
        var first = SearchIndex.Find(text)[0];
        Assert.Equal((title, page), (first.Title, first.Page));
    }

    [Theory]
    [InlineData("")]
    [InlineData("  ")]
    [InlineData("zzzz")]
    public void Finds_nothing_for_nothing(string text) => Assert.Empty(SearchIndex.Find(text));
}
