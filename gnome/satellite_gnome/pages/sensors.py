from gi.repository import Adw, Gtk

from .. import model
from ..widgets import ReadingRow, Tile, button, scrolled

# (action, label, what has to allow it)
QUICK_ACTIONS = (
    ("lock", "Lock", "remote_lock"),
    ("volume_mute", "Mute", None),
    ("volume_down", "Volume down", None),
    ("volume_up", "Volume up", None),
    ("test_toast", "Test notification", "notifications"),
)


class SensorsPage(Gtk.Box):
    """Live readings: graphs on top, grouped lists below, then quick actions."""

    __gtype_name__ = "SatelliteSensorsPage"

    def __init__(self, on_action, on_choose_sensors):
        super().__init__(orientation=Gtk.Orientation.VERTICAL)
        self._history = model.History()
        self._tiles = {}
        self._rows = {}
        self._shape = None

        self._tile_box = Gtk.FlowBox(
            selection_mode=Gtk.SelectionMode.NONE,
            homogeneous=True,
            min_children_per_line=2,
            max_children_per_line=4,
            column_spacing=12,
            row_spacing=12,
        )
        self.columns = Gtk.Box(spacing=24, homogeneous=True)
        sides = [
            Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=24) for _ in range(2)
        ]
        for side in sides:
            self.columns.append(side)
        self._left, self._right = sides

        self._actions = {}
        action_box = Gtk.FlowBox(
            selection_mode=Gtk.SelectionMode.NONE,
            max_children_per_line=len(QUICK_ACTIONS),
            column_spacing=8,
            row_spacing=8,
        )
        for name, title, _ in QUICK_ACTIONS:
            widget = button(title, lambda name=name: on_action(name))
            child = Gtk.FlowBoxChild(child=widget, focusable=False)
            action_box.append(child)
            self._actions[name] = child
        self._action_group = Adw.PreferencesGroup(title="Quick actions")
        self._action_group.add(action_box)

        self._footer = Gtk.Label(wrap=True)
        self._footer.add_css_class("caption")
        self._footer.add_css_class("dim-label")

        content = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=24)
        for child in (self._tile_box, self.columns, self._action_group, self._footer):
            content.append(child)

        empty = Adw.StatusPage(
            icon_name="view-grid-symbolic",
            title="No sensors are on",
            description="Choose what this computer should report.",
        )
        choose = button("Choose sensors", on_choose_sensors, "pill", "suggested-action")
        choose.set_halign(Gtk.Align.CENTER)
        empty.set_child(choose)

        self._stack = Gtk.Stack(vexpand=True)
        self._stack.add_named(scrolled(content), "readings")
        self._stack.add_named(empty, "empty")
        self.append(self._stack)

    def show(self, status, capabilities):
        rows = model.readings(status)
        self._history.add(status, rows)
        self._stack.set_visible_child_name("readings" if rows else "empty")
        self._show_tiles([r for r in rows if model.is_graphed(r)])
        self._show_groups(model.grouped(rows))
        self._show_actions(status, capabilities)
        self._show_footer(status, rows)

    def _show_tiles(self, rows):
        if list(self._tiles) != [r.id for r in rows]:
            self._tile_box.remove_all()
            self._tiles = {r.id: Tile() for r in rows}
            for tile in self._tiles.values():
                self._tile_box.append(Gtk.FlowBoxChild(child=tile, focusable=False))
            self._tile_box.set_visible(bool(rows))
        for reading in rows:
            self._tiles[reading.id].show(reading, self._history.points(reading.id))

    def _show_groups(self, groups):
        # Rows are only rebuilt when the list changes, so that focus and scrolling
        # survive an update.
        shape = [(title, [r.id for r in rows]) for title, rows in groups]
        if shape != self._shape:
            self._shape = shape
            self._rows = {}
            for side in (self._left, self._right):
                while child := side.get_first_child():
                    side.remove(child)
            for title, rows in groups:
                group = Adw.PreferencesGroup(title=title)
                for reading in rows:
                    self._rows[reading.id] = ReadingRow()
                    group.add(self._rows[reading.id])
                side = self._left if title in ("System", "Network") else self._right
                side.append(group)
            for side in (self._left, self._right):
                side.set_visible(side.get_first_child() is not None)
            self.columns.set_visible(bool(groups))
        for _, rows in groups:
            for reading in rows:
                self._rows[reading.id].show(reading)

    def _show_actions(self, status, capabilities):
        allowed = model.lookup(status, "privacy.media_commands", {})
        for name, _, capability in QUICK_ACTIONS:
            usable = capabilities.get(capability) if capability else allowed.get(name)
            self._actions[name].set_visible(bool(usable))
        self._action_group.set_visible(
            any(child.get_visible() for child in self._actions.values())
        )

    def _show_footer(self, status, rows):
        noun = "sensor" if len(rows) == 1 else "sensors"
        text = f"{len(rows)} {noun}"
        taken = model.last_reading(status)
        self._footer.set_label(f"{text}, last reading {taken}" if taken else text)
