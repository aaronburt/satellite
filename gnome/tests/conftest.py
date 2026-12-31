import gi
import pytest

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")


@pytest.fixture(scope="session")
def application():
    """One application for every UI test. Needs a display, such as Xvfb."""
    from gi.repository import Gio

    from satellite_gnome.app import Application

    app = Application()
    app.set_flags(Gio.ApplicationFlags.NON_UNIQUE)
    app.register(None)
    return app
