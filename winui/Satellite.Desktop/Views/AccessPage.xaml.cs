using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Views;

public sealed partial class AccessPage : Page
{
    public AccessPage() => InitializeComponent();

    public SettingsAccessViewModel View { get; } = App.Pages.Access;

    private async void OnOpenBrowser(object sender, RoutedEventArgs e) => await Windows.System.Launcher.LaunchUriAsync(View.BrowserUri);
}
