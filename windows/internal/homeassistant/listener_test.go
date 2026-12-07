package homeassistant

import (
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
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

	"satellite/internal/config"
	"satellite/internal/diagnostics"
	"satellite/internal/testutil"
)

// fakePush is Home Assistant's websocket API as far as the local push channel
// goes: it greets, checks the token, accepts mobile_app/push_notification_channel
// for a known webhook id, delivers notifications with a confirm id, and records
// what the agent says back.
type fakePush struct {
	t      *testing.T
	srv    *httptest.Server
	token  string
	hookID string

	mu         sync.Mutex
	conns      []*websocket.Conn
	connects   int
	subscribed int
	confirms   []string
	subscribe  func() map[string]any // optional: the reply to the subscription
}

func newFakePush(t *testing.T) *fakePush {
	t.Helper()
	f := &fakePush{t: t, token: "llat-secret", hookID: "hook-1"}
	f.srv = httptest.NewUnstartedServer(http.HandlerFunc(f.serve))
	f.srv.Config.ErrorLog = log.New(io.Discard, "", 0)
	f.srv.Start()
	t.Cleanup(f.srv.Close)
	return f
}

func (f *fakePush) url() string { return f.srv.URL }

func (f *fakePush) serve(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/api/websocket" {
		http.NotFound(w, r)
		return
	}
	up := websocket.Upgrader{}
	c, err := up.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	f.mu.Lock()
	f.connects++
	f.conns = append(f.conns, c)
	f.mu.Unlock()
	defer c.Close()

	send := func(v any) bool { return c.WriteJSON(v) == nil }
	if !send(map[string]any{"type": "auth_required", "ha_version": "2025.1.0"}) {
		return
	}
	var auth struct {
		Type  string `json:"type"`
		Token string `json:"access_token"`
	}
	if c.ReadJSON(&auth) != nil {
		return
	}
	if auth.Type != "auth" || auth.Token != f.token {
		send(map[string]any{"type": "auth_invalid", "message": "Invalid access token or password"})
		return
	}
	send(map[string]any{"type": "auth_ok", "ha_version": "2025.1.0"})

	var sub map[string]any
	if c.ReadJSON(&sub) != nil {
		return
	}
	ok := sub["type"] == "mobile_app/push_notification_channel" && sub["webhook_id"] == f.hookID
	reply := map[string]any{"id": sub["id"], "type": "result", "success": ok, "result": nil}
	if !ok {
		reply["error"] = map[string]any{"code": "not_found", "message": "Webhook not found"}
	}
	if f.subscribe != nil {
		reply = f.subscribe()
		reply["id"] = sub["id"]
	}
	if !send(reply) || reply["success"] != true {
		return
	}
	f.mu.Lock()
	f.subscribed++
	f.mu.Unlock()
	for {
		var in map[string]any
		if c.ReadJSON(&in) != nil {
			return
		}
		if in["type"] == "mobile_app/push_notification_confirm" && in["webhook_id"] == f.hookID {
			f.mu.Lock()
			f.confirms = append(f.confirms, fmt.Sprint(in["confirm_id"]))
			f.mu.Unlock()
		}
	}
}

// push sends a notification to every subscribed connection, as notify.mobile_app_<name> does.
func (f *fakePush) push(message, confirmID string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	for _, c := range f.conns {
		_ = c.WriteJSON(map[string]any{"id": subscriptionID, "type": "event", "event": map[string]any{"message": message, "hass_confirm_id": confirmID}})
	}
}

func (f *fakePush) drop() {
	f.mu.Lock()
	defer f.mu.Unlock()
	for _, c := range f.conns {
		_ = c.Close()
	}
	f.conns = nil
}

func (f *fakePush) counts() (connects, subscribed int) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.connects, f.subscribed
}

func (f *fakePush) confirmed() []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]string(nil), f.confirms...)
}

// pushRig is a Listener wired to a fake Home Assistant, with settings the test can change.
type pushRig struct {
	t   *testing.T
	ha  *fakePush
	l   *Listener
	mu  sync.Mutex
	cfg config.Config
	reg *Registration
	ran []string
	err error // what Execute returns
}

