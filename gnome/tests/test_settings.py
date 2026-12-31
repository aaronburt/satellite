import pytest

from satellite_gnome.settings import (
    SAVE_DELAY_MS,
    Settings,
    lookup,
    media_commands_allowed,
    media_permission_patch,
    media_permissions,
    merged,
    nested,
    sensor_patch,
)


class Client:
    """The agent's side: lays each patch over what it has, or refuses it."""

    def __init__(self, settings):
        self.settings = settings
        self.saves = []
        self.error = None

    def config(self):
        return merged(self.settings, {})

    def save(self, patch):
        self.saves.append(patch)
        if self.error:
            raise self.error
        self.settings = merged(self.settings, patch)


class Loop:
    """Holds background work and timers until the test lets them run."""

    def __init__(self):
        self.work = []
        self.timers = []

    def run(self, work, done, failed):
        self.work.append((work, done, failed))

    def after(self, milliseconds, callback):
        self.timers.append((milliseconds, callback))

    def fire(self):
        timers, self.timers = self.timers, []
        for _, callback in timers:
            callback()

    def step(self):
        work, done, failed = self.work.pop(0)
        try:
            result = work()
        except Exception as error:  # noqa: BLE001
            failed(error)
        else:
            done(result)

    def finish(self):
        while self.work:
            self.step()


@pytest.fixture
def client():
    return Client({"expose": {"cpu": True, "gpu": True}, "interval_sec": 5})


@pytest.fixture
def loop():
    return Loop()


@pytest.fixture
def errors():
    return []


@pytest.fixture
def settings(client, loop, errors):
    settings = Settings(client, loop.run, loop.after, lambda: None, errors.append)
    settings.reload()
    loop.finish()
    return settings


def test_merging_leaves_both_sides_alone():
    base = {"a": {"b": 1, "c": 2}, "list": [1]}
    patch = {"a": {"b": 5}, "list": [2]}
    assert merged(base, patch) == {"a": {"b": 5, "c": 2}, "list": [2]}
    assert base == {"a": {"b": 1, "c": 2}, "list": [1]}
    merged(base, patch)["list"].append(3)
    assert patch["list"] == [2]


def test_paths():
    assert nested("a.b", 1) == {"a": {"b": 1}}
    assert lookup({"a": {"b": 0}}, "a.b", 9) == 0
    assert lookup({"a": None}, "a.b", 9) == 9
    assert lookup({"a": {"b": None}}, "a.b", 9) == 9


def test_quick_changes_are_shown_at_once_and_sent_together(settings, client, loop):
    settings.change({"expose": {"cpu": False}})
    settings.change({"interval_sec": 10})
    settings.change({"interval_sec": 15})
    assert settings.get("expose.cpu") is False
    assert settings.get("expose.gpu") is True
    assert client.saves == []
    assert [delay for delay, _ in loop.timers] == [SAVE_DELAY_MS]

    loop.fire()
    loop.finish()
    assert client.saves == [{"expose": {"cpu": False}, "interval_sec": 15}]


def test_a_change_during_a_save_is_sent_after_it(settings, client, loop):
    settings.change({"expose": {"cpu": False}})
    loop.fire()
    settings.change({"expose": {"cpu": True}})
    loop.fire()
    assert len(loop.work) == 1  # one save at a time
    assert settings.get("expose.cpu") is True
    loop.finish()
    assert client.saves == [{"expose": {"cpu": False}}, {"expose": {"cpu": True}}]
    assert client.settings["expose"]["cpu"] is True


def test_closing_sends_what_is_still_waiting(settings, client, loop):
    settings.change({"interval_sec": 60})
    settings.flush()
    loop.finish()
    loop.fire()  # the timer then has nothing left to send
    loop.finish()
    assert client.saves == [{"interval_sec": 60}]


def test_a_refused_change_goes_back_and_says_why(settings, client, loop, errors):
    client.error = ValueError("no")
    settings.change({"interval_sec": 60})
    loop.fire()
    loop.finish()
    assert [str(error) for error in errors] == ["no"]
    assert settings.get("interval_sec") == 5


def test_a_change_made_while_another_is_refused_is_still_sent(settings, client, loop):
    client.error = ValueError("no")
    settings.change({"interval_sec": 0})
    loop.fire()
    settings.change({"expose": {"cpu": False}})
    loop.step()
    client.error = None
    loop.finish()
    assert client.settings["expose"]["cpu"] is False
    assert settings.get("interval_sec") == 5


def test_a_form_shows_nothing_until_it_is_saved(settings, client, loop):
    outcome = []
    settings.save({"node_id": "x"}, lambda: outcome.append("saved"), outcome.append)
    assert settings.get("node_id") is None
    loop.finish()
    assert outcome == ["saved"]
    assert settings.get("node_id") == "x"

    client.error = ValueError("no")
    settings.save({"node_id": "y"}, lambda: outcome.append("saved"), outcome.append)
    loop.finish()
    assert str(outcome[-1]) == "no"
    assert settings.get("node_id") == "x"


def test_media_commands_follow_media_details_until_they_are_set():
    assert media_commands_allowed({"expose": {"media_control": True}})
    assert not media_commands_allowed({"expose": {"media_control": False}})
    unset = {"expose": {"media_control": True, "media_commands": None}}
    assert media_commands_allowed(unset)
    off = {"expose": {"media_control": True, "media_commands": False}}
    assert not media_commands_allowed(off)


def test_switching_media_details_on_does_not_allow_commands():
    off = {"expose": {"media_control": False}}
    patch = sensor_patch(off, "media_control", True)
    assert patch == {"expose": {"media_control": True, "media_commands": False}}
    chosen = {"expose": {"media_control": False, "media_commands": True}}
    assert sensor_patch(chosen, "media_control", True) == {
        "expose": {"media_control": True}
    }
    assert sensor_patch(off, "cpu", False) == {"expose": {"cpu": False}}


def test_a_media_permission_is_sent_with_all_the_others():
    patch = media_permission_patch({}, "next", False)["expose"]["media_permissions"]
    assert patch.pop("next") is False
    assert len(patch) == 6
    assert all(patch.values())
    saved = {"expose": {"media_permissions": {"stop": True}}}
    assert media_permissions(saved)["stop"] is True
    assert media_permissions(saved)["next"] is False
