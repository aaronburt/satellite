"""The client against a small HTTP server on a real Unix socket."""

import json
import os
import socketserver
import threading
import time
from http.server import BaseHTTPRequestHandler

import pytest

from satellite_gnome.client import (
    AgentClient,
    AgentError,
    AgentUnavailable,
    LogStream,
    socket_path,
)


class Handler(BaseHTTPRequestHandler):
    def address_string(self):
        return "local"

    def log_message(self, *_):
        pass

    def answer(self):
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length)
        body = json.loads(raw) if raw else None
        self.server.requests.append((self.command, self.path, body))
        reply = self.server.replies[self.path]
        if callable(reply):
            reply(self)
            return
        status, payload = reply
        data = payload if isinstance(payload, bytes) else json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    do_GET = do_POST = answer


class Agent(socketserver.ThreadingUnixStreamServer):
    daemon_threads = True

    def __init__(self, path):
        super().__init__(path, Handler)
        self.path = path
        self.requests = []
        self.replies = {}


def serve(server):
    # A short poll lets shutdown return at once.
    threading.Thread(target=server.serve_forever, args=(0.01,), daemon=True).start()


@pytest.fixture
def agent(tmp_path):
    server = Agent(str(tmp_path / "agent.sock"))
    serve(server)
    yield server
    server.shutdown()
    server.server_close()


@pytest.fixture
def client(agent):
    return AgentClient(agent.path)


def wait_for(condition, seconds=5):
    deadline = time.monotonic() + seconds
    while not condition():
        assert time.monotonic() < deadline, "timed out"
        time.sleep(0.01)


def test_the_socket_is_in_the_users_runtime_folder():
    assert socket_path({"XDG_RUNTIME_DIR": "/run/x"}) == "/run/x/satellite/agent.sock"
    assert socket_path({}) == f"/run/user/{os.getuid()}/satellite/agent.sock"


def test_requests_reach_the_agent_as_it_expects_them(agent, client):
    agent.replies = {
        "/api/status": (200, {"sensors": []}),
        "/api/config": (200, {"success": True}),
        "/api/privacy/pause": (
            200,
            {"success": True, "privacy_pause": {"paused": True}},
        ),
        "/api/action": (200, {"success": True}),
        "/api/web-ui": (200, {"success": True, "url": "http://127.0.0.1:9/?token=t"}),
        "/api/config/export": (200, b"\x00raw"),
        "/api/config/import": (200, {"success": True}),
    }
    assert client.status() == {"sensors": []}
    client.save({"expose": {"cpu": False}})
    assert client.pause(300) == {"paused": True}
    client.action("lock")
    assert client.web_page() == "http://127.0.0.1:9/?token=t"
    assert client.export_config("secret") == b"\x00raw"
    client.import_config("{}", "secret", reset_node_id=False)
    assert agent.requests == [
        ("GET", "/api/status", None),
        ("POST", "/api/config", {"expose": {"cpu": False}}),
        ("POST", "/api/privacy/pause", {"duration_seconds": 300}),
        ("POST", "/api/action", {"action": "lock"}),
        ("POST", "/api/web-ui", {"enabled": True}),
        ("POST", "/api/config/export", {"passphrase": "secret"}),
        (
            "POST",
            "/api/config/import",
            {"content": "{}", "passphrase": "secret", "reset_node_id": False},
        ),
    ]


def test_a_refusal_carries_the_agents_reason(agent, client):
    agent.replies["/api/config"] = (400, {"success": False, "error": "Bad broker"})
    with pytest.raises(AgentError) as caught:
        client.save({})
    assert str(caught.value) == "Bad broker"
    assert caught.value.status == 400
    assert not isinstance(caught.value, AgentUnavailable)


@pytest.mark.parametrize(
    ("status", "body", "text"),
    [
        (404, b"404 page not found\n", "Update Satellite"),
        (405, b"Method not allowed\n", "Update Satellite"),
        (500, b"oops", "error (500)"),
        (500, b'["a list"]', "error (500)"),
        (200, b"<html>", "isn't valid"),
    ],
)
def test_other_failures_are_explained(agent, client, status, body, text):
    agent.replies["/api/privacy/pause"] = (status, body)
    with pytest.raises(AgentError, match=text.replace("(", r"\(").replace(")", r"\)")):
        client.pause(60)