func startPushRig(t *testing.T, ha *fakePush, mutate func(*config.Config)) *pushRig {
	t.Helper()
	oldWatch, oldBackoff := watchInterval, backoffFor
	watchInterval = 20 * time.Millisecond
	backoffFor = func(failures int) time.Duration {
		if failures >= 100 {
			return time.Hour // refused for good: only a settings change helps
		}
		return 10 * time.Millisecond
	}
	t.Cleanup(func() { watchInterval, backoffFor = oldWatch, oldBackoff })

	cfg := config.DefaultConfig()
	cfg.HomeAssistant = config.HomeAssistantConfig{Enabled: true, URL: ha.url(), AccessToken: ha.token}
	cfg.Expose = config.ExposeConfig{RemoteLock: true, DisplayState: true, MediaControl: true}
	if mutate != nil {
		mutate(&cfg)
	}
	r := &pushRig{t: t, ha: ha, cfg: cfg, reg: &Registration{WebhookID: ha.hookID}}
	r.l = NewListener(
		func() config.Config { r.mu.Lock(); defer r.mu.Unlock(); return r.cfg },
		func(config.Config) (Registration, bool) {
			r.mu.Lock()
			defer r.mu.Unlock()
			if r.reg == nil {
				return Registration{}, false
			}
			return *r.reg, true
		},
		func(action string) error {
			r.mu.Lock()
			defer r.mu.Unlock()
			r.ran = append(r.ran, action)
			return r.err
		})
	t.Cleanup(r.l.Close)
	return r
}

func (r *pushRig) set(f func(*config.Config)) {
	r.mu.Lock()
	defer r.mu.Unlock()
	f(&r.cfg)
}

func (r *pushRig) commands() []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	return append([]string(nil), r.ran...)
}

func eventually(t *testing.T, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", what)
}

func (r *pushRig) waitSubscribed(n int) {
	r.t.Helper()
	eventually(r.t, fmt.Sprintf("%d subscription(s)", n), func() bool { _, s := r.ha.counts(); return s >= n })
}

func TestListenerRunsCommandsThatAreSwitchedOn(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, nil)
	r.waitSubscribed(1)

	ha.push("lock", "c1")
	ha.push("Dinner is ready", "c2")
	ha.push("media_next", "c3")
	eventually(t, "both commands", func() bool { return len(r.commands()) == 2 })
	eventually(t, "every push confirmed", func() bool { return len(ha.confirmed()) == 3 })

	if got, want := r.commands(), []string{"lock", "media_next"}; strings.Join(got, ",") != strings.Join(want, ",") {
		t.Errorf("ran %v, want %v, in order", got, want)
	}
	if got := strings.Join(ha.confirmed(), ","); got != "c1,c2,c3" {
		t.Errorf("confirmed %q: Home Assistant must hear about every push, commands or not", got)
	}
	eventually(t, "connected status", func() bool { return r.l.Diagnostics().Status == "connected" })
}

func TestListenerRefusesCommandsThatAreSwitchedOff(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, func(c *config.Config) {
		c.Expose = config.ExposeConfig{DisplayState: true} // only display sleep
	})
	r.waitSubscribed(1)

	ha.push("lock", "c1")
	ha.push("media_stop", "c2")
	ha.push("display_sleep", "c3")
	eventually(t, "display sleep", func() bool { return len(r.commands()) == 1 })
	eventually(t, "all confirmed", func() bool { return len(ha.confirmed()) == 3 })
	time.Sleep(50 * time.Millisecond) // a refused command must not trickle in late
	if got := r.commands(); len(got) != 1 || got[0] != "display_sleep" {
		t.Errorf("ran %v, want only display_sleep", got)
	}
}

