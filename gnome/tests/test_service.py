from types import SimpleNamespace

import pytest

from satellite_gnome import service
from satellite_gnome.service import UNIT, Service, ServiceError


class Systemctl:
    def __init__(self, stdout="", stderr="", returncode=0):
        self.calls = []
        self.result = SimpleNamespace(
            stdout=stdout, stderr=stderr, returncode=returncode
        )

    def __call__(self, *args):
        self.calls.append(args)
        return self.result


@pytest.mark.parametrize(
    ("answer", "state"),
    [
        ("enabled\n", "enabled"),
        ("enabled-runtime\n", "enabled"),
        ("disabled\n", "disabled"),
        ("linked\n", "disabled"),
        ("masked\n", "missing"),
        ("not-found\n", "missing"),
        ("", "missing"),
    ],
)
def test_state(answer, state):
    assert Service(Systemctl(answer)).state() == state


def test_start_at_login_leaves_the_running_agent_alone():
    systemctl = Systemctl()
    Service(systemctl).set_enabled(True)
    Service(systemctl).set_enabled(False)
    Service(systemctl).start()
    # Neither uses --now, which would also start or stop it.
    assert systemctl.calls == [("enable", UNIT), ("disable", UNIT), ("start", UNIT)]


def test_a_refusal_gives_systemds_reason():
    refused = Systemctl(stderr="Warning: x\nUnit is masked.\n", returncode=1)
    with pytest.raises(ServiceError, match=r"^Unit is masked\.$"):
        Service(refused).start()
    with pytest.raises(ServiceError, match="refused"):
        Service(Systemctl(returncode=1)).start()


def test_a_computer_without_systemd(monkeypatch):
    monkeypatch.setenv("PATH", "/nowhere")
    assert Service().state() == "missing"
    with pytest.raises(ServiceError, match="systemd"):
        Service().start()


def test_it_asks_for_the_users_own_service(monkeypatch):
    seen = []

    def run(command, **_):
        seen.append(command)
        return SimpleNamespace(stdout="enabled\n")

    monkeypatch.setattr(service.subprocess, "run", run)
    Service().state()
    assert seen == [["systemctl", "--user", "is-enabled", UNIT]]
