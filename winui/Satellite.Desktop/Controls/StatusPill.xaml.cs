using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop.Controls;

/// <summary>The small coloured label at the end of a card, such as "Connected".</summary>
public sealed partial class StatusPill : UserControl
{
    public static readonly DependencyProperty LabelProperty = DependencyProperty.Register(
        nameof(Label), typeof(string), typeof(StatusPill), new PropertyMetadata("", (d, _) => ((StatusPill)d).Paint()));

    public static readonly DependencyProperty ToneProperty = DependencyProperty.Register(
        nameof(Tone), typeof(Tone), typeof(StatusPill), new PropertyMetadata(Tone.Neutral, (d, _) => ((StatusPill)d).Paint()));

    public StatusPill()
    {
        InitializeComponent();
        ActualThemeChanged += (_, _) => Paint();
        Paint();
    }

    public string Label
    {
        get => (string)GetValue(LabelProperty);
        set => SetValue(LabelProperty, value);
    }

    public Tone Tone
    {
        get => (Tone)GetValue(ToneProperty);
        set => SetValue(ToneProperty, value);
    }

    private void Paint()
    {
        Words.Text = Label;
        var (text, back) = Tone switch
        {
            Tone.Good => ("SystemFillColorSuccessBrush", "SystemFillColorSuccessBackgroundBrush"),
            Tone.Caution => ("SystemFillColorCautionBrush", "SystemFillColorCautionBackgroundBrush"),
            Tone.Critical => ("SystemFillColorCriticalBrush", "SystemFillColorCriticalBackgroundBrush"),
            _ => ("TextFillColorSecondaryBrush", "SystemFillColorNeutralBackgroundBrush"),
        };
        Words.Foreground = Look.Brush(text);
        Shape.Background = Look.Brush(back);
    }
}
