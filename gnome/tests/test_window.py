import pytest
from fakes import FakeClient, FakeService
from gi.repository import Adw, Gdk, GLib
from ui import click, row, rows, spin, texts, until, visible, walk

from satellite_gnome import model
from satellite_gnome.client import AgentError, AgentUnavailable
from satellite_gnome.window import Window


@pytest.fixture
def client():
    return FakeClient()


@pytest.fixture
def service():
    return FakeService()


@pytest.fixture
def window(application, client, service):
    window = Window(application, client, service)
    window.start()
    window.present()
    yield window
    window.close()
    window.destroy()


@pytest.fixture
def ready(window):
    until(lambda: window.settings.loaded and window.status)
    return window


def page(window):
    return window._root.get_visible_child_name()


def toasts(window):
    return texts(window._toasts)


def again(window, client):
    """Reads the agent once more, as the timer does, and waits for the answer."""
    before = len(client.called("status"))
    window.refresh()
    until(lambda: len(client.called("status")) > before and not window._reading)


def clipboard(window):
    found = []
    Gdk.Display.get_default().get_clipboard().read_text_async(
        None, lambda board, result: found.append(board.read_text_finish(result))
    )
    until(lambda: found)
    return found[0]


# Sensors


def test_sensors_are_shown_with_their_readings(ready):
    sensors = ready.pages["sensors"]
    assert "23.4%" in texts(sensors)
    assert row(sensors, "Disk (/)").get_subtitle() == "412.3 / 476.9 GB"
    assert "86%" in texts(row(sensors, "Disk (/)"))
    assert "Active" in texts(row(sensors, "User"))
    assert not rows(sensors, "Foreground app")


def test_new_readings_replace_old_ones_in_the_same_rows(ready, client):
    sensors = ready.pages["sensors"]
    disk = row(sensors, "Disk (/)")
    next(s for s in client.sensors if s["id"] == "disk:/")["value"] = "87%"
    client.tick()
    again(ready, client)
    assert "87%" in texts(disk)
    assert row(sensors, "Disk (/)") is disk  # keeps focus and scrolling


def test_a_drive_that_is_unplugged_disappears(ready, client):
    client.sensors = [s for s in client.sensors if s["id"] != "disk:/home"]
    again(ready, client)
    assert not rows(ready.pages["sensors"], "Disk (/home)")


def test_a_column_without_readings_leaves_its_space_to_the_other(ready, client):
    client.sensors = [s for s in client.sensors if s["group"] == "System"]
    again(ready, client)
    left, right = ready.pages["sensors"].columns
    assert left.get_visible() and not right.get_visible()


def test_no_sensors(ready, client):
    client.sensors = []
    again(ready, client)
    click(ready.pages["sensors"], "Choose sensors")
    assert ready.preferences.get_visible_page().get_title() == "Sensors"


def test_quick_actions(ready, client):
    sensors = ready.pages["sensors"]
    click(sensors, "Lock")
    click(sensors, "Mute")
    until(lambda: len(client.called("action")) == 2)
    assert sorted(client.called("action")) == [("lock",), ("volume_mute",)]


def test_a_refused_action_says_why(ready, client):
    client.fail["action"] = AgentError("The screen could not be locked.")
    click(ready.pages["sensors"], "Lock")
    until(lambda: "The screen could not be locked." in toasts(ready))


def test_the_limit_banner_names_the_reading_and_opens_the_limits(ready):
    until(lambda: ready._page_banner.get_revealed())
    assert ready._page_banner.get_title() == ("Disk (/) is at 86%, over your 80% limit")
    ready._page_banner.emit("button-clicked")
    assert ready.preferences.get_visible_page().get_title() == "Sensors"


# Privacy pause


