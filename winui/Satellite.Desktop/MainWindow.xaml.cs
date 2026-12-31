using System.Numerics;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Navigation;
using Satellite.Core.ViewModels;
using Satellite.Desktop.Views;
using Windows.Graphics;

namespace Satellite.Desktop;

public sealed partial class MainWindow : Window
{
    private static readonly TimeSpan NoticeTime = TimeSpan.FromSeconds(6);

    private static readonly Dictionary<AppPage, Type> PageTypes = new()
    {
        [AppPage.Sensors] = typeof(SensorsPage),
        [AppPage.Privacy] = typeof(PrivacyPage),
        [AppPage.Diagnostics] = typeof(DiagnosticsPage),
        [AppPage.Logs] = typeof(LogsPage),
        [AppPage.Settings] = typeof(SettingsPage),
        [AppPage.SettingsReporting] = typeof(ReportingPage),
        [AppPage.SettingsSensors] = typeof(SensorSettingsPage),
        [AppPage.SettingsControls] = typeof(ControlsPage),
        [AppPage.SettingsAccess] = typeof(AccessPage),
        [AppPage.SettingsMaintenance] = typeof(MaintenancePage),
    };

    private readonly AppHost host;
    private readonly DispatcherQueueTimer noticeTimer;
    private AppPage wanted = AppPage.Sensors;

