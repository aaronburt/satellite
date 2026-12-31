import signal
import sys


def main():
    try:
        from gi.repository import GLib

        from .app import MINIMUM_ADWAITA, Adw, Application
    except (ImportError, ValueError) as error:
        sys.exit(f"Satellite needs GTK 4, libadwaita and PyGObject: {error}")
    if (Adw.get_major_version(), Adw.get_minor_version()) < MINIMUM_ADWAITA:
        sys.exit("Satellite needs libadwaita 1.5 or newer.")
    GLib.set_application_name("Satellite")
    app = Application()
    GLib.unix_signal_add(GLib.PRIORITY_DEFAULT, signal.SIGINT, app.quit)
    return app.run(sys.argv)


if __name__ == "__main__":
    sys.exit(main())
