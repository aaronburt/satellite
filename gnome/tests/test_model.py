import copy

import pytest
from fakes import CAPABILITIES, CONFIG, FakeClient

from satellite_gnome import model


@pytest.fixture(autouse=True)
def utc(monkeypatch):
    import time

    monkeypatch.setenv("TZ", "UTC")
    time.tzset()
    yield
    monkeypatch.undo()
    time.tzset()


@pytest.fixture
def client():
    return FakeClient()


@pytest.fixture
def status(client):
    return client.status()


def by_id(status):
    return {reading.id: reading for reading in model.readings(status)}


# Readings


def test_sensors_without_a_real_reading_on_linux_are_left_out(status):
    listed = set(by_id(status))
    assert not listed & model.HIDDEN_SENSORS
    assert {"cpu", "disk:/", "session_lock", "webcam"} <= listed


def test_readings_are_worded_for_the_window(status):
    status["sensors"].append(
        {
            "id": "update_pending",
            "group": "System",
            "label": "Windows Update",
            "value": "Restart required",
        }
    )
    found = by_id(status)
    assert found["gpu0"].detail == "3.8 / 12.0 GB, 58°C, 74 W"
    assert found["network"].value == "2.1 MB/s"
    assert found["network"].detail == "Down, with 48.2 kB/s up"
    assert found["wifi"].percent is None
    assert found["update_pending"].label == "System updates"
    assert found["disk:/"].alert == "warning"


def test_paused_sensors_stay_in_their_places(client):
    before = model.grouped(model.readings(client.status()))
    client.paused_seconds = 600
    during = model.grouped(model.readings(client.status()))
    assert [(t, [r.id for r in rows]) for t, rows in during] == [
        (t, [r.id for r in rows]) for t, rows in before
    ]
    paused = {r.id for _, rows in during for r in rows if r.paused}
    assert paused == {
        "user_presence",
        "session_lock",
        "media_control",
        "microphone",
        "webcam",
    }


def test_a_paused_sensor_that_is_switched_off_is_not_listed(client):
    client.settings["expose"]["webcam"] = False
    client.paused_seconds = 600
    assert "webcam" not in by_id(client.status())


def test_graphed_readings_are_not_repeated_in_the_lists(status):
    rows = model.readings(status)
    graphed = [r.id for r in rows if model.is_graphed(r)]
    assert graphed == ["cpu", "memory", "gpu0", "network"]
    listed = [r.id for _, members in model.grouped(rows) for r in members]
    assert sorted(graphed + listed) == sorted(r.id for r in rows)


# Graphs


def record(history, timestamp, percent, rate=0):
    status = {
        "telemetry": {"timestamp": timestamp, "network_rx_kbs": rate},
        "sensors": [
            {
                "id": "cpu",
                "group": "System",
                "label": "",
                "value": "",
                "percent": percent,
            },
            {"id": "network", "group": "Network", "label": "", "value": "Down 0"},
        ],
    }
    history.add(status, model.readings(status))


def test_a_graph_covers_the_last_minute():
    history = model.History()
    for second in range(0, 91, 10):
        record(history, 1000 + second, second)
    points = history.points("cpu")
    assert points[0] == (0, 0.3)
    assert points[-1] == (1, 0.9)
    assert len(points) == 7


def test_reading_the_same_collection_twice_adds_one_point():
    history = model.History()
    record(history, 1000, 50)
    record(history, 1000, 50)
    assert history.points("cpu") == [(1, 0.5)]


def test_a_graph_restarts_when_the_clock_goes_back():
    history = model.History()
    record(history, 5000, 50)
    record(history, 1000, 60)
    assert history.points("cpu") == [(1, 0.6)]


def test_the_network_graph_scales_to_its_highest_rate():
    history = model.History()
    record(history, 1000, 0, rate=0)
    assert history.points("network") == [(1, 0)]
    record(history, 1030, 0, rate=500)
    record(history, 1060, 0, rate=1000)
    heights = [round(y, 3) for _, y in history.points("network")]
    assert heights == [0, 0.455, 0.909]


def test_a_sensor_that_is_switched_off_loses_its_graph():
    history = model.History()
    record(history, 1000, 50)
    history.add({"telemetry": {"timestamp": 1010}}, [])
    assert history.points("cpu") == []


# Limits


def test_the_most_serious_reading_is_the_one_announced(status):
    rows = model.readings(status)
    assert model.alert_message(rows, CONFIG) == (
        "Disk (/) is at 86%, over your 80% limit"
    )
    rows[0].alert = "critical"
    assert model.alert_message(rows, {}) == "Processor is at 23.4%"
    rows[1].alert = "critical"
    assert model.alert_message(rows, {}).endswith(", and 1 more")
    for row in rows:
        row.alert = ""
    assert model.alert_message(rows, CONFIG) == ""


def test_a_low_battery_is_under_its_limit():
    battery = model.Reading("battery", "System", "Battery", "9%", alert="critical")
    limits = {"sensor_thresholds": {"battery": {"critical": 10}}}
    assert model.alert_message([battery], limits) == (
        "Battery is at 9%, under your 10% limit"
    )


