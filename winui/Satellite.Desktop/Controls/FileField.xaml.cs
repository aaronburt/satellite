using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Controls;

/// <summary>A file's path, to type or to choose.</summary>
public sealed partial class FileField : UserControl
{
    public static readonly DependencyProperty HeaderProperty = DependencyProperty.Register(
        nameof(Header), typeof(string), typeof(FileField), new PropertyMetadata(""));

    public static readonly DependencyProperty FieldProperty = DependencyProperty.Register(
        nameof(Field), typeof(TextField), typeof(FileField), new PropertyMetadata(null));

    public FileField() => InitializeComponent();

    public string Header
    {
        get => (string)GetValue(HeaderProperty);
        set => SetValue(HeaderProperty, value);
    }

    public TextField Field
    {
        get => (TextField)GetValue(FieldProperty);
        set => SetValue(FieldProperty, value);
    }

    /// <summary>The kinds of file to offer, such as ".pfx .p12". Every other file is one choice away.</summary>
    public string FileTypes { get; set; } = "";

    internal static string BrowseName(string header) => $"Browse for {header}";

    private async void OnBrowse(object sender, RoutedEventArgs e)
    {
        var picker = new FileOpenPicker(XamlRoot.ContentIslandEnvironment.AppWindowId);
        foreach (var type in FileTypes.Split(' ', StringSplitOptions.RemoveEmptyEntries))
        {
            picker.FileTypeFilter.Add(type);
        }
        picker.FileTypeFilter.Add("*");
        if (await picker.PickSingleFileAsync() is { } file)
        {
            Field.Value = file.Path;
        }
    }
}
