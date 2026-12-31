from gi.repository import Adw, Gio, GLib, GObject, Gtk, Pango

KEEP = 1000

_LEVEL_CLASSES = {3: "error", 2: "warning"}


class _Item(GObject.Object):
    __gtype_name__ = "SatelliteLogItem"

    def __init__(self, entry):
        super().__init__()
        self.entry = entry


class LogsPage(Gtk.Box):
    """The agent's log since this window opened, newest first."""

    __gtype_name__ = "SatelliteLogsPage"

    def __init__(self):
        super().__init__(orientation=Gtk.Orientation.VERTICAL)
        self._severity = 0
        self._store = Gio.ListStore(item_type=_Item)
        self._filter = Gtk.CustomFilter.new(self._matches)
        self._shown = Gtk.FilterListModel(model=self._store, filter=self._filter)
        self._shown.connect("items-changed", lambda *_: self._update())

        self.search = Gtk.SearchEntry(placeholder_text="Search logs", hexpand=True)
        self.search.connect("search-changed", lambda _: self._refilter())
        levels = Gtk.Box()
        levels.add_css_class("linked")
        first = None
        for title, severity in (("All", 0), ("Warnings", 2), ("Errors", 3)):
            toggle = Gtk.ToggleButton(label=title, group=first, active=first is None)
            first = first or toggle
            toggle.connect("toggled", self._level_chosen, severity)
            levels.append(toggle)
            toggle.set_hexpand(True)
        self.tools = Gtk.Box(
            spacing=12, margin_start=12, margin_end=12, margin_bottom=12
        )
        self.tools.append(self.search)
        self.tools.append(levels)

        view = Gtk.ColumnView(model=Gtk.NoSelection(model=self._shown))
        view.add_css_class("satellite-log")
        view.append_column(_column("Time", lambda e: e.time, numeric=True))
        view.append_column(_column("Level", lambda e: e.level, coloured=True))
        self.source_column = _column("Source", lambda e: e.source)
        view.append_column(self.source_column)
        view.append_column(_column("Message", lambda e: e.message, expand=True))
        self._view = view

        self._empty = Adw.StatusPage(icon_name="view-list-symbolic", vexpand=True)
        self._stack = Gtk.Stack(vexpand=True)
        self._stack.add_named(
            Gtk.ScrolledWindow(child=view, hscrollbar_policy=Gtk.PolicyType.NEVER),
            "events",
        )
        self._stack.add_named(self._empty, "empty")

        self._count = Gtk.Label(xalign=0, hexpand=True, wrap=True)
        self._count.add_css_class("caption")
        self._count.add_css_class("dim-label")
        self._follow = Gtk.Switch(active=True, valign=Gtk.Align.CENTER)
        follow_label = Gtk.Label(
            label="Follow new events", mnemonic_widget=self._follow
        )
        follow_label.add_css_class("caption")
        bottom = Gtk.Box(
            spacing=12, margin_start=12, margin_end=12, margin_top=8, margin_bottom=8
        )
        for child in (self._count, follow_label, self._follow):
            bottom.append(child)

        for child in (self.tools, self._stack, Gtk.Separator(), bottom):
            self.append(child)
        self._update()

    def add(self, entry):
        self._store.insert(0, _Item(entry))
        if len(self._store) > KEEP:
            self._store.remove(KEEP)
        if self._follow.get_active() and self._shown.get_n_items():
            GLib.idle_add(self._scroll_to_newest)

    def clear(self):
        self._store.remove_all()

    def text(self):
        """The events on show, oldest first, as in a log file."""
        lines = [item.entry.line() for item in self._shown]
        return "\n".join(reversed(lines)) + "\n" if lines else ""

    def _scroll_to_newest(self):
        if self._shown.get_n_items():
            self._view.scroll_to(0, None, Gtk.ListScrollFlags.NONE, None)
        return GLib.SOURCE_REMOVE

    def _level_chosen(self, toggle, severity):
        if toggle.get_active():
            self._severity = severity
            self._refilter()

    def _refilter(self):
        self._filter.changed(Gtk.FilterChange.DIFFERENT)
        self._update()

    def _matches(self, item):
        return item.entry.matches(self.search.get_text(), self._severity)

    def _update(self):
        total, shown = len(self._store), self._shown.get_n_items()
        self._stack.set_visible_child_name("events" if shown else "empty")
        if total:
            self._empty.set_title("No matching events")
            self._empty.set_description("Try another search or level.")
        else:
            self._empty.set_title("No events yet")
            self._empty.set_description(
                "New events show here while this window is open."
            )
        noun = "event" if total == 1 else "events"
        count = f"{total} {noun}" if shown == total else f"{shown} of {total} {noun}"
        self._count.set_label(f"{count}, newest first. Not saved to disk.")


def _column(title, read, numeric=False, coloured=False, expand=False):
    factory = Gtk.SignalListItemFactory()

    def setup(_, cell):
        text = Gtk.Label(xalign=0, yalign=0)
        if numeric:
            text.add_css_class("numeric")
        if expand:
            text.set_wrap(True)
            text.set_wrap_mode(Pango.WrapMode.WORD_CHAR)
        elif not coloured:
            text.add_css_class("dim-label")
        cell.set_child(text)

    def bind(_, cell):
        entry = cell.get_item().entry
        text = cell.get_child()
        text.set_label(read(entry))
        if coloured:
            for name in _LEVEL_CLASSES.values():
                text.remove_css_class(name)
            if name := _LEVEL_CLASSES.get(entry.severity):
                text.add_css_class(name)

    factory.connect("setup", setup)
    factory.connect("bind", bind)
    return Gtk.ColumnViewColumn(title=title, factory=factory, expand=expand)
