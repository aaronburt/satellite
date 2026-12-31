"""Turns the agent's replies into what the window shows. No GTK."""

import re
from collections import deque
from dataclasses import dataclass, field
from datetime import UTC, datetime

from .settings import lookup

HISTORY_SECONDS = 60

# The Linux agent lists these as supported but never has a real reading for them
# (see platform_linux.go), or doesn't support them at all.
HIDDEN_SENSORS = {
    "active_window",
    "window_title",
    "fullscreen",
    "display_state",
    "screen_thumbnail",
    "icue_rgb",
    "media_controls",  # only says that media commands are allowed
}

GROUPS = (
    ("System", "System"),
    ("Network", "Network"),
    ("Session", "Session"),
    ("Media & devices", "Media and devices"),
)


# Sensors and permissions


@dataclass(frozen=True)
class Feature:
    key: str
    title: str
    description: str = ""
    capability: str = ""

    def supported(self, capabilities):
        return bool(capabilities.get(self.capability or self.key))


@dataclass(frozen=True)
class Tier:
    title: str
    risk: str
    features: tuple


TIERS = (
    Tier(
        "Hardware and system",
        "Low risk. Health counters that don't identify you.",
        (
            Feature("cpu", "Processor", "Processor usage"),
            Feature("memory", "Memory", "Used and total memory"),
            Feature("gpu", "Graphics", "Load, memory, temperature and power"),
            Feature("storage", "Storage", "Drive names, used and total space"),
            Feature("network", "Network traffic", "Download and upload rates"),
            Feature("uptime", "Uptime", "Time since the computer started"),
            Feature("battery", "Battery", "Level and whether it's plugged in"),
            Feature("system_theme", "System theme", "Light or dark"),
            Feature("update_pending", "Restart needed", "After a system update"),
        ),
    ),
    Tier(
        "Network and devices around it",
        "Moderate risk",
        (
            Feature("local_ip", "Local IP address", "This computer's address"),
            Feature("wifi", "Wi-Fi", "Interface name and signal strength"),
            Feature(
                "audio_output", "Audio output", "Device name. No audio is recorded."
            ),
        ),
    ),
    Tier(
        "Presence and app activity",
        "High risk. Shows when you are here.",
        (
            Feature("user_presence", "Presence", "Idle time and whether you're active"),
            Feature("session_lock", "Session lock", "Whether the screen is locked"),
            Feature(
                "media_control", "Media details", "Track, artist and playback state"
            ),
        ),
    ),
    Tier(
        "Sensitive content",
        "Critical risk",
        (
            Feature("microphone", "Microphone in use", "No audio is recorded"),
            Feature("webcam", "Webcam in use", "No camera image"),
        ),
    ),
)

# Where a paused sensor belongs, because the agent leaves it out of its list.
_PAUSED_ROWS = {
    "user_presence": ("Session", "User"),
    "session_lock": ("Session", "Session"),
    "media_control": ("Media & devices", "Media player"),
    "microphone": ("Media & devices", "Microphone"),
    "webcam": ("Media & devices", "Webcam"),
}

# The order of the rows below the graphs, after System and Network.
_ORDER = (
    "user_presence",
    "session_lock",
    "system_theme",
    "media_control",
    "audio_output",
    "microphone",
    "webcam",
)


@dataclass
class Reading:
    id: str
    group: str
    label: str
    value: str
    detail: str = ""
    percent: float | None = None
    alert: str = ""  # "", "warning" or "critical"
    paused: bool = False


def readings(status):
    """Every sensor to list, including the ones that privacy pause is hiding."""
    found = [
        _reading(sensor)
        for sensor in status.get("sensors") or []
        if sensor["id"] not in HIDDEN_SENSORS
    ]
    listed = {reading.id for reading in found}
    for permission in lookup(status, "privacy.permissions", []):
        key = permission["key"]
        paused = permission.get("paused") and permission.get("supported")
        if paused and key in _PAUSED_ROWS and key not in listed:
            group, label = _PAUSED_ROWS[key]
            found.append(Reading(key, group, label, "Paused", paused=True))
    # A paused row stays where it was before the pause.
    found.sort(key=lambda r: _ORDER.index(r.id) if r.id in _ORDER else -1)
    return found


# The graphics card's memory comes as "VRAM 3.8 / 12.0 GB (32%)", which is too long
# for its tile.
_PERCENT_NOTE = re.compile(r" \(\d+%\)")


def _reading(sensor):
    reading = Reading(
        id=sensor["id"],
        group=sensor["group"],
        label=sensor["label"],
        value=sensor["value"],
        detail=_PERCENT_NOTE.sub("", sensor.get("detail", "")).replace(" · ", ", "),
        percent=sensor.get("percent"),
        alert=sensor.get("threshold", ""),
    )
    if reading.id == "update_pending":
        reading.label = "System updates"  # the agent calls it Windows Update
    elif reading.id.startswith("gpu"):
        reading.detail = reading.detail.removeprefix("VRAM ")
    elif reading.id == "wifi":
        reading.percent = None  # signal strength isn't a gauge to fill up
    elif reading.id == "network" and reading.value.startswith("Down "):
        up = reading.detail.removeprefix("Up ")
        reading.value = reading.value.removeprefix("Down ")
        reading.detail = f"Down, with {up} up"
    return reading