func TestListenerChecksTheSwitchesWhenTheCommandArrives(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, nil)
	r.waitSubscribed(1)

	// Lock is switched off after the connection was made, and the media switch stays on so the channel stays open.
	r.set(func(c *config.Config) { c.Expose.RemoteLock = false })
	ha.push("lock", "c1")
	eventually(t, "confirmation", func() bool { return len(ha.confirmed()) == 1 })
	time.Sleep(50 * time.Millisecond)
	if got := r.commands(); len(got) != 0 {
		t.Errorf("ran %v after lock was switched off", got)
	}
}

func TestListenerAnswersWhenTheActionFails(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, nil)
	r.err = errors.New("cooldown")
	r.waitSubscribed(1)
	ha.push("lock", "c1")
	ha.push("volume_up", "c2")
	eventually(t, "both attempted", func() bool { return len(r.commands()) == 2 })
	if _, s := ha.counts(); s != 1 {
		t.Error("a failing action must not drop the connection")
	}
}

func TestListenerReconnectsAfterTheConnectionDrops(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, nil)
	r.waitSubscribed(1)
	ha.drop()
	r.waitSubscribed(2)
	ha.push("media_play_pause", "c1")
	eventually(t, "command after reconnecting", func() bool { return len(r.commands()) == 1 })
	eventually(t, "the reconnect to be counted", func() bool { return r.l.Diagnostics().Reconnects >= 1 })
}

func TestListenerWaitsForARegistrationAndForACommandToBeSwitchedOn(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, func(c *config.Config) { c.Expose = config.ExposeConfig{CPU: true} })
	time.Sleep(100 * time.Millisecond)
	if c, _ := ha.counts(); c != 0 {
		t.Fatalf("connected although no command is switched on")
	}
	if got := r.l.Diagnostics().Status; got != "disabled" {
		t.Errorf("status = %q, want disabled", got)
	}

	r.mu.Lock()
	r.reg = nil
	r.mu.Unlock()
	r.set(func(c *config.Config) { c.Expose.RemoteLock = true })
	time.Sleep(100 * time.Millisecond)
	if c, _ := ha.counts(); c != 0 {
		t.Fatalf("connected before this computer is registered")
	}
	if got := r.l.Diagnostics().Status; got != "waiting" {
		t.Errorf("status = %q, want waiting", got)
	}

	r.mu.Lock()
	r.reg = &Registration{WebhookID: ha.hookID}
	r.mu.Unlock()
	r.waitSubscribed(1)
}

func TestListenerStaysOffWhenHomeAssistantIsOffOrHasNoToken(t *testing.T) {
	for name, mutate := range map[string]func(*config.Config){
		"disabled": func(c *config.Config) { c.HomeAssistant.Enabled = false },
		"no url":   func(c *config.Config) { c.HomeAssistant.URL = "" },
		"no token": func(c *config.Config) { c.HomeAssistant.AccessToken = "  " },
	} {
		t.Run(name, func(t *testing.T) {
			ha := newFakePush(t)
			startPushRig(t, ha, mutate)
			time.Sleep(100 * time.Millisecond)
			if c, _ := ha.counts(); c != 0 {
				t.Errorf("connected %d times", c)
			}
		})
	}
}

func TestListenerDoesNotRetryARefusedTokenUntilSettingsChange(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, func(c *config.Config) { c.HomeAssistant.AccessToken = "wrong" })
	eventually(t, "the first attempt", func() bool { c, _ := ha.counts(); return c == 1 })
	time.Sleep(200 * time.Millisecond)
	if c, _ := ha.counts(); c != 1 {
		t.Fatalf("%d connections: a refused token must not be retried in a loop", c)
	}
	d := r.l.Diagnostics()
	if d.Status != "failed" || d.CurrentError == nil || d.CurrentError.Code != "authorization" {
		t.Errorf("diagnostics = %+v", d)
	}

	r.set(func(c *config.Config) { c.HomeAssistant.AccessToken = ha.token })
	r.waitSubscribed(1)
	// The fake counts the subscription a moment before the agent has read the reply.
	eventually(t, "a healthy status after fixing the token", func() bool {
		d := r.l.Diagnostics()
		return d.Status == "connected" && d.CurrentError == nil
	})
}

