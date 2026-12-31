"""Holds the agent's settings and saves changes to them. No GTK.

Every save makes the agent reconnect to MQTT, so quick changes in a row are
collected and sent as one.
"""

import copy

SAVE_DELAY_MS = 600


def merged(base, patch):
    """base with patch laid over it, dict by dict. Neither argument is changed."""
    result = copy.deepcopy(base)
    for key, value in patch.items():
        if isinstance(value, dict) and isinstance(result.get(key), dict):
            result[key] = merged(result[key], value)
        else:
            result[key] = copy.deepcopy(value)
    return result


def nested(path, value):
    """nested("a.b", 1) is {"a": {"b": 1}}."""
    for key in reversed(path.split(".")):
        value = {key: value}
    return value


def lookup(settings, path, default=None):
    for key in path.split("."):
        if not isinstance(settings, dict) or key not in settings:
            return default
        settings = settings[key]
    return default if settings is None else settings


class Settings:
    """The settings as the person sees them: saved ones plus unsent changes.

    run(work, done, failed) does work off the main thread and calls back on it.
    after(milliseconds, callback) calls back once later.
    """

    def __init__(self, client, run, after, on_change, on_error):
        self._client = client
        self._run = run
        self._after = after
        self._on_change = on_change
        self._on_error = on_error
        self._saved = {}
        self._sending = None
        self._pending = {}
        self._scheduled = False
        self.loaded = False

    @property
    def current(self):
        view = self._saved
        if self._sending:
            view = merged(view, self._sending)
        return merged(view, self._pending)

    def get(self, path, default=None):
        return lookup(self.current, path, default)

    def reload(self):
        def done(config):
            self._saved = config
            self.loaded = True
            self._on_change()

        self._run(self._client.config, done, self._on_error)

    def change(self, patch):
        """Applies patch at once in the window and saves it shortly after."""
        self._pending = merged(self._pending, patch)
        if not self._scheduled:
            self._scheduled = True
            self._after(SAVE_DELAY_MS, self._due)

    def _due(self):
        self._scheduled = False
        self.flush()

    def flush(self):
        """Sends collected changes now, unless a save is already on its way."""
        if self._sending is not None or not self._pending:
            return
        patch, self._pending = self._pending, {}
        self._sending = patch

        def done(_reply):
            self._saved = merged(self._saved, patch)
            self._sending = None
            self.flush()

        def failed(error):
            self._sending = None
            self._on_error(error)
            self.reload()  # puts switches back to what is really saved
            self.flush()

        self._run(lambda: self._client.save(patch), done, failed)

    def save(self, patch, done, failed):
        """Saves a form. Unlike change, nothing shows as applied until it is."""

        def saved(_reply):
            done()
            self.reload()  # the agent trims and fills in some values

        self._run(lambda: self._client.save(patch), saved, failed)


# Media commands

MEDIA_COMMANDS = (
    ("play_pause", "Play and pause"),
    ("stop", "Stop"),
    ("next", "Next track"),
    ("previous", "Previous track"),
    ("mute", "Mute and unmute"),
    ("volume_up", "Volume up"),
    ("volume_down", "Volume down"),
)


def media_commands_allowed(settings):
    """Until the switch is first used, the agent ties it to media details."""
    allowed = lookup(settings, "expose.media_commands")
    if allowed is None:
        return bool(lookup(settings, "expose.media_control", False))
    return bool(allowed)


def media_permissions(settings):
    """Which commands are allowed. Without a saved list the agent allows all."""
    saved = lookup(settings, "expose.media_permissions")
    return {key: saved is None or bool(saved.get(key)) for key, _ in MEDIA_COMMANDS}


def media_permission_patch(settings, key, allowed):
    """The whole list has to be sent: the agent reads a missing command as off."""
    permissions = media_permissions(settings) | {key: allowed}
    return {"expose": {"media_permissions": permissions}}


def sensor_patch(settings, key, enabled):
    """Switching media details on must not also allow media commands."""
    expose = {key: enabled}
    if key == "media_control" and lookup(settings, "expose.media_commands") is None:
        expose["media_commands"] = media_commands_allowed(settings)
    return {"expose": expose}
