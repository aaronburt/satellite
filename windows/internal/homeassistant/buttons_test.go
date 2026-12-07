package homeassistant

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/gorilla/websocket"

	"satellite/internal/capabilities"
	"satellite/internal/config"
	"satellite/internal/testutil"
)

// fakeAdmin is the parts of Home Assistant that adding buttons talks to: the
// websocket API (device registry, services, template helpers) and the config
// flow REST API.
type fakeAdmin struct {
	t   *testing.T
	srv *httptest.Server

	token       string
	admin       bool   // a token whose user may create helpers
	deviceID    string // the device id sent at registration
	haDevice    string // Home Assistant's id of that device
	services    map[string]bool
	hideDevice  bool
	failCreates int // the nth creation (1-based) answers 500 when it is submitted; 0 means never

	mu       sync.Mutex
	titles   []string // helpers that exist
	created  []map[string]any
	flows    map[string]int // open flow id -> step
	deleted  []string
	flowSeq  int
	asked    []string // websocket request types
	restAuth []string
}

func newFakeAdmin(t *testing.T) *fakeAdmin {
	t.Helper()
	f := &fakeAdmin{t: t, token: "llat-admin", admin: true, deviceID: "desk", haDevice: "ha-device-1",
		services: map[string]bool{"mobile_app_desk_pc": true, "persistent_notification": true}, flows: map[string]int{}}
	f.srv = httptest.NewServer(http.HandlerFunc(f.serve))
	t.Cleanup(f.srv.Close)
	return f
}

func (f *fakeAdmin) serve(w http.ResponseWriter, r *http.Request) {
	switch {
	case r.URL.Path == "/api/websocket":
		f.websocket(w, r)
	case strings.HasPrefix(r.URL.Path, "/api/config/config_entries/flow"):
		f.flow(w, r)
	default:
		http.NotFound(w, r)
	}
}

func (f *fakeAdmin) websocket(w http.ResponseWriter, r *http.Request) {
	c, err := (&websocket.Upgrader{}).Upgrade(w, r, nil)
	if err != nil {
		return
	}
	defer c.Close()
	_ = c.WriteJSON(map[string]any{"type": "auth_required"})
	var auth map[string]any
	if c.ReadJSON(&auth) != nil {
		return
	}
	if auth["access_token"] != f.token {
		_ = c.WriteJSON(map[string]any{"type": "auth_invalid", "message": "Invalid access token or password"})
		return
	}
	_ = c.WriteJSON(map[string]any{"type": "auth_ok"})
	for {
		var req map[string]any
		if c.ReadJSON(&req) != nil {
			return
		}
		typ := fmt.Sprint(req["type"])
		f.mu.Lock()
		f.asked = append(f.asked, typ)
		f.mu.Unlock()
		reply := map[string]any{"id": req["id"], "type": "result", "success": true}
		// Home Assistant's registries and config entries are admin-only.
		if !f.admin && (typ == "config/device_registry/list" || typ == "config_entries/get") {
			reply["success"] = false
			reply["error"] = map[string]any{"code": "unauthorized", "message": "Unauthorized"}
			_ = c.WriteJSON(reply)
			continue
		}
		switch typ {
		case "config/device_registry/list":
			devices := []map[string]any{{"id": "other", "identifiers": [][]string{{"hue", "bridge"}}}}
			if !f.hideDevice {
				devices = append(devices, map[string]any{"id": f.haDevice, "identifiers": [][]string{{"mobile_app", f.deviceID}}})
			}
			reply["result"] = devices
		case "get_services":
			notify := map[string]any{}
			for name := range f.services {
				notify[name] = map[string]any{"name": name}
			}
			reply["result"] = map[string]any{"notify": notify, "light": map[string]any{"turn_on": map[string]any{}}}
		case "config_entries/get":
			f.mu.Lock()
			var entries []map[string]any
			for _, title := range f.titles {
				entries = append(entries, map[string]any{"title": title, "domain": "template"})
			}
			f.mu.Unlock()
			if req["domain"] != "template" {
				entries = nil
			}
			reply["result"] = entries
		default:
			reply["success"] = false
			reply["error"] = map[string]any{"code": "unknown_command"}
		}
		_ = c.WriteJSON(reply)
	}
}

