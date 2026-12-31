"""The Preferences window: Reporting, Sensors, Controls and General.

Switches and numbers apply at once. Connection details are forms with an Apply
button, because half an address is no use to the agent.
"""

import contextlib
import os

from gi.repository import Adw, Gio, GLib, Gtk

from . import model
from .settings import (
    MEDIA_COMMANDS,
    lookup,
    media_commands_allowed,
    media_permission_patch,
    media_permissions,
    merged,
    nested,
    sensor_patch,
)
from .widgets import button, text_row

KEEP_HINT = "Leave the password empty to keep the saved one."


class Preferences(Adw.PreferencesDialog):
    __gtype_name__ = "SatellitePreferences"

    def __init__(self, window):
        super().__init__(title="Preferences", search_enabled=False)
        self.window = window
        self.settings = window.settings
        self._loading = False
        self._toast = None
        self._readers = []  # each puts one saved value back into its row
        self._labels = {}
        self._pages = {
            "reporting": self._reporting(),
            "sensors": self._sensors(),
            "controls": self._controls(),
            "general": self._general(),
        }
        for page in self._pages.values():
            self.add(page)
        self.show_settings()
        for form in self._forms:
            form.fill()

    def set_visible_page_name(self, name):
        self.set_visible_page(self._pages[name])

    def toast(self, text):
        if self._toast:
            self._toast.dismiss()  # or the news would wait behind it
        self._toast = Adw.Toast(title=GLib.markup_escape_text(text), timeout=5)
        self.add_toast(self._toast)

    # Keeping rows and settings the same

    def show_settings(self):
        self._loading = True
        for read in self._readers:
            read()
        self._loading = False

    def show_status(self, status):
        labels = {c.key: c.label for c in model.connections(status)}
        labels["webhook"] = "On" if self.settings.get("webhook.enabled") else "Off"
        tls = self.settings.get("tls", {})
        used = any(tls.get(k) for k in ("pkcs12_file", "client_cert_file", "ca_file"))
        labels["tls"] = "In use" if used else "None"
        for key, label in self._labels.items():
            label.set_label(labels.get(key, ""))

    def _switch(self, title, subtitle, read, patch):
        """A switch that shows read() and saves patch(on) when it's flipped."""
        row = Adw.SwitchRow(title=title, subtitle=subtitle)
        self._readers.append(lambda: row.set_active(bool(read())))

        def flipped(*_):
            if not self._loading:
                self.settings.change(patch(row.get_active()))

        row.connect("notify::active", flipped)
        return row

    def _setting_switch(self, title, subtitle, path):
        return self._switch(
            title,
            subtitle,
            lambda: self.settings.get(path),
            lambda on: nested(path, on),
        )

    def _number(self, title, subtitle, path, low, high, default):
        row = Adw.SpinRow.new_with_range(low, high, 1)
        row.set_title(title)
        row.set_subtitle(subtitle)
        self._readers.append(lambda: row.set_value(self.settings.get(path, default)))

        def changed(*_):
            if not self._loading:
                self.settings.change(nested(path, int(row.get_value())))

        row.connect("notify::value", changed)
        return row

    # Reporting

    def _reporting(self):
        page = Adw.PreferencesPage(title="Reporting", icon_name="send-to-symbolic")
        self._forms = [
            _Form(
                self,
                "mqtt",
                "MQTT",
                "Home Assistant finds this computer through the same broker",
                [
                    _Text("Broker address", "mqtt.broker"),
                    _Text("Device ID", "node_id"),
                    _Text("Username", "mqtt.username"),
                    _Secret("Password", "mqtt.password"),
                    _Text("Topic prefix", "mqtt.topic_prefix"),
                    _Toggle(
                        "Skip certificate checks",
                        "mqtt.insecure_tls",
                        "Accepts any server certificate. Insecure.",
                    ),
                ],
                ("Test connection", "test-connection", "mqtt"),
            ),
            _Form(
                self,
                "home_assistant",
                "Home Assistant (mobile app)",
                "No broker needed. Use this or MQTT, not both.",
                [
                    _Toggle("Report to Home Assistant", "home_assistant.enabled"),
                    _Text("Home Assistant URL", "home_assistant.url"),
                    _Secret("Long-lived access token", "home_assistant.access_token"),
                ],
                ("Test connection", "test-home-assistant", "home_assistant"),
            ),
            _Form(
                self,
                "telemetry_webhook",
                "Telemetry webhook",
                "Posts readings as JSON to any address",
                [
                    _Toggle("Send readings", "telemetry_webhook.enabled"),
                    _Text("Webhook URL", "telemetry_webhook.url"),
                    _Secret("Bearer token", "telemetry_webhook.bearer_token"),
                ],
                (
                    "Send test snapshot",
                    "test-telemetry-webhook",
                    "telemetry_webhook",
                ),
            ),
            _Form(
                self,
                "webhook",
                "Log webhook",
                "Posts log events to Discord, Slack or any address",
                [
                    _Toggle("Send log events", "webhook.enabled"),
                    _Text("Log webhook URL", "webhook.url"),
                    _Secret("Bearer token", "webhook.secret"),
                ],
                ("Send test event", "test-webhook", "webhook"),
            ),
            _Form(
                self,
                "tls",
                "Client certificate",
                "For servers that ask this computer to prove who it is",
                [
                    _Certificate(),
                    _File("Private key (for .pem)", "tls.client_key_file"),
                    _Secret("Certificate password (for .p12)", "tls.pkcs12_password"),
                    _File("Extra certificate authority", "tls.ca_file"),
                ],
                ("Check certificate", "test-tls", "tls"),
            ),
        ]
        send = Adw.PreferencesGroup(title="Send readings to", description=KEEP_HINT)
        logs = Adw.PreferencesGroup(title="Logs and security")
        for form in self._forms:
            self._labels[form.key] = form.state
            (logs if form.key in ("webhook", "tls") else send).add(form)
        timing = Adw.PreferencesGroup(title="Timing")
        timing.add(
            self._number(
                "Collect readings every", "Seconds", "interval_sec", 1, 3600, 5
            )
        )
        for group in (send, logs, timing):
            page.add(group)
        return page

    # Sensors

    def _sensors(self):
        page = Adw.PreferencesPage(title="Sensors", icon_name="view-grid-symbolic")
        for tier in model.TIERS:
            features = [
                f for f in tier.features if f.supported(self.window.capabilities)
            ]
            if not features:
                continue
            group = Adw.PreferencesGroup(title=tier.title, description=tier.risk)
            for feature in features:
                group.add(self._sensor_switch(feature))
                if feature.key == "gpu" and os.path.exists("/proc/driver/nvidia"):
                    group.add(
                        self._setting_switch(
                            "NVIDIA details",
                            "Temperature and power. Uses more memory.",
                            "expose.nvidia_nvml",
                        )
                    )
            page.add(group)
        limits = Adw.PreferencesGroup(
            title="Warning limits",
            description="Only changes what you see in Satellite. "
            "Nothing extra is sent.",
        )
        for limit in model.LIMITS:
            limits.add(self._limit(*limit))
        page.add(limits)
        return page

    def _sensor_switch(self, feature):
        return self._switch(
            feature.title,
            feature.description,
            lambda: self.settings.get(f"expose.{feature.key}"),
            lambda on: sensor_patch(self.settings.current, feature.key, on),
        )

    def _limit(self, key, title, falling):
        """A limit that can be switched on, with its two percentages inside."""
        row = Adw.ExpanderRow(title=title, show_enable_switch=True)
        warning = Adw.SpinRow.new_with_range(0, 100, 1)
        warning.set_title("Warning, percent")
        critical = Adw.SpinRow.new_with_range(0, 100, 1)
        critical.set_title("Critical, percent")
        row.add_row(warning)
        row.add_row(critical)
        path = f"sensor_thresholds.{key}"

        def read():
            low, high = model.limit_values(self.settings.current, key)
            row.set_enable_expansion(bool(self.settings.get(f"{path}.enabled")))
            warning.set_value(low)
            critical.set_value(high)
            describe()

        def describe():
            low, high = int(warning.get_value()), int(critical.get_value())
            right_way_round = high < low if falling else high > low
            if right_way_round:
                row.set_subtitle(f"Warning at {low}%, critical at {high}%")
            else:
                side = "below" if falling else "above"
                row.set_subtitle(f"Critical has to be {side} the warning")
            for spin in (warning, critical):
                if right_way_round:
                    spin.remove_css_class("error")
                else:
                    spin.add_css_class("error")
            return right_way_round

        def changed(*_):
            # The agent refuses limits that are the wrong way round, so wait until
            # both make sense.
            if self._loading or not (describe() or not row.get_enable_expansion()):
                return
            values = {
                "enabled": row.get_enable_expansion(),
                "warning": int(warning.get_value()),
                "critical": int(critical.get_value()),
            }
            self.settings.change(nested(path, values))

        row.connect("notify::enable-expansion", changed)
        warning.connect("notify::value", changed)
        critical.connect("notify::value", changed)
        self._readers.append(read)
        return row

    # Controls

    def _controls(self):
        page = Adw.PreferencesPage(title="Controls", icon_name="input-gaming-symbolic")
        capabilities = self.window.capabilities
        computer = Adw.PreferencesGroup(
            title="This computer",
            description="Anyone who can publish to your broker can use what you turn "
            "on here.",
        )
        if capabilities.get("remote_lock"):
            computer.add(
                self._setting_switch("Lock the screen", "", "expose.remote_lock")
            )
            computer.add(
                self._number(
                    "Wait between lock commands",
                    "Seconds. Extra lock commands in this time are ignored.",
                    "lock_cooldown_sec",
                    0,
                    86400,
                    60,
                )
            )
        if capabilities.get("notifications"):
            computer.add(
                self._setting_switch(
                    "Show notifications",
                    "Lets Home Assistant show notifications here",
                    "expose.notifications",
                )
            )
        page.add(computer)
        if capabilities.get("media_control"):
            page.add(self._media_group())
        return page

    def _media_group(self):
        group = Adw.PreferencesGroup(title="Media and volume")
        everything = self._switch(
            "Allow media commands",
            "",
            lambda: media_commands_allowed(self.settings.current),
            lambda on: {"expose": {"media_commands": on}},
        )
        group.add(everything)
        for key, title in MEDIA_COMMANDS:
            row = self._switch(
                title,
                "",
                lambda key=key: media_permissions(self.settings.current)[key],
                lambda on, key=key: media_permission_patch(
                    self.settings.current, key, on
                ),
            )
            everything.bind_property("active", row, "sensitive", 2)  # SYNC_CREATE
            group.add(row)
        return group

    # General

    def _general(self):
        page = Adw.PreferencesPage(
            title="General", icon_name="preferences-system-symbolic"
        )
        background = Adw.PreferencesGroup(title="Background")
        self._login = Adw.SwitchRow(title="Start at login", sensitive=False)
        self._login.set_subtitle("Keeps reporting while this window is closed")
        self._login_known = None
        self._login.connect("notify::active", self._login_flipped)
        background.add(self._login)
        background.add(
            self._setting_switch(
                "Look for updates automatically",
                "You install new versions yourself",
                "check_updates",
            )
        )
        self.window.run(self.window.service.state, self._show_login, self._failed)

        access = Adw.PreferencesGroup(title="Local access")
        browser = text_row(
            "Open in browser", "The same settings as a web page on this computer"
        )
        browser.add_suffix(
            button("Open", lambda: self.window.activate_action("open-browser", None))
        )
        access.add(browser)
        access.add(
            self._setting_switch(
                "JSON endpoint",
                "Serves the current readings at /json to anyone with the key",
                "json_enabled",
            )
        )
        self._key = text_row("JSON key", "")
        self._key.add_css_class("property")
        self._key.add_suffix(button("Copy", self._copy_key))
        self._readers.append(self._show_key)
        access.add(self._key)
        address = _Form(
            self,
            "address",
            "Address",
            "For the web page and the JSON endpoint",
            [
                _Text("Listen on", "bind_address"),
                _Port("Port (0 picks a free one)", "port"),
            ],
        )
        self._forms.append(address)
        access.add(address)

        backup = Adw.PreferencesGroup(title="Backup")
        export = text_row(
            "Export settings", "Add a passphrase to protect saved passwords"
        )
        export.add_suffix(button("Export", self._export))
        backup.add(export)
        load = text_row("Import settings", "Reads a .satconfig or .json file")
        load.add_suffix(button("Import", self._import))
        backup.add(load)
        for group in (background, access, backup):
            page.add(group)
        return page

    def _show_login(self, state):
        self._login_known = state == "enabled"
        self._login.set_active(self._login_known)
        self._login.set_sensitive(state != "missing")
        if state == "missing":
            self._login.set_subtitle("Satellite isn't installed as a user service")

    def _login_flipped(self, *_):
        wanted = self._login.get_active()
        if self._login_known is None or wanted == self._login_known:
            return

        def done(_):
            self._login_known = wanted

        def failed(error):
            self._login.set_active(self._login_known)
            self._failed(error)

        self.window.run(lambda: self.window.service.set_enabled(wanted), done, failed)

    def _show_key(self):
        key = self.settings.get("api_key", "")
        on = self.settings.get("json_enabled")
        # The agent makes the key when the endpoint is first switched on.
        self._key.set_visible(bool(on and key))
        self._key.set_subtitle(key)

    def _copy_key(self):
        self.get_clipboard().set(self.settings.get("api_key", ""))
        self.toast("Key copied")

    def _failed(self, error):
        self.toast(str(error))

    # Backup

    def _export(self):
        def choose(passphrase, _):
            dialog = Gtk.FileDialog(title="Export settings")
            dialog.set_initial_name("satellite.satconfig")
            dialog.save(self.window, None, chosen, passphrase)

        def chosen(dialog, result, passphrase):
            file = _picked(dialog.save_finish, result)
            if file:
                self._write_export(file, passphrase)

        self._ask_passphrase(
            "Export settings",
            "The file holds your passwords and tokens. With a passphrase it is "
            "encrypted. Without one, anyone who gets the file can read them.",
            "Export",
            choose,
        )

    def _write_export(self, file, passphrase):
        def work():
            data = self.window.client.export_config(passphrase)
            # Private: the file can hold passwords.
            file.replace_contents(data, None, False, Gio.FileCreateFlags.PRIVATE, None)

        self.window.run(work, lambda _: self.toast("Settings exported"), self._failed)

    def _import(self):
        dialog = Gtk.FileDialog(title="Import settings")
        kinds = Gtk.FileFilter(name="Satellite settings")
        kinds.add_suffix("satconfig")
        kinds.add_suffix("json")
        filters = Gio.ListStore(item_type=Gtk.FileFilter)
        filters.append(kinds)
        dialog.set_filters(filters)

        def chosen(dialog, result):
            file = _picked(dialog.open_finish, result)
            if file:
                self._confirm_import(file)

        dialog.open(self.window, None, chosen)

    def _confirm_import(self, file):
        self._ask_passphrase(
            "Import settings?",
            "This replaces all of Satellite's settings on this computer.",
            "Import",
            lambda passphrase, keep_id: self._read_import(file, passphrase, keep_id),
            keep_id=True,
        )

    def _read_import(self, file, passphrase, use_own_id):
        def work():
            _, data, _ = file.load_contents(None)
            text = data.decode("utf-8")
            return self.window.client.import_config(text, passphrase, use_own_id)

        def done(_):
            self.toast("Settings imported")
            self.settings.reload()
            GLib.timeout_add(500, self._refill)

        self.window.run(work, done, self._failed)

    def _refill(self):
        for form in self._forms:
            form.fill()
        return GLib.SOURCE_REMOVE

    def _ask_passphrase(self, heading, body, action, then, keep_id=False):
        dialog = Adw.AlertDialog(heading=heading, body=body)
        rows = Gtk.ListBox(selection_mode=Gtk.SelectionMode.NONE)
        rows.add_css_class("boxed-list")
        entry = Adw.PasswordEntryRow(title="Passphrase (optional)")
        entry.set_activates_default(True)
        rows.append(entry)
        own_id = Adw.SwitchRow(title="Use this computer's name", active=True)
        own_id.set_subtitle("Turn off to keep the device ID in the file")
        if keep_id:
            rows.append(own_id)
        dialog.set_extra_child(rows)
        dialog.add_response("cancel", "Cancel")
        dialog.add_response("go", action)
        dialog.set_response_appearance("go", Adw.ResponseAppearance.SUGGESTED)
        dialog.set_default_response("go")
        dialog.set_close_response("cancel")

        def answered(_, response):
            if response == "go":
                then(entry.get_text(), own_id.get_active())

        dialog.connect("response", answered)
        dialog.present(self)
        return dialog


