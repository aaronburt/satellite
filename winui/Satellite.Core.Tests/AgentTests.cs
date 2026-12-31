using System.Net;
using System.Text.Json.Nodes;
using Satellite.Core.Agent;
using Satellite.Core.Launch;

namespace Satellite.Core.Tests;

public class AgentAddressTests
{
    [Theory]
    [InlineData("http://127.0.0.1:52144/?token=abc", "127.0.0.1", 52144, "abc")]
    [InlineData("http://localhost:80/?token=abc", "localhost", 80, "abc")]
    [InlineData("http://[::1]:8080/?token=a%2Bb", "::1", 8080, "a+b")]
    [InlineData("http://192.168.1.5:9000/?x=1&token=abc", "192.168.1.5", 9000, "abc")]
    public void Reads_the_address_the_agent_passes(string url, string host, int port, string token)
    {
        Assert.True(AgentAddress.TryParse(url, out var address));
        Assert.Equal((host, port, token), (address.Host, address.Port, address.Token));
        Assert.Equal("?token=" + Uri.EscapeDataString(token), address.BrowserUri.Query);
        Assert.Equal(port, address.BrowserUri.Port);
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("not a url")]
    [InlineData("https://127.0.0.1:52144/?token=abc")]
    [InlineData("http://evil.example:80/?token=abc")]
    [InlineData("http://user:pass@127.0.0.1:52144/?token=abc")]
    [InlineData("http://127.0.0.1:52144/other?token=abc")]
    [InlineData("http://127.0.0.1/?token=abc")]
    [InlineData("http://127.0.0.1:52144/")]
    [InlineData("http://127.0.0.1:52144/?token=")]
    public void Refuses_anything_that_is_not_the_local_agent(string? url) =>
        Assert.False(AgentAddress.TryParse(url, out _));

    [Fact]
    public void Follows_a_moved_listener_and_keeps_the_token()
    {
        var address = new AgentAddress("127.0.0.1", 5000, "abc");
        Assert.Equal(new AgentAddress("192.168.1.5", 6000, "abc"), address.MovedTo(new ListenResult { Moved = true, Host = "192.168.1.5", Port = 6000 }));
        // Listening everywhere sends no host, so the current one still works.
        Assert.Equal(new AgentAddress("127.0.0.1", 6000, "abc"), address.MovedTo(new ListenResult { Moved = true, Port = 6000 }));
    }

    [Fact]
    public void Printing_an_address_does_not_reveal_the_token() =>
        Assert.DoesNotContain("abc", new AgentAddress("127.0.0.1", 5000, "abc").ToString());
}

public class LaunchChannelTests
{
    [Fact]
    public async Task Skips_what_it_cannot_use_and_stops_when_the_agent_exits()
    {
        var input = new StringReader("""
            nonsense
            42
            "http://evil.example:80/?token=x"
            "http://127.0.0.1:5000/?token=one"
            {"view":"flyout"}
            {"url":"http://127.0.0.1:5000/?token=two","view":"flyout"}
            {"url":"http://127.0.0.1:5000/?token=three","view":"something-new"}
            """);
        var channel = new LaunchChannel(input, TextWriter.Null);
        var cancel = TestContext.Current.CancellationToken;

        Assert.Equal(new LaunchRequest(new("127.0.0.1", 5000, "one"), LaunchView.Window), await channel.ReadAsync(cancel));
        Assert.Equal(new LaunchRequest(new("127.0.0.1", 5000, "two"), LaunchView.Flyout), await channel.ReadAsync(cancel));
        Assert.Equal(new LaunchRequest(new("127.0.0.1", 5000, "three"), LaunchView.Window), await channel.ReadAsync(cancel));
        Assert.Null(await channel.ReadAsync(cancel));
    }

    [Fact]
    public void Answers_with_whole_lines_the_agent_can_compare()
    {
        var output = new StringWriter { NewLine = "\r\n" };
        var channel = new LaunchChannel(TextReader.Null, output);
        channel.SendReady();
        channel.SendQuit();
        Assert.Equal("ready\nquit\n", output.ToString());
    }
}

public class AgentClientTests
{
    private readonly FakeAgent agent = new();

    private AgentClient Client => agent.NewSession().Client;

    private static CancellationToken Cancel => TestContext.Current.CancellationToken;

    [Fact]
    public async Task An_old_token_is_told_apart_from_other_errors()
    {
        agent.Token = "changed";
        await Assert.ThrowsAsync<AgentSessionEndedException>(() => Client.GetConfigAsync(Cancel));
    }