func (f *fakeAdmin) flow(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.restAuth = append(f.restAuth, r.Header.Get("Authorization"))
	if r.Header.Get("Authorization") != "Bearer "+f.token || !f.admin {
		w.WriteHeader(http.StatusUnauthorized)
		return
	}
	raw, _ := io.ReadAll(r.Body)
	var body map[string]any
	_ = json.Unmarshal(raw, &body)
	id := strings.TrimPrefix(strings.TrimPrefix(r.URL.Path, "/api/config/config_entries/flow"), "/")
	reply := func(v map[string]any) { _ = json.NewEncoder(w).Encode(v) }

	switch {
	case r.Method == http.MethodPost && id == "":
		if body["handler"] != "template" {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		f.flowSeq++
		flowID := fmt.Sprintf("flow%d", f.flowSeq)
		f.flows[flowID] = 0
		reply(map[string]any{"type": "menu", "flow_id": flowID, "step_id": "user", "menu_options": []string{"sensor", "button"}})
	case r.Method == http.MethodPost:
		step, open := f.flows[id]
		if !open {
			w.WriteHeader(http.StatusNotFound)
			return
		}
		if step == 0 {
			if body["next_step_id"] != "button" {
				w.WriteHeader(http.StatusBadRequest)
				return
			}
			f.flows[id] = 1
			reply(map[string]any{"type": "form", "flow_id": id, "step_id": "button"})
			return
		}
		if f.failCreates > 0 && len(f.created)+1 == f.failCreates {
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		delete(f.flows, id)
		f.created = append(f.created, body)
		f.titles = append(f.titles, fmt.Sprint(body["name"]))
		reply(map[string]any{"type": "create_entry", "flow_id": id, "title": body["name"]})
	case r.Method == http.MethodDelete:
		delete(f.flows, id)
		f.deleted = append(f.deleted, id)
		reply(map[string]any{"message": "Flow aborted"})
	default:
		w.WriteHeader(http.StatusMethodNotAllowed)
	}
}

func (f *fakeAdmin) config(expose config.ExposeConfig) (config.HomeAssistantConfig, DeviceInfo, []Button) {
	ha := config.HomeAssistantConfig{Enabled: true, URL: f.srv.URL, AccessToken: f.token}
	caps := capabilities.PlatformCapabilities{MediaControl: true, RemoteLock: true, DisplayState: true}
	return ha, DeviceInfo{DeviceID: f.deviceID, DeviceName: "Desk PC"}, WantedButtons(expose, caps)
}

func (f *fakeAdmin) titlesNow() []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]string(nil), f.titles...)
}

func allCommands() config.ExposeConfig {
	return config.ExposeConfig{RemoteLock: true, DisplayState: true, MediaControl: true}
}

func TestSlugifyFollowsHomeAssistantsRule(t *testing.T) {
	for in, want := range map[string]string{
		"Desk PC":        "desk_pc",
		"Aaron's Laptop": "aarons_laptop",
		"Café-01":        "cafe_01",
		"  --X--  ":      "x",
		"DESKTOP-4F2G9":  "desktop_4f2g9",
		"Büro Rechner":   "buro_rechner",
		"a   b":          "a_b",
		"":               "",
	} {
		if got := slugify(in); got != want {
			t.Errorf("slugify(%q) = %q, want %q", in, got, want)
		}
	}
	if got := NotifyService("Desk PC"); got != "mobile_app_desk_pc" {
		t.Errorf("NotifyService = %q", got)
	}
}

func TestWantedButtonsFollowSwitchesAndSupport(t *testing.T) {
	caps := capabilities.PlatformCapabilities{MediaControl: true, RemoteLock: true, DisplayState: true}
	actionsOf := func(bs []Button) string {
		var a []string
		for _, b := range bs {
			a = append(a, b.Action)
		}
		return strings.Join(a, ",")
	}
	if got := actionsOf(WantedButtons(config.ExposeConfig{}, caps)); got != "" {
		t.Errorf("nothing switched on gave %q", got)
	}
	if got := actionsOf(WantedButtons(config.ExposeConfig{RemoteLock: true}, caps)); got != "lock" {
		t.Errorf("lock only gave %q", got)
	}
	if got := actionsOf(WantedButtons(config.ExposeConfig{DisplayState: true}, caps)); got != "display_sleep" {
		t.Errorf("display only gave %q", got)
	}
	media := actionsOf(WantedButtons(config.ExposeConfig{MediaControl: true}, caps))
	if media != "media_play_pause,media_next,media_prev,media_stop,volume_mute,volume_up,volume_down" {
		t.Errorf("media gave %q", media)
	}
	// A command the platform cannot do gets no button, however the switch is set.
	if got := actionsOf(WantedButtons(allCommands(), capabilities.PlatformCapabilities{MediaControl: true})); strings.Contains(got, "lock") || strings.Contains(got, "display_sleep") {
		t.Errorf("unsupported commands got buttons: %q", got)
	}
	// Media permissions apply: a muted-off permission means no mute button.
	perms := config.ExposeConfig{MediaControl: true, MediaPermissions: &config.MediaPermissions{PlayPause: true}}
	if got := actionsOf(WantedButtons(perms, caps)); got != "media_play_pause" {
		t.Errorf("per-command permissions gave %q", got)
	}
	// Every button's action is a command the listener accepts.
	for _, b := range allButtons {
		if got, ok := CommandFor(b.Action); !ok || got != b.Action {
			t.Errorf("button %q sends %q, which the command channel does not accept", b.Label, b.Action)
		}
	}
}

