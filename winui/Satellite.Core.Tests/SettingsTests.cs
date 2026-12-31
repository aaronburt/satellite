using System.Net;
using System.Text.Json.Nodes;
using Satellite.Core.Settings;
using Satellite.Core.ViewModels;

namespace Satellite.Core.Tests;

public class SettingsSensorsTests
{
    private readonly FakeAgent agent = new();

    private static ToggleRow Row(SettingsSensorsViewModel page, string key) =>
        page.Groups.SelectMany(g => g.Rows).Single(r => r.Path == "expose." + key);

    [Fact]
    public async Task Leaves_out_what_this_computer_does_not_support()
    {
        var page = new SettingsSensorsViewModel(await agent.LoadedSessionAsync());
        var keys = page.Groups.SelectMany(g => g.Rows).Select(r => r.Path).ToList();
        Assert.DoesNotContain("expose.battery", keys);
        Assert.DoesNotContain("expose.icue_rgb", keys);
        Assert.Contains("expose.cpu", keys);
        Assert.DoesNotContain(page.Limits, l => l.Title.StartsWith("Battery"));
    }

    [Fact]
    public async Task Turning_on_hardware_leaves_personal_readings_and_the_costly_one_alone()
    {
        var session = await agent.LoadedSessionAsync();
        var page = new SettingsSensorsViewModel(session);
        page.TurnOnHardware();
        await session.Config.FlushAsync();
        var sent = agent.Saves.Single()["expose"]!.AsObject().Select(p => p.Key).ToList();
        Assert.Contains("gpu", sent);
        Assert.DoesNotContain("cpu", sent); // was on already
        Assert.DoesNotContain("nvidia_nvml", sent);
        Assert.DoesNotContain("webcam", sent);
    }

    [Fact]
    public async Task Turning_all_off_also_covers_the_sensitive_ones_but_not_remote_controls()
    {
        agent.Config["expose"]!["remote_lock"] = true;
        var session = await agent.LoadedSessionAsync();
        var page = new SettingsSensorsViewModel(session);
        page.TurnAllOff();
        await session.Config.FlushAsync();
        Assert.All(page.Groups.SelectMany(g => g.Rows), r => Assert.False(r.IsOn, r.Path));
        Assert.True(agent.Config["expose"]!["remote_lock"]!.GetValue<bool>());
    }

    [Fact]
    public async Task Nvidia_details_need_graphics_to_be_on()
    {
        var session = await agent.LoadedSessionAsync();
        var page = new SettingsSensorsViewModel(session);
        Assert.False(Row(page, "nvidia_nvml").IsEnabled);
        Row(page, "gpu").IsOn = true;
        Assert.True(Row(page, "nvidia_nvml").IsEnabled);
    }

    [Fact]
    public async Task Redrawing_a_switch_does_not_save_it()
    {
        var session = await agent.LoadedSessionAsync();
        var row = Row(new SettingsSensorsViewModel(session), "cpu");
        row.IsOn = row.IsOn;
        await session.Config.FlushAsync();
        Assert.Empty(agent.Saves);
    }

    [Fact]
    public async Task Displays_can_be_combined_but_not_with_the_main_display()
    {
        agent.On("/api/displays", HttpStatusCode.OK, """[{"id":1,"name":"Display 1","width":2560,"height":1440,"primary":true},{"id":2,"name":"Display 2","width":1920,"height":1080}]""");
        agent.Config["screen_thumbnail_displays"] = new JsonArray(3);
        var session = await agent.LoadedSessionAsync();
        var page = new SettingsSensorsViewModel(session);
        await page.LoadDisplaysAsync();
        Assert.Equal(["Main display", "Display 1, 2560 x 1440", "Display 2, 1920 x 1080", "Display 3, not connected"], page.Displays.Select(d => d.Name));

        page.ChooseDisplay(1, true);
        page.ChooseDisplay(3, false);
        page.ChooseDisplay(2, true);
        Assert.Equal("Displays 1, 2", page.DisplaysText);
        Assert.Equal([false, true, true, false], page.Displays.Select(d => d.IsChosen));

        page.ChooseDisplay(0, true);
        Assert.Equal("Main display", page.DisplaysText);
        await session.Config.FlushAsync();
        Assert.Empty(agent.Config["screen_thumbnail_displays"]!.AsArray());
    }

