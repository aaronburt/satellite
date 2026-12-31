"""Small widgets shared by the pages."""

from gi.repository import Adw, Gdk, Graphene, Gsk, Gtk, Pango

# Shown in place of a gauge's usual colour once a limit is crossed.
ALERT_CLASSES = {"warning": "warning", "critical": "error"}


def button(label, on_click, *classes, tooltip=None):
    widget = Gtk.Button(label=label, valign=Gtk.Align.CENTER, tooltip_text=tooltip)
    for name in classes:
        widget.add_css_class(name)
    widget.connect("clicked", lambda _: on_click())
    return widget


def label(text="", *classes, **properties):
    widget = Gtk.Label(label=text, xalign=0, **properties)
    for name in classes:
        widget.add_css_class(name)
    return widget


def text_row(title, subtitle=""):
    """A row that shows text as it is, never as markup."""
    return Adw.ActionRow(use_markup=False, title=title, subtitle=subtitle)


def value_row(title, value=""):
    """A row with a value at its end. Returns the row and the value's label."""
    row = text_row(title)
    value_label = label(value, "dim-label", "numeric")
    row.add_suffix(value_label)
    return row, value_label


def scrolled(child, max_width=840):
    """The child in a column that stays readable in a wide window."""
    clamp = Adw.Clamp(child=child, maximum_size=max_width, tightening_threshold=600)
    for side in ("top", "bottom", "start", "end"):
        getattr(clamp, f"set_margin_{side}")(24 if side in ("top", "bottom") else 12)
    return Gtk.ScrolledWindow(
        child=clamp, hscrollbar_policy=Gtk.PolicyType.NEVER, vexpand=True
    )


def set_alert(widget, alert):
    for severity, name in ALERT_CLASSES.items():
        if severity == alert:
            widget.add_css_class(name)
        else:
            widget.remove_css_class(name)


class Graph(Gtk.Widget):
    """A small filled line. It is decoration: the reading beside it is the text."""

    __gtype_name__ = "SatelliteGraph"

    def __init__(self):
        super().__init__(
            height_request=44,
            hexpand=True,
            accessible_role=Gtk.AccessibleRole.PRESENTATION,
        )
        self.add_css_class("satellite-graph")
        self.points = []

    def set_points(self, points):
        self.points = points
        self.queue_draw()

    def do_snapshot(self, snapshot):
        width, height = self.get_width(), self.get_height()
        colour = self.get_color()
        base = Graphene.Rect().init(0, height - 1, width, 1)
        snapshot.append_color(_faded(colour, 0.25), base)
        if len(self.points) < 2:
            return
        # Half the line's width stays clear at the top and bottom.
        places = [(x * width, 1 + (1 - y) * (height - 2)) for x, y in self.points]
        line = Gsk.PathBuilder.new()
        line.move_to(*places[0])
        for place in places[1:]:
            line.line_to(*place)
        area = Gsk.PathBuilder.new()
        area.move_to(places[0][0], height)
        for place in places:
            area.line_to(*place)
        area.line_to(places[-1][0], height)
        area.close()
        snapshot.append_fill(area.to_path(), Gsk.FillRule.WINDING, _faded(colour, 0.15))
        stroke = Gsk.Stroke.new(2)
        stroke.set_line_join(Gsk.LineJoin.ROUND)
        snapshot.append_stroke(line.to_path(), stroke, colour)


def _faded(colour, alpha):
    faded = Gdk.RGBA()
    faded.red, faded.green, faded.blue = colour.red, colour.green, colour.blue
    faded.alpha = colour.alpha * alpha
    return faded


class Tile(Gtk.Box):
    """A graphed reading: name, large value, graph and a line of detail."""

    __gtype_name__ = "SatelliteTile"

    def __init__(self):
        super().__init__(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        self.add_css_class("card")
        self.add_css_class("satellite-tile")
        # A long detail must not make the tile wider than its neighbours.
        narrow = {"ellipsize": Pango.EllipsizeMode.END, "max_width_chars": 12}
        self._title = label("", "caption-heading", "dim-label", **narrow)
        self._value = label("", "title-2", "numeric", **narrow)
        self._graph = Graph()
        self._detail = label("", "caption", "dim-label", **narrow)
        for child in (self._title, self._value, self._graph, self._detail):
            self.append(child)

    def show(self, reading, points):
        self._title.set_label(reading.label)
        self._value.set_label(reading.value)
        self._detail.set_label(reading.detail or "Last 60 seconds")
        self._detail.set_tooltip_text(reading.detail or None)
        self._graph.set_points(points)
        set_alert(self._value, reading.alert)
        set_alert(self._graph, reading.alert)


class ReadingRow(Adw.ActionRow):
    """A reading in a list, with a gauge when it is a percentage."""

    __gtype_name__ = "SatelliteReadingRow"

    def __init__(self):
        super().__init__(use_markup=False)
        self._gauge = Gtk.ProgressBar(
            valign=Gtk.Align.CENTER,
            width_request=90,
            accessible_role=Gtk.AccessibleRole.PRESENTATION,
        )
        self._gauge.add_css_class("satellite-gauge")
        self._pause_icon = Gtk.Image(icon_name="media-playback-pause-symbolic")
        self._pause_icon.add_css_class("dim-label")
        self._value = label(
            "",
            "numeric",
            ellipsize=Pango.EllipsizeMode.END,
            max_width_chars=24,
        )
        self._value.set_xalign(1)
        for child in (self._gauge, self._pause_icon, self._value):
            self.add_suffix(child)

    def show(self, reading):
        self.set_title(reading.label)
        self.set_subtitle(reading.detail)
        self._value.set_label(reading.value)
        # Short values are never cut off, and gauges above each other line up.
        self._value.set_width_chars(min(max(len(reading.value), 5), 12))
        self._value.set_tooltip_text(reading.value)
        self._pause_icon.set_visible(reading.paused)
        self._gauge.set_visible(reading.percent is not None)
        self._gauge.set_fraction((reading.percent or 0) / 100)
        set_alert(self._value, reading.alert)
        set_alert(self._gauge, reading.alert)
        if reading.alert:
            self._value.remove_css_class("dim-label")
        else:
            self._value.add_css_class("dim-label")
