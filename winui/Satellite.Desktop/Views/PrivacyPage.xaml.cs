using System.Globalization;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Views;

public sealed partial class PrivacyPage : Page
{
    public PrivacyPage() => InitializeComponent();

    public PrivacyViewModel View { get; } = App.Pages.Privacy;

    private async void OnPause(object sender, RoutedEventArgs e) =>
        await View.PauseAsync(int.Parse((string)((FrameworkElement)sender).Tag, CultureInfo.InvariantCulture));

    private void OnCopy(object sender, RoutedEventArgs e) => ClipboardText.Copy(View.Json, "Copied the current readings.");

    private void OnChange(object sender, RoutedEventArgs e) => ((App)Application.Current).ShowWindow(AppPage.SettingsSensors);
}