def test_limits_that_were_never_set_start_at_sensible_values():
    assert model.limit_values(CONFIG, "storage") == (80, 95)
    assert model.limit_values(CONFIG, "battery") == (20, 10)
    chosen = {"sensor_thresholds": {"cpu": {"warning": 0, "critical": 50}}}
    assert model.limit_values(chosen, "cpu") == (0, 50)


# Connections


def test_connections(status):
    mqtt, home_assistant, webhook = model.connections(status)
    assert (mqtt.label, mqtt.on, mqtt.problem) == ("Connected", True, "")
    assert mqtt.host == "192.168.1.50"
    assert ("Telemetry updates sent", "1,284") in mqtt.facts
    assert ("Last connected", "08:04:12") in mqtt.facts
    assert (home_assistant.label, home_assistant.on) == ("Off", False)
    assert home_assistant.host == "Not set up"
    assert webhook.label == "Waiting to retry"
    assert webhook.problem.startswith("The server did not respond in time. Check")
    assert [when for when, _ in webhook.failures] == ["10:21:28", "10:19:26"]
    assert model.problem_message([mqtt, webhook]) == (
        "Telemetry webhook is not getting through. Next try at 10:22:30."
    )
    assert model.problem_message([mqtt]) == ""


def test_an_old_error_on_a_connection_that_is_off_is_not_a_problem(client):
    client.connections["telemetry_webhook"]["status"] = "disabled"
    assert model.problem_message(model.connections(client.status())) == ""


def test_the_command_channel_shows_only_when_home_assistant_uses_it(client):
    client.connections["home_assistant_commands"]["status"] = "connected"
    titles = [c.title for c in model.connections(client.status())]
    assert titles[-1] == "Home Assistant commands"


@pytest.mark.parametrize(
    ("mqtt", "webhook", "expected"),
    [
        ("connected", "disabled", ("ok", "Reporting to MQTT")),
        ("connected", "healthy", ("ok", "Reporting to MQTT and Telemetry webhook")),
        ("connected", "retrying", ("busy", "Reporting to MQTT")),
        ("connecting", "disabled", ("busy", "Connecting to MQTT")),
        ("retrying", "disabled", ("bad", "Not getting through")),
        ("unconfigured", "disabled", ("bad", "Not getting through")),
        ("disabled", "disabled", ("off", "Not reporting anywhere yet")),
    ],
)
def test_the_summary_says_what_is_working(client, mqtt, webhook, expected):
    client.connections["mqtt"]["status"] = mqtt
    client.connections["telemetry_webhook"]["status"] = webhook
    assert model.reporting_summary(client.status()) == expected


def test_a_copied_report_holds_no_addresses(status):
    report = model.diagnostics_report(status, "0.99")
    assert report.startswith("Satellite agent 0.99 on Linux\n")
    assert "Telemetry webhook: Waiting to retry" in report
    assert "10:19:26  The webhook server returned an error." in report
    assert "192.168.1.50" not in report
    assert "example.com" not in report


# Small formats


def test_moments_from_the_agent():
    assert model.clock("2026-12-31T10:21:28.123456789Z") == "10:21:28"
    assert model.clock("2026-12-31T10:21:28+02:00") == "08:21:28"
    assert model.clock("0001-01-01T00:00:00Z") == ""
    assert model.clock(None) == ""
    assert model.clock("soon") == ""


@pytest.mark.parametrize(
    ("seconds", "text"),
    [(900, "15 more minutes"), (61, "2 more minutes"), (60, "1 more minute")],
)
def test_the_pause_counts_whole_minutes(seconds, text):
    message = model.pause_message({"paused": True, "remaining_seconds": seconds})
    assert message.endswith(text)
    assert model.pause_message({"paused": False}) == ""


# Logs


def entry(level="INFO", category="mqtt", message="Connected"):
    return model.log_entry(
        {
            "time": "2026-12-31T08:04:12Z",
            "level": level,
            "category": category,
            "message": message,
        }
    )


def test_log_entries():
    assert entry("WARN").level == "Warning"
    assert entry("something").level == "Debug"
    assert entry("ERROR").line() == "08:04:12  Error    mqtt: Connected"


def test_log_filters():
    warning = entry("WARN", message="Broker went away")
    assert warning.matches("", 0)
    assert warning.matches("BROKER", 2)
    assert warning.matches("mqtt", 0)
    assert not warning.matches("", 3)
    assert not warning.matches("webhook", 2)


# The permission list


def test_every_sensor_that_reads_something_can_be_switched(status):
    keys = {feature.key for tier in model.TIERS for feature in tier.features}
    listed = {r.id.split(":")[0].rstrip("0") for r in model.readings(status)}
    assert {{"disk": "storage"}.get(key, key) for key in listed} <= keys


def test_only_supported_features_are_offered():
    capabilities = copy.deepcopy(CAPABILITIES)
    battery = next(f for t in model.TIERS for f in t.features if f.key == "battery")
    assert battery.supported(capabilities)
    capabilities["battery"] = False
    assert not battery.supported(capabilities)
