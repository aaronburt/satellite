using System.Text.Json.Nodes;
using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Agent;
using Satellite.Core.Settings;

namespace Satellite.Core.ViewModels;

/// <summary>
/// One value in a form with a Save button. Until it is edited it follows the
/// saved setting; after that it keeps the edit until Save or Discard.
/// </summary>
public abstract partial class FormField : ObservableObject
{
    protected FormField(string path) => Path = path;

    public string Path { get; }

    public abstract bool IsEdited { get; }

    internal event Action? Edited;

    /// <summary>Shows the saved value again. An edit is kept unless <paramref name="discard"/> is set.</summary>
    internal abstract void Load(ConfigStore config, bool discard);

    internal abstract JsonNode? ToJson();

    protected void OnEdited() => Edited?.Invoke();
}

public sealed partial class TextField(string path) : FormField(path)
{
    private string saved = "";
    private bool loading;

    [ObservableProperty]
    public partial string Value { get; set; } = "";

    public override bool IsEdited => Value.Trim() != saved;

    internal override void Load(ConfigStore config, bool discard)
    {
        var keep = IsEdited && !discard;
        saved = config.GetString(Path);
        if (!keep)
        {
            loading = true;
            Value = saved;
            loading = false;
        }
    }

    internal override JsonNode? ToJson() => JsonValue.Create(Value.Trim());

    partial void OnValueChanged(string value)
    {
        if (!loading)
        {
            OnEdited();
        }
    }
}

/// <summary>
/// A password or token. The agent never sends a saved one back, so the field
/// starts empty, and leaving it empty keeps what is saved.
/// </summary>
public sealed partial class SecretField(string path) : FormField(path)
{
    [ObservableProperty]
    public partial string Value { get; set; } = "";

    public override bool IsEdited => Value.Length > 0;

    internal override void Load(ConfigStore config, bool discard)
    {
        if (discard)
        {
            Value = "";
        }
    }

    internal override JsonNode? ToJson() => JsonValue.Create(Value);

    partial void OnValueChanged(string value) => OnEdited();
}

public sealed partial class SwitchField(string path) : FormField(path)
{
    private bool saved;
    private bool loading;

    [ObservableProperty]
    public partial bool Value { get; set; }

    public override bool IsEdited => Value != saved;

    internal override void Load(ConfigStore config, bool discard)
    {
        var keep = IsEdited && !discard;
        saved = config.GetBool(Path);
        if (!keep)
        {
            loading = true;
            Value = saved;
            loading = false;
        }
    }

    internal override JsonNode? ToJson() => JsonValue.Create(Value);

    partial void OnValueChanged(bool value)
    {
        if (!loading)
        {
            OnEdited();
        }
    }
}

public sealed partial class NumberField(string path, int minimum, int maximum, int whenEmpty) : FormField(path)
{
    private double saved;
    private bool loading;

    public double Minimum => minimum;

    public double Maximum => maximum;

    [ObservableProperty]
    public partial double Value { get; set; }

    public override bool IsEdited => Whole != saved;

    /// <summary>A number box shows an empty field as NaN.</summary>
    internal int Whole => double.IsNaN(Value) ? whenEmpty : (int)Math.Clamp(Math.Round(Value), minimum, maximum);

    internal override void Load(ConfigStore config, bool discard)
    {
        var keep = IsEdited && !discard;
        saved = config.GetNumber(Path) is var n && n >= minimum ? n : whenEmpty;
        if (!keep)
        {
            loading = true;
            Value = saved;
            loading = false;
        }
    }

    internal override JsonNode? ToJson() => JsonValue.Create(Whole);

    partial void OnValueChanged(double value)
    {
        if (!loading)
        {
            OnEdited();
        }
    }
}

/// <summary>A group of fields that are saved together.</summary>
public sealed partial class SettingsForm : ObservableObject
{
    private readonly AppSession session;
    private readonly IReadOnlyList<FormField> fields;

    [ObservableProperty]
    public partial bool HasEdits { get; private set; }

    [ObservableProperty]
    public partial bool IsBusy { get; private set; }

    /// <summary>How the last save or test went, or empty.</summary>
    [ObservableProperty]
    public partial string Result { get; private set; } = "";

    [ObservableProperty]
    public partial Tone ResultTone { get; private set; }

    /// <summary>Extra values a save must send along, such as a port that has two names.</summary>
    internal Func<IEnumerable<KeyValuePair<string, JsonNode?>>>? Extra { get; init; }

    internal SettingsForm(AppSession session, params FormField[] fields)
    {
        this.session = session;
        this.fields = fields;
        foreach (var field in fields)
        {
            field.Edited += OnEdited;
        }
        session.Config.Changed += () => Load(discard: false);
        Load(discard: true);
    }

    public void Discard()
    {
        Load(discard: true);
        Show("", Tone.Neutral);
    }

    public async Task SaveAsync()
    {
        if (IsBusy || !HasEdits)
        {
            return;
        }
        var edited = fields.Where(f => f.IsEdited).ToList();
        List<KeyValuePair<string, JsonNode?>> values = [.. edited.Select(f => KeyValuePair.Create(f.Path, f.ToJson())), .. Extra?.Invoke() ?? []];
        await RunAsync("Saving", async () =>
        {
            await session.Config.SaveAsync(values);
            Load(discard: true);
            return "Saved";
        }, "Not saved.");
    }

    /// <summary>Tries what is on screen, without saving it.</summary>
    internal Task TestAsync(string endpoint, Func<JsonObject> settings, string pending, Func<AgentReply, string> done) =>
        RunAsync(pending, async () => done(await session.Client.TestAsync(endpoint, settings())), "");

    internal async Task RunAsync(string pending, Func<Task<string>> work, string failure)
    {
        if (IsBusy)
        {
            return;
        }
        IsBusy = true;
        Show(pending, Tone.Neutral);
        try
        {
            Show(await work(), Tone.Good);
        }
        catch (Exception ex) when (ex is AgentException or AgentUnreachableException)
        {
            Show($"{failure} {Text.Sentence(ex.Message)}".Trim(), Tone.Critical);
        }
        finally
        {
            IsBusy = false;
        }
    }

    private void Load(bool discard)
    {
        foreach (var field in fields)
        {
            field.Load(session.Config, discard);
        }
        HasEdits = fields.Any(f => f.IsEdited);
    }

    private void OnEdited()
    {
        HasEdits = fields.Any(f => f.IsEdited);
        // An old "Saved" or test result says nothing about the new text.
        if (!IsBusy)
        {
            Show("", Tone.Neutral);
        }
    }

    private void Show(string text, Tone tone)
    {
        Result = text;
        ResultTone = tone;
    }
}