    [Fact]
    public async Task Hidden_apps_accept_lines_or_commas_and_drop_repeats()
    {
        var session = await agent.LoadedSessionAsync();
        var page = new SettingsSensorsViewModel(session);
        page.SaveHiddenApps("chrome.exe\r\n  signal.exe , Chrome.exe\r\n\r\n");
        Assert.Equal(["chrome.exe", "signal.exe"], session.Config.GetStrings("screen_thumbnail_hidden_apps"));
    }
}

public class WarningLimitTests
{
    private readonly FakeAgent agent = new();

    private static WarningLimit Limit(string key) => WarningLimit.All.Single(l => l.Key == key);

    [Theory]
    [InlineData("cpu", 80, 95, true)]
    [InlineData("cpu", 95, 80, false)]
    [InlineData("cpu", 80, 80, false)]
    [InlineData("cpu", 0, 101, false)]
    [InlineData("cpu", double.NaN, 95, false)]
    [InlineData("battery", 20, 10, true)]
    [InlineData("battery", 10, 20, false)]
    public void Follows_the_agents_rules(string key, double warning, double critical, bool valid) =>
        Assert.Equal(valid, Limit(key).Problem(warning, critical) is null);

    [Fact]
    public async Task Shows_sensible_defaults_until_limits_are_set()
    {
        var session = await agent.LoadedSessionAsync();
        var cpu = new WarningLimitRow(session.Config, Limit("cpu"));
        Assert.Equal((false, 80d, 95d), (cpu.IsOn, cpu.Warning, cpu.Critical));
        var battery = new WarningLimitRow(session.Config, Limit("battery"));
        Assert.Equal((true, 25d, 5d), (battery.IsOn, battery.Warning, battery.Critical));
        await session.Config.FlushAsync();
        Assert.Empty(agent.Saves);
    }

    [Fact]
    public async Task Limits_that_make_no_sense_are_explained_and_not_saved()
    {
        var session = await agent.LoadedSessionAsync();
        var row = new WarningLimitRow(session.Config, Limit("battery"));
        session.Config.Changed += row.Refresh;
        row.Warning = 3;
        Assert.Contains("below", row.Problem);
        await session.Config.LoadAsync(TestContext.Current.CancellationToken); // a refresh must not wipe the edit
        Assert.Equal(3, row.Warning);
        await session.Config.FlushAsync();
        Assert.Empty(agent.Saves);

        row.Critical = 1;
        Assert.Equal("", row.Problem);
        await session.Config.FlushAsync();
        Assert.Equal("""{"enabled":true,"warning":3,"critical":1}""", agent.Saves.Single()["sensor_thresholds"]!["battery"]!.ToJsonString());
    }
}

public class SettingsControlsTests
{
    [Fact]
    public async Task Single_media_commands_need_the_main_switch()
    {
        var agent = new FakeAgent();
        var session = await agent.LoadedSessionAsync();
        var page = new SettingsControlsViewModel(session);
        Assert.True(page.Media[1].IsEnabled);
        page.Media[0].IsOn = false;
        Assert.False(page.Media[1].IsEnabled);
        await session.Config.FlushAsync();
        Assert.Equal("""{"expose":{"media_commands":false}}""", agent.Saves.Single().ToJsonString());
    }

    [Fact]
    public async Task The_lock_wait_can_be_turned_off_and_an_empty_box_changes_nothing()
    {
        var session = await new FakeAgent().LoadedSessionAsync();
        var page = new SettingsControlsViewModel(session);
        Assert.Equal(60, page.LockWait.Value);
        page.LockWait.Value = double.NaN;
        Assert.Equal(60, page.LockWait.Value);
        page.LockWait.Value = 0;
        Assert.Equal(0, page.LockWait.Value);
    }
}

public class SettingsReportingTests
{
    private readonly FakeAgent agent = new();

    [Fact]
    public async Task Saving_sends_only_edited_fields_and_never_blanks_a_password()
    {
        var page = new SettingsReportingViewModel(await agent.LoadedSessionAsync());
        Assert.False(page.Mqtt.HasEdits);
        page.Broker.Value = " ssl://broker:8883 ";
        page.Interval.Value = 10;
        Assert.True(page.Mqtt.HasEdits);
        await page.Mqtt.SaveAsync();
        Assert.Equal("""{"mqtt":{"broker":"ssl://broker:8883"},"interval_sec":10}""", agent.Saves.Single().ToJsonString());
        Assert.Equal(("Saved", Tone.Good, false), (page.Mqtt.Result, page.Mqtt.ResultTone, page.Mqtt.HasEdits));
        Assert.Equal("ssl://broker:8883", page.Broker.Value);
    }

