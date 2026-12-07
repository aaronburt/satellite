package homeassistant

import (
	"errors"
	"fmt"
	"reflect"
	"strings"
	"testing"
	"time"

	"satellite/internal/actions"
)

func TestWebsocketURL(t *testing.T) {
	for in, want := range map[string]string{
		"http://ha.local:8123":         "ws://ha.local:8123/api/websocket",
		"https://ha.example.com/":      "wss://ha.example.com/api/websocket",
		"https://ha.example.com/api":   "wss://ha.example.com/api/websocket",
		" HTTPS://HA.example.com/api/": "wss://HA.example.com/api/websocket",
		"https://example.com/ha":       "wss://example.com/ha/api/websocket",
	} {
		if got := WebsocketURL(in); got != want {
			t.Errorf("WebsocketURL(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestMessagesMatchHomeAssistantsProtocol(t *testing.T) {
	m := decode(t, AuthMessage("tok"))
	if m["type"] != "auth" || m["access_token"] != "tok" {
		t.Errorf("auth: %v", m)
	}
	m = decode(t, SubscribeMessage("hook1"))
	if m["type"] != "mobile_app/push_notification_channel" || m["webhook_id"] != "hook1" || m["id"] != float64(1) || m["support_confirm"] != true {
		t.Errorf("subscribe: %v", m)
	}
	m = decode(t, ConfirmMessage(7, "hook1", "c9"))
	if m["type"] != "mobile_app/push_notification_confirm" || m["webhook_id"] != "hook1" || m["confirm_id"] != "c9" || m["id"] != float64(7) {
		t.Errorf("confirm: %v", m)
	}
}

func TestParseInbound(t *testing.T) {
	cases := map[string]inbound{
		`{"type":"auth_required","ha_version":"2025.1"}`:                             {Kind: inAuthRequired},
		`{"type":"auth_ok"}`:                                                         {Kind: inAuthOK},
		`{"type":"auth_invalid","message":"no"}`:                                     {Kind: inAuthInvalid},
		`{"id":1,"type":"result","success":true,"result":null}`:                      {Kind: inResult, ID: 1, Success: true},
		`{"id":1,"type":"result","success":false,"error":{"code":"not_found"}}`:      {Kind: inResult, ID: 1},
		`{"id":1,"type":"event","event":{"message":"lock","hass_confirm_id":"abc"}}`: {Kind: inEvent, ID: 1, Message: "lock", ConfirmID: "abc"},
		`{"id":1,"type":"event","event":{"message":"hello"}}`:                        {Kind: inEvent, ID: 1, Message: "hello"},
		`{"id":1,"type":"event"}`:                                                    {},
		`{"type":"pong"}`:                                                            {},
		`not json`:                                                                   {},
		``:                                                                           {},
	}
	for in, want := range cases {
		if got := parseInbound([]byte(in)); got != want {
			t.Errorf("parseInbound(%q) = %+v, want %+v", in, got, want)
		}
	}
}

func TestOnlyCanonicalActionNamesAreCommands(t *testing.T) {
	for _, action := range actions.Commands {
		for _, message := range []string{action, strings.ToUpper(action), "  " + action + "\n"} {
			got, ok := CommandFor(message)
			if !ok || got != action {
				t.Errorf("CommandFor(%q) = %q, %v; want %q", message, got, ok, action)
			}
		}
	}
	// Aliases the MQTT topic accepts are too easy to send by accident in an ordinary notification.
	for _, message := range []string{"", "hello", "next", "stop", "mute", "play", "pause", "lock_workstation", "shutdown", "lock now", "volume_up please", `{"action":"lock"}`} {
		if got, ok := CommandFor(message); ok {
			t.Errorf("CommandFor(%q) = %q; an ordinary notification must not be a command", message, got)
		}
	}
}

func TestPushBackoff(t *testing.T) {
	want := []time.Duration{0, 2 * time.Second, 4 * time.Second, 8 * time.Second, 16 * time.Second, 32 * time.Second, 64 * time.Second,
		128 * time.Second, 256 * time.Second, 5 * time.Minute, 5 * time.Minute}
	for failures, d := range want {
		if got := pushBackoff(failures); got != d {
			t.Errorf("pushBackoff(%d) = %v, want %v", failures, got, d)
		}
	}
	if got := pushBackoff(100); got != 5*time.Minute {
		t.Errorf("pushBackoff(100) = %v, want the cap", got)
	}
	if got := pushBackoff(-3); got != 0 {
		t.Errorf("pushBackoff(-3) = %v", got)
	}
}

// scriptConn feeds runSession frames and records what it writes.
type scriptConn struct {
	frames   []string
	readErr  error
	writes   []string
	writeErr error
}

func (c *scriptConn) Read() ([]byte, error) {
	if len(c.frames) == 0 {
		return nil, c.readErr
	}
	f := c.frames[0]
	c.frames = c.frames[1:]
	return []byte(f), nil
}

func (c *scriptConn) Write(b []byte) error {
	if c.writeErr != nil {
		return c.writeErr
	}
	c.writes = append(c.writes, string(b))
	return nil
}

func (c *scriptConn) Close() error { return nil }

func writtenTypes(t *testing.T, c *scriptConn) []string {
	t.Helper()
	var types []string
	for _, w := range c.writes {
		types = append(types, fmt.Sprint(decode(t, []byte(w))["type"]))
	}
	return types
}

func TestSessionSignsInSubscribesConfirmsAndRunsCommands(t *testing.T) {
	c := &scriptConn{readErr: errors.New("eof"), frames: []string{
		`{"type":"auth_required"}`,
		`{"type":"auth_ok"}`,
		`{"id":1,"type":"result","success":true}`,
		`{"id":1,"type":"event","event":{"message":"lock","hass_confirm_id":"c1"}}`,
		`{"id":1,"type":"event","event":{"message":"Dinner is ready"}}`, // an ordinary notification
		`{"id":1,"type":"event","event":{"message":"volume_up","hass_confirm_id":"c2"}}`,
		`{"id":5,"type":"event","event":{"message":"display_sleep"}}`, // another subscription's event
		`{"id":9,"type":"result","success":false}`,                    // another request's result
		`{"type":"pong"}`,
	}}
	var ran []string
	subscribed := 0
	end := runSession(c, "tok", "hook1", func() { subscribed++ }, func(a string) { ran = append(ran, a) })

	if end.Kind != endClosed || !end.Subscribed || end.Err == nil {
		t.Errorf("end = %+v", end)
	}
	if subscribed != 1 {
		t.Errorf("onSubscribed called %d times", subscribed)
	}
	if want := []string{"lock", "volume_up"}; !reflect.DeepEqual(ran, want) {
		t.Errorf("ran %v, want %v", ran, want)
	}
	if want := []string{"auth", "mobile_app/push_notification_channel", "mobile_app/push_notification_confirm", "mobile_app/push_notification_confirm"}; !reflect.DeepEqual(writtenTypes(t, c), want) {
		t.Errorf("wrote %v, want %v", writtenTypes(t, c), want)
	}
	if got := decode(t, []byte(c.writes[0])); got["access_token"] != "tok" {
		t.Errorf("auth: %v", got)
	}
	// Each confirmation uses its own request id, after the subscription's.
	first, second := decode(t, []byte(c.writes[2])), decode(t, []byte(c.writes[3]))
	if first["confirm_id"] != "c1" || second["confirm_id"] != "c2" || first["id"] == second["id"] || first["id"] == float64(1) {
		t.Errorf("confirmations: %v %v", first, second)
	}
}

func TestSessionEndsWhenTheTokenIsRefused(t *testing.T) {
	c := &scriptConn{frames: []string{`{"type":"auth_required"}`, `{"type":"auth_invalid"}`}, readErr: errors.New("eof")}
	if end := runSession(c, "bad", "hook", nil, func(string) { t.Error("no command expected") }); end.Kind != endUnauthorized || end.Subscribed {
		t.Errorf("end = %+v", end)
	}
}

func TestSessionEndsWhenTheSubscriptionIsRefused(t *testing.T) {
	c := &scriptConn{frames: []string{`{"type":"auth_ok"}`, `{"id":1,"type":"result","success":false,"error":{"code":"not_found"}}`}, readErr: errors.New("eof")}
	if end := runSession(c, "tok", "gone", nil, nil); end.Kind != endRefused || end.Subscribed {
		t.Errorf("end = %+v", end)
	}
}

func TestSessionThatNeverSubscribedSaysSo(t *testing.T) {
	c := &scriptConn{frames: []string{`{"type":"auth_required"}`}, readErr: errors.New("reset")}
	if end := runSession(c, "tok", "hook", nil, nil); end.Kind != endClosed || end.Subscribed {
		t.Errorf("end = %+v", end)
	}
}

func TestSessionEndsWhenAWriteFails(t *testing.T) {
	c := &scriptConn{frames: []string{`{"type":"auth_required"}`}, readErr: errors.New("eof"), writeErr: errors.New("broken pipe")}
	if end := runSession(c, "tok", "hook", nil, nil); end.Kind != endClosed || end.Err == nil {
		t.Errorf("end = %+v", end)
	}
}