func TestListenerDoesNotRetryAGoneRegistration(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, nil)
	r.mu.Lock()
	r.reg = &Registration{WebhookID: "removed-in-home-assistant"}
	r.mu.Unlock()
	eventually(t, "the first attempt", func() bool { c, _ := ha.counts(); return c >= 1 })
	time.Sleep(200 * time.Millisecond)
	if c, _ := ha.counts(); c != 1 {
		t.Fatalf("%d connections: a refused subscription must not be retried in a loop", c)
	}
	if d := r.l.Diagnostics(); d.CurrentError == nil || d.CurrentError.Code != "rejected" {
		t.Errorf("diagnostics = %+v", d)
	}
	// A new registration (after the agent registers again) is picked up without a restart.
	r.mu.Lock()
	r.reg = &Registration{WebhookID: ha.hookID}
	r.mu.Unlock()
	r.waitSubscribed(1)
}

func TestListenerReconnectsWhenTheSettingsChange(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, nil)
	r.waitSubscribed(1)
	other := newFakePush(t)
	r.set(func(c *config.Config) { c.HomeAssistant.URL = other.url(); c.HomeAssistant.AccessToken = other.token })
	other.hookID = ha.hookID
	eventually(t, "the new instance", func() bool { _, s := other.counts(); return s == 1 })

	other.push("lock", "c1")
	eventually(t, "a command from the new instance", func() bool { return len(r.commands()) == 1 })
}

func TestListenerCloseStopsEverything(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, nil)
	r.waitSubscribed(1)
	done := make(chan struct{})
	go func() { r.l.Close(); close(done) }()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("Close did not return")
	}
	connects, _ := ha.counts()
	time.Sleep(100 * time.Millisecond)
	if c, _ := ha.counts(); c != connects {
		t.Error("the listener reconnected after Close")
	}
}

func TestListenerExplainsAnUnreachableHomeAssistant(t *testing.T) {
	ha := newFakePush(t)
	url := ha.url()
	ha.srv.Close()
	r := startPushRig(t, ha, func(c *config.Config) { c.HomeAssistant.URL = url })
	// Between attempts the status is "failed" (it flickers to "connecting" while one is being made).
	var d diagnostics.Snapshot
	eventually(t, "a failed status", func() bool { d = r.l.Diagnostics(); return d.Status == "failed" && d.CurrentError != nil })
	if d.CurrentError.Message == "" || d.CurrentError.Hint == "" {
		t.Errorf("diagnostics = %+v", d)
	}
}

// TestListenerUsesTheClientCertificate runs the whole channel over wss to a
// server that only accepts clients with a certificate from its CA.
func TestListenerUsesTheClientCertificate(t *testing.T) {
	ca := testutil.NewAuthority(t, "Home Assistant CA")
	certPEM, keyPEM, _, _ := ca.Issue(t, "localhost", true, time.Now().Add(time.Hour))
	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		t.Fatal(err)
	}
	clients := x509.NewCertPool()
	clients.AddCert(ca.Cert)

	ha := newFakePush(t)
	ha.srv.Close()
	ha.srv = httptest.NewUnstartedServer(http.HandlerFunc(ha.serve))
	ha.srv.Config.ErrorLog = log.New(io.Discard, "", 0)
	ha.srv.TLS = &tls.Config{Certificates: []tls.Certificate{pair}, ClientCAs: clients, ClientAuth: tls.RequireAndVerifyClientCert}
	ha.srv.StartTLS()
	t.Cleanup(ha.srv.Close)
	address := strings.Replace(ha.srv.URL, "127.0.0.1", "localhost", 1)

	dir := t.TempDir()
	write := func(name string, data []byte) string {
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, data, 0o600); err != nil {
			t.Fatal(err)
		}
		return p
	}
	clientCert, clientKey, _, _ := ca.Issue(t, "satellite-desktop", false, time.Now().Add(time.Hour))

	// Without a certificate the server hangs up, and the problem is reported.
	r := startPushRig(t, ha, func(c *config.Config) {
		c.HomeAssistant.URL = address
		c.TLS = config.TLSConfig{CAFile: write("ca.pem", ca.PEM)}
	})
	eventually(t, "a refused handshake", func() bool { return r.l.Diagnostics().CurrentError != nil })
	if _, s := ha.counts(); s != 0 {
		t.Fatal("subscribed without a client certificate")
	}

	r.set(func(c *config.Config) {
		c.TLS = config.TLSConfig{CAFile: write("ca.pem", ca.PEM), ClientCertFile: write("c.pem", clientCert), ClientKeyFile: write("c.key", clientKey)}
	})
	r.waitSubscribed(1)
	ha.push("display_sleep", "c1")
	eventually(t, "a command over mTLS", func() bool { return len(r.commands()) == 1 })
}