    [Fact]
    public async Task A_new_password_is_sent_once_and_then_forgotten()
    {
        var page = new SettingsReportingViewModel(await agent.LoadedSessionAsync());
        page.Password.Value = " pass word ";
        await page.Mqtt.SaveAsync();
        Assert.Equal(" pass word ", agent.Saves.Single()["mqtt"]!["password"]!.GetValue<string>());
        Assert.Equal("", page.Password.Value);
    }

    [Fact]
    public async Task A_refused_save_keeps_the_edits()
    {
        var page = new SettingsReportingViewModel(await agent.LoadedSessionAsync());
        agent.RefuseSaves = "broker address is invalid";
        page.Broker.Value = "nope";
        page.Password.Value = "new";
        await page.Mqtt.SaveAsync();
        Assert.Equal("Not saved. Broker address is invalid.", page.Mqtt.Result);
        Assert.Equal(("nope", "new", true), (page.Broker.Value, page.Password.Value, page.Mqtt.HasEdits));
        page.Mqtt.Discard();
        Assert.Equal(("tcp://10.0.0.2:1883", "", false), (page.Broker.Value, page.Password.Value, page.Mqtt.HasEdits));
    }

    [Fact]
    public async Task Saving_something_else_does_not_wipe_a_half_typed_form()
    {
        var session = await agent.LoadedSessionAsync();
        var page = new SettingsReportingViewModel(session);
        page.Broker.Value = "tcp://half";
        session.Config.Set("expose.cpu", JsonValue.Create(false));
        await session.Config.FlushAsync();
        Assert.Equal("tcp://half", page.Broker.Value);
        Assert.True(page.Mqtt.HasEdits);
    }

    [Fact]
    public async Task A_test_uses_what_is_typed_and_saves_nothing()
    {
        var page = new SettingsReportingViewModel(await agent.LoadedSessionAsync());
        page.Broker.Value = "tcp://other:1883";
        await page.TestMqttAsync();
        Assert.Equal("tcp://other:1883", agent.Posts.Single().Body["broker"]!.GetValue<string>());
        Assert.Equal("Connected", page.Mqtt.Result);
        Assert.True(page.Mqtt.HasEdits);
        page.Broker.Value = "tcp://third:1883";
        Assert.Equal("", page.Mqtt.Result); // the old result was about another broker
    }

    [Fact]
    public async Task A_store_certificate_and_files_replace_each_other()
    {
        agent.Config["tls"] = new JsonObject { ["pkcs12_file"] = @"C:\old.pfx" };
        agent.On("/api/tls/store-certificates", HttpStatusCode.OK, """
            {"supported":true,"certificates":[
              {"thumbprint":"AA","subject":"CN=Aaron,O=Home","issuer":"CN=Home CA","not_after":"2027-06-01T00:00:00Z","has_private_key":true,"client_auth":true},
              {"thumbprint":"BB","subject":"CN=Old","issuer":"CN=Home CA","not_after":"2020-06-01T00:00:00Z","has_private_key":true,"client_auth":true,"expired":true}]}
            """);
        var page = new SettingsReportingViewModel(await agent.LoadedSessionAsync());
        await page.LoadStoreAsync();
        Assert.Equal("None: use a file", page.StoreChoice!.Name);
        Assert.StartsWith("Aaron, from Home CA, until ", page.StoreChoices[1].Name);
        Assert.EndsWith("(expired)", page.StoreChoices[2].Name);
        Assert.False(page.StoreChoices[2].IsUsable);

        page.StoreChoice = page.StoreChoices[1];
        Assert.Equal("", page.Pkcs12File.Value);
        await page.Certificate.SaveAsync();
        Assert.Equal("""{"tls":{"store_thumbprint":"AA","pkcs12_file":""}}""", agent.Saves.Single().ToJsonString());

        page.Pkcs12File.Value = @"C:\new.pfx";
        Assert.Equal("", page.StoreThumbprint.Value);
        Assert.Equal("", page.StoreChoice!.Thumbprint);
        page.Certificate.Discard();
        Assert.Equal("AA", page.StoreChoice!.Thumbprint);
    }

