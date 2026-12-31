using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Views;

public sealed partial class LogsPage : Page
{
    public LogsPage() => InitializeComponent();

    public LogFollower Follower { get; } = App.Pages.Logs;

    public LogsViewModel View => Follower.View;

    // The list has the same order as LogLevelFilter.
    private void OnLevelChanged(object sender, SelectionChangedEventArgs e) =>
        View.Level = (LogLevelFilter)((ComboBox)sender).SelectedIndex;

    private void OnCopy(object sender, RoutedEventArgs e) => ClipboardText.Copy(View.BuildText(), "Copied the events on screen.");

    private void OnClear(object sender, RoutedEventArgs e) => View.Clear();
}