def _picked(finish, result):
    """The chosen file, or None when the person cancelled."""
    with contextlib.suppress(GLib.Error):
        return finish(result)
    return None


# Forms


class _Text:
    """One line of text."""

    def __init__(self, title, path):
        self.path = path
        self.row = Adw.EntryRow(title=title)

    def fill(self, settings, _parent):
        self.row.set_text(str(lookup(settings, self.path, "")))

    def patch(self):
        return nested(self.path, self.row.get_text().strip())


class _Secret(_Text):
    """A password. The agent never sends the saved one, so this starts empty."""

    def __init__(self, title, path):
        super().__init__(title, path)
        self.row = Adw.PasswordEntryRow(title=title)

    def fill(self, _settings, _parent):
        self.row.set_text("")

    def patch(self):
        return nested(self.path, self.row.get_text())


class _Port(_Text):
    def fill(self, settings, _parent):
        self.row.set_text(str(lookup(settings, self.path, 0)))

    def patch(self):
        text = self.row.get_text().strip() or "0"
        if not text.isascii() or not text.isdigit() or int(text) > 65535:
            raise ValueError("The port has to be a number from 0 to 65535.")
        # The agent keeps the port under two names and prefers the first.
        return {"port": int(text), "webui_port": int(text)}


class _Toggle:
    def __init__(self, title, path, subtitle=""):
        self.path = path
        self.row = Adw.SwitchRow(title=title, subtitle=subtitle)

    def fill(self, settings, _parent):
        self.row.set_active(bool(lookup(settings, self.path)))

    def patch(self):
        return nested(self.path, self.row.get_active())