def test_pausing_and_resuming(ready, client):
    ready.show_section("privacy")
    privacy = ready.pages["privacy"]
    click(privacy, "5 min")
    until(lambda: client.paused_seconds == 300 and not ready._reading)
    until(lambda: "Paused" in texts(row(ready.pages["sensors"], "Webcam")))
    assert not ready._pause_banner.get_revealed()  # this page says it itself

    ready.show_section("sensors")
    assert ready._pause_banner.get_revealed()
    assert "5 more minutes" in ready._pause_banner.get_title()

    ready._pause_banner.emit("button-clicked")
    until(lambda: not ready._pause_banner.get_revealed())
    assert client.called("pause") == [(300,), (0,)]


def test_the_pause_menu(ready, client):
    ready.activate_action("win.pause", GLib.Variant("i", 3600))
    until(lambda: client.called("pause") == [(3600,)])
    until(lambda: ready._pause_menu.get_n_items() == 5)  # now with Resume now


def test_a_pause_that_did_not_happen_is_not_shown(ready, client):
    client.fail["pause"] = AgentError("Update Satellite and try again.")
    ready.pause(300)
    until(lambda: "Update Satellite and try again." in toasts(ready))
    assert not ready._pause_banner.get_revealed()


def test_what_is_shared(ready, client):
    ready.show_section("privacy")
    privacy = ready.pages["privacy"]
    assert "2 of 2 on" in texts(row(privacy, "Sensitive content"))
    assert row(privacy, "MQTT").get_subtitle() == "192.168.1.50"
    client.settings["expose"]["webcam"] = False
    again(ready, client)
    assert "1 of 2 on" in texts(row(privacy, "Sensitive content"))


def test_copying_the_readings(ready):
    ready.show_section("privacy")
    click(ready.pages["privacy"], "Copy")
    assert '"cpu_percent": 23.4' in clipboard(ready)


# Diagnostics


def test_a_broken_connection_is_easy_to_find_and_try_again(ready, client):
    assert ready._badge.get_visible()
    assert ready._badge.get_label() == "1"
    ready.show_section("diagnostics")
    assert ready._page_banner.get_title().startswith("Telemetry webhook is not")
    client.fail["test_saved"] = AgentError("Still no answer.")
    ready._page_banner.emit("button-clicked")
    until(lambda: "Still no answer." in toasts(ready))
    assert client.called("test_saved") == [("telemetry_webhook",)]
    until(lambda: ready._page_banner.get_sensitive())


def test_a_connection_that_is_switched_on_gets_its_details(ready, client):
    ready.show_section("diagnostics")
    diagnostics = ready.pages["diagnostics"]
    assert rows(
        row(diagnostics, "Home Assistant (mobile app)"), "This connection is off"
    )
    client.connections["home_assistant"]["status"] = "healthy"
    again(ready, client)
    card = row(diagnostics, "Home Assistant (mobile app)")
    assert rows(card, "Reports delivered")
    assert not rows(card, "This connection is off")
    titles = [
        w.get_title() for w in walk(diagnostics) if isinstance(w, Adw.ExpanderRow)
    ]
    assert titles == [
        "MQTT broker",
        "Home Assistant (mobile app)",
        "Telemetry webhook",
    ]


def test_testing_a_connection(ready, client):
    ready.show_section("diagnostics")
    card = row(ready.pages["diagnostics"], "MQTT broker")
    click(card, "Test")
    until(lambda: "It answered." in toasts(ready))
    assert client.called("test_saved") == [("mqtt",)]


def test_copying_the_report(ready):
    ready.show_section("diagnostics")
    click(ready, "Copy report")
    assert clipboard(ready).startswith("Satellite agent 0.99 on Linux")


# Logs


