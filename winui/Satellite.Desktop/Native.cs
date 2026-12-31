using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;
using Windows.Graphics;

namespace Satellite.Desktop;

/// <summary>The few things WinUI has no call for.</summary>
internal static partial class Native
{
    private const uint InformationIcon = 0x40;

    public static void ShowMessage(string text) => MessageBox(0, text, "Satellite", InformationIcon);

    /// <summary>Brings a window to the front. The agent allows it, since the person just clicked its icon.</summary>
    public static void BringToFront(Window window) => SetForegroundWindow(WinRT.Interop.WindowNative.GetWindowHandle(window));

    public static double ScaleOf(Window window) => GetDpiForWindow(WinRT.Interop.WindowNative.GetWindowHandle(window)) / 96.0;

    public static PointInt32 Cursor() => GetCursorPos(out var point) ? new(point.X, point.Y) : default;

    [LibraryImport("user32.dll", EntryPoint = "MessageBoxW", StringMarshalling = StringMarshalling.Utf16)]
    private static partial int MessageBox(nint owner, string text, string caption, uint type);

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool SetForegroundWindow(nint window);

    [LibraryImport("user32.dll")]
    private static partial uint GetDpiForWindow(nint window);

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool GetCursorPos(out Point point);

    private struct Point
    {
        public int X;
        public int Y;
    }
}
