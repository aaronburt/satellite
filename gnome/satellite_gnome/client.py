"""Talks to the agent over its Unix socket. Standard library only, no GTK.

The socket belongs to the signed-in user, so there is no address, port or token
to configure. The endpoints are described in docs/http-api.md.
"""

import http.client
import json
import os
import socket
import threading

DEFAULT_TIMEOUT = 15
# Connection tests wait for the other server, which the agent limits to 20-45 s.
TEST_TIMEOUT = 60
# The agent sends a keep-alive line every 25 s on an idle log stream.
STREAM_TIMEOUT = 60


class AgentError(Exception):
    """The agent answered, but refused or failed. The message is for the person."""

    def __init__(self, message, status=0, body=None):
        super().__init__(message)
        self.status = status
        self.body = body


class AgentUnavailable(AgentError):
    """No agent answers on the socket."""


def socket_path(environ=os.environ):
    runtime = environ.get("XDG_RUNTIME_DIR") or f"/run/user/{os.getuid()}"
    return os.path.join(runtime, "satellite", "agent.sock")


class _UnixConnection(http.client.HTTPConnection):
    def __init__(self, path, timeout):
        super().__init__("localhost", timeout=timeout)
        self._path = path

    def connect(self):
        self.sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.sock.settimeout(self.timeout)
        self.sock.connect(self._path)


class AgentClient:
    """One request per connection, so calls are safe from any thread."""

    def __init__(self, path=None):
        self.path = path or socket_path()
        # The agent lays each save over the settings it has, so two at once could
        # undo each other.
        self._saving = threading.Lock()

    # Reading

    def status(self):
        return self._json("GET", "/api/status")

    def config(self):
        return self._json("GET", "/api/config")

    def capabilities(self):
        return self._json("GET", "/api/capabilities")

    # Changing

    def save(self, patch):
        """Saves only the settings in patch; the agent keeps the rest."""
        with self._saving:
            return self._json("POST", "/api/config", patch)

    def pause(self, seconds):
        """Pauses the sensitive sensors; 0 resumes. Returns the pause state."""
        body = {"duration_seconds": seconds}
        return self._json("POST", "/api/privacy/pause", body)["privacy_pause"]

    def action(self, name):
        return self._json("POST", "/api/action", {"action": name})

    def web_page(self):
        """Switches the browser page on and returns its private address."""
        return self._json("POST", "/api/web-ui", {"enabled": True})["url"]

    def export_config(self, passphrase=""):
        return self._send("POST", "/api/config/export", {"passphrase": passphrase})

    def import_config(self, content, passphrase="", reset_node_id=True):
        body = {
            "content": content,
            "passphrase": passphrase,
            "reset_node_id": reset_node_id,
        }
        with self._saving:
            return self._json("POST", "/api/config/import", body)

    def check_updates(self):
        try:
            return self._json("POST", "/api/update/check", timeout=TEST_TIMEOUT)
        except AgentError as error:
            # On Linux the agent reports an error once it finds an update, because
            # it cannot install one. The reply still says which version it found.
            if isinstance(error.body, dict) and error.body.get("available"):
                return error.body
            raise

    # Testing. Each returns the reply, or raises AgentError with the reason.

    def test_saved(self, transport):
        """Tests the saved mqtt, home_assistant or telemetry_webhook connection."""
        reply = self._json(
            "POST", "/api/diagnostics/test", {"transport": transport}, TEST_TIMEOUT
        )
        if not reply.get("success"):
            parts = [reply.get("message"), reply.get("hint")]
            raise AgentError(" ".join(p for p in parts if p) or "The test failed.")
        return reply

    def test_settings(self, endpoint, settings):
        """Tests settings that are not saved yet, such as a new broker address."""
        return self._succeed(f"/api/{endpoint}", settings)

    def _succeed(self, path, body):
        reply = self._json("POST", path, body, TEST_TIMEOUT)
        if not reply.get("success"):
            raise AgentError(reply.get("error") or "The test failed.")
        return reply

    # Plumbing

    def _json(self, method, path, body=None, timeout=DEFAULT_TIMEOUT):
        raw = self._send(method, path, body, timeout)
        try:
            return json.loads(raw)
        except ValueError as error:
            raise AgentError("The agent sent a reply that isn't valid.") from error

    def _send(self, method, path, body=None, timeout=DEFAULT_TIMEOUT):
        connection = _UnixConnection(self.path, timeout)
        try:
            payload = None if body is None else json.dumps(body)
            headers = {"Content-Type": "application/json"} if payload else {}
            connection.request(method, path, payload, headers)
            response = connection.getresponse()
            raw = response.read()
        except TimeoutError as error:
            raise AgentError("The agent took too long to answer.") from error
        except (OSError, http.client.HTTPException) as error:
            raise AgentUnavailable("The agent isn't running.") from error
        finally:
            connection.close()
        if response.status >= 400:
            raise _refusal(response.status, raw)
        return raw

    def stream_logs(self, on_event):
        """Starts following the log. Returns a LogStream to stop it with."""
        return LogStream(self.path, on_event)


def _refusal(status, raw):
    try:
        body = json.loads(raw)
    except ValueError:
        body = None
    message = body.get("error") if isinstance(body, dict) else None
    if not message:
        message = (
            "This version of the agent can't do that. Update Satellite and try again."
            if status in (404, 405)
            else f"The agent answered with an error ({status})."
        )
    return AgentError(message, status, body)


class LogStream:
    """Follows the agent's log on its own thread and reconnects when it drops.

    on_event is called on that thread with each event as a dict.
    """

    def __init__(self, path, on_event, retry_seconds=3):
        self._path = path
        self._on_event = on_event
        self._retry_seconds = retry_seconds
        self._stopped = threading.Event()
        self._lock = threading.Lock()
        self._socket = None
        self._thread = threading.Thread(target=self._run, daemon=True)
        self._thread.start()

    def stop(self):
        self._stopped.set()
        with self._lock:
            if self._socket:
                try:
                    self._socket.shutdown(socket.SHUT_RDWR)  # wakes a blocked read
                except OSError:
                    pass
        self._thread.join(timeout=2)

    def _run(self):
        while not self._stopped.is_set():
            try:
                self._follow()
            except (OSError, http.client.HTTPException):
                pass
            self._stopped.wait(self._retry_seconds)

    def _follow(self):
        connection = _UnixConnection(self._path, STREAM_TIMEOUT)
        try:
            connection.connect()
            # The connection may let go of its socket once the reply has begun.
            with self._lock:
                self._socket = connection.sock
            connection.request("GET", "/api/logs/stream")
            response = connection.getresponse()
            if response.status != 200:
                return
            while not self._stopped.is_set():
                line = response.readline()
                if not line:
                    return
                if line.startswith(b"data: "):
                    try:
                        event = json.loads(line[len(b"data: ") :])
                    except ValueError:
                        continue
                    self._on_event(event)
        finally:
            with self._lock:
                self._socket = None
            connection.close()