class _File(_Text):
    """A path, typed or picked."""

    def __init__(self, title, path):
        super().__init__(title, path)
        self._parent = None
        pick = Gtk.Button(
            icon_name="document-open-symbolic",
            valign=Gtk.Align.CENTER,
            tooltip_text="Choose a file",
        )
        pick.add_css_class("flat")
        pick.connect("clicked", lambda _: self._choose())
        self.row.add_suffix(pick)

    def fill(self, settings, parent):
        super().fill(settings, parent)
        self._parent = parent

    def _choose(self):
        def chosen(dialog, result):
            file = _picked(dialog.open_finish, result)
            if file and file.get_path():
                self.row.set_text(file.get_path())

        Gtk.FileDialog(title=self.row.get_title()).open(self._parent, None, chosen)


class _Certificate(_File):
    """One field for both kinds of certificate, told apart by the file's name."""

    def __init__(self):
        super().__init__("Certificate file (.p12 or .pem)", "tls")

    def fill(self, settings, parent):
        self._parent = parent
        tls = lookup(settings, "tls", {})
        self.row.set_text(tls.get("pkcs12_file") or tls.get("client_cert_file") or "")

    def patch(self):
        path = self.row.get_text().strip()
        bundle = path.lower().endswith((".p12", ".pfx"))
        return {
            "tls": {
                "pkcs12_file": path if bundle else "",
                "client_cert_file": "" if bundle else path,
            }
        }