func TestAddCreatesButtonsOnTheComputersDevice(t *testing.T) {
	f := newFakeAdmin(t)
	ha, device, buttons := f.config(allCommands())
	res := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons)
	if !res.OK() || res.Created != len(buttons) || res.AlreadyThere != 0 {
		t.Fatalf("result = %+v", res)
	}
	if len(f.created) != 9 {
		t.Fatalf("created %d helpers, want 9", len(f.created))
	}
	byName := map[string]map[string]any{}
	for _, body := range f.created {
		byName[fmt.Sprint(body["name"])] = body
	}
	lock := byName["Desk PC Lock"]
	if lock == nil {
		t.Fatalf("no 'Desk PC Lock' helper in %v", f.titlesNow())
	}
	if lock["device_id"] != "ha-device-1" {
		t.Errorf("device_id = %v: the button must belong to the computer's device", lock["device_id"])
	}
	press, _ := lock["press"].([]any)
	if len(press) != 1 {
		t.Fatalf("press = %v", lock["press"])
	}
	step := press[0].(map[string]any)
	if step["action"] != "notify.mobile_app_desk_pc" || step["data"].(map[string]any)["message"] != "lock" {
		t.Errorf("press = %v", step)
	}
	if msg := byName["Desk PC Volume up"]["press"].([]any)[0].(map[string]any)["data"].(map[string]any)["message"]; msg != "volume_up" {
		t.Errorf("volume up sends %v", msg)
	}
	for _, auth := range f.restAuth {
		if auth != "Bearer llat-admin" {
			t.Errorf("a config flow call used %q", auth)
		}
	}
	if len(f.flows) != 0 || len(f.deleted) != 0 {
		t.Errorf("flows left open %v, deleted %v", f.flows, f.deleted)
	}
}

func TestAddIsSafeToRepeat(t *testing.T) {
	f := newFakeAdmin(t)
	ha, device, buttons := f.config(allCommands())
	first := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons)
	second := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons)
	if !first.OK() || !second.OK() || second.Created != 0 || second.AlreadyThere != 9 {
		t.Errorf("first %+v, second %+v", first, second)
	}
	if len(f.created) != 9 {
		t.Errorf("%d helpers exist after two runs", len(f.created))
	}
}

func TestAddOnlyCreatesWhatIsMissing(t *testing.T) {
	f := newFakeAdmin(t)
	f.titles = []string{"Desk PC Lock", "Somebody else's helper"}
	ha, device, buttons := f.config(config.ExposeConfig{RemoteLock: true, DisplayState: true})
	res := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons)
	if !res.OK() || res.Created != 1 || res.AlreadyThere != 1 {
		t.Fatalf("result = %+v", res)
	}
	if len(f.created) != 1 || f.created[0]["name"] != "Desk PC Sleep displays" {
		t.Errorf("created %v", f.created)
	}
}

func TestAddWithoutSwitchedOnCommandsOrSettingsDoesNothing(t *testing.T) {
	f := newFakeAdmin(t)
	ha, device, _ := f.config(allCommands())
	if res := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, nil); res.Code != ButtonsNoControls {
		t.Errorf("no buttons: %+v", res)
	}
	for name, mutate := range map[string]func(*config.HomeAssistantConfig){
		"disabled": func(c *config.HomeAssistantConfig) { c.Enabled = false },
		"no url":   func(c *config.HomeAssistantConfig) { c.URL = "" },
		"no token": func(c *config.HomeAssistantConfig) { c.AccessToken = "" },
	} {
		cfg := ha
		mutate(&cfg)
		if res := (&ButtonInstaller{}).Add(t.Context(), cfg, config.TLSConfig{}, device, []Button{allButtons[0]}); res.Code != ButtonsNotConfigured {
			t.Errorf("%s: %+v", name, res)
		}
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	if len(f.asked) != 0 || len(f.created) != 0 {
		t.Errorf("Home Assistant was contacted: %v %v", f.asked, f.created)
	}
}