func TestDialWebsocketRejectsBrokenTLSSettings(t *testing.T) {
	_, err := DialWebsocket(t.Context(), "wss://localhost:1/api/websocket", config.TLSConfig{ClientCertFile: "/nonexistent.pem", ClientKeyFile: "/nonexistent.key"})
	if err == nil || !strings.Contains(err.Error(), "TLS settings") {
		t.Errorf("err = %v; broken TLS settings must fail, never connect without them", err)
	}
}

func TestListenerSurvivesAnUnexpectedSubscriptionReply(t *testing.T) {
	ha := newFakePush(t)
	ha.subscribe = func() map[string]any {
		return map[string]any{"type": "result", "success": true, "result": json.RawMessage("null")}
	}
	r := startPushRig(t, ha, nil)
	r.waitSubscribed(1)
	ha.push("lock", "c1")
	eventually(t, "a command", func() bool { return len(r.commands()) == 1 })
}

func TestListenerRunsManyCommandsInArrivalOrder(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, nil)
	r.waitSubscribed(1)

	var want []string
	for i := 0; i < 20; i++ {
		action := []string{"volume_up", "volume_down", "media_next", "media_prev"}[i%4]
		want = append(want, action)
		ha.push(action, fmt.Sprintf("c%d", i))
	}
	eventually(t, "every command", func() bool { return len(r.commands()) == len(want) })
	if got := r.commands(); strings.Join(got, ",") != strings.Join(want, ",") {
		t.Errorf("commands ran out of order:\ngot  %v\nwant %v", got, want)
	}
}

func TestSlowCommandDoesNotBlockTheConnection(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, nil)
	release := make(chan struct{})
	r.l.Execute = func(action string) error {
		r.mu.Lock()
		r.ran = append(r.ran, action)
		r.mu.Unlock()
		<-release
		return nil
	}
	r.waitSubscribed(1)

	ha.push("media_stop", "c1")
	eventually(t, "the slow command to start", func() bool { return len(r.commands()) == 1 })
	ha.push("Dinner is ready", "c2")
	eventually(t, "a later push to be confirmed while the first still runs", func() bool { return len(ha.confirmed()) == 2 })
	close(release)
}

func TestCommandSwitchedOffWhileWaitingIsNotRun(t *testing.T) {
	ha := newFakePush(t)
	r := startPushRig(t, ha, nil)
	release := make(chan struct{})
	r.l.Execute = func(action string) error {
		r.mu.Lock()
		r.ran = append(r.ran, action)
		r.mu.Unlock()
		<-release
		return nil
	}
	r.waitSubscribed(1)

	ha.push("media_stop", "c1")
	eventually(t, "the first command to start", func() bool { return len(r.commands()) == 1 })
	ha.push("lock", "c2") // allowed on arrival, waits behind the first
	eventually(t, "the second push", func() bool { return len(ha.confirmed()) == 2 })
	r.set(func(c *config.Config) { c.Expose.RemoteLock = false })
	close(release)
	time.Sleep(100 * time.Millisecond)
	if got := r.commands(); len(got) != 1 {
		t.Errorf("ran %v: lock was switched off before it got its turn", got)
	}
}
