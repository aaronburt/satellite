"""The main window: sidebar, header bar and the four sections."""

from gi.repository import Adw, Gdk, Gio, GLib, Gtk

from . import model, tasks
from .client import AgentUnavailable
from .pages.diagnostics import DiagnosticsPage
from .pages.logs import LogsPage
from .pages.privacy import PAUSE_MINUTES, PrivacyPage
from .pages.sensors import SensorsPage
from .preferences import Preferences
from .settings import Settings

POLL_MS = 2000

SECTIONS = (
    ("sensors", "Sensors", "view-grid-symbolic"),
    ("privacy", "Privacy", "satellite-shield-symbolic"),
    ("diagnostics", "Diagnostics", "satellite-pulse-symbolic"),
    ("logs", "Logs", "view-list-symbolic"),
)

_TITLES = {name: title for name, title, _ in SECTIONS}


class Window(Adw.ApplicationWindow):
    __gtype_name__ = "SatelliteWindow"

    def __init__(self, application, client, service, run=tasks.run, after=tasks.after):
        super().__init__(
            application=application,
            title="Satellite",
            default_width=1120,
            default_height=840,
            width_request=380,
            height_request=400,
        )
        self.client = client
        self.service = service
        self.run = run
        self.status = {}
        self.capabilities = {}
        self.preferences = None
        self._version = ""
        self._reading = False
        self._connected = None
        self._log_stream = None
        self._toast = None
        self._poll_id = 0
        self.settings = Settings(
            client, run, after, self._settings_changed, self.show_error
        )

        self._build()
        self._add_actions()
        self.connect("close-request", self._closing)
        self.connect("notify::suspended", lambda *_: self.refresh())

    def start(self):
        """Begins talking to the agent."""
        self._log_stream = self.client.stream_logs(
            lambda event: GLib.idle_add(self._log_event, event)
        )
        self._poll_id = GLib.timeout_add(POLL_MS, self._poll)
        self.refresh()

    # Building

    def _build(self):
        self.pages = {
            "sensors": SensorsPage(
                self.do_quick_action, lambda: self.open_preferences("sensors")
            ),
            "privacy": PrivacyPage(
                self.pause, lambda: self.open_preferences("sensors"), self.copy
            ),
            "diagnostics": DiagnosticsPage(
                self.test_connection, lambda: self.open_preferences("reporting")
            ),
            "logs": LogsPage(),
        }

        self._list = Gtk.ListBox()
        self._list.add_css_class("navigation-sidebar")
        self._badge = Gtk.Label(visible=False, valign=Gtk.Align.CENTER)
        self._badge.add_css_class("satellite-badge")
        for name, title, icon in SECTIONS:
            line = Gtk.Box(spacing=12, margin_top=9, margin_bottom=9)
            line.append(Gtk.Image(icon_name=icon))
            line.append(Gtk.Label(label=title, xalign=0, hexpand=True))
            if name == "diagnostics":
                line.append(self._badge)
            row = Gtk.ListBoxRow(child=line, name=name)
            row.update_property([Gtk.AccessibleProperty.LABEL], [title])
            self._list.append(row)
        self._list.connect("row-selected", self._section_selected)
        self._list.connect(
            "row-activated", lambda *_: self._split.set_show_content(True)
        )

        self._dot = Gtk.Image(icon_name="media-record-symbolic", pixel_size=12)
        self._summary = Gtk.Label(xalign=0, wrap=True)
        self._summary.add_css_class("dim-label")
        self._summary.add_css_class("caption")
        summary = Gtk.Box(
            spacing=12, margin_start=18, margin_end=12, margin_top=12, margin_bottom=14
        )
        summary.append(self._dot)
        summary.append(self._summary)

        menu = Gio.Menu()
        first, second = Gio.Menu(), Gio.Menu()
        first.append("Preferences", "win.preferences")
        first.append("Open in browser", "win.open-browser")
        first.append("Check for updates", "win.check-updates")
        second.append("Keyboard shortcuts", "win.show-help-overlay")
        second.append("About Satellite", "win.about")
        menu.append_section(None, first)
        menu.append_section(None, second)
        sidebar_bar = Adw.HeaderBar()
        sidebar_bar.pack_end(
            Gtk.MenuButton(
                icon_name="open-menu-symbolic",
                menu_model=menu,
                primary=True,
                tooltip_text="Main menu",
            )
        )
        sidebar = Adw.ToolbarView(
            content=Gtk.ScrolledWindow(
                child=self._list, hscrollbar_policy=Gtk.PolicyType.NEVER, vexpand=True
            )
        )
        sidebar.add_top_bar(sidebar_bar)
        sidebar.add_bottom_bar(summary)

        bar = Adw.HeaderBar()
        self._copy_report = _bar_button(
            "edit-copy-symbolic",
            "Copy report",
            lambda: self.copy(self._report(), "Report"),
        )
        self._copy_logs = _bar_button(
            "edit-copy-symbolic",
            "Copy events",
            lambda: self.copy(self.pages["logs"].text(), "Events"),
        )
        self._clear_logs = _bar_button(
            "edit-clear-all-symbolic", "Clear logs", self.pages["logs"].clear
        )
        for widget in (self._copy_report, self._copy_logs, self._clear_logs):
            bar.pack_start(widget)
        self._pause_menu = Gio.Menu()
        pause_label = Adw.ButtonContent(
            icon_name="satellite-shield-symbolic", label="Pause"
        )
        self._pause_button = Gtk.MenuButton(
            menu_model=self._pause_menu,
            child=pause_label,
            always_show_arrow=True,
            tooltip_text="Pause sensitive sensors",
        )
        bar.pack_end(self._pause_button)

        self._pause_banner = Adw.Banner(button_label="Resume now")
        self._pause_banner.connect("button-clicked", lambda _: self.pause(0))
        self._page_banner = Adw.Banner()
        self._page_banner.connect("button-clicked", lambda _: self._banner_clicked())

        self._stack = Gtk.Stack(
            transition_type=Gtk.StackTransitionType.CROSSFADE, vexpand=True
        )
        for name, page in self.pages.items():
            self._stack.add_named(page, name)

        self._content = Adw.ToolbarView(content=self._stack)
        for widget in (bar, self._pause_banner, self._page_banner):
            self._content.add_top_bar(widget)
        self._content_page = Adw.NavigationPage(child=self._content, title="Sensors")

        self._split = Adw.NavigationSplitView(
            sidebar=Adw.NavigationPage(child=sidebar, title="Satellite"),
            content=self._content_page,
            min_sidebar_width=200,
            max_sidebar_width=240,
            show_content=True,
        )

        self._offline = self._build_offline_page()
        self._root = Gtk.Stack()
        self._root.add_named(Adw.ToolbarView(content=Adw.StatusPage()), "starting")
        self._root.get_child_by_name("starting").add_top_bar(Adw.HeaderBar())
        self._root.add_named(self._split, "main")
        self._root.add_named(self._offline, "offline")

        self._toasts = Adw.ToastOverlay(child=self._root)
        self.set_content(self._toasts)

        # Only the last breakpoint that fits applies, so the narrow one repeats
        # what the medium one does.
        columns = self.pages["sensors"].columns
        medium = Adw.Breakpoint.new(Adw.BreakpointCondition.parse("max-width: 820sp"))
        narrow = Adw.Breakpoint.new(Adw.BreakpointCondition.parse("max-width: 600sp"))
        for point in (medium, narrow):
            point.add_setter(columns, "orientation", Gtk.Orientation.VERTICAL)
            point.add_setter(columns, "homogeneous", False)
        narrow.add_setter(self._split, "collapsed", True)
        narrow.add_setter(pause_label, "label", "")
        logs = self.pages["logs"]
        narrow.add_setter(logs.tools, "orientation", Gtk.Orientation.VERTICAL)
        narrow.add_setter(logs.source_column, "visible", False)
        self.add_breakpoint(medium)
        self.add_breakpoint(narrow)

        self.show_section("sensors")

    def _build_offline_page(self):
        self._offline_page = Adw.StatusPage(
            icon_name="network-offline-symbolic", title="Satellite isn't running"
        )
        self._start_button = Gtk.Button(label="Start", halign=Gtk.Align.CENTER)
        self._start_button.add_css_class("pill")
        self._start_button.add_css_class("suggested-action")
        self._start_button.connect("clicked", lambda _: self._start_agent())
        self._offline_page.set_child(self._start_button)
        view = Adw.ToolbarView(content=self._offline_page)
        view.add_top_bar(Adw.HeaderBar())
        return view

    def _add_actions(self):
        def add(name, callback, accelerators=(), parameter=None):
            action = Gio.SimpleAction.new(name, parameter)
            action.connect("activate", lambda _, value: callback(value))
            self.add_action(action)
            if accelerators:
                target = f"win.{name}"
                self.get_application().set_accels_for_action(target, accelerators)

        add("preferences", lambda _: self.open_preferences(), ["<Control>comma"])
        add("open-browser", lambda _: self._open_browser())
        add("check-updates", lambda _: self._check_updates())
        add("about", lambda _: self.get_application().show_about(self))
        add("search-logs", lambda _: self._search_logs(), ["<Control>f"])
        seconds = GLib.VariantType.new("i")
        add("pause", lambda value: self.pause(value.get_int32()), (), seconds)
        text = GLib.VariantType.new("s")
        add("section", lambda value: self.show_section(value.get_string()), (), text)
        for number, (name, *_) in enumerate(SECTIONS, start=1):
            self.get_application().set_accels_for_action(
                f"win.section::{name}", [f"<Alt>{number}"]
            )

    # Sections

    @property
    def section(self):
        return self._stack.get_visible_child_name()

    def show_section(self, name):
        index = [section for section, *_ in SECTIONS].index(name)
        self._list.select_row(self._list.get_row_at_index(index))

    def _section_selected(self, _, row):
        if row is None:
            return
        name = row.get_name()
        self._stack.set_visible_child_name(name)
        self._content_page.set_title(_TITLES[name])
        self._copy_report.set_visible(name == "diagnostics")
        self._copy_logs.set_visible(name == "logs")
        self._clear_logs.set_visible(name == "logs")
        self._show_status()

    def _search_logs(self):
        self.show_section("logs")
        self._split.set_show_content(True)
        self.pages["logs"].search.grab_focus()

    # Reading the agent

    def _poll(self):
        self.refresh()
        return GLib.SOURCE_CONTINUE

    def refresh(self):
        # Nothing is asked while the window can't be seen, or while an answer is
        # still on its way.
        if self._reading or self.is_suspended():
            return
        self._reading = True
        self.run(self._read, self._read_done, self._read_failed)

    def _read(self):
        status = self.client.status()
        capabilities = self.capabilities or self.client.capabilities()
        return status, capabilities

    def _read_done(self, result):
        self._reading = False
        self.status, self.capabilities = result
        if self._connected is not True:
            self._connected = True
            self._root.set_visible_child_name("main")
            self.settings.reload()
        update = self.status.get("update_status") or {}
        self._version = update.get("current_version", "")
        self._show_status()

    def _read_failed(self, error):
        self._reading = False
        if not isinstance(error, AgentUnavailable):
            if self._connected:
                self.show_error(error)
                return
        elif self._connected is False:
            return
        self._connected = False
        self.capabilities = {}  # another version may start next
        self.run(self.service.state, self._show_offline, self.show_error)

    def _show_offline(self, service_state):
        if self._connected:
            return
        installed = service_state != "missing"
        self._start_button.set_visible(installed)
        self._offline_page.set_description(
            "Start the agent to see this computer's sensors."
            if installed
            else "Install the Satellite agent and start it, then come back here. If "
            "it's already running, update it to the latest version."
        )
        if self.preferences:
            self.preferences.force_close()
        self._root.set_visible_child_name("offline")

    def _start_agent(self):
        self._start_button.set_sensitive(False)

        def done(_):
            self._start_button.set_sensitive(True)
            self.refresh()

        def failed(error):
            self._start_button.set_sensitive(True)
            self.show_error(error)

        self.run(self.service.start, done, failed)

    def _log_event(self, event):
        self.pages["logs"].add(model.log_entry(event))
        return GLib.SOURCE_REMOVE

    # Showing

    def _show_status(self):
        if not self.status:
            return
        for name in ("sensors", "privacy", "diagnostics"):
            self.pages[name].show(self.status, self.capabilities)

        kind, text = model.reporting_summary(self.status)
        self._summary.set_label(text)
        for name in ("success", "warning", "error", "dim-label"):
            self._dot.remove_css_class(name)
        self._dot.add_css_class(
            {"ok": "success", "busy": "warning", "bad": "error"}.get(kind, "dim-label")
        )
        problems = sum(bool(c.problem) for c in model.connections(self.status))
        self._badge.set_visible(problems > 0)
        self._badge.set_label(str(problems))
        self._badge.set_tooltip_text(
            "1 problem" if problems == 1 else f"{problems} problems"
        )
        self._show_pause()
        self._show_page_banner()
        if self.preferences:
            self.preferences.show_status(self.status)

    def _show_pause(self):
        message = model.pause_message(self.status.get("privacy_pause", {}))
        self._pause_banner.set_title(message)
        # The Privacy section says this itself, with its own button.
        self._pause_banner.set_revealed(bool(message) and self.section != "privacy")
        count = len(PAUSE_MINUTES) + bool(message)
        if self._pause_menu.get_n_items() != count:
            self._pause_menu.remove_all()
            for minutes in PAUSE_MINUTES:
                self._pause_menu.append(
                    f"Pause for {minutes} minutes", f"win.pause({minutes * 60})"
                )
            if message:
                self._pause_menu.append("Resume now", "win.pause(0)")

    def _show_page_banner(self):
        title, action = "", ""
        if self.section == "sensors":
            rows = model.readings(self.status)
            title = model.alert_message(rows, self.settings.current)
            action = "Change limits"
        elif self.section == "diagnostics":
            found = model.connections(self.status)
            title = model.problem_message(found)
            broken = next((c.key for c in found if c.problem), None)
            self._broken = broken
            action = "Try now" if broken != "home_assistant_commands" else ""
        self._page_banner.set_revealed(bool(title))
        if title:  # an empty title would show while the banner slides away
            self._page_banner.set_title(GLib.markup_escape_text(title))
            self._page_banner.set_button_label(action or None)

    def _banner_clicked(self):
        if self.section == "sensors":
            self.open_preferences("sensors")
        elif self.section == "diagnostics" and self._broken:
            self._page_banner.set_sensitive(False)
            self.test_connection(
                self._broken, lambda: self._page_banner.set_sensitive(True)
            )

    def _settings_changed(self):
        if self.preferences:
            self.preferences.show_settings()
        self._show_page_banner()

    def toast(self, text):
        self._show_toast(Adw.Toast(title=GLib.markup_escape_text(text), timeout=4))

    def _show_toast(self, toast):
        # Toasts queue up by default, which would hold back the news.
        if self._toast:
            self._toast.dismiss()
        self._toast = toast
        self._toasts.add_toast(toast)

    def show_error(self, error):
        if self.preferences:
            self.preferences.toast(str(error))
        else:
            self.toast(str(error))

    # Doing

    def pause(self, seconds):
        def done(state):
            self.status = self.status | {"privacy_pause": state}
            self._show_status()
            self.refresh()

        self.run(lambda: self.client.pause(seconds), done, self.show_error)

    def do_quick_action(self, name):
        self.run(lambda: self.client.action(name), lambda _: None, self.show_error)

    def test_connection(self, transport, finished):
        def done(reply):
            finished()
            self.toast(reply.get("message", "The test succeeded."))
            self.refresh()

        def failed(error):
            finished()
            self.show_error(error)
            self.refresh()

        self.run(lambda: self.client.test_saved(transport), done, failed)

    def copy(self, text, what):
        Gdk.Display.get_default().get_clipboard().set(text)
        self.toast(f"{what} copied")

    def _report(self):
        return model.diagnostics_report(self.status, self._version)

    def open_preferences(self, page="reporting"):
        if not self.settings.loaded or not self._connected:
            return
        if self.preferences is None:
            self.preferences = Preferences(self)
            self.preferences.connect("closed", self._preferences_closed)
            self.preferences.show_status(self.status)
            self.preferences.present(self)
        self.preferences.set_visible_page_name(page)

    def _preferences_closed(self, _):
        self.preferences = None
        self.settings.flush()

    def _open_browser(self):
        def done(url):
            Gtk.UriLauncher.new(url).launch(self, None, launched)

        def launched(launcher, result):
            try:
                launcher.launch_finish(result)
            except GLib.Error:
                self.toast("Couldn't open a browser.")

        self.run(self.client.web_page, done, self.show_error)

    def _check_updates(self):
        def done(update):
            if not update.get("available"):
                self.toast("Satellite is up to date.")
                return
            latest = update.get("latest_version", "").removeprefix("desktop-v")
            toast = Adw.Toast(title=f"Satellite {latest} is available", timeout=0)
            url = update.get("release_url", "")
            if url.startswith("https://github.com/"):
                toast.set_button_label("Open download page")
                toast.connect(
                    "button-clicked",
                    lambda _: Gtk.UriLauncher.new(url).launch(self, None, None),
                )
            self._show_toast(toast)

        self.toast("Checking for updates")
        self.run(self.client.check_updates, done, self.show_error)

    def _closing(self, _):
        self.settings.flush()
        if self._poll_id:
            GLib.source_remove(self._poll_id)
            self._poll_id = 0
        if self._log_stream:
            self._log_stream.stop()
            self._log_stream = None
        return False


def _bar_button(icon, title, on_click):
    widget = Gtk.Button(icon_name=icon, tooltip_text=title)
    widget.connect("clicked", lambda _: on_click())
    return widget
