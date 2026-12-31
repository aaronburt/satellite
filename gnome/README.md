# Satellite for GNOME

A native window for the Satellite agent on Linux, made with GTK 4 and libadwaita. It
shows live readings, chooses what is shared, pauses the sensitive sensors, tests the
connections and follows the log.

The [agent](../windows/README.md) does the reporting. It runs in the background with or
without this window, and its web page still works.

> **Not released yet.** Release downloads don't include this app. Install it from
> source, as below.

## Requirements

- The Satellite agent from the same checkout, or a release that has the
  [local API](../docs/http-api.md#the-local-socket-on-linux)
- GTK 4.14 and libadwaita 1.5 or newer (GNOME 46, Ubuntu 24.04, Fedora 40)
- Python 3.11 or newer with PyGObject

On Ubuntu and Debian: `sudo apt install gir1.2-adw-1 python3-gi meson`.
On Fedora: `sudo dnf install libadwaita python3-gobject meson`.

## Install

First install the agent as a
[systemd user service](../windows/README.md#2-run). Then, from `gnome/`:

```sh
meson setup build --prefix "$HOME/.local"
meson install -C build
```

Satellite is then in the app grid. If `python3` isn't the Python that has PyGObject,
add `-Dpython=/usr/bin/python3` to the first command.

To remove it, delete `~/.local/bin/satellite-gnome`, `~/.local/share/satellite-gnome`
and the files called `io.github.aaronburt.Satellite` in `~/.local/share/applications`,
`~/.local/share/metainfo` and `~/.local/share/icons/hicolor/scalable/apps`.

## How it talks to the agent

The agent listens on a Unix socket, `$XDG_RUNTIME_DIR/satellite/agent.sock`, that only
your own user can open. There is no port, address or token to set up. The app uses the
same endpoints as the web page; see the [HTTP API](../docs/http-api.md).

"Start at login" and the Start button use `systemctl --user` on `satellite.service`.

## Good to know

- Switches and numbers apply at once. Connection details apply with **Apply**.
- Readings that the Linux agent can't take are left out: foreground app, window title,
  fullscreen and display state.
- The log shows events from the moment the window opens.
- One-tap Home Assistant buttons, the device summary entity and the log webhook's
  minimum level are only on the web page. **Open in browser** in the menu goes there.

## Development

Run it from the source folder, without installing:

```sh
python3 -m satellite_gnome
```

Set `XDG_RUNTIME_DIR` to the same folder for the agent and the app to use an agent
other than your own.

| File | What it does |
| --- | --- |
| `client.py` | Requests to the agent over the socket |
| `settings.py` | The saved settings and the changes on their way |
| `model.py` | Turns the agent's replies into what the window shows |
| `service.py` | `systemctl --user` |
| `window.py`, `preferences.py`, `pages/` | The interface |

The first four don't use GTK. Slow work goes through `tasks.run`, which brings the
result back to the main thread.

The tests need `pytest`, a display and, for the tests against the real agent, a built
agent:

```sh
(cd ../windows && go build -o /tmp/satellite .)
SATELLITE_AGENT=/tmp/satellite xvfb-run -a dbus-run-session python3 -m pytest
ruff check . && ruff format --check .
```

Without `SATELLITE_AGENT` the tests in `test_agent.py` are skipped. CI runs them all.