    [Fact]
    public async Task A_lost_connection_is_told_apart_from_a_refusal()
    {
        agent.Unreachable = true;
        await Assert.ThrowsAsync<AgentUnreachableException>(() => Client.GetConfigAsync(Cancel));
    }

    [Fact]
    public async Task The_callers_own_cancellation_stays_a_cancellation()
    {
        using var stop = new CancellationTokenSource();
        await stop.CancelAsync();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => Client.GetConfigAsync(stop.Token));
    }

    [Fact]
    public async Task A_refusal_carries_the_agents_own_reason()
    {
        agent.On("/api/action", HttpStatusCode.TooManyRequests, """{"success":false,"error":"lock is cooling down"}""");
        var ex = await Assert.ThrowsAsync<AgentException>(() => Client.RunActionAsync("lock", Cancel));
        Assert.Equal("lock is cooling down", ex.Message);
    }

    [Fact]
    public async Task A_failed_test_throws_even_though_http_said_ok()
    {
        agent.On("/api/test-connection", HttpStatusCode.OK, """{"success":false,"error":"not authorized"}""");
        var ex = await Assert.ThrowsAsync<AgentException>(() => Client.TestAsync("/api/test-connection", [], Cancel));
        Assert.Equal("not authorized", ex.Message);
    }

    [Theory]
    [InlineData(HttpStatusCode.NotFound, "404 page not found", "text/plain")]
    [InlineData(HttpStatusCode.OK, "<html>", "text/html")]
    [InlineData(HttpStatusCode.InternalServerError, "", "application/json")]
    public async Task An_answer_that_is_not_json_is_an_error_and_not_a_crash(HttpStatusCode code, string body, string type)
    {
        agent.On("/api/config", code, body, type);
        await Assert.ThrowsAsync<AgentException>(() => Client.GetConfigAsync(Cancel));
    }

    [Fact]
    public async Task Pausing_sends_seconds_and_returns_the_new_state()
    {
        agent.On("/api/privacy/pause", HttpStatusCode.OK,
            """{"success":true,"privacy_pause":{"paused":true,"until":"2026-12-31T10:36:57Z","remaining_seconds":900}}""");
        var pause = await Client.PausePrivacyAsync(TimeSpan.FromMinutes(15), Cancel);
        Assert.True(pause.Paused);
        Assert.Equal(900, pause.RemainingSeconds);
        Assert.Equal(900, agent.Posts.Single().Body["duration_seconds"]!.GetValue<int>());
    }

    [Fact]
    public async Task A_missing_screen_picture_is_not_an_error()
    {
        agent.On("/api/screen-thumbnail", HttpStatusCode.NotFound, "404 page not found", "text/plain");
        Assert.Null(await Client.GetScreenPictureAsync(2, Cancel));
        Assert.Equal("?display=2", agent.Requests.Single().Query);
    }

    [Fact]
    public async Task An_update_check_that_failed_shows_the_reason()
    {
        agent.On("/api/update/check", HttpStatusCode.InternalServerError, """{"available":false,"error":"rate limited"}""");
        var ex = await Assert.ThrowsAsync<AgentException>(() => Client.CheckForUpdatesAsync(Cancel));
        Assert.Equal("rate limited", ex.Message);
    }

    [Fact]
    public async Task The_log_stream_yields_events_and_ignores_the_rest()
    {
        agent.On("/api/logs/stream", HttpStatusCode.OK,
            ": connected\n\ndata: {\"level\":\"WARN\",\"category\":\"mqtt\",\"message\":\"one\"}\n\n: ping\n\ndata: broken\n\ndata: {\"level\":\"INFO\",\"message\":\"two\"}\n\n",
            "text/event-stream");
        var messages = new List<string>();
        await foreach (var entry in Client.StreamLogsAsync(Cancel))
        {
            messages.Add(entry.Message);
        }
        Assert.Equal(["one", "two"], messages);
    }

    [Fact]
    public async Task An_unknown_field_or_a_missing_one_still_loads()
    {
        agent.Status = new JsonObject { ["reporting_status"] = "connected", ["brand_new"] = new JsonObject { ["x"] = 1 } };
        var status = await Client.GetStatusAsync(false, Cancel);
        Assert.Equal("connected", status.ReportingStatus);
        Assert.Empty(status.Sensors);
        Assert.False(status.PrivacyPause.Paused);
    }
}
