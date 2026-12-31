import json

from gi.repository import Adw, Gtk

from .. import model
from ..widgets import button, scrolled, text_row, value_row

PAUSE_MINUTES = (5, 15, 30, 60)


class PrivacyPage(Gtk.Box):
    """Pausing, where readings go, and what they contain."""

    __gtype_name__ = "SatellitePrivacyPage"

    def __init__(self, on_pause, on_change_sensors, on_copy):
        super().__init__(orientation=Gtk.Orientation.VERTICAL)
        self._status = {}
        self._capabilities = None

        self._pause_group = Adw.PreferencesGroup(
            description="Stops presence, session lock, media details, microphone and "
            "webcam for a while. Everything else keeps reporting."
        )
        self._pause_buttons = Gtk.Box(spacing=8, homogeneous=True)
        for minutes in PAUSE_MINUTES:
            choice = button(
                f"{minutes} min",
                lambda minutes=minutes: on_pause(minutes * 60),
                tooltip=f"Pause for {minutes} minutes",
            )
            self._pause_buttons.append(choice)
        self._resume = button("Resume now", lambda: on_pause(0), "suggested-action")
        self._resume.set_halign(Gtk.Align.START)
        self._pause_group.add(self._pause_buttons)
        self._pause_group.add(self._resume)

        self._outputs = Adw.PreferencesGroup(title="Where data goes")
        self._output_rows = {}

        self._shares = Adw.PreferencesGroup(title="What this computer shares")
        change = button("Change", on_change_sensors, "flat")
        self._shares.set_header_suffix(change)
        self._tiers = []

        payload = Adw.PreferencesGroup()
        row = text_row(
            "Current readings as JSON", "The readings Satellite would send right now"
        )
        row.add_suffix(button("Copy", lambda: on_copy(self._payload(), "Readings")))
        payload.add(row)

        content = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=24)
        for child in (self._pause_group, self._outputs, self._shares, payload):
            content.append(child)
        self.append(scrolled(content, 640))

    def show(self, status, capabilities):
        self._status = status
        paused = model.lookup(status, "privacy_pause.paused", False)
        message = model.pause_message(status.get("privacy_pause", {}))
        self._pause_group.set_title(message or "Pause sensitive sensors")
        self._pause_buttons.set_visible(not paused)
        self._resume.set_visible(paused)

        for output in model.lookup(status, "privacy.outputs", []):
            name = output["name"]
            if name not in self._output_rows:
                self._output_rows[name] = value_row(name)
                self._outputs.add(self._output_rows[name][0])
            row, value = self._output_rows[name]
            host = output["host"]
            row.set_subtitle("Not set up" if host == "Not configured" else host)
            value.set_label("On" if output["enabled"] else "Off")

        if capabilities != self._capabilities:
            self._capabilities = capabilities
            self._build_tiers(capabilities)
        permissions = {
            p["key"]: p for p in model.lookup(status, "privacy.permissions", [])
        }
        for expander, summary, values in self._tiers:
            on = 0
            for key, value in values.items():
                permission = permissions.get(key, {})
                on += bool(permission.get("enabled"))
                if permission.get("paused"):
                    value.set_label("Paused")
                else:
                    value.set_label("On" if permission.get("enabled") else "Off")
            summary.set_label(f"{on} of {len(values)} on")
            expander.set_visible(bool(values))

    def _build_tiers(self, capabilities):
        for expander, _, _ in self._tiers:
            self._shares.remove(expander)
        self._tiers = []
        for tier in model.TIERS:
            expander = Adw.ExpanderRow(title=tier.title, subtitle=tier.risk)
            summary = Gtk.Label()
            summary.add_css_class("dim-label")
            expander.add_suffix(summary)
            values = {}
            for feature in tier.features:
                if feature.supported(capabilities):
                    row, values[feature.key] = value_row(feature.title)
                    row.set_subtitle(feature.description)
                    expander.add_row(row)
            self._shares.add(expander)
            self._tiers.append((expander, summary, values))

    def _payload(self):
        return json.dumps(self._status.get("telemetry", {}), indent=2)
