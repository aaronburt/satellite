using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Satellite.Core.ViewModels;
using Windows.Foundation;

namespace Satellite.Desktop.Controls;

/// <summary>A small line graph. The newest reading is on the right, and older ones move left.</summary>
public sealed partial class Sparkline : Grid
{
    public static readonly DependencyProperty ValuesProperty = DependencyProperty.Register(
        nameof(Values), typeof(object), typeof(Sparkline), new PropertyMetadata(null, (d, _) => ((Sparkline)d).Draw()));

    private const double LineWidth = 2;

    private readonly Polygon area = new() { Opacity = 0.16 };
    private readonly Polyline line = new() { StrokeThickness = LineWidth, StrokeLineJoin = PenLineJoin.Round };

    public Sparkline()
    {
        Children.Add(area);
        Children.Add(line);
        SizeChanged += (_, _) => Draw();
        ActualThemeChanged += (_, _) => Paint();
        BorderThickness = new Thickness(0, 0, 0, 1);
        Paint();
    }

    /// <summary>A list of numbers from 0 (bottom) to 1 (top), oldest first.</summary>
    public object? Values
    {
        get => GetValue(ValuesProperty);
        set => SetValue(ValuesProperty, value);
    }

    private void Paint()
    {
        area.Fill = line.Stroke = Look.Brush("AccentFillColorDefaultBrush");
        BorderBrush = Look.Brush("DividerStrokeColorDefaultBrush");
    }

    private void Draw()
    {
        var points = new PointCollection();
        var filled = new PointCollection();
        var height = ActualHeight - 1;
        if (Values is IReadOnlyList<double> { Count: > 1 } values && ActualWidth > 0 && height > 0)
        {
            var step = ActualWidth / (SensorGraphViewModel.Capacity - 1);
            var left = ActualWidth - (step * (values.Count - 1));
            filled.Add(new Point(left, height));
            for (var i = 0; i < values.Count; i++)
            {
                // Keep the whole line inside at 0 and at 1.
                var y = (LineWidth / 2) + ((1 - values[i]) * (height - LineWidth));
                var point = new Point(left + (step * i), y);
                points.Add(point);
                filled.Add(point);
            }
            filled.Add(new Point(ActualWidth, height));
        }
        line.Points = points;
        area.Points = filled;
    }
}
