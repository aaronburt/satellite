import pytest
from fakes import CONFIG, FakeClient, FakeService
from gi.repository import Gio
from ui import click, row, rows, spin, texts, until

from satellite_gnome.client import AgentError
from satellite_gnome.preferences import describe_certificate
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
    until(lambda: window.settings.loaded and window.status)
    yield window
    window.close()
    window.destroy()


@pytest.fixture
def preferences(window):
    window.open_preferences()
    return window.preferences


def saves(client):
    return [patch for (patch,) in client.called("save")]


def section(preferences, name):
    return preferences._pages[name]


def test_opening_changes_nothing(preferences, client):
    spin(800)  # longer than the wait before a save
    assert saves(client) == []


def test_switches_show_and_save_the_agents_settings(preferences, client):
    # The warning limit further down has the same name.
    cpu, _ = rows(section(preferences, "sensors"), "Processor")
    assert cpu.get_active()
    cpu.set_active(False)
    row(section(preferences, "controls"), "Lock the screen").set_active(False)
    until(lambda: saves(client))
    assert saves(client) == [{"expose": {"cpu": False, "remote_lock": False}}]


def test_a_refused_switch_flips_back(preferences, client):
    client.fail["save"] = AgentError("The settings file can't be written.")
    lock = row(section(preferences, "controls"), "Lock the screen")
    lock.set_active(False)
    until(lambda: lock.get_active())
    until(lambda: "The settings file can't be written." in texts(preferences))
    assert len(saves(client)) == 1


def test_unsupported_sensors_are_not_offered(preferences):
    # The stand-in computer can't tell whether a restart is needed.
    assert not rows(section(preferences, "sensors"), "Restart needed")
    assert rows(section(preferences, "sensors"), "Webcam in use")


def test_media_permissions_need_media_commands(preferences, client):
    controls = section(preferences, "controls")
    stop = row(controls, "Stop")
    assert stop.get_sensitive() and stop.get_active()
    stop.set_active(False)
    until(lambda: saves(client))
    sent = saves(client)[0]["expose"]["media_permissions"]
    assert sent["stop"] is False and sent["next"] is True
    row(controls, "Allow media commands").set_active(False)
    assert not stop.get_sensitive()


def test_the_interval(preferences, client):
    row(section(preferences, "reporting"), "Collect readings every").set_value(30)
    until(lambda: saves(client) == [{"interval_sec": 30}])


# Warning limits


def limit(preferences, title):
    return next(
        w
        for w in rows(section(preferences, "sensors"), title)
        if hasattr(w, "set_enable_expansion")
    )


def test_a_limit_is_saved_only_when_it_makes_sense(preferences, client):
    disk = limit(preferences, "Disk space used")
    assert disk.get_subtitle() == "Warning at 80%, critical at 95%"
    row(disk, "Warning, percent").set_value(97)
    assert "has to be above" in disk.get_subtitle()
    spin(700)
    assert saves(client) == []
    row(disk, "Critical, percent").set_value(99)
    until(lambda: saves(client))
    assert saves(client) == [
        {
            "sensor_thresholds": {
                "storage": {"enabled": True, "warning": 97, "critical": 99}
            }
        }
    ]


def test_a_battery_limit_counts_down(preferences, client):
    battery = limit(preferences, "Battery")
    battery.set_enable_expansion(True)
    until(lambda: saves(client))
    assert saves(client)[0]["sensor_thresholds"]["battery"] == {
        "enabled": True,
        "warning": 20,
        "critical": 10,
    }
    row(battery, "Critical, percent").set_value(50)
    assert "has to be below" in battery.get_subtitle()


# Connection forms


def form(preferences, title):
    return row(section(preferences, "reporting"), title)


def test_a_form_is_saved_only_with_apply(preferences, client):
    mqtt = form(preferences, "MQTT")
    broker = row(mqtt, "Broker address")
    assert broker.get_text() == "tcp://192.168.1.50:1883"
    broker.set_text(" tcp://10.0.0.2:1883 ")
    row(mqtt, "Password").set_text(" secret ")
    spin(700)
    assert saves(client) == []
    click(mqtt, "Apply")
    until(lambda: "Settings applied" in texts(preferences))
    sent = saves(client)[0]
    assert sent["mqtt"]["broker"] == "tcp://10.0.0.2:1883"
    assert sent["mqtt"]["password"] == " secret "  # spaces can belong to it
    assert sent["node_id"] == "workstation"
    assert row(mqtt, "Password").get_text() == ""


def test_a_refused_form_keeps_what_was_typed(preferences, client):
    client.fail["save"] = AgentError("That isn't a broker address.")
    mqtt = form(preferences, "MQTT")
    row(mqtt, "Broker address").set_text("nonsense")
    row(mqtt, "Password").set_text("secret")
    click(mqtt, "Apply")
    until(lambda: "That isn't a broker address." in texts(preferences))
    assert row(mqtt, "Broker address").get_text() == "nonsense"
    assert row(mqtt, "Password").get_text() == "secret"


