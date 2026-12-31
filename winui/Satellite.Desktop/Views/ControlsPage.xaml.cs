using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;
using Satellite.Desktop.Controls;

namespace Satellite.Desktop.Views;

public sealed partial class ControlsPage : Page
{
    public ControlsPage()
    {
        InitializeComponent();
        foreach (var row in View.Media)
        {
            Media.Items.Add(new ToggleCard { Row = row });
        }
    }

    public SettingsControlsViewModel View { get; } = App.Pages.Controls;
}
