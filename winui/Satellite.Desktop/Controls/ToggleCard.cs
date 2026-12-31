using System.ComponentModel;
using CommunityToolkit.WinUI.Controls;
using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Controls;

/// <summary>A settings card with a switch that saves as soon as it is flipped.</summary>
public sealed partial class ToggleCard : SettingsCard
{
    private readonly ToggleSwitch toggle = new();
    private ToggleRow? row;

    public ToggleCard()
    {
        Content = toggle;
        toggle.Toggled += (_, _) =>
        {
            if (row is not null)
            {
                row.IsOn = toggle.IsOn;
            }
        };
    }

    public ToggleRow? Row
    {
        get => row;
        set
        {
            if (row is not null)
            {
                row.PropertyChanged -= OnRowChanged;
            }
            row = value;
            if (row is null)
            {
                return;
            }
            Header = row.Title;
            Description = row.Note;
            row.PropertyChanged += OnRowChanged;
            Show();
        }
    }

    private void OnRowChanged(object? sender, PropertyChangedEventArgs e) => Show();

    private void Show()
    {
        toggle.IsOn = row!.IsOn;
        toggle.IsEnabled = row.IsEnabled;
    }
}
