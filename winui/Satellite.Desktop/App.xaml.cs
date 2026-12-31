using System.Text;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Satellite.Core.Launch;
using Satellite.Core.ViewModels;

namespace Satellite.Desktop;

/// <summary>
/// Shows what the agent asks for. The agent starts this program, tells it over
/// standard input what to open, and ends it by closing that pipe.
/// </summary>
public partial class App : Application
{
    // Opening the tray panel again soon should be quick, but the app should not
    // keep its memory when nobody looks at it.
    private static readonly TimeSpan KeepRunning = TimeSpan.FromSeconds(60);

    private readonly LaunchChannel channel = new(
        new StreamReader(Console.OpenStandardInput(), new UTF8Encoding(false)),
        new StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false)));

    private AppHost? host;
    private MainWindow? window;
    private FlyoutWindow? flyout;
    private DispatcherQueueTimer? idle;
    private bool exiting;

    public App()
    {
        InitializeComponent();
        UnhandledException += (_, e) => Report(e.Exception);
    }

    /// <summary>What the pages show. The window opens a page only once this is there.</summary>
    internal static Pages Pages => Host.Pages!;

    internal static AppHost Host => ((App)Current).host!;

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        DispatcherShutdownMode = DispatcherShutdownMode.OnExplicitShutdown;
        idle = DispatcherQueue.GetForCurrentThread().CreateTimer();
        idle.Interval = KeepRunning;
        idle.IsRepeating = false;
        idle.Tick += async (_, _) => await ExitAsync();
        _ = RunAsync();
    }

    private async Task RunAsync()
    {
        try
        {
            await ListenAsync();
        }
        catch (Exception ex)
        {
            // Ending is better than staying without a window: the agent then opens the web page.
            Report(ex);
            Environment.Exit(1);
        }
    }

    private async Task ListenAsync()
    {
        var ready = false;
        while (await Task.Run(() => channel.ReadAsync()) is { } request)
        {
            if (exiting)
            {
                return;
            }
            if (host is null)
            {
                host = new AppHost(request.Address);
            }
            else
            {
                host.Connect(request.Address);
            }
            if (request.View == LaunchView.Flyout)
            {
                ShowFlyout();
            }
            else
            {
                ShowWindow(null);
            }
            if (!ready)
            {
                ready = true;
                channel.SendReady();
            }
        }
        if (!ready)
        {
            Native.ShowMessage("Satellite opens this window itself. Look for its icon near the clock, and double-click it.");
        }
        await ExitAsync();
    }

    internal static void Report(Exception ex)
    {
        // WinUI keeps the useful part, such as the line of XAML, out of the message.
        for (var e = ex; e is not null; e = e.InnerException)
        {
            foreach (var key in e.Data.Keys)
            {
                Console.Error.WriteLine($"{key}: {e.Data[key]}");
            }
        }
        Console.Error.WriteLine(ex);
    }

    /// <summary>Opens the window, or brings it to the front. With no page it stays where it was.</summary>
    internal void ShowWindow(AppPage? page)
    {
        if (window is null)
        {
            window = new MainWindow(host!);
            window.Hidden += () =>
            {
                host!.HideWindow();
                CheckIdle();
            };
        }
        window.Show(page);
        host!.ShowWindow();
        CheckIdle();
    }

    private void ShowFlyout()
    {
        if (flyout is null)
        {
            flyout = new FlyoutWindow(host!, ShowWindow, channel.SendQuit);
            flyout.Hidden += () =>
            {
                host!.HideFlyout();
                CheckIdle();
            };
        }
        if (flyout.Show())
        {
            host!.ShowFlyout();
        }
        CheckIdle();
    }

    private void CheckIdle()
    {
        if (window is not { IsOpen: true } && flyout is not { IsOpen: true })
        {
            // A closed window ends the app soon, but a change made just before
            // closing is saved right away.
            _ = host!.Session.Config.FlushAsync();
            idle!.Start();
        }
        else
        {
            idle!.Stop();
        }
    }

    private async Task ExitAsync()
    {
        if (exiting)
        {
            return;
        }
        exiting = true;
        if (host is not null)
        {
            // The agent may be gone already. Do not wait long for it.
            await Task.WhenAny(host.Session.Config.FlushAsync(), Task.Delay(TimeSpan.FromSeconds(2)));
        }
        Exit();
    }
}
