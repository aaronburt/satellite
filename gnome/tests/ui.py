"""Finds and uses widgets the way a person would: by the words on them."""

import fakes
from gi.repository import Adw, GLib, Gtk


def until(condition):
    fakes.wait_until(condition, GLib.MainContext.default())


def spin(milliseconds):
    """Runs the main loop for a while, to show that nothing happens."""
    done = []
    GLib.timeout_add(milliseconds, lambda: done.append(1))
    until(lambda: done)


def walk(widget):
    yield widget
    child = widget.get_first_child()
    while child:
        yield from walk(child)
        child = child.get_next_sibling()


def visible(widget, root):
    """Whether the person could see it: neither it nor a parent is hidden."""
    while widget is not None and widget is not root:
        if not widget.get_visible() or not widget.get_child_visible():
            return False
        widget = widget.get_parent()
    return True


def rows(root, title):
    """The rows with this title. An expander also holds a row for its own header."""
    found = [
        w
        for w in walk(root)
        if isinstance(w, Adw.PreferencesRow) and w.get_title() == title
    ]
    return [w for w in found if not any(w.is_ancestor(other) for other in found)]


def row(root, title):
    found = rows(root, title)
    assert len(found) == 1, f"{len(found)} rows are called {title!r}"
    return found[0]


def click(root, name):
    """Presses the one usable button with this label or tooltip."""
    found = [
        w
        for w in walk(root)
        if isinstance(w, Gtk.Button)
        and name in (w.get_label(), w.get_tooltip_text())
        and w.get_visible()
    ]
    assert len(found) == 1, f"{len(found)} buttons are called {name!r}"
    assert found[0].is_sensitive(), f"{name!r} can't be pressed"
    found[0].emit("clicked")


def texts(root):
    """Everything there is to read under root, in order."""
    return [
        w.get_text()
        for w in walk(root)
        if isinstance(w, Gtk.Label) and w.get_label() and visible(w, root)
    ]
