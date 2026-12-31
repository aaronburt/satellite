using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Controls;

/// <summary>A page's title, with its buttons on the right.</summary>
public sealed partial class PageHeader : UserControl
{
    public static readonly DependencyProperty TitleProperty = DependencyProperty.Register(
        nameof(Title), typeof(string), typeof(PageHeader), new PropertyMetadata(""));

    public static readonly DependencyProperty IsSettingsPageProperty = DependencyProperty.Register(
        nameof(IsSettingsPage), typeof(bool), typeof(PageHeader), new PropertyMetadata(false));

    public static readonly DependencyProperty ActionsProperty = DependencyProperty.Register(
        nameof(Actions), typeof(object), typeof(PageHeader), new PropertyMetadata(null));

    public PageHeader() => InitializeComponent();

    public string Title
    {
        get => (string)GetValue(TitleProperty);
        set => SetValue(TitleProperty, value);
    }

    /// <summary>Shows the way back to Settings in front of the title.</summary>
    public bool IsSettingsPage
    {
        get => (bool)GetValue(IsSettingsPageProperty);
        set => SetValue(IsSettingsPageProperty, value);
    }

    public object? Actions
    {
        get => GetValue(ActionsProperty);
        set => SetValue(ActionsProperty, value);
    }

    private void OnParentClick(object sender, RoutedEventArgs e) => ((App)Application.Current).ShowWindow(AppPage.Settings);
}
