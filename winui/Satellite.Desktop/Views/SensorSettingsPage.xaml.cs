using CommunityToolkit.WinUI.Controls;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using Satellite.Core.ViewModels;
using Satellite.Desktop.Controls;

namespace Satellite.Desktop.Views;

public sealed partial class SensorSettingsPage : Page
{
    private CancellationTokenSource? watching;

    public SensorSettingsPage()
    {
        InitializeComponent();
        SettingsExpander[] cards = [LowGroup, ModerateGroup, HighGroup, CriticalGroup];
        foreach (var (card, group) in cards.Zip(View.Groups))
        {
            card.Header = group.Title;
            card.Description = group.Description;
            card.HeaderIcon = new FontIcon { Glyph = Look.RiskGlyph(group.Risk) };
            card.Content = new TextBlock { Text = group.RiskLabel, Style = (Style)Application.Current.Resources["SecondaryBody"] };
            for (var i = 0; i < group.Rows.Count; i++)
            {
                card.Items.Insert(i, new ToggleCard { Row = group.Rows[i] });
            }
        }
    }

    public SettingsSensorsViewModel View { get; } = App.Pages.SensorSettings;

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        watching = new CancellationTokenSource();
        await Task.WhenAll(View.LoadDisplaysAsync(), View.WatchIcueAsync(watching.Token));
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e) => watching?.Cancel();

    private void OnTurnOnHardware(object sender, RoutedEventArgs e) => View.TurnOnHardware();

    private void OnTurnAllOff(object sender, RoutedEventArgs e) => View.TurnAllOff();

    private void OnChooseDisplay(object sender, RoutedEventArgs e)
    {
        var box = (CheckBox)sender;
        var display = (DisplayChoice)box.Tag;
        View.ChooseDisplay(display.Id, box.IsChecked == true);
        // "Main display" can't be cleared, only replaced by another choice.
        box.IsChecked = display.IsChosen;
    }

    private async void OnEditHiddenApps(object sender, RoutedEventArgs e)
    {
        var list = new TextBox
        {
            Text = View.HiddenApps,
            Header = "One program per line, such as signal.exe",
            AcceptsReturn = true,
            Height = 200,
            IsSpellCheckEnabled = false,
        };
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = "Hidden apps",
            Content = list,
            PrimaryButtonText = "Save",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Primary,
        };
        if (await dialog.ShowAsync() == ContentDialogResult.Primary)
        {
            View.SaveHiddenApps(list.Text);
        }
    }
}