def test_testing_uses_what_is_typed_and_saves_nothing(preferences, client):
    mqtt = form(preferences, "MQTT")
    row(mqtt, "Broker address").set_text("tcp://10.0.0.2:1883")
    click(mqtt, "Test connection")
    until(lambda: "It works" in texts(preferences))
    ((endpoint, sent),) = client.called("test_settings")
    assert endpoint == "test-connection"
    assert sent["broker"] == "tcp://10.0.0.2:1883"
    assert sent["client_id"] == "satellite-workstation"  # not on the form
    assert saves(client) == []


@pytest.mark.parametrize(
    ("path", "expected"),
    [
        ("/k/me.p12", {"pkcs12_file": "/k/me.p12", "client_cert_file": ""}),
        ("/k/me.PFX", {"pkcs12_file": "/k/me.PFX", "client_cert_file": ""}),
        ("/k/me.pem", {"pkcs12_file": "", "client_cert_file": "/k/me.pem"}),
        ("", {"pkcs12_file": "", "client_cert_file": ""}),
    ],
)
def test_the_certificate_kind_comes_from_its_name(preferences, path, expected):
    tls = form(preferences, "Client certificate")
    row(tls, "Certificate file (.p12 or .pem)").set_text(path)
    sent = tls.patch()["tls"]
    assert {key: sent[key] for key in expected} == expected


def test_certificate_check_results():
    info = {"subject": "CN=me", "not_after": "2027-03-04T12:00:00Z"}
    assert describe_certificate(info) == "CN=me can be used until 4 March 2027"
    assert "expired on 4 March" in describe_certificate(info | {"expired": True})
    assert describe_certificate({}) == "The certificate can be used"


# General


def test_start_at_login(preferences, service):
    login = row(section(preferences, "general"), "Start at login")
    until(login.get_sensitive)
    assert login.get_active()
    assert service.calls == []
    login.set_active(False)
    until(lambda: service.calls == [("set_enabled", False)])


def test_start_at_login_flips_back_when_systemd_refuses(preferences, service):
    def refuse(_):
        raise AgentError("Unit is masked.")

    service.set_enabled = refuse
    login = row(section(preferences, "general"), "Start at login")
    until(login.get_sensitive)
    login.set_active(False)
    until(login.get_active)
    until(lambda: "Unit is masked." in texts(preferences))


def test_start_at_login_needs_an_installed_service(window, service):
    service.current = "missing"
    window.open_preferences("general")
    login = row(window.preferences, "Start at login")
    until(lambda: "isn't installed" in login.get_subtitle())
    assert not login.get_sensitive()


def test_the_json_key_shows_only_while_the_endpoint_is_on(window, client):
    window.open_preferences("general")
    key = row(window.preferences, "JSON key")
    assert not key.get_visible()
    client.settings |= {"json_enabled": True, "api_key": "k1"}
    window.settings.reload()
    until(key.get_visible)
    assert key.get_subtitle() == "k1"


@pytest.mark.parametrize("port", ["70000", "-1", "http", "٣"])
def test_a_bad_port_is_not_sent(preferences, client, port):
    address = row(section(preferences, "general"), "Address")
    row(address, "Port (0 picks a free one)").set_text(port)
    click(address, "Apply")
    until(lambda: any("port has to be" in text for text in texts(preferences)))
    assert saves(client) == []


def test_a_port_is_sent_under_both_its_names(preferences, client):
    address = row(section(preferences, "general"), "Address")
    row(address, "Port (0 picks a free one)").set_text("8080")
    click(address, "Apply")
    until(lambda: saves(client))
    assert saves(client)[0] == {
        "bind_address": "127.0.0.1",
        "port": 8080,
        "webui_port": 8080,
    }


# Backup


def test_an_export_is_private(preferences, client, tmp_path):
    path = tmp_path / "x.satconfig"
    preferences._write_export(Gio.File.new_for_path(str(path)), "secret")
    until(lambda: "Settings exported" in texts(preferences))
    assert path.read_bytes() == b"{}"
    assert path.stat().st_mode & 0o077 == 0
    assert client.called("export_config") == [("secret",)]


def test_an_import_asks_first_and_then_fills_the_forms(preferences, client, tmp_path):
    path = tmp_path / "x.json"
    path.write_text('{"a": 1}')
    preferences._confirm_import(Gio.File.new_for_path(str(path)))
    assert client.called("import_config") == []

    client.settings = CONFIG | {"mqtt": {"broker": "tcp://imported:1883"}}
    preferences._read_import(Gio.File.new_for_path(str(path)), "secret", True)
    broker = row(form(preferences, "MQTT"), "Broker address")
    until(lambda: broker.get_text() == "tcp://imported:1883")
    assert client.called("import_config") == [('{"a": 1}', "secret", True)]


def test_a_wrong_passphrase_is_explained(preferences, client, tmp_path):
    client.fail["import_config"] = AgentError("The passphrase is wrong.")
    path = tmp_path / "x.json"
    path.write_text("{}")
    preferences._read_import(Gio.File.new_for_path(str(path)), "", True)
    until(lambda: "The passphrase is wrong." in texts(preferences))
