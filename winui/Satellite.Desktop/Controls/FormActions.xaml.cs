using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Controls;

/// <summary>The last row of a form: a test, how it went, Discard and Save.</summary>
public sealed partial class FormActions : UserControl
{
    public static readonly DependencyProperty FormProperty = DependencyProperty.Register(
        nameof(Form), typeof(SettingsForm), typeof(FormActions), new PropertyMetadata(null));

    public static readonly DependencyProperty TestLabelProperty = DependencyProperty.Register(
        nameof(TestLabel), typeof(string), typeof(FormActions), new PropertyMetadata(""));

    public static readonly DependencyProperty TestGlyphProperty = DependencyProperty.Register(
        nameof(TestGlyph), typeof(string), typeof(FormActions), new PropertyMetadata(""));

    public FormActions() => InitializeComponent();

    /// <summary>The person pressed the test button.</summary>
    public event RoutedEventHandler? Test;

    public SettingsForm Form
    {
        get => (SettingsForm)GetValue(FormProperty);
        set => SetValue(FormProperty, value);
    }

    /// <summary>The test button's text. There is no button without one.</summary>
    public string TestLabel
    {
        get => (string)GetValue(TestLabelProperty);
        set => SetValue(TestLabelProperty, value);
    }

    public string TestGlyph
    {
        get => (string)GetValue(TestGlyphProperty);
        set => SetValue(TestGlyphProperty, value);
    }

    private void OnTest(object sender, RoutedEventArgs e) => Test?.Invoke(this, e);

    private void OnDiscard(object sender, RoutedEventArgs e) => Form.Discard();

    private async void OnSave(object sender, RoutedEventArgs e) => await Form.SaveAsync();
}
