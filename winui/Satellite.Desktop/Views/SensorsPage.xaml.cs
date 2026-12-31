using System.Globalization;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Views;

public sealed partial class SensorsPage : Page
{
    public SensorsPage() => InitializeComponent();

    public SensorsViewModel View { get; } = App.Pages.Sensors;

    private async void OnPause(object sender, RoutedEventArgs e) =>
        await View.PauseAsync(int.Parse((string)((FrameworkElement)sender).Tag, CultureInfo.InvariantCulture));

    private async void OnAction(object sender, RoutedEventArgs e) =>
        await App.Host.Session.RunActionAsync((string)((FrameworkElement)sender).Tag);

    private void OnChooseSensors(object sender, RoutedEventArgs e) => ((App)Application.Current).ShowWindow(AppPage.SettingsSensors);
}
