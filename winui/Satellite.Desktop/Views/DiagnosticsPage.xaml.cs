using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Views;

public sealed partial class DiagnosticsPage : Page
{
    public DiagnosticsPage() => InitializeComponent();

    public DiagnosticsViewModel View { get; } = App.Pages.Diagnostics;

    private async void OnTest(object sender, RoutedEventArgs e) =>
        await ((ConnectionViewModel)((FrameworkElement)sender).Tag).TestAsync();

    private async void OnTestProblem(object sender, RoutedEventArgs e)
    {
        if (View.Problem is { } problem)
        {
            await problem.TestAsync();
            App.Host.Session.Notify(
                problem.TestTone == Tone.Good ? NoticeKind.Success : NoticeKind.Error, $"{problem.Title}: {problem.TestResult}");
        }
    }

    private void OnCopy(object sender, RoutedEventArgs e) => ClipboardText.Copy(View.BuildReport(), "Copied the report.");
}
