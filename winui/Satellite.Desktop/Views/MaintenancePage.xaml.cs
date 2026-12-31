using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Views;

public sealed partial class MaintenancePage : Page
{
    public MaintenancePage() => InitializeComponent();

    public SettingsMaintenanceViewModel View { get; } = App.Pages.Maintenance;

    private async void OnExport(object sender, RoutedEventArgs e)
    {
        if (await View.ExportAsync() is not { } export)
        {
            return;
        }
        var picker = new FileSavePicker(XamlRoot.ContentIslandEnvironment.AppWindowId)
        {
            SuggestedFileName = Path.GetFileNameWithoutExtension(export.FileName),
            DefaultFileExtension = ".satconfig",
        };
        picker.FileTypeChoices.Add("Satellite settings", [".satconfig"]);
        if (await picker.PickSaveFileAsync() is not { } file)
        {
            return;
        }
        try
        {
            await File.WriteAllBytesAsync(file.Path, export.Content);
            View.ExportFinished(Path.GetFileName(file.Path));
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            App.Host.Session.Notify(NoticeKind.Error, $"Could not save the file. {ex.Message}");
        }
    }

    private async void OnChooseImport(object sender, RoutedEventArgs e)
    {
        var picker = new FileOpenPicker(XamlRoot.ContentIslandEnvironment.AppWindowId);
        picker.FileTypeFilter.Add(".satconfig");
        picker.FileTypeFilter.Add(".json");
        if (await picker.PickSingleFileAsync() is not { } file)
        {
            return;
        }
        try
        {
            View.ChooseImport(Path.GetFileName(file.Path), await File.ReadAllBytesAsync(file.Path));
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            App.Host.Session.Notify(NoticeKind.Error, $"Could not read the file. {ex.Message}");
        }
    }

    private async void OnImport(object sender, RoutedEventArgs e) => await View.ImportAsync();
}