def is_graphed(reading):
    return reading.id in ("cpu", "memory", "network") or (
        reading.id.startswith("gpu") and reading.percent is not None
    )


def grouped(rows):
    """The rows that aren't graphed, as (title, rows) in the order to show them."""
    result = []
    for group, title in GROUPS:
        members = [r for r in rows if r.group == group and not is_graphed(r)]
        if members:
            result.append((title, members))
    return result


class History:
    """The last minute of each graphed reading."""

    def __init__(self):
        self._points = {}
        self._latest = 0

    def add(self, status, rows):
        """Records rows once per collection, however often the status is read."""
        timestamp = lookup(status, "telemetry.timestamp", 0)
        if timestamp < self._latest:  # the clock was set back
            self._points.clear()
        elif timestamp == self._latest:
            return
        self._latest = timestamp
        graphed = {r.id: r for r in rows if is_graphed(r)}
        for key in set(self._points) - set(graphed):
            del self._points[key]
        for key, reading in graphed.items():
            value = reading.percent
            if key == "network":
                value = lookup(status, "telemetry.network_rx_kbs")
            if value is None:
                continue
            points = self._points.setdefault(key, deque())
            points.append((timestamp, value))
            while points[0][0] < timestamp - HISTORY_SECONDS:
                points.popleft()

    def points(self, key):
        """(x, y) pairs from 0 to 1, with the newest reading at the right edge."""
        points = self._points.get(key, ())
        if key == "network":
            top = max([value for _, value in points], default=0) * 1.1 or 1
        else:
            top = 100
        start = self._latest - HISTORY_SECONDS
        return [
            ((time - start) / HISTORY_SECONDS, min(max(value / top, 0), 1))
            for time, value in points
        ]


def alert_message(rows, settings):
    """The most serious reading over its limit, as a sentence, or an empty one."""
    for severity in ("critical", "warning"):
        over = [r for r in rows if r.alert == severity]
        if not over:
            continue
        first = over[0]
        limit = lookup(settings, f"sensor_thresholds.{_limit_key(first.id)}.{severity}")
        side = "under" if first.id == "battery" else "over"
        text = f"{first.label} is at {first.value}"
        if limit is not None:
            text += f", {side} your {limit:g}% limit"
        if len(over) > 1:
            text += f", and {len(over) - 1} more"
        return text
    return ""


def _limit_key(sensor_id):
    if sensor_id.startswith("disk:"):
        return "storage"
    return "gpu" if sensor_id.startswith("gpu") else sensor_id


# (key, title, whether a low reading is the bad one)
LIMITS = (
    ("cpu", "Processor", False),
    ("memory", "Memory", False),
    ("gpu", "Graphics", False),
    ("storage", "Disk space used", False),
    ("battery", "Battery", True),
)


def limit_values(settings, key):
    """The warning and critical limits, or sensible ones if none were ever set."""
    warning = lookup(settings, f"sensor_thresholds.{key}.warning", 0)
    critical = lookup(settings, f"sensor_thresholds.{key}.critical", 0)
    if not warning and not critical:
        return (20, 10) if key == "battery" else (80, 95)
    return warning, critical


# Reporting and diagnostics


CONNECTIONS = (
    ("mqtt", "MQTT broker", "MQTT", "mqtt.broker"),
    (
        "home_assistant",
        "Home Assistant (mobile app)",
        "Home Assistant (mobile app)",
        "home_assistant.url",
    ),
    (
        "telemetry_webhook",
        "Telemetry webhook",
        "Telemetry webhook",
        "telemetry_webhook.url",
    ),
    ("home_assistant_commands", "Home Assistant commands", "", "home_assistant.url"),
)

_STATUS_LABELS = {
    "disabled": "Off",
    "unavailable": "Off",
    "unconfigured": "Needs setup",
    "waiting": "Waiting for first report",
    "connecting": "Connecting",
    "connected": "Connected",
    "disconnected": "Disconnected",
    "retrying": "Waiting to retry",
    "sending": "Sending",
    "failed": "Not getting through",
    "healthy": "Working",
}

_OFF = ("disabled", "unavailable")


@dataclass
class Connection:
    key: str
    title: str
    host: str
    label: str
    on: bool
    problem: str = ""
    next_try: str = ""
    facts: list = field(default_factory=list)
    failures: list = field(default_factory=list)


def connections(status):
    """The state of each way out, in the order to show them."""
    hosts = {
        output["name"]: output["host"]
        for output in lookup(status, "privacy.outputs", [])
    }
    result = []
    for key, title, output, _ in CONNECTIONS:
        data = lookup(status, f"connections.{key}", {})
        state = data.get("status", "unavailable")
        on = state not in _OFF
        if key == "home_assistant_commands":
            if not on:
                continue
            host = hosts.get("Home Assistant (mobile app)", "")
        else:
            host = hosts.get(output, "")
        error = data.get("current_error") if on else None
        result.append(
            Connection(
                key=key,
                title=title,
                host="Not set up" if host == "Not configured" else host,
                label=_STATUS_LABELS.get(state, state.capitalize()),
                on=on,
                problem=_sentence(error) if error else "",
                next_try=clock(data.get("next_retry")),
                facts=_facts(key, data) if on else [],
                failures=[
                    (clock(event.get("at")), _sentence(event))
                    for event in reversed(data.get("recent_errors") or [])
                ]
                if on
                else [],
            )
        )
    return result