class _Form(Adw.ExpanderRow):
    """Fields that are saved together with Apply, and can be tested before."""

    __gtype_name__ = "SatelliteForm"

    def __init__(self, preferences, key, title, subtitle, fields, test=None):
        super().__init__(title=title, subtitle=subtitle)
        self.key = key
        self.fields = fields
        self._preferences = preferences
        self._window = preferences.window
        self.state = Gtk.Label()
        self.state.add_css_class("dim-label")
        self.add_suffix(self.state)
        for field in fields:
            self.add_row(field.row)

        buttons = Gtk.Box(
            spacing=8,
            halign=Gtk.Align.END,
            margin_top=8,
            margin_bottom=8,
            margin_start=12,
            margin_end=12,
        )
        self._buttons = []
        if test:
            name, self._endpoint, self._section = test
            self._buttons.append(button(name, self._test))
        self._buttons.append(button("Apply", self._apply, "suggested-action"))
        for widget in self._buttons:
            buttons.append(widget)
        self.add_row(Gtk.ListBoxRow(child=buttons, activatable=False, focusable=False))

    def fill(self):
        settings = self._preferences.settings.current
        for field in self.fields:
            field.fill(settings, self._window)

    def patch(self):
        patch = {}
        for field in self.fields:
            patch = merged(patch, field.patch())
        return patch

    def _apply(self):
        try:
            patch = self.patch()
        except ValueError as error:
            self._preferences.toast(str(error))
            return

        def done():
            self._finish("Settings applied")
            for field in self.fields:
                if isinstance(field, _Secret):
                    field.row.set_text("")

        self._busy(True)
        self._preferences.settings.save(patch, done, self._finish)

    def _test(self):
        settings = merged(self._preferences.settings.current, self.patch())
        wanted = settings[self._section]

        def done(reply):
            info = reply.get("info") or {}
            self._finish(describe_certificate(info) if info else "It works")

        self._busy(True)
        self._window.run(
            lambda: self._window.client.test_settings(self._endpoint, wanted),
            done,
            self._finish,
        )

    def _finish(self, message):
        self._busy(False)
        self._preferences.toast(str(message))

    def _busy(self, busy):
        for widget in self._buttons:
            widget.set_sensitive(not busy)


def describe_certificate(info):
    subject = info.get("subject") or "The certificate"
    until = model.moment(info.get("not_after"))
    if until is None:
        return f"{subject} can be used"
    day = f"{until.day} {until.strftime('%B %Y')}"
    if info.get("expired"):
        return f"{subject} expired on {day}"
    return f"{subject} can be used until {day}"
