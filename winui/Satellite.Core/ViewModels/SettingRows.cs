using System.Text.Json.Nodes;
using CommunityToolkit.Mvvm.ComponentModel;
using Satellite.Core.Settings;

namespace Satellite.Core.ViewModels;

/// <summary>A row that redraws itself when the settings change underneath it.</summary>
public interface ISettingRow
{
    void Refresh();
}

/// <summary>A switch that saves as soon as it is flipped.</summary>
public sealed class ToggleRow : ObservableObject, ISettingRow
{
    private readonly ConfigStore config;
    private readonly string path;
    private readonly Func<bool>? enabledWhen;

    public ToggleRow(ConfigStore config, string path, string title, string note = "", Func<bool>? enabledWhen = null)
    {
        this.config = config;
        this.path = path;
        this.enabledWhen = enabledWhen;
        Title = title;
        Note = note;
    }

    public string Path => path;

    public string Title { get; }

    public string Note { get; }

    public bool IsEnabled => config.IsLoaded && (enabledWhen?.Invoke() ?? true);

    public bool IsOn
    {
        get => config.GetBool(path);
        set
        {
            // The page writes the value back when it redraws. That is not a change.
            if (config.IsLoaded && value != config.GetBool(path))
            {
                config.Set(path, JsonValue.Create(value));
            }
        }
    }

    public void Refresh()
    {
        OnPropertyChanged(nameof(IsOn));
        OnPropertyChanged(nameof(IsEnabled));
    }
}

/// <summary>A whole number that saves when it changes.</summary>
public sealed class NumberRow(ConfigStore config, string path, int minimum, int maximum, int whenUnset = 0) : ObservableObject, ISettingRow
{
    public double Minimum => minimum;

    public double Maximum => maximum;

    /// <summary>A number box shows an empty field as NaN. That puts the saved value back.</summary>
    public double Value
    {
        get => config.GetNumber(path) is var n and not 0 ? n : whenUnset;
        set
        {
            if (!config.IsLoaded)
            {
                return;
            }
            if (double.IsNaN(value))
            {
                Refresh();
                return;
            }
            var whole = (int)Math.Clamp(Math.Round(value), minimum, maximum);
            if (whole != Value)
            {
                config.Set(path, JsonValue.Create(whole));
            }
            else if (whole != value)
            {
                Refresh();
            }
        }
    }

    public void Refresh() => OnPropertyChanged(nameof(Value));
}

/// <summary>The warning and critical limit of one kind of reading. Saved only while the pair makes sense.</summary>
public sealed partial class WarningLimitRow : ObservableObject, ISettingRow
{
    private readonly ConfigStore config;
    private readonly WarningLimit limit;
    private bool loading;

    public WarningLimitRow(ConfigStore config, WarningLimit limit)
    {
        this.config = config;
        this.limit = limit;
        Refresh();
    }

    public string Title => limit.Title;

    [ObservableProperty]
    public partial bool IsOn { get; set; }

    [ObservableProperty]
    public partial double Warning { get; set; }

    [ObservableProperty]
    public partial double Critical { get; set; }

    /// <summary>Why the limits on screen are not saved, or empty.</summary>
    [ObservableProperty]
    public partial string Problem { get; private set; } = "";

    public void Refresh()
    {
        if (Problem.Length > 0)
        {
            // Keep what the person is still correcting.
            return;
        }
        loading = true;
        var on = config.GetBool(limit.Path + ".enabled");
        var warning = config.GetNumber(limit.Path + ".warning");
        var critical = config.GetNumber(limit.Path + ".critical");
        if (!on && warning == 0 && critical == 0)
        {
            (warning, critical) = (limit.DefaultWarning, limit.DefaultCritical);
        }
        (IsOn, Warning, Critical) = (on, warning, critical);
        loading = false;
    }

    partial void OnIsOnChanged(bool value) => Save();

    partial void OnWarningChanged(double value) => Save();

    partial void OnCriticalChanged(double value) => Save();

    private void Save()
    {
        if (loading || !config.IsLoaded)
        {
            return;
        }
        // The agent does not check limits that are off, but it can't store "not a number".
        Problem = IsOn || double.IsNaN(Warning) || double.IsNaN(Critical) ? limit.Problem(Warning, Critical) ?? "" : "";
        if (Problem.Length == 0)
        {
            config.Set(limit.Path, WarningLimit.ToJson(IsOn, Warning, Critical));
        }
    }
}