    [Fact]
    public async Task A_saved_certificate_that_left_the_store_is_still_shown()
    {
        agent.Config["tls"] = new JsonObject { ["store_thumbprint"] = "GONE" };
        agent.On("/api/tls/store-certificates", HttpStatusCode.OK, """{"supported":true,"certificates":[]}""");
        var page = new SettingsReportingViewModel(await agent.LoadedSessionAsync());
        await page.LoadStoreAsync();
        Assert.Equal("GONE, not in the store", page.StoreChoice!.Name);
        Assert.False(page.Certificate.HasEdits);
        Assert.Equal("In use", page.CertificateStatus.Label);
    }

    [Theory]
    [InlineData("WARNING", "warn")]
    [InlineData("", "info")]
    [InlineData("trace", "debug")]
    public async Task An_unusual_saved_log_level_selects_what_the_agent_does_with_it(string saved, string shown)
    {
        agent.Config["webhook"]!["min_level"] = saved;
        var page = new SettingsReportingViewModel(await agent.LoadedSessionAsync());
        Assert.Equal(shown, page.LogLevel!.Key);
        Assert.False(page.Logs.HasEdits);
        page.LogLevel = page.LogLevels[3];
        await page.Logs.SaveAsync();
        Assert.Equal("""{"webhook":{"min_level":"error"}}""", agent.Saves.Single().ToJsonString());
    }
}

public class SettingsAccessTests
{
    [Theory]
    [InlineData("127.0.0.1", false)]
    [InlineData("", false)]
    [InlineData("localhost", false)]
    [InlineData("[::1]", false)]
    [InlineData("0.0.0.0", true)]
    [InlineData("::", true)]
    [InlineData("192.168.1.5", true)]
    public async Task Warns_when_other_computers_get_in(string address, bool open)
    {
        var page = new SettingsAccessViewModel(await new FakeAgent().LoadedSessionAsync());
        page.ListenAddress.Value = address;
        Assert.Equal(open, page.IsOpenToNetwork);
    }

    [Fact]
    public async Task Going_back_to_an_automatic_port_clears_both_names_of_it()
    {
        var agent = new FakeAgent();
        agent.Config["port"] = 8080;
        agent.Config["webui_port"] = 8080;
        var page = new SettingsAccessViewModel(await agent.LoadedSessionAsync());
        Assert.Equal("127.0.0.1, port 8080", page.Summary);
        page.Port.Value = double.NaN;
        await page.Form.SaveAsync();
        Assert.Equal("""{"port":0,"webui_port":0}""", agent.Saves.Single().ToJsonString());
        Assert.Equal("127.0.0.1, automatic port", page.Summary);
    }
}

public class SettingsMaintenanceTests
{
    private readonly FakeAgent agent = new();

    [Fact]
    public async Task An_import_sends_the_file_and_then_shows_the_new_settings()
    {
        var session = await agent.LoadedSessionAsync();
        var page = new SettingsMaintenanceViewModel(session);
        Assert.False(page.CanImport);
        page.ChooseImport("old.satconfig", "{\"x\":1}"u8.ToArray());
        page.ImportPassphrase = "wrong";
        agent.On("/api/config/import", (HttpStatusCode)422, """{"success":false,"error":"invalid passphrase"}""");
        await page.ImportAsync();
        Assert.Equal(("Invalid passphrase.", Tone.Critical, true), (page.ImportResult, page.ImportTone, page.CanImport));
        Assert.Equal("wrong", page.ImportPassphrase);

        agent.On("/api/config/import", HttpStatusCode.OK, """{"success":true,"node_id":"desktop","listen":{"moved":true,"port":7001}}""");
        agent.Config["node_id"] = "imported";
        await page.ImportAsync();
        var sent = agent.Posts[^1].Body;
        Assert.Equal("{\"x\":1}", sent["content"]!.GetValue<string>());
        Assert.True(sent["reset_node_id"]!.GetValue<bool>());
        Assert.Equal("imported", session.Config.GetString("node_id"));
        Assert.Equal(7001, session.Client.Address.Port);
        Assert.Equal("", page.ImportPassphrase);
    }

    [Fact]
    public async Task An_export_first_saves_what_is_on_screen()
    {
        var session = await agent.LoadedSessionAsync();
        var page = new SettingsMaintenanceViewModel(session);
        page.CheckUpdates.IsOn = true;
        await page.ExportAsync();
        Assert.Equal(["/api/config", "/api/config/export"], agent.Posts.Select(p => p.Path));
    }
}
