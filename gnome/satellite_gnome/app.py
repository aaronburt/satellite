import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")

from importlib import resources

from gi.repository import Adw, Gdk, Gio, Gtk

from . import APP_ID, WEBSITE
from .client import AgentClient
from .service import Service
from .window import Window

MINIMUM_ADWAITA = (1, 5)


class Application(Adw.Application):
    __gtype_name__ = "SatelliteApplication"

    def __init__(self, client=None, service=None):
        super().__init__(
            application_id=APP_ID, flags=Gio.ApplicationFlags.DEFAULT_FLAGS
        )
        self._client = client or AgentClient()
        self._service = service or Service()

    def do_startup(self):
        Adw.Application.do_startup(self)
        load_style()
        quit_action = Gio.SimpleAction.new("quit", None)
        quit_action.connect("activate", lambda *_: self._quit())
        self.add_action(quit_action)
        self.set_accels_for_action("app.quit", ["<Control>q"])
        self.set_accels_for_action("window.close", ["<Control>w"])

    def do_activate(self):
        window = self.props.active_window
        if window is None:
            window = Window(self, self._client, self._service)
            window.set_help_overlay(_shortcuts())
            window.start()
        window.present()

    def _quit(self):
        # Closing lets a window save what was just changed.
        for window in self.get_windows():
            window.close()

    def show_about(self, parent):
        about = Adw.AboutDialog(
            application_name="Satellite",
            application_icon=APP_ID,
            developer_name="Aaron Burt",
            website=WEBSITE,
            issue_url=f"{WEBSITE}/issues",
            license_type=Gtk.License.MIT_X11,
            comments="Shares this computer's sensors with Home Assistant.",
        )
        about.present(parent)


def load_style():
    display = Gdk.Display.get_default()
    data = resources.files(__package__) / "data"
    provider = Gtk.CssProvider()
    provider.load_from_string((data / "style.css").read_text())
    Gtk.StyleContext.add_provider_for_display(
        display, provider, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION
    )
    Gtk.IconTheme.get_for_display(display).add_search_path(str(data / "icons"))


def _shortcuts():
    text = (resources.files(__package__) / "data" / "shortcuts.ui").read_text()
    return Gtk.Builder.new_from_string(text, -1).get_object("shortcuts")
