"""The app against the real agent, so that a change to either side shows up here.

Set SATELLITE_AGENT to a built agent to run these. The agent gets folders of its
own, so it never touches the settings of the person running the tests.
"""

import json
import os
import subprocess
import time
import urllib.error
import urllib.request

import pytest

from satellite_gnome import model
from satellite_gnome.client import AgentClient, AgentError, AgentUnavailable
from satellite_gnome.settings import (
    MEDIA_COMMANDS,
    lookup,
    media_permission_patch,
    media_permissions,
)

AGENT = os.environ.get("SATELLITE_AGENT")
pytestmark = pytest.mark.skipif(not AGENT, reason="SATELLITE_AGENT is not set")


def wait_for(condition, seconds=15):
    deadline = time.monotonic() + seconds
    while not (result := condition()):
        assert time.monotonic() < deadline, "timed out"
        time.sleep(0.05)
    return result


@pytest.fixture(scope="module")
def folder(tmp_path_factory):
    return tmp_path_factory.mktemp("agent")


@pytest.fixture(scope="module")
def client(folder):
    environ = dict(os.environ)
    for name in ("HOME", "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_RUNTIME_DIR"):
        path = folder / name.lower()
        path.mkdir(mode=0o700)
        environ[name] = str(path)
    # Without a session bus the agent can't lock or notify the computer that runs
    # the tests.
    environ["DBUS_SESSION_BUS_ADDRESS"] = "unix:path=/nonexistent"
    environ["DBUS_SYSTEM_BUS_ADDRESS"] = "unix:path=/nonexistent"
    with open(folder / "output.txt", "wb") as output:
        agent = subprocess.Popen(
            [AGENT, "--headless"], env=environ, stdout=output, stderr=output
        )
    client = AgentClient(str(folder / "xdg_runtime_dir" / "satellite" / "agent.sock"))

    def answers():
        assert agent.poll() is None, (folder / "output.txt").read_text()
        try:
            return client.status()
        except AgentUnavailable:
            return None

    try:
        wait_for(answers)
        client.save({"check_updates": False})
        yield client
    finally:
        agent.terminate()
        assert agent.wait(timeout=15) is not None
    assert not os.path.exists(client.path), "the agent left its socket behind"


def test_the_status_has_what_the_window_shows(client):
    client.save({"interval_sec": 1, "expose": {"uptime": True, "storage": True}})

    def with_readings():
        status = client.status()
        rows = {reading.id: reading for reading in model.readings(status)}
        ready = rows["cpu"].percent is not None and "uptime" in rows
        return (status, rows) if ready else None

    status, rows = wait_for(with_readings)
    assert model.last_reading(status)
    assert rows["memory"].percent > 0
    assert "GB" in rows["memory"].detail
    assert lookup(status, "telemetry.network_rx_kbs") is not None
    assert lookup(status, "update_status.current_version")

    names = {output["name"] for output in lookup(status, "privacy.outputs")}
    assert names >= {output for _, _, output, _ in model.CONNECTIONS if output}
    assert [c.title for c in model.connections(status)][:3] == [
        title for _, title, _, _ in model.CONNECTIONS[:3]
    ]
    assert model.pause_message(status["privacy_pause"]) == ""


def test_every_sensor_in_the_app_is_known_to_the_agent(client):
    capabilities = client.capabilities()
    permissions = {p["key"] for p in lookup(client.status(), "privacy.permissions")}
    for tier in model.TIERS:
        for feature in tier.features:
            assert (feature.capability or feature.key) in capabilities
            assert feature.key in permissions
    assert model.HIDDEN_SENSORS <= permissions | {"display_state", "media_controls"}


def test_every_switch_in_the_app_is_saved_by_the_agent(client):
    keys = [f.key for tier in model.TIERS for f in tier.features]
    keys += ["remote_lock", "notifications"]
    for wanted in (True, False):
        client.save({"expose": {key: wanted for key in keys}})
        saved = client.config()["expose"]
        assert {key: saved.get(key) for key in keys} == {key: wanted for key in keys}
    client.save({"expose": {key: True for key in keys}})


def test_a_save_changes_only_what_it_names(client):
    client.save({"mqtt": {"topic_prefix": "before"}, "interval_sec": 7})
    client.save({"interval_sec": 9})
    saved = client.config()
    assert saved["interval_sec"] == 9
    assert saved["mqtt"]["topic_prefix"] == "before"


def test_a_media_permission_can_be_taken_away(client):
    client.save({"expose": {"media_commands": True}})
    client.save(media_permission_patch(client.config(), "next", False))
    allowed = media_permissions(client.config())
    assert allowed == {key: key != "next" for key, _ in MEDIA_COMMANDS}


