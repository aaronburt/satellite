using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Windows.Automation;

namespace Satellite.Desktop.Tests;

/// <summary>The app as the agent runs it, with ways to look at it and press its buttons.</summary>
internal sealed partial class RunningApp : IDisposable
{
    private static readonly TimeSpan Patience = TimeSpan.FromSeconds(30);

    private readonly Process process;
    private readonly StringBuilder errors = new();
    private readonly List<string> replies = [];

    public RunningApp()
    {
        var path = Environment.GetEnvironmentVariable("SATELLITE_WINDOW_PATH");
        Assert.SkipWhen(string.IsNullOrEmpty(path), "SATELLITE_WINDOW_PATH is not set");
        process = new Process
        {
            StartInfo = new ProcessStartInfo(path!)
            {
                RedirectStandardInput = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                StandardInputEncoding = new UTF8Encoding(false),
            },
        };
        process.OutputDataReceived += (_, e) => Keep(() => replies.Add(e.Data!), e.Data);
        process.ErrorDataReceived += (_, e) => Keep(() => errors.AppendLine(e.Data), e.Data);
        process.Start();
        process.BeginOutputReadLine();
        process.BeginErrorReadLine();
    }

    public bool HasExited => process.HasExited;

    public string Errors
    {
        get
        {
            lock (replies)
            {
                return errors.ToString();
            }
        }
    }

    public IReadOnlyList<string> Replies
    {
        get
        {
            lock (replies)
            {
                return [.. replies];
            }
        }
    }

    public void Send(string url, string? view = null)
    {
        process.StandardInput.WriteLine(view is null
            ? JsonSerializer.Serialize(url)
            : JsonSerializer.Serialize(new Dictionary<string, string> { ["url"] = url, ["view"] = view }));
        process.StandardInput.Flush();
    }

    /// <summary>What the agent does when it exits.</summary>
    public void ClosePipe() => process.StandardInput.Close();

    /// <summary>Waits for something, and explains itself with the app's own errors if it does not happen.</summary>
    public T Wait<T>(Func<T?> find, string what)
        where T : class
    {
        var watch = Stopwatch.StartNew();
        while (watch.Elapsed < Patience && !process.HasExited)
        {
            try
            {
                if (find() is { } found)
                {
                    return found;
                }
            }
            catch (Exception ex) when (ex is ElementNotAvailableException or InvalidOperationException or COMException)
            {
                // It was being redrawn. Look again.
            }
            Thread.Sleep(100);
        }
        if (!process.HasExited && process.MainWindowHandle != 0)
        {
            Capture(process.MainWindowHandle, "failed");
        }
        if (process.HasExited)
        {
            // Read its errors to the end.
            process.WaitForExit();
        }
        Assert.Fail($"No sign of {what} after {watch.Elapsed.TotalSeconds:0} s. Exited: {process.HasExited}. Errors: {Errors}");
        return null!;
    }

    public void WaitUntilExited() => Assert.True(process.WaitForExit(Patience), "The app is still running");

    public void WaitUntil(Func<bool> condition, string what) => Wait(() => condition() ? "yes" : null, what);

    public AutomationElement Window() => Wait(
        () => AutomationElement.RootElement.FindFirst(TreeScope.Children, new AndCondition(
            new PropertyCondition(AutomationElement.ProcessIdProperty, process.Id),
            new PropertyCondition(AutomationElement.IsOffscreenProperty, false))),
        "a window");

    public bool HasWindow() => AutomationElement.RootElement.FindFirst(TreeScope.Children, new AndCondition(
        new PropertyCondition(AutomationElement.ProcessIdProperty, process.Id),
        new PropertyCondition(AutomationElement.IsOffscreenProperty, false))) is not null;

    public AutomationElement Find(string name, ControlType? type = null) => Wait(
        () => Window().FindFirst(TreeScope.Descendants, type is null
            ? new PropertyCondition(AutomationElement.NameProperty, name)
            : new AndCondition(
                new PropertyCondition(AutomationElement.NameProperty, name),
                new PropertyCondition(AutomationElement.ControlTypeProperty, type))),
        $"\"{name}\"");

    public void Press(string name, ControlType type) =>
        ((InvokePattern)Find(name, type).GetCurrentPattern(InvokePattern.Pattern)).Invoke();

    public void GoTo(string page) =>
        ((SelectionItemPattern)Find(page, ControlType.ListItem).GetCurrentPattern(SelectionItemPattern.Pattern)).Select();

    public void Flip(string name) =>
        ((TogglePattern)Find(name, ControlType.Button).GetCurrentPattern(TogglePattern.Pattern)).Toggle();

    /// <summary>Saves a picture of the window, for people to look at.</summary>
    public void Capture(string name)
    {
        // Let animations and pictures finish.
        Thread.Sleep(1200);
        var window = Window();
        Capture(window.Current.NativeWindowHandle, name);
        if (Environment.GetEnvironmentVariable("SATELLITE_SCREENSHOTS") is { Length: > 0 } folder)
        {
            File.WriteAllLines(Path.Combine(folder, name + ".txt"), Describe(window));
        }
    }

    // The same picture in words, for a log: each element's place, size, kind and name.
    private static IEnumerable<string> Describe(AutomationElement window)
    {
        var origin = window.Current.BoundingRectangle;
        foreach (AutomationElement element in window.FindAll(TreeScope.Subtree, Condition.TrueCondition))
        {
            var e = element.Current;
            var at = e.BoundingRectangle;
            yield return at.IsEmpty
                ? $"(not shown) {e.ControlType.ProgrammaticName["ControlType.".Length..]} {e.Name}"
                : $"{at.X - origin.X:0},{at.Y - origin.Y:0} {at.Width:0}x{at.Height:0} {e.ControlType.ProgrammaticName["ControlType.".Length..]} {e.Name}";
        }
    }

    public void Dispose()
    {
        if (!process.HasExited)
        {
            process.Kill();
        }
        process.Dispose();
    }

    private static void Capture(nint window, string name)
    {
        if (Environment.GetEnvironmentVariable("SATELLITE_SCREENSHOTS") is not { Length: > 0 } folder
            || !GetWindowRect(window, out var area))
        {
            return;
        }
        Directory.CreateDirectory(folder);
        using var image = new Bitmap(area.Right - area.Left, area.Bottom - area.Top);
        using (var g = Graphics.FromImage(image))
        {
            var target = g.GetHdc();
            // 2 also draws what the graphics card composes, which is all of WinUI.
            PrintWindow(window, target, 2);
            g.ReleaseHdc(target);
        }
        image.Save(Path.Combine(folder, name + ".png"), ImageFormat.Png);
    }

    private void Keep(Action add, string? line)
    {
        if (line is not null)
        {
            lock (replies)
            {
                add();
            }
        }
    }

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool GetWindowRect(nint window, out Rect area);

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool PrintWindow(nint window, nint target, uint flags);

    private struct Rect
    {
        public int Left;
        public int Top;
        public int Right;
        public int Bottom;
    }
}
