using System.Windows.Automation;

namespace Satellite.Desktop.Tests;

// Kept in one class, because xUnit runs a class one test at a time and there is one desktop.
public class WindowTests
{
    [Fact]
    public void Every_page_opens_and_shows_what_the_agent_sent()
    {
        using var agent = new SampleAgent();
        using var app = new RunningApp();
        app.Send(agent.Url);
        app.Find("GeForce RTX 4070");
        app.WaitUntil(() => app.Replies.SequenceEqual(["ready"]), "\"ready\"");
        app.Find("Disk (C:) is at 86%");
        app.Find("Reporting to MQTT and a webhook");
        // The graph needs a few readings.
        Thread.Sleep(9000);
        app.Capture("1-sensors");

        app.GoTo("Privacy");
        app.Find("Privacy pause is off");
        app.Find("3 of 4 on");
        app.Capture("2-privacy");

        app.GoTo("Diagnostics");
        app.Find("Telemetry webhook is not getting through");
        app.Find("1,284");
        app.Capture("3-diagnostics");

        app.GoTo("Logs");
        app.Find("Action lock failed: access denied");
        app.Capture("4-logs");

        app.GoTo("Settings");
        app.Find("Satellite 0.60, up to date");
        app.Capture("5-settings");

        Assert.Empty(agent.Posts);
        Assert.Equal("", app.Errors);
    }

    [Theory]
    [InlineData("Reporting", "Broker address")]
    [InlineData("Sensors", "Turn on hardware sensors")]
    [InlineData("Remote controls", "Commands act on this computer")]
    [InlineData("Local access", "Listen address")]
    [InlineData("Maintenance", "Choose a file")]
    public void Settings_opens_its_pages_and_they_lead_back(string page, string text)
    {
        using var agent = new SampleAgent();
        using var app = new RunningApp();
        app.Send(agent.Url);
        app.Find("Processor");
        app.GoTo("Settings");
        app.Press(page, ControlType.Button);
        app.Find(text);
        app.Capture($"6-settings-{page.ToLowerInvariant().Replace(' ', '-')}");
        app.Press("Settings", ControlType.Hyperlink);
        app.Find("Check for updates");
        Assert.Empty(agent.Posts);
        Assert.Equal("", app.Errors);
    }

    [Fact]
    public void Flipping_a_switch_saves_that_switch_only()
    {
        using var agent = new SampleAgent();
        using var app = new RunningApp();
        app.Send(agent.Url);
        app.Find("Processor");
        app.GoTo("Settings");
        app.Press("Remote controls", ControlType.Button);
        app.Flip("Lock this computer");
        app.WaitUntil(() => !agent.Posts.IsEmpty, "the change to be saved");
        Assert.Equal("""/api/config {"expose":{"remote_lock":false}}""", agent.Posts.Single());
    }

    [Fact]
    public void Closing_the_window_hides_it_and_the_agent_can_bring_it_back()
    {
        using var agent = new SampleAgent();
        using var app = new RunningApp();
        app.Send(agent.Url);
        app.Find("Processor");
        ((WindowPattern)app.Window().GetCurrentPattern(WindowPattern.Pattern)).Close();
        app.WaitUntil(() => !app.HasWindow(), "the window to go away");
        Assert.False(app.HasExited);
        app.Send(agent.Url);
        app.Find("Processor");
    }

    [Fact]
    public void The_tray_panel_shows_readings_and_passes_on_what_is_pressed()
    {
        using var agent = new SampleAgent();
        using var app = new RunningApp();
        app.Send(agent.Url, view: "flyout");
        app.Find("86%");
        app.Capture("7-tray");
        app.Press("30 min", ControlType.Button);
        app.WaitUntil(() => agent.Posts.Contains("""/api/privacy/pause {"duration_seconds":1800}"""), "the pause");
        app.Press("Mute", ControlType.Button);
        app.WaitUntil(() => agent.Posts.Contains("""/api/action {"action":"volume_mute"}"""), "the action");
        app.Press("Quit", ControlType.Button);
        app.WaitUntil(() => app.Replies.Contains("quit"), "\"quit\"");
        Assert.Equal("", app.Errors);
    }

    [Fact]
    public void The_app_ends_with_the_agent()
    {
        using var agent = new SampleAgent();
        using var app = new RunningApp();
        app.Send(agent.Url);
        app.Find("Processor");
        app.ClosePipe();
        app.WaitUntilExited();
    }
}
