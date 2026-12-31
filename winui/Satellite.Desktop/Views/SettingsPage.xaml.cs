using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Views;

public sealed partial class SettingsPage : Page
{
    public SettingsPage() => InitializeComponent();

    public SettingsHomeViewModel View { get; } = App.Pages.Settings;

    private async void OnCheckForUpdates(object sender, RoutedEventArgs e) => await View.CheckForUpdatesAsync();
}