def test_limits(client):
    for key, _, falling in model.LIMITS:
        low, high = model.limit_values({}, key)
        limit = {"enabled": True, "warning": low, "critical": high}
        client.save({"sensor_thresholds": {key: limit}})
        assert lookup(client.config(), f"sensor_thresholds.{key}") == limit
        # The window holds these back; the agent has to agree on which way is up.
        swapped = {"enabled": True, "warning": high, "critical": low}
        with pytest.raises(AgentError):
            client.save({"sensor_thresholds": {key: swapped}})


def test_a_refused_save_gives_a_reason(client):
    with pytest.raises(AgentError) as caught:
        client.save({"lock_cooldown_sec": -1})
    assert caught.value.status == 400
    assert str(caught.value)


def test_passwords_are_kept_but_not_shown(client):
    client.save({"mqtt": {"username": "me", "password": "hunter2"}})
    client.save({"mqtt": {"username": "you", "password": ""}})
    assert "hunter2" not in json.dumps(client.config())
    assert b"hunter2" in client.export_config()


def test_settings_survive_export_and_import(client):
    client.save({"interval_sec": 11})
    exported = client.export_config("passphrase").decode()
    client.save({"interval_sec": 12})
    with pytest.raises(AgentError):
        client.import_config(exported, "wrong")
    client.import_config(exported, "passphrase")
    assert client.config()["interval_sec"] == 11


@pytest.mark.parametrize(
    ("endpoint", "settings"),
    [
        ("test-connection", {"broker": "tcp://127.0.0.1:1"}),
        (
            "test-home-assistant",
            {"enabled": True, "url": "http://127.0.0.1:1", "access_token": "x"},
        ),
        ("test-telemetry-webhook", {"enabled": True, "url": "http://127.0.0.1:1/"}),
        ("test-webhook", {"enabled": True, "url": "http://127.0.0.1:1/"}),
        ("test-tls", {"client_cert_file": "/nonexistent.pem"}),
    ],
)
def test_every_test_button_reaches_the_agent(client, endpoint, settings):
    with pytest.raises(AgentError) as caught:
        client.test_settings(endpoint, settings)
    assert caught.value.status not in (404, 405)
    assert str(caught.value)


@pytest.mark.parametrize("transport", ["mqtt", "home_assistant", "telemetry_webhook"])
def test_every_saved_connection_can_be_tested(client, transport):
    client.save(
        {
            "mqtt": {"broker": "tcp://127.0.0.1:1"},
            "telemetry_webhook": {"enabled": False, "url": "http://127.0.0.1:1/"},
        }
    )
    with pytest.raises(AgentError) as caught:
        client.test_saved(transport)
    assert caught.value.status not in (404, 405)
    assert str(caught.value)


def test_quick_actions_reach_the_agent(client):
    with pytest.raises(AgentError) as caught:
        client.action("no_such_action")
    assert caught.value.status == 400


def test_the_log_reaches_the_window(client):
    events = []
    stream = client.stream_logs(events.append)
    try:

        def something_was_logged():
            # Reconnecting to a broker that isn't there writes to the log.
            client.save({"mqtt": {"broker": "tcp://127.0.0.1:1"}})
            return events

        wait_for(something_was_logged)
    finally:
        stream.stop()
    entry = model.log_entry(events[0])
    assert entry.time and entry.source and entry.message
    assert entry.severity > 0


def test_the_web_page_opens(client):
    address = client.web_page()
    with urllib.request.urlopen(address, timeout=5) as page:
        assert b"Satellite" in page.read()
    without_token = address.split("?")[0].split("#")[0]
    with pytest.raises(urllib.error.HTTPError) as caught:
        urllib.request.urlopen(f"{without_token.rstrip('/')}/api/status", timeout=5)
    assert caught.value.code == 401


def test_pausing(client):
    try:
        state = client.pause(300)
    except AgentError as error:
        if error.status == 404:
            pytest.skip("this agent can't be paused over its API (pull request 110)")
        raise
    assert model.pause_message(state).endswith("5 more minutes")
    paused = {r.id for r in model.readings(client.status()) if r.paused}
    supported = client.capabilities()
    assert paused == {
        key
        for key in (
            "user_presence",
            "session_lock",
            "media_control",
            "microphone",
            "webcam",
        )
        if supported[key]
    }
    assert model.pause_message(client.pause(0)) == ""
    assert not any(r.paused for r in model.readings(client.status()))
