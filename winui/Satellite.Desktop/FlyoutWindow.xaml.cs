using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Input;
using Satellite.Core.ViewModels;
using Windows.Foundation;
using Windows.Graphics;

namespace Satellite.Desktop;

/// <summary>The panel above the tray icon. It goes away as soon as something else is clicked.</summary>
public sealed partial class FlyoutWindow : Window
{
    private const double PanelWidth = 360;
    private const double Gap = 12;

    // Clicking the tray icon while the panel is open first takes its focus,
    // which hides it, and then asks to open it again.
    private static readonly TimeSpan SameClick = TimeSpan.FromMilliseconds(400);

    private readonly AppHost host;
    private readonly Action<AppPage?> openWindow;
    private readonly Action quit;
    private RectInt32 screen;
    private DateTime hiddenAt;

    public FlyoutWindow(AppHost host, Action<AppPage?> openWindow, Action quit)
    {
        this.host = host;
        this.openWindow = openWindow;
        this.quit = quit;
        Panel = host.Flyout;
        InitializeComponent();

        ExtendsContentIntoTitleBar = true;
        if (AppWindow.Presenter is OverlappedPresenter presenter)
        {
            presenter.SetBorderAndTitleBar(hasBorder: true, hasTitleBar: false);
            presenter.IsResizable = false;
            presenter.IsMaximizable = false;
            presenter.IsMinimizable = false;
            presenter.IsAlwaysOnTop = true;
        }
        AppWindow.IsShownInSwitchers = false;
        Root.SizeChanged += (_, _) =>
        {
            if (IsOpen)
            {
                Place();
            }
        };
        Activated += (_, e) =>
        {
            if (e.WindowActivationState == WindowActivationState.Deactivated)
            {
                Hide();
            }
        };
        host.Session.Noticed += OnNotice;
    }

    public event Action? Hidden;

    public FlyoutViewModel Panel { get; }

    public bool IsOpen { get; private set; }

    /// <summary>Opens the panel. Returns false when this click was the one that just closed it.</summary>
    public bool Show()
    {
        if (DateTime.UtcNow - hiddenAt < SameClick)
        {
            return false;
        }
        Problem.Visibility = Visibility.Collapsed;
        screen = DisplayArea.GetFromPoint(Native.Cursor(), DisplayAreaFallback.Nearest).WorkArea;
        // Move there first, since the scale is the one of the screen it is on.
        AppWindow.Move(new PointInt32(screen.X + (screen.Width / 2), screen.Y + (screen.Height / 2)));
        Place();
        IsOpen = true;
        Activate();
        Native.BringToFront(this);
        return true;
    }

    private void Hide()
    {
        if (!IsOpen)
        {
            return;
        }
        IsOpen = false;
        hiddenAt = DateTime.UtcNow;
        AppWindow.Hide();
        Hidden?.Invoke();
    }

    /// <summary>Sizes the window to its content, in the corner of the screen where the icon was clicked.</summary>
    private void Place()
    {
        Root.Measure(new Size(PanelWidth, double.PositiveInfinity));
        var scale = Native.ScaleOf(this);
        var width = (int)Math.Ceiling(PanelWidth * scale);
        var height = (int)Math.Ceiling(Root.DesiredSize.Height * scale);
        var gap = (int)Math.Round(Gap * scale);
        AppWindow.MoveAndResize(new RectInt32(
            screen.X + screen.Width - width - gap, screen.Y + screen.Height - height - gap, width, height));
    }

    private void Open(AppPage? page)
    {
        openWindow(page);
        Hide();
    }

    private void OnOpen(object sender, RoutedEventArgs e) => Open(null);

    private void OnSettings(object sender, RoutedEventArgs e) => Open(AppPage.Settings);

    private void OnQuit(object sender, RoutedEventArgs e) => quit();

    private void OnEscape(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs e)
    {
        e.Handled = true;
        Hide();
    }

    private async void OnPause(object sender, RoutedEventArgs e) =>
        await Panel.PauseAsync(int.Parse((string)((FrameworkElement)sender).Tag, System.Globalization.CultureInfo.InvariantCulture));

    private async void OnAction(object sender, RoutedEventArgs e) =>
        await host.Session.RunActionAsync((string)((FrameworkElement)sender).Tag);

    // The window has its own place for messages. The panel only says what went wrong.
    private void OnNotice(Notice notice)
    {
        if (IsOpen && notice.Kind == NoticeKind.Error)
        {
            Problem.Text = notice.Text;
            Problem.Visibility = Visibility.Visible;
        }
    }
}
