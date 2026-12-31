using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Shapes;
using Satellite.Core.Settings;
using Satellite.Core.ViewModels;
using Windows.Storage.Streams;

namespace Satellite.Desktop;

/// <summary>Turns what the view models say into colours, icons and visibility, for use in XAML.</summary>
public static class Look
{
    /// <summary>
    /// Colours a text, icon, dot or progress bar. A neutral one keeps the colour
    /// of its style, so set the normal colour there and not on the element.
    /// </summary>
    public static readonly DependencyProperty ToneProperty = DependencyProperty.RegisterAttached(
        "Tone", typeof(Tone), typeof(Look), new PropertyMetadata(Tone.Neutral, OnToneChanged));

    public static Tone GetTone(DependencyObject element) => (Tone)element.GetValue(ToneProperty);

    public static void SetTone(DependencyObject element, Tone value) => element.SetValue(ToneProperty, value);

    public static Brush Brush(string resource) => (Brush)Application.Current.Resources[resource];

    public static Visibility When(bool on) => on ? Visibility.Visible : Visibility.Collapsed;

    public static Visibility Unless(bool on) => When(!on);

    public static Visibility WhenText(string text) => When(text.Length > 0);

    public static Visibility WhenCount(int count) => When(count > 0);

    public static bool Not(bool value) => !value;

    public static bool IsText(string text) => text.Length > 0;

    /// <summary>On, Off or Paused, as the Privacy page words it.</summary>
    public static Tone StateTone(string state) => state switch
    {
        "On" => Tone.Good,
        "Paused" => Tone.Caution,
        _ => Tone.Neutral,
    };

    public static string OnOff(bool on) => on ? "On" : "Off";

    public static Tone OnTone(bool on) => on ? Tone.Good : Tone.Neutral;

    /// <summary>Lines up the bars of readings that have one.</summary>
    public static double ValueWidth(bool hasGauge) => hasGauge ? 112 : 0;

    public static InfoBarSeverity Severity(bool critical) => critical ? InfoBarSeverity.Error : InfoBarSeverity.Warning;

    public static string ToneGlyph(Tone tone) => tone switch
    {
        Tone.Caution => "\uE7BA",
        Tone.Critical => "\uEA39",
        _ => "\uE930",
    };

    public static string InfoGlyph(Tone tone) => tone == Tone.Neutral ? "\uE946" : ToneGlyph(tone);

    public static string RiskGlyph(PrivacyRisk risk) => risk switch
    {
        PrivacyRisk.Low => "\uE950",
        PrivacyRisk.Moderate => "\uE701",
        PrivacyRisk.High => "\uE77B",
        _ => "\uE7BA",
    };

    public static string OutputGlyph(string name) => name switch
    {
        "MQTT" or "mqtt" => "\uE703",
        "Home Assistant (mobile app)" or "home_assistant" => "\uE80F",
        "Telemetry webhook" or "telemetry_webhook" => "\uE724",
        "home_assistant_commands" => "\uE8AF",
        "Log webhook" => "\uE8FD",
        _ => "\uE774",
    };

    public static string SensorGlyph(string id) => id.Split(':')[0] switch
    {
        "cpu" => "\uE950",
        "memory" => "\uEEA0",
        "disk" => "\uEDA2",
        "battery" => "\uE83F",
        "uptime" => "\uE823",
        "update_pending" => "\uE777",
        "network" => "\uE8CB",
        "local_ip" => "\uE774",
        "wifi" => "\uE701",
        "user_presence" => "\uE77B",
        "session_lock" => "\uE72E",
        "display_state" => "\uE7F4",
        "fullscreen" => "\uE740",
        "system_theme" => "\uE793",
        "active_window" => "\uE737",
        "window_title" => "\uE8D2",
        "media_control" => "\uE8D6",
        "audio_output" => "\uE767",
        "microphone" => "\uE720",
        "webcam" => "\uE960",
        "icue_rgb" => "\uE790",
        var other when other.StartsWith("gpu", StringComparison.Ordinal) => "\uF211",
        _ => "\uE9D9",
    };

    /// <summary>A picture from memory. It is not written to disk or kept in a cache.</summary>
    public static ImageSource? Picture(byte[]? jpeg)
    {
        if (jpeg is null)
        {
            return null;
        }
        var image = new BitmapImage();
        _ = LoadAsync(image, jpeg);
        return image;
    }

    private static async Task LoadAsync(BitmapImage image, byte[] jpeg)
    {
        try
        {
            using var stream = new InMemoryRandomAccessStream();
            await stream.WriteAsync(System.Runtime.InteropServices.WindowsRuntime.WindowsRuntimeBufferExtensions.AsBuffer(jpeg));
            stream.Seek(0);
            await image.SetSourceAsync(stream);
        }
        catch (Exception)
        {
            // Not a picture. The next one replaces it.
        }
    }

    private static void OnToneChanged(DependencyObject element, DependencyPropertyChangedEventArgs e)
    {
        if (element is not FrameworkElement target)
        {
            return;
        }
        Paint(target);
        // A brush from code stays the same when Windows switches between light and dark.
        target.ActualThemeChanged -= OnThemeChanged;
        target.ActualThemeChanged += OnThemeChanged;
    }

    private static void OnThemeChanged(FrameworkElement element, object args) => Paint(element);

    private static void Paint(FrameworkElement element)
    {
        var property = element switch
        {
            TextBlock => TextBlock.ForegroundProperty,
            IconElement => IconElement.ForegroundProperty,
            Shape => Shape.FillProperty,
            _ => Control.ForegroundProperty,
        };
        var resource = GetTone(element) switch
        {
            Tone.Good => "SystemFillColorSuccessBrush",
            Tone.Caution => "SystemFillColorCautionBrush",
            Tone.Critical => "SystemFillColorCriticalBrush",
            _ => null,
        };
        if (resource is null)
        {
            element.ClearValue(property);
        }
        else
        {
            element.SetValue(property, Brush(resource));
        }
    }
}
