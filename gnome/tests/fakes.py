"""A stand-in agent with the readings from the design mockup."""

import copy
import time

from satellite_gnome.settings import merged

NOW = 1_798_712_517

CAPABILITIES = {
    "os": "linux",
    "cpu": True,
    "memory": True,
    "storage": True,
    "network": True,
    "uptime": True,
    "local_ip": True,
    "battery": True,
    "gpu": True,
    "session_lock": True,
    "user_presence": True,
    "media_control": True,
    "remote_lock": True,
    "webcam": True,
    "microphone": True,
    "display_state": True,
    "audio_output": True,
    "wifi": True,
    "notifications": True,
    "system_theme": True,
    "fullscreen": True,
    "active_window": True,
    "update_pending": False,
    "screen_thumbnail": False,
    "icue_rgb": False,
}

SENSITIVE = ("user_presence", "session_lock", "media_control", "microphone", "webcam")

EXPOSED = [
    "cpu",
    "memory",
    "gpu",
    "storage",
    "network",
    "uptime",
    "battery",
    "system_theme",
    "local_ip",
    "wifi",
    "audio_output",
    "user_presence",
    "session_lock",
    "media_control",
    "microphone",
    "webcam",
]


def sensor(id, group, label, value, **more):
    return {
        "id": id,
        "group": group,
        "label": label,
        "value": value,
        "state": "ok",
    } | more


SENSORS = [
    sensor("cpu", "System", "Processor", "23.4%", percent=23.4),
    sensor("memory", "System", "Memory", "57%", percent=57, detail="18.2 / 31.9 GB"),
    sensor(
        "gpu0",
        "System",
        "AMD GPU 0",
        "31.0%",
        percent=31,
        detail="VRAM 3.8 / 12.0 GB (32%) · 58°C · 74 W",
    ),
    sensor(
        "disk:/",
        "System",
        "Disk (/)",
        "86%",
        percent=86.4,
        detail="412.3 / 476.9 GB",
        threshold="warning",
        threshold_message="Warning: at or above 80%",
    ),
    sensor(
        "disk:/home",
        "System",
        "Disk (/home)",
        "34%",
        percent=34,
        detail="640.0 / 1862.0 GB",
    ),
    sensor("uptime", "System", "Uptime", "3d 5h"),
    sensor("battery", "System", "Battery", "82%", percent=82, detail="Plugged in"),
    sensor(
        "network",
        "Network",
        "Network traffic",
        "Down 2.1 MB/s",
        detail="Up 48.2 kB/s",
    ),
    sensor("local_ip", "Network", "IPv4 address", "192.168.1.42"),
    sensor("wifi", "Network", "Wi-Fi", "wlp3s0", percent=78, detail="Signal 78%"),
    sensor("user_presence", "Session", "User", "Active", detail="Idle for 4s"),
    sensor("session_lock", "Session", "Session", "Unlocked"),
    sensor("display_state", "Session", "Display", "On"),
    sensor("system_theme", "Session", "Theme", "Light"),
    sensor("active_window", "Session", "Foreground app", "None"),
    sensor(
        "media_control",
        "Media & devices",
        "Media player",
        "Midnight City",
        detail="Playing · M83 · Spotify",
    ),
    sensor("audio_output", "Media & devices", "Audio output", "Default Output"),
    sensor("microphone", "Media & devices", "Microphone", "In use"),
    sensor("webcam", "Media & devices", "Webcam", "Not in use"),
]


def connection(status, **more):
    return {
        "status": status,
        "since": "2026-12-31T08:03:55Z",
        "attempts": 0,
        "reconnects": 0,
        "publishes": 0,
        "failures": 0,
        "recent_errors": [],
    } | more


def failure(at, message, hint=""):
    return {
        "code": "timeout",
        "message": message,
        "hint": hint,
        "at": at,
        "operation": "publish",
    }


TIMEOUT = failure(
    "2026-12-31T10:21:28.123456789Z",
    "The server did not respond in time.",
    "Check the address, port, firewall and whether the server is running.",
)

CONNECTIONS = {
    "mqtt": connection(
        "connected",
        attempts=2,
        reconnects=1,
        failures=1,
        publishes=1284,
        last_published="2026-12-31T10:21:57Z",
        last_connected="2026-12-31T08:04:12Z",
    ),
    "telemetry_webhook": connection(
        "retrying",
        attempts=219,
        failures=7,
        publishes=212,
        last_published="2026-12-31T10:14:03Z",
        next_retry="2026-12-31T10:22:30Z",
        current_error=TIMEOUT,
        recent_errors=[
            failure("2026-12-31T10:19:26Z", "The webhook server returned an error."),
            TIMEOUT,
        ],
    ),
    "home_assistant": connection("disabled"),
    "home_assistant_commands": connection("disabled"),
}


def output(name, enabled, host):
    return {"name": name, "enabled": enabled, "host": host, "data": ""}


OUTPUTS = [
    output("MQTT", True, "192.168.1.50"),
    output("Home Assistant (mobile app)", False, "Not configured"),
    output("Telemetry webhook", True, "example.com"),
    output("JSON API", False, "This device"),
    output("Log webhook", False, "Not configured"),
]


