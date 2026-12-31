from gi.repository import Adw, Gtk

from .. import model
from ..widgets import button, label, scrolled, text_row, value_row

_TESTS = {
    "mqtt": ("Test connection", "Uses the saved broker and password", "Test"),
    "home_assistant": ("Test connection", "Uses the saved address and token", "Test"),
    "telemetry_webhook": (
        "Send test snapshot",
        "Sends your latest readings to the saved address",
        "Send",
    ),
}


class DiagnosticsPage(Gtk.Box):
    """Whether each connection works, and what went wrong when it doesn't."""

    __gtype_name__ = "SatelliteDiagnosticsPage"

    def __init__(self, on_test, on_set_up):
        super().__init__(orientation=Gtk.Orientation.VERTICAL)
        self._on_test = on_test
        self._on_set_up = on_set_up
        self._cards = {}
        self._group = Adw.PreferencesGroup(title="Connections")
        note = label(
            "Counters restart when Satellite or the connection settings change.",
            "caption",
            "dim-label",
            wrap=True,
        )
        content = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12)
        content.append(self._group)
        content.append(note)
        self.append(scrolled(content, 640))

    def show(self, status, _capabilities):
        found = model.connections(status)
        for connection in found:
            # A card has different rows while its connection is off.
            card = self._cards.get(connection.key)
            if card is None or card.on != connection.on:
                self._replace_card(connection)
            self._cards[connection.key].show(connection)
        shown = {connection.key for connection in found}
        for key in set(self._cards) - shown:
            self._group.remove(self._cards.pop(key))

    def _replace_card(self, connection):
        # A group can only add at the end, so take the cards out and put them back
        # in order.
        for card in self._cards.values():
            self._group.remove(card)
        self._cards[connection.key] = _Card(connection, self._on_test, self._on_set_up)
        for key, *_ in model.CONNECTIONS:
            if key in self._cards:
                self._group.add(self._cards[key])


class _Card(Adw.ExpanderRow):
    __gtype_name__ = "SatelliteConnectionCard"

    def __init__(self, connection, on_test, on_set_up):
        super().__init__(title=connection.title)
        self.on = connection.on
        self._state = Gtk.Label()
        self.add_suffix(self._state)
        self._problem = text_row("Current problem")
        self._facts = {}
        self._failure_rows = []
        self._failures = []
        if not connection.on:
            row = text_row("This connection is off")
            row.add_suffix(button("Set up", on_set_up))
            self.add_row(row)
            return
        self.add_row(self._problem)
        for name, _ in connection.facts:
            row, value = value_row(name)
            self._facts[name] = value
            self.add_row(row)
        if connection.key in _TESTS:
            title, subtitle, action = _TESTS[connection.key]
            row = text_row(title, subtitle)
            test = button(action, lambda: self._test(on_test, connection.key, test))
            row.add_suffix(test)
            self.add_row(row)

    def _test(self, on_test, key, widget):
        widget.set_sensitive(False)
        on_test(key, lambda: widget.set_sensitive(True))

    def show(self, connection):
        self.set_subtitle(connection.host)
        self._state.set_label(connection.label)
        for name in ("warning", "dim-label"):
            self._state.remove_css_class(name)
        self._state.add_css_class("warning" if connection.problem else "dim-label")
        if not connection.on:
            return
        self._problem.set_visible(bool(connection.problem))
        self._problem.set_subtitle(connection.problem)
        for name, value in connection.facts:
            self._facts[name].set_label(value)
        if connection.failures != self._failures:
            self._failures = connection.failures
            for row in self._failure_rows:
                self.remove(row)
            self._failure_rows = [
                text_row(f"Failed at {when}", what) for when, what in self._failures
            ]
            for row in self._failure_rows:
                self.add_row(row)