func TestAddNeedsAnAdministrator(t *testing.T) {
	f := newFakeAdmin(t)
	f.admin = false
	ha, device, buttons := f.config(allCommands())
	res := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons)
	if res.Code != ButtonsNotAllowed || !strings.Contains(res.Message(), "administrator") {
		t.Errorf("websocket refusal: %+v / %s", res, res.Message())
	}

	// A token that may read the registries but not create helpers is refused by the config flow.
	g := newFakeAdmin(t)
	g.admin = true
	ha, device, buttons = g.config(allCommands())
	g.srv.Config.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/api/config/config_entries/flow") {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		g.serve(w, r)
	})
	if res := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons); res.Code != ButtonsNotAllowed || res.Created != 0 {
		t.Errorf("config flow refusal: %+v", res)
	}
}

func TestAddWithARefusedToken(t *testing.T) {
	f := newFakeAdmin(t)
	ha, device, buttons := f.config(allCommands())
	ha.AccessToken = "wrong"
	if res := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons); res.Code != ButtonsNotAllowed {
		t.Errorf("result = %+v", res)
	}
}

func TestAddReportsAMissingDeviceAndAMissingNotifyService(t *testing.T) {
	f := newFakeAdmin(t)
	f.hideDevice = true
	ha, device, buttons := f.config(allCommands())
	res := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons)
	if res.Code != ButtonsDeviceNotFound || !strings.Contains(res.Message(), "first report") {
		t.Errorf("result = %+v / %s", res, res.Message())
	}

	g := newFakeAdmin(t)
	g.services = map[string]bool{"mobile_app_somebody_elses_phone": true}
	ha, device, buttons = g.config(allCommands())
	res = (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons)
	if res.Code != ButtonsNotifyUnavailable || !strings.Contains(res.Message(), "notify.mobile_app_desk_pc") {
		t.Errorf("result = %+v / %s", res, res.Message())
	}
	if len(g.created) != 0 {
		t.Error("a button that cannot reach the computer must not be created")
	}
}

func TestAddStopsAtAFailureAndClosesTheFlow(t *testing.T) {
	f := newFakeAdmin(t)
	f.failCreates = 3 // the third helper's form is answered with an error
	ha, device, buttons := f.config(allCommands())
	res := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons)
	if res.Code != ButtonsFailed || res.Created != 2 || !strings.Contains(res.Detail, "500") {
		t.Fatalf("result = %+v", res)
	}
	if len(f.created) != 2 {
		t.Errorf("created %d", len(f.created))
	}
	if len(f.deleted) != 1 || len(f.flows) != 0 {
		t.Errorf("the failed flow must be closed: deleted %v, still open %v", f.deleted, f.flows)
	}
	if !strings.Contains(res.Message(), "2 were made first") {
		t.Errorf("message = %q", res.Message())
	}

	// Trying again finishes the job and does not duplicate what was made.
	f.failCreates = 0
	again := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons)
	if !again.OK() || again.AlreadyThere != 2 || again.Created != 7 || len(f.created) != 9 {
		t.Errorf("again = %+v, %d helpers", again, len(f.created))
	}
}

func TestAddWithAnUnreachableHomeAssistant(t *testing.T) {
	f := newFakeAdmin(t)
	ha, device, buttons := f.config(allCommands())
	f.srv.Close()
	res := (&ButtonInstaller{}).Add(t.Context(), ha, config.TLSConfig{}, device, buttons)
	if res.Code != ButtonsUnreachable || res.Detail == "" {
		t.Errorf("result = %+v", res)
	}
}

func TestAddGivesUpWhenHomeAssistantStopsAnswering(t *testing.T) {
	f := newFakeAdmin(t)
	ha, device, buttons := f.config(allCommands())
	f.srv.Config.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		c, err := (&websocket.Upgrader{}).Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer c.Close()
		_ = c.WriteJSON(map[string]any{"type": "auth_required"})
		_, _, _ = c.ReadMessage()
		_ = c.WriteJSON(map[string]any{"type": "auth_ok"})
		var req map[string]any
		_ = c.ReadJSON(&req) // never answers
		time.Sleep(time.Second)
	})
	ctx, cancel := contextWithTimeout(t, 300*time.Millisecond)
	defer cancel()
	start := time.Now()
	res := (&ButtonInstaller{}).Add(ctx, ha, config.TLSConfig{}, device, buttons)
	if res.Code != ButtonsUnreachable || time.Since(start) > 3*time.Second {
		t.Errorf("result = %+v after %v", res, time.Since(start))
	}
}

