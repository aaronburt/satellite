"""Starts the agent and controls whether it starts at login, through systemd."""

import subprocess

UNIT = "satellite.service"


class ServiceError(Exception):
    pass


def _systemctl(*args):
    try:
        return subprocess.run(
            ["systemctl", "--user", *args],
            capture_output=True,
            text=True,
            timeout=15,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired) as error:
        raise ServiceError("Couldn't reach systemd on this computer.") from error


class Service:
    def __init__(self, systemctl=_systemctl):
        self._systemctl = systemctl

    def state(self):
        """Returns enabled, disabled, or missing when the service isn't installed."""
        try:
            answer = self._systemctl("is-enabled", UNIT).stdout.strip()
        except ServiceError:
            return "missing"
        if answer in ("enabled", "enabled-runtime", "linked", "linked-runtime"):
            return "enabled" if answer.startswith("enabled") else "disabled"
        return "disabled" if answer == "disabled" else "missing"

    def start(self):
        self._do("start", UNIT)

    def set_enabled(self, enabled):
        """Only changes what happens at login. The running agent carries on."""
        self._do("enable" if enabled else "disable", UNIT)

    def _do(self, *args):
        result = self._systemctl(*args)
        if result.returncode != 0:
            reason = result.stderr.strip().splitlines()
            raise ServiceError(reason[-1] if reason else "systemd refused the change.")
