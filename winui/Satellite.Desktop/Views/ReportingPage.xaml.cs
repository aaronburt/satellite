using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Views;

public sealed partial class ReportingPage : Page
{
    public ReportingPage() => InitializeComponent();

    public SettingsReportingViewModel View { get; } = App.Pages.Reporting;

    // Someone may have just added a certificate, so look every time.
    protected override async void OnNavigatedTo(NavigationEventArgs e) => await View.LoadStoreAsync();

    private async void OnTestMqtt(object sender, RoutedEventArgs e) => await View.TestMqttAsync();

    private async void OnTestHomeAssistant(object sender, RoutedEventArgs e) => await View.TestHomeAssistantAsync();

    private async void OnAddButtons(object sender, RoutedEventArgs e) => await View.AddButtonsAsync();

    private async void OnTestWebhook(object sender, RoutedEventArgs e) => await View.TestWebhookAsync();

    private async void OnTestLogs(object sender, RoutedEventArgs e) => await View.TestLogsAsync();

    private async void OnTestCertificate(object sender, RoutedEventArgs e) => await View.TestCertificateAsync();
}