def test_log_events_from_the_agent_are_listed_and_filtered(ready, client):
    ready.show_section("logs")
    logs = ready.pages["logs"]
    for level, message in (("INFO", "one"), ("WARN", "two"), ("ERROR", "three")):
        client.on_log({"level": level, "category": "mqtt", "message": message})
    until(lambda: len(logs._store) == 3)
    assert [line.split()[-1] for line in logs.text().splitlines()] == [
        "one",
        "two",
        "three",
    ]
    errors = next(
        w
        for w in walk(logs)
        if hasattr(w, "set_active")
        and w.get_name()
        and getattr(w, "get_label", lambda: "")() == "Errors"
    )
    errors.set_active(True)
    assert logs.text().endswith("three\n") and "one" not in logs.text()
    assert "1 of 3 events, newest first. Not saved to disk." in texts(logs)
    logs.search.set_text("nothing like this")
    until(lambda: logs.text() == "")
    assert "No matching events" in texts(logs)


def test_clearing_and_limiting_the_log(ready):
    ready.show_section("logs")
    logs = ready.pages["logs"]
    for number in range(1002):
        logs.add(model.LogEntry("", 1, "x", str(number)))
    assert len(logs._store) == 1000
    assert logs.text().splitlines()[-1].endswith("1001")
    click(ready, "Clear logs")
    assert "No events yet" in texts(logs)


# The agent coming and going


def test_no_agent_offers_to_start_it(application, client, service):
    client.fail["status"] = AgentUnavailable("The agent isn't running.")
    window = Window(application, client, service)
    window.start()
    until(lambda: page(window) == "offline")
    click(window._offline, "Start")
    until(lambda: service.calls == ["start"])
    del client.fail["status"]
    again(window, client)
    assert page(window) == "main"
    until(lambda: window.settings.loaded)
    window.close()


def test_no_installed_agent_says_what_to_do(application, client):
    client.fail["status"] = AgentUnavailable("The agent isn't running.")
    window = Window(application, client, FakeService("missing"))
    window.start()
    until(lambda: page(window) == "offline")
    assert not visible(window._start_button, window)
    assert "Install the Satellite agent" in window._offline_page.get_description()
    window.close()


def test_an_agent_that_stops_closes_preferences_and_can_come_back(ready, client):
    ready.open_preferences()
    client.fail["status"] = AgentUnavailable("The agent isn't running.")
    again(ready, client)
    until(lambda: page(ready) == "offline")
    until(lambda: ready.preferences is None)
    client.settings["interval_sec"] = 42
    del client.fail["status"]
    again(ready, client)
    until(lambda: ready.settings.get("interval_sec") == 42)
    assert page(ready) == "main"


def test_one_bad_answer_keeps_the_window(ready, client):
    client.fail["status"] = AgentError("The agent took too long to answer.")
    again(ready, client)
    until(lambda: "The agent took too long to answer." in toasts(ready))
    assert page(ready) == "main"


def test_a_slow_agent_is_asked_once_at_a_time(ready, client):
    until(lambda: not ready._reading)
    before = len(client.called("status"))
    for _ in range(5):
        ready.refresh()
    until(lambda: not ready._reading)
    spin(50)
    assert len(client.called("status")) == before + 1


def test_closing_saves_what_was_just_changed_and_stops_the_log(ready, client):
    ready.settings.change({"interval_sec": 30})
    ready.close()
    until(lambda: client.called("save") == [({"interval_sec": 30},)])
    assert client.stream.stopped
    assert not ready._poll_id


# The menu


def test_checking_for_updates(ready, client):
    ready.activate_action("win.check-updates", None)
    until(lambda: "Satellite is up to date." in toasts(ready))
    client.check_updates = lambda: {
        "available": True,
        "latest_version": "desktop-v1.2",
        "release_url": "https://github.com/x",
    }
    ready.activate_action("win.check-updates", None)
    until(lambda: "Satellite 1.2 is available" in toasts(ready))


@pytest.mark.parametrize("section", ["sensors", "privacy", "diagnostics", "logs"])
def test_sections_open_by_name(ready, section):
    ready.activate_action("win.section", GLib.Variant("s", section))
    assert ready.section == section
    assert ready._content_page.get_title() == section.capitalize()