def _sentence(problem):
    return " ".join(p for p in (problem.get("message"), problem.get("hint")) if p)


def _facts(key, data):
    sent = {
        "mqtt": ("Telemetry updates sent", "Last update sent"),
        "home_assistant": ("Reports delivered", "Last report delivered"),
        "telemetry_webhook": ("Snapshots accepted", "Last accepted"),
    }.get(key)
    facts = []
    if sent:
        facts.append((sent[0], count(data.get("publishes", 0))))
        facts.append((sent[1], clock(data.get("last_published")) or "Never"))
    connects = key in ("mqtt", "home_assistant_commands")
    attempts = "Connection attempts" if connects else "Delivery attempts"
    facts.append((attempts, count(data.get("attempts", 0))))
    if connects:
        facts.append(("Reconnects", count(data.get("reconnects", 0))))
    facts.append(("Failures", count(data.get("failures", 0))))
    if connects:
        facts.append(("Last connected", clock(data.get("last_connected")) or "Never"))
    return facts


def problem_message(found):
    """The first connection in trouble, as a sentence, or an empty one."""
    for connection in found:
        if connection.problem:
            text = f"{connection.title} is not getting through."
            if connection.next_try:
                text += f" Next try at {connection.next_try}."
            return text
    return ""


_WORKING = ("connected", "healthy", "sending")


def reporting_summary(status):
    """(kind, text) for the line under the sidebar. kind is ok, busy, bad or off."""
    states = {
        name.removesuffix(" (mobile app)"): lookup(status, f"connections.{key}.status")
        for key, _, name, _ in CONNECTIONS
        if name
    }
    active = {n: s for n, s in states.items() if s and s not in _OFF}
    if not active:
        return "off", "Not reporting anywhere yet"
    working = [name for name, state in active.items() if state in _WORKING]
    if working:
        kind = "ok" if len(working) == len(active) else "busy"
        return kind, f"Reporting to {' and '.join(working)}"
    if any(state in ("connecting", "waiting") for state in active.values()):
        return "busy", f"Connecting to {' and '.join(active)}"
    return "bad", "Not getting through"


def diagnostics_report(status, version):
    """Plain text to paste into a bug report. Holds no addresses or passwords."""
    lines = [f"Satellite agent {version or 'unknown version'} on Linux"]
    for connection in connections(status):
        lines += ["", f"{connection.title}: {connection.label}"]
        lines += [f"  {name}: {value}" for name, value in connection.facts]
        if connection.problem:
            lines.append(f"  Current problem: {connection.problem}")
        lines += [f"  {when}  {what}" for when, what in connection.failures]
    return "\n".join(lines) + "\n"


# Small formats


def moment(text):
    """A local datetime from the agent's RFC 3339 text, or None."""
    if not text or text.startswith("0001-"):  # Go's zero time
        return None
    try:
        return datetime.fromisoformat(text).astimezone()
    except ValueError:
        return None


def clock(text):
    when = moment(text)
    return when.strftime("%H:%M:%S") if when else ""


def last_reading(status):
    timestamp = lookup(status, "telemetry.timestamp", 0)
    if not timestamp:
        return ""
    return datetime.fromtimestamp(timestamp, UTC).astimezone().strftime("%H:%M:%S")


def count(number):
    return f"{number:,}"


def pause_message(pause):
    """How much longer the pause lasts, or an empty string when it's off."""
    if not pause.get("paused"):
        return ""
    minutes = -(-pause.get("remaining_seconds", 0) // 60)  # rounded up
    left = "1 more minute" if minutes <= 1 else f"{minutes} more minutes"
    return f"Sensitive sensors are paused for {left}"


# Logs

_LEVELS = {"ERROR": 3, "WARN": 2, "WARNING": 2, "INFO": 1}
_LEVEL_NAMES = {3: "Error", 2: "Warning", 1: "Info", 0: "Debug"}


@dataclass(frozen=True)
class LogEntry:
    time: str
    severity: int
    source: str
    message: str

    @property
    def level(self):
        return _LEVEL_NAMES[self.severity]

    def matches(self, text, severity):
        """severity is 0 for everything, 2 for warnings only, 3 for errors only."""
        if severity and self.severity != severity:
            return False
        text = text.casefold()
        return text in self.message.casefold() or text in self.source.casefold()

    def line(self):
        return f"{self.time}  {self.level:<7}  {self.source}: {self.message}"


def log_entry(event):
    return LogEntry(
        time=clock(event.get("time")),
        severity=_LEVELS.get(event.get("level", "").upper(), 0),
        source=event.get("category", ""),
        message=event.get("message", ""),
    )