def test_no_agent_is_told_apart_from_a_refusal(tmp_path):
    with pytest.raises(AgentUnavailable):
        AgentClient(str(tmp_path / "nothing.sock")).status()


def test_an_agent_that_hangs_up_counts_as_not_running(agent, client):
    agent.replies["/api/status"] = lambda handler: handler.connection.close()
    with pytest.raises(AgentUnavailable):
        client.status()


def test_an_update_found_on_linux_is_not_an_error(agent, client):
    # The agent answers 500 because it can't install the update it found.
    found = {"success": False, "error": "No installer", "available": True}
    agent.replies["/api/update/check"] = (500, found)
    assert client.check_updates()["available"] is True
    agent.replies["/api/update/check"] = (502, {"error": "GitHub is down"})
    with pytest.raises(AgentError, match="GitHub is down"):
        client.check_updates()


def test_a_failed_connection_test_is_an_error_with_its_hint(agent, client):
    agent.replies["/api/diagnostics/test"] = (
        200,
        {"success": False, "message": "Timed out.", "hint": "Check the port."},
    )
    with pytest.raises(AgentError, match=r"^Timed out\. Check the port\.$"):
        client.test_saved("mqtt")
    assert agent.requests[-1][2] == {"transport": "mqtt"}

    agent.replies["/api/test-connection"] = (200, {"success": False, "error": "No."})
    with pytest.raises(AgentError, match=r"^No\.$"):
        client.test_settings("test-connection", {"broker": "tcp://x"})
    agent.replies["/api/test-connection"] = (200, {"success": True})
    assert client.test_settings("test-connection", {})["success"]


def test_saves_wait_for_each_other(agent, client):
    active, most = 0, 0
    lock = threading.Lock()

    def slow(handler):
        nonlocal active, most
        with lock:
            active += 1
            most = max(most, active)
        time.sleep(0.05)
        with lock:
            active -= 1
        handler.send_response(200)
        handler.send_header("Content-Length", "2")
        handler.end_headers()
        handler.wfile.write(b"{}")

    agent.replies = {"/api/config": slow, "/api/config/import": slow}
    work = [
        threading.Thread(target=client.save, args=({},)),
        threading.Thread(target=client.import_config, args=("{}",)),
        threading.Thread(target=client.save, args=({},)),
    ]
    for thread in work:
        thread.start()
    for thread in work:
        thread.join()
    assert len(agent.requests) == 3
    assert most == 1


def stream(*chunks, hold=None):
    def reply(handler):
        handler.send_response(200)
        handler.send_header("Content-Type", "text/event-stream")
        handler.end_headers()
        for chunk in chunks:
            handler.wfile.write(chunk)
            handler.wfile.flush()
        if hold:
            hold.wait(10)

    return reply


def test_log_events_arrive_and_the_stream_reconnects(agent):
    # Each connection ends after one event, as when the agent restarts.
    agent.replies["/api/logs/stream"] = stream(
        b": keep-alive\n\n", b"data: not json\n\n", b'data: {"message": "hi"}\n\n'
    )
    events = []
    log = LogStream(agent.path, events.append, retry_seconds=0.01)
    wait_for(lambda: len(events) >= 2)
    log.stop()
    assert events[:2] == [{"message": "hi"}] * 2


def test_the_log_stream_waits_for_an_agent_that_starts_later(tmp_path):
    path = str(tmp_path / "late.sock")
    events = []
    log = LogStream(path, events.append, retry_seconds=0.01)
    time.sleep(0.05)
    server = Agent(path)
    server.replies["/api/logs/stream"] = stream(b'data: {"message": "up"}\n\n')
    serve(server)
    try:
        wait_for(lambda: events)
    finally:
        log.stop()
        server.shutdown()
        server.server_close()
    assert events[0] == {"message": "up"}


def test_stopping_ends_a_log_stream_that_is_waiting_for_events(agent):
    release = threading.Event()
    agent.replies["/api/logs/stream"] = stream(b'data: {"n": 1}\n\n', hold=release)
    events = []
    log = LogStream(agent.path, events.append)
    wait_for(lambda: events)
    started = time.monotonic()
    log.stop()
    assert time.monotonic() - started < 1
    assert not log._thread.is_alive()
    release.set()