def limit(enabled=False, warning=0, critical=0):
    return {"enabled": enabled, "warning": warning, "critical": critical}


CONFIG = {
    "node_id": "workstation",
    "mqtt": {
        "broker": "tcp://192.168.1.50:1883",
        "username": "satellite",
        "password": "",
        "client_id": "satellite-workstation",
        "topic_prefix": "satellite",
        "insecure_tls": False,
    },
    "expose": {key: True for key in EXPOSED}
    | {"remote_lock": True, "notifications": True},
    "sensor_thresholds": {
        "cpu": limit(),
        "memory": limit(),
        "gpu": limit(),
        "storage": limit(True, 80, 95),
        "battery": limit(),
    },
    "interval_sec": 5,
    "port": 0,
    "webui_port": 0,
    "bind_address": "127.0.0.1",
    "json_enabled": False,
    "api_key": "",
    "webhook": {"enabled": False, "url": "", "min_level": "info"},
    "check_updates": True,
    "telemetry_webhook": {"enabled": True, "url": "https://example.com/satellite"},
    "tls": {},
    "home_assistant": {"enabled": False, "url": ""},
}


class FakeStream:
    stopped = False

    def stop(self):
        self.stopped = True


class FakeClient:
    """Records what the window asks for, and answers like the agent."""

    def __init__(self):
        self.calls = []
        self.fail = {}  # method name -> error to raise
        self.settings = copy.deepcopy(CONFIG)
        self.sensors = copy.deepcopy(SENSORS)
        self.connections = copy.deepcopy(CONNECTIONS)
        self.paused_seconds = 0
        self.timestamp = NOW
        self.stream = FakeStream()
        self.on_log = None

    def _record(self, name, *args):
        self.calls.append((name, *args))
        if name in self.fail:
            raise self.fail[name]

    def called(self, name):
        return [call[1:] for call in self.calls if call[0] == name]

    def status(self):
        self._record("status")
        paused = self.paused_seconds > 0
        expose = self.settings["expose"]
        return copy.deepcopy(
            {
                "reporting_status": "connecting",
                "connections": self.connections,
                "telemetry": {
                    "timestamp": self.timestamp,
                    "cpu_percent": 23.4,
                    "network_rx_kbs": 2150.4,
                },
                "sensors": [
                    s for s in self.sensors if not (paused and s["id"] in SENSITIVE)
                ],
                "update_status": {"current_version": "0.99", "available": False},
                "privacy_pause": self._pause(),
                "privacy": {
                    "outputs": OUTPUTS,
                    "media_commands": {
                        "volume_mute": True,
                        "volume_up": True,
                        "volume_down": True,
                    },
                    "permissions": [
                        {
                            "key": key,
                            "enabled": bool(expose.get(key)),
                            "supported": value,
                            "paused": paused
                            and key in SENSITIVE
                            and bool(expose.get(key)),
                        }
                        for key, value in CAPABILITIES.items()
                        if key != "os"
                    ],
                },
            }
        )

    def _pause(self):
        return {
            "paused": self.paused_seconds > 0,
            "until": "0001-01-01T00:00:00Z",
            "remaining_seconds": self.paused_seconds,
        }

    def capabilities(self):
        self._record("capabilities")
        return dict(CAPABILITIES)

    def config(self):
        self._record("config")
        return copy.deepcopy(self.settings)

    def save(self, patch):
        self._record("save", patch)
        self.settings = merged(self.settings, patch)
        return {"success": True}

    def pause(self, seconds):
        self._record("pause", seconds)
        self.paused_seconds = seconds
        return self._pause()

    def action(self, name):
        self._record("action", name)

    def test_saved(self, transport):
        self._record("test_saved", transport)
        return {"success": True, "message": "It answered."}

    def test_settings(self, endpoint, settings):
        self._record("test_settings", endpoint, settings)
        return {"success": True}

    def web_page(self):
        self._record("web_page")
        return "http://127.0.0.1:1/?token=x"

    def export_config(self, passphrase=""):
        self._record("export_config", passphrase)
        return b"{}"

    def import_config(self, content, passphrase="", reset_node_id=True):
        self._record("import_config", content, passphrase, reset_node_id)
        return {"success": True}

    def check_updates(self):
        self._record("check_updates")
        return {"available": False}

    def stream_logs(self, on_event):
        self.on_log = on_event
        return self.stream

    def tick(self, seconds=5):
        self.timestamp += seconds


class FakeService:
    def __init__(self, state="enabled"):
        self.current = state
        self.calls = []

    def state(self):
        return self.current

    def start(self):
        self.calls.append("start")

    def set_enabled(self, enabled):
        self.calls.append(("set_enabled", enabled))
        self.current = "enabled" if enabled else "disabled"


def wait_until(condition, context, seconds=5):
    """Runs the main loop until condition() holds."""
    deadline = time.monotonic() + seconds
    while not condition():
        if time.monotonic() > deadline:
            raise AssertionError("timed out")
        if not context.iteration(False):
            time.sleep(0.005)
