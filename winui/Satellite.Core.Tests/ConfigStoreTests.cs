using System.Text.Json;
using System.Text.Json.Nodes;
using Satellite.Core.Agent;
using Satellite.Core.Settings;

namespace Satellite.Core.Tests;

public class ConfigStoreTests
{
    private readonly FakeAgent agent = new();
    private readonly TestClock clock = new();

    private async Task<ConfigStore> StoreAsync() => (await agent.LoadedSessionAsync(clock)).Config;

    private static JsonNode On => JsonValue.Create(true);

    private static JsonNode Off => JsonValue.Create(false);

    [Fact]
    public async Task Switches_flipped_together_are_one_save_with_only_the_changes()
    {
        var store = await StoreAsync();
        store.Set("expose.cpu", Off);
        clock.Advance(ConfigStore.SaveDelay / 2);
        store.Set("expose.gpu", On);
        clock.Advance(ConfigStore.SaveDelay / 2);
        Assert.Empty(agent.Saves);
        clock.Advance(ConfigStore.SaveDelay);
        await Eventually.TrueAsync(() => agent.Saves.Count == 1, "the save");

        Assert.Equal("""{"expose":{"cpu":false,"gpu":true}}""", agent.Saves[0].ToJsonString());
        Assert.True(agent.Config["expose"]!["memory"]!.GetValue<bool>());
    }

    [Fact]
    public async Task A_change_shows_at_once_and_goes_back_if_the_agent_refuses()
    {
        var store = await StoreAsync();
        agent.RefuseSaves = "disk full";
        var reasons = new List<string>();
        store.SaveFailed += reasons.Add;

        store.Set("expose.cpu", Off);
        Assert.False(store.GetBool("expose.cpu"));
        await store.FlushAsync();

        Assert.True(store.GetBool("expose.cpu"));
        Assert.Equal(["disk full"], reasons);
    }

    [Fact]
    public async Task A_change_made_while_saving_is_kept_and_saved_next()
    {
        var store = await StoreAsync();
        agent.HoldSaves = new TaskCompletionSource();
        store.Set("expose.cpu", Off);
        var first = store.FlushAsync();
        Assert.False(store.GetBool("expose.cpu"));

        store.Set("expose.cpu", On);
        store.Set("expose.gpu", On);
        Assert.True(store.GetBool("expose.cpu"));
        agent.HoldSaves.SetResult();
        await first;
        Assert.True(store.GetBool("expose.cpu"));

        await store.FlushAsync();
        Assert.Equal(2, agent.Saves.Count);
        Assert.True(agent.Config["expose"]!["cpu"]!.GetValue<bool>());
        Assert.True(agent.Config["expose"]!["gpu"]!.GetValue<bool>());
    }

    [Fact]
    public async Task Flushing_with_nothing_to_save_sends_nothing()
    {
        // Every save makes the agent reconnect to MQTT.
        var store = await StoreAsync();
        await store.FlushAsync();
        Assert.Empty(agent.Saves);
    }

    [Fact]
    public async Task Changing_one_media_permission_keeps_the_others_allowed()
    {
        // No list in the config means everything is allowed. A list with gaps
        // would switch the missing ones off.
        var store = await StoreAsync();
        Assert.True(store.GetBool("expose.media_permissions.next"));
        store.Set("expose.media_permissions.stop", Off);
        Assert.False(store.GetBool("expose.media_permissions.stop"));
        Assert.True(store.GetBool("expose.media_permissions.next"));
        store.Set("expose.media_permissions.mute", Off);
        await store.FlushAsync();

        var sent = agent.Saves.Single()["expose"]!["media_permissions"]!.AsObject();
        Assert.Equal(SensorCatalog.MediaPermissionKeys.Order(), sent.Select(p => p.Key).Order());
        Assert.Equal(["mute", "stop"], sent.Where(p => p.Value!.GetValueKind() == JsonValueKind.False).Select(p => p.Key).Order());
    }

    [Fact]
    public async Task Settings_the_agent_leaves_out_read_as_what_the_agent_uses()
    {
        var store = await StoreAsync();
        Assert.True(store.GetBool("expose.media_commands")); // follows media_control in older configs
        Assert.Equal(60, store.GetNumber("lock_cooldown_sec"));
        store.Set("lock_cooldown_sec", JsonValue.Create(0));
        Assert.Equal(0, store.GetNumber("lock_cooldown_sec"));
    }

    [Fact]
    public async Task A_save_that_moves_the_agent_moves_the_client_too()
    {
        var session = await agent.LoadedSessionAsync(clock);
        agent.SaveReplyExtra = new JsonObject { ["listen"] = new JsonObject { ["moved"] = true, ["host"] = "127.0.0.1", ["port"] = 6123 } };
        await session.Config.SaveAsync([new("port", JsonValue.Create(6123))]);
        Assert.Equal(6123, session.Client.Address.Port);
        // The read-back after the save already went to the new address.
        Assert.Equal(6123, agent.Requests[^1].Port);
    }

    [Fact]
    public async Task A_form_save_takes_waiting_switches_along_and_reports_failure()
    {
        var store = await StoreAsync();
        store.Set("expose.cpu", Off);
        agent.RefuseSaves = "port 70000 must be between 0 and 65535";
        var ex = await Assert.ThrowsAsync<AgentException>(() => store.SaveAsync([new("port", JsonValue.Create(70000))]));
        Assert.Contains("70000", ex.Message);
        Assert.True(store.GetBool("expose.cpu"));

        agent.RefuseSaves = null;
        store.Set("expose.cpu", Off);
        await store.SaveAsync([new("port", JsonValue.Create(7000))]);
        Assert.Equal("""{"expose":{"cpu":false},"port":7000}""", agent.Saves[^1].ToJsonString());
    }
}