    public MainWindow(AppHost host)
    {
        this.host = host;
        Shell = host.Shell;
        InitializeComponent();

        ExtendsContentIntoTitleBar = true;
        SetTitleBar(Bar);
        AppWindow.TitleBar.PreferredHeightOption = TitleBarHeightOption.Tall;
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "Satellite.ico"));
        SetSize();

        // The shadow needs height, which the XAML compiler does not accept as text.
        NoticeBar.Translation = new Vector3(0, 0, 32);
        noticeTimer = DispatcherQueue.CreateTimer();
        noticeTimer.Interval = NoticeTime;
        noticeTimer.IsRepeating = false;
        noticeTimer.Tick += (_, _) => NoticeBar.IsOpen = false;

        host.Session.Noticed += ShowNotice;
        host.Loaded += Navigate;
        VisibilityChanged += OnVisibilityChanged;
        // Closing only hides it. The app ends itself after a while, and until
        // then opening the window again is instant.
        AppWindow.Closing += (_, e) =>
        {
            e.Cancel = true;
            IsOpen = false;
            AppWindow.Hide();
            Hidden?.Invoke();
        };
        Navigate();
    }

    public event Action? Hidden;

    public ShellViewModel Shell { get; }

    public bool IsOpen { get; private set; }

    /// <summary>Brings the window to the front, on a page or where it was.</summary>
    public void Show(AppPage? page)
    {
        if (page is { } next)
        {
            wanted = next;
            Navigate();
        }
        IsOpen = true;
        if (AppWindow.Presenter is OverlappedPresenter { State: OverlappedPresenterState.Minimized } presenter)
        {
            presenter.Restore();
        }
        Activate();
        Native.BringToFront(this);
    }

    internal static string UpdateText(string version) => $"Satellite {version} is ready to install.";

    private void SetSize()
    {
        var scale = Native.ScaleOf(this);
        int Pixels(double size) => (int)Math.Round(size * scale);
        if (AppWindow.Presenter is OverlappedPresenter presenter)
        {
            presenter.PreferredMinimumWidth = Pixels(760);
            presenter.PreferredMinimumHeight = Pixels(560);
        }
        var screen = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        var width = Math.Min(Pixels(1200), screen.Width);
        var height = Math.Min(Pixels(820), screen.Height);
        AppWindow.MoveAndResize(new RectInt32(
            screen.X + ((screen.Width - width) / 2), screen.Y + ((screen.Height - height) / 2), width, height));
    }

    private void Navigate()
    {
        var loaded = host.Pages is not null;
        Waiting.IsActive = !loaded;
        if (loaded && Body.CurrentSourcePageType != PageTypes[wanted])
        {
            try
            {
                Body.Navigate(PageTypes[wanted]);
            }
            catch (Exception ex)
            {
                // Keep the window and its other pages.
                App.Report(ex);
                ShowNotice(new Notice(NoticeKind.Error, "This page could not open."));
            }
        }
    }

    private void OnNavigated(object sender, NavigationEventArgs e)
    {
        host.WantsScreenPictures = wanted == AppPage.Sensors;
        // Settings has pages below it that are not in the menu.
        Nav.SelectedItem = wanted < AppPage.Settings
            ? Nav.MenuItems.OfType<NavigationViewItem>().First(i => (string)i.Tag == wanted.ToString())
            : Nav.SettingsItem;
        // The way back is the breadcrumb, so there is nothing to keep.
        Body.BackStack.Clear();
    }

    private void OnItemInvoked(NavigationView sender, NavigationViewItemInvokedEventArgs e)
    {
        wanted = PageOf(e.InvokedItemContainer, e.IsSettingsInvoked);
        Navigate();
    }

    // Screen readers select an item without pressing it. "Invoked" is still needed,
    // to go from a page below Settings back to Settings.
    private void OnSelectionChanged(NavigationView sender, NavigationViewSelectionChangedEventArgs e)
    {
        var page = PageOf(e.SelectedItemContainer, e.IsSettingsSelected);
        if (page != wanted && !(page == AppPage.Settings && wanted > AppPage.Settings))
        {
            wanted = page;
            Navigate();
        }
    }

    private static AppPage PageOf(NavigationViewItemBase item, bool isSettings) =>
        isSettings ? AppPage.Settings : Enum.Parse<AppPage>((string)item.Tag);

    private void OnPaneToggle(TitleBar sender, object args) => Nav.IsPaneOpen = !Nav.IsPaneOpen;

    private void OnDisplayModeChanged(NavigationView sender, NavigationViewDisplayModeChangedEventArgs e) =>
        Bar.IsPaneToggleButtonVisible = e.DisplayMode != NavigationViewDisplayMode.Expanded;

    private void OnVisibilityChanged(object sender, WindowVisibilityChangedEventArgs e)
    {
        // Also when minimized, or covered by the lock screen.
        if (e.Visible && IsOpen)
        {
            host.ShowWindow();
        }
        else
        {
            host.HideWindow();
        }
    }

    private void OnSearchChanged(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs e)
    {
        if (e.Reason == AutoSuggestionBoxTextChangeReason.UserInput)
        {
            sender.ItemsSource = SearchIndex.Find(sender.Text);
        }
    }

    private void OnSearchSubmitted(AutoSuggestBox sender, AutoSuggestBoxQuerySubmittedEventArgs e)
    {
        if ((e.ChosenSuggestion as SearchHit ?? SearchIndex.Find(e.QueryText).FirstOrDefault()) is not { } hit)
        {
            return;
        }
        wanted = hit.Page;
        sender.Text = "";
        sender.ItemsSource = null;
        Navigate();
        Body.Focus(FocusState.Programmatic);
    }

    private void OnSearchKey(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs e)
    {
        Search.Focus(FocusState.Keyboard);
        e.Handled = true;
    }

    private void ShowNotice(Notice notice)
    {
        NoticeBar.Severity = notice.Kind switch
        {
            NoticeKind.Success => InfoBarSeverity.Success,
            NoticeKind.Error => InfoBarSeverity.Error,
            _ => InfoBarSeverity.Informational,
        };
        NoticeBar.Message = notice.Text;
        NoticeBar.IsOpen = true;
        noticeTimer.Stop();
        if (notice.Kind != NoticeKind.Error)
        {
            noticeTimer.Start();
        }
    }

    private void OnUpdateDismissed(InfoBar sender, object args) => Shell.DismissUpdate();

    private async void OnReleaseNotes(object sender, RoutedEventArgs e)
    {
        if (Uri.TryCreate(Shell.ReleaseUrl, UriKind.Absolute, out var page) && page.Scheme == Uri.UriSchemeHttps)
        {
            await Windows.System.Launcher.LaunchUriAsync(page);
        }
    }
}