func TestAddUsesTheClientCertificate(t *testing.T) {
	ca := testutil.NewAuthority(t, "Home Assistant CA")
	certPEM, keyPEM, _, _ := ca.Issue(t, "localhost", true, time.Now().Add(time.Hour))
	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		t.Fatal(err)
	}
	clients := x509.NewCertPool()
	clients.AddCert(ca.Cert)

	f := newFakeAdmin(t)
	f.srv.Close()
	f.srv = httptest.NewUnstartedServer(http.HandlerFunc(f.serve))
	f.srv.Config.ErrorLog = log.New(io.Discard, "", 0)
	f.srv.TLS = &tls.Config{Certificates: []tls.Certificate{pair}, ClientCAs: clients, ClientAuth: tls.RequireAndVerifyClientCert}
	f.srv.StartTLS()
	t.Cleanup(f.srv.Close)

	dir := t.TempDir()
	write := func(name string, data []byte) string {
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, data, 0o600); err != nil {
			t.Fatal(err)
		}
		return p
	}
	clientCert, clientKey, _, _ := ca.Issue(t, "satellite-desktop", false, time.Now().Add(time.Hour))
	ha, device, buttons := f.config(config.ExposeConfig{RemoteLock: true})
	ha.URL = strings.Replace(f.srv.URL, "127.0.0.1", "localhost", 1)

	without := config.TLSConfig{CAFile: write("ca.pem", ca.PEM)}
	if res := (&ButtonInstaller{}).Add(t.Context(), ha, without, device, buttons); res.OK() || res.Code != ButtonsUnreachable {
		t.Fatalf("without a client certificate: %+v", res)
	}
	with := config.TLSConfig{CAFile: without.CAFile, ClientCertFile: write("c.pem", clientCert), ClientKeyFile: write("c.key", clientKey)}
	if res := (&ButtonInstaller{}).Add(t.Context(), ha, with, device, buttons); !res.OK() || res.Created != 1 {
		t.Fatalf("with a client certificate: %+v", res)
	}
}

func TestButtonsResultMessages(t *testing.T) {
	cases := map[ButtonsResult]string{
		{Code: ButtonsDone, Created: 9}:                                 "Added 9 buttons",
		{Code: ButtonsDone, AlreadyThere: 9}:                            "already in Home Assistant",
		{Code: ButtonsDone, Created: 2, AlreadyThere: 7}:                "7 were already there",
		{Code: ButtonsNoControls}:                                       "Switch on a command",
		{Code: ButtonsNotConfigured}:                                    "Save the Home Assistant URL",
		{Code: ButtonsNotAllowed}:                                       "administrator",
		{Code: ButtonsDeviceNotFound}:                                   "first report",
		{Code: ButtonsUnreachable, Detail: "no route"}:                  "no route",
		{Code: ButtonsRefused, Detail: "asking: not_found"}:             "not_found",
		{Code: ButtonsFailed, Created: 1, Detail: "HTTP 500"}:           "HTTP 500",
		{Code: ButtonsNotifyUnavailable, Detail: "notify.mobile_app_x"}: "notify.mobile_app_x",
	}
	for res, want := range cases {
		if got := res.Message(); !strings.Contains(got, want) {
			t.Errorf("%+v: %q does not mention %q", res, got, want)
		}
	}
}

func TestReporterAddsButtonsFromItsOwnSettings(t *testing.T) {
	f := newFakeAdmin(t)
	cfg := config.DefaultConfig()
	cfg.HomeAssistant = config.HomeAssistantConfig{Enabled: true, URL: f.srv.URL, AccessToken: f.token}
	cfg.Expose = config.ExposeConfig{RemoteLock: true}
	cfg.NodeID = f.deviceID
	r := NewReporter(func() config.Config { return cfg }, capabilities.PlatformCapabilities{RemoteLock: true}, nil)
	defer r.Close()
	r.Device = func(config.Config) DeviceInfo { return DeviceInfo{DeviceID: f.deviceID, DeviceName: "Desk PC"} }

	res := r.AddButtons(t.Context())
	if !res.OK() || res.Created != 1 || len(f.created) != 1 || f.created[0]["name"] != "Desk PC Lock" {
		t.Errorf("result = %+v, created %v", res, f.created)
	}
}

func contextWithTimeout(t *testing.T, d time.Duration) (context.Context, context.CancelFunc) {
	t.Helper()
	return context.WithTimeout(t.Context(), d)
}
