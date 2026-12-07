package homeassistant

import (
	"encoding/json"
	"reflect"
	"strings"
	"testing"
)

func decode(t *testing.T, b []byte) map[string]any {
	t.Helper()
	var m map[string]any
	if err := json.Unmarshal(b, &m); err != nil {
		t.Fatalf("not JSON: %v\n%s", err, b)
	}
	return m
}

func TestURLs(t *testing.T) {
	for _, base := range []string{"http://ha.local:8123", "http://ha.local:8123/", "  http://ha.local:8123/api  ", "http://ha.local:8123/api/"} {
		if got := RegistrationsURL(base); got != "http://ha.local:8123/api/mobile_app/registrations" {
			t.Errorf("RegistrationsURL(%q) = %q", base, got)
		}
		if got := WebhookURL(base, "abc"); got != "http://ha.local:8123/api/webhook/abc" {
			t.Errorf("WebhookURL(%q) = %q", base, got)
		}
	}
	// A path prefix (a reverse proxy) is kept.
	if got := WebhookURL("https://example.com/ha/", "x"); got != "https://example.com/ha/api/webhook/x" {
		t.Errorf("prefix lost: %q", got)
	}
}

func TestSameInstance(t *testing.T) {
	if !SameInstance("http://HA.local:8123/", "http://ha.local:8123/api") {
		t.Error("a trailing slash, /api and case must not make a new instance")
	}
	if SameInstance("http://ha.local:8123", "https://ha.local:8123") || SameInstance("http://a:8123", "http://b:8123") {
		t.Error("different schemes or hosts are different instances")
	}
}

func testInfo() DeviceInfo {
	return DeviceInfo{DeviceID: "desk", DeviceName: "Desk PC", AppVersion: "0.29", Manufacturer: "Satellite", Model: "Windows PC", OSName: "Windows", OSVersion: "10.0.26100"}
}

func TestRegistrationBodyHasEveryRequiredField(t *testing.T) {
	m := decode(t, RegistrationBody(testInfo()))
	for _, k := range registrationFields {
		if v, ok := m[k]; !ok || v == "" {
			t.Errorf("registration is missing %s", k)
		}
	}
	if m["supports_encryption"] != false {
		t.Error("encryption is not supported; transport security is TLS")
	}
	if m["app_id"] != "uk.co.aaronburt.satellite" || m["device_id"] != "desk" || m["os_name"] != "Windows" {
		t.Errorf("unexpected body: %v", m)
	}
	if data, _ := m["app_data"].(map[string]any); data["push_websocket_channel"] != true {
		t.Errorf("registration must ask for the local push channel, got %v", m["app_data"])
	}
}

func TestUpdateRegistrationBody(t *testing.T) {
	m := decode(t, UpdateRegistrationBody(testInfo()))
	data := m["data"].(map[string]any)
	if m["type"] != "update_registration" || data["device_name"] != "Desk PC" || data["app_version"] != "0.29" || data["os_version"] != "10.0.26100" {
		t.Errorf("unexpected body: %v", m)
	}
	// Registrations made before commands existed learn about the push channel on the next run.
	if appData, _ := data["app_data"].(map[string]any); appData["push_websocket_channel"] != true {
		t.Errorf("update must also claim the local push channel, got %v", data["app_data"])
	}
}

func TestRegisterSensorBody(t *testing.T) {
	r := Reading{Spec: Spec{Key: "memory_used", Name: "Memory Used", Platform: "sensor", Unit: "GB", DeviceClass: "data_size", StateClass: "measurement", EntityCategory: "diagnostic", Icon: "mdi:memory"}, State: 12.5,
		Attributes: map[string]any{"a": "b"}}
	m := decode(t, RegisterSensorBody(r))
	d := m["data"].(map[string]any)
	want := map[string]any{"type": "sensor", "unique_id": "memory_used", "name": "Memory Used", "state": 12.5, "device_class": "data_size",
		"unit_of_measurement": "GB", "state_class": "measurement", "entity_category": "diagnostic", "icon": "mdi:memory", "attributes": map[string]any{"a": "b"}}
	if m["type"] != "register_sensor" || !reflect.DeepEqual(d, want) {
		t.Errorf("got %v\nwant %v", d, want)
	}

	plain := decode(t, RegisterSensorBody(Reading{Spec: Spec{Key: "k", Name: "N", Platform: "binary_sensor"}, State: true}))["data"].(map[string]any)
	for _, k := range []string{"device_class", "unit_of_measurement", "state_class", "entity_category", "icon", "attributes"} {
		if _, ok := plain[k]; ok {
			t.Errorf("an empty %s must be left out, Home Assistant rejects empty values", k)
		}
	}
	if plain["state"] != true || plain["type"] != "binary_sensor" {
		t.Errorf("unexpected plain body: %v", plain)
	}
}

func TestUpdateStatesBodyCarriesEveryReadingInOneRequest(t *testing.T) {
	m := decode(t, UpdateStatesBody([]Reading{
		{Spec: Spec{Key: "cpu", Platform: "sensor", Icon: "mdi:cpu-64-bit"}, State: 3.5},
		{Spec: Spec{Key: "webcam", Platform: "binary_sensor"}, State: false},
	}))
	list := m["data"].([]any)
	if m["type"] != "update_sensor_states" || len(list) != 2 {
		t.Fatalf("unexpected body: %v", m)
	}
	first, second := list[0].(map[string]any), list[1].(map[string]any)
	if first["unique_id"] != "cpu" || first["state"] != 3.5 || first["type"] != "sensor" || first["icon"] != "mdi:cpu-64-bit" {
		t.Errorf("first: %v", first)
	}
	if second["unique_id"] != "webcam" || second["state"] != false {
		t.Errorf("a false state must be sent as false, not dropped: %v", second)
	}
	if _, ok := first["name"]; ok {
		t.Error("state updates do not carry names")
	}
}

func TestParseRegistration(t *testing.T) {
	reg, ok := ParseRegistration([]byte(`{"webhook_id":"abc","cloudhook_url":"https://hooks.nabu.casa/x","secret":"s"}`))
	if !ok || reg.WebhookID != "abc" || reg.CloudhookURL != "https://hooks.nabu.casa/x" {
		t.Errorf("got %+v %v", reg, ok)
	}
	if reg, ok := ParseRegistration([]byte(`{"webhook_id":"abc"}`)); !ok || reg.CloudhookURL != "" {
		t.Errorf("no cloudhook: %+v %v", reg, ok)
	}
	for _, bad := range []string{``, `not json`, `{}`, `{"webhook_id":"  "}`, `<html>login</html>`} {
		if _, ok := ParseRegistration([]byte(bad)); ok {
			t.Errorf("%q must not be taken for a registration", bad)
		}
	}
}

func TestParseUpdate(t *testing.T) {
	tests := []struct {
		name string
		body string
		want UpdateOutcome
	}{
		{"all accepted", `{"cpu":{"success":true},"memory":{"success":true}}`, UpdateOutcome{}},
		{"empty object", `{}`, UpdateOutcome{}},
		{"empty body is a missing webhook", ``, UpdateOutcome{Gone: true}},
		{"whitespace body", "  \n", UpdateOutcome{Gone: true}},
		{"not json", `<html>`, UpdateOutcome{Gone: true}},
		{"not registered", `{"b":{"success":false,"error":{"code":"not_registered"}},"a":{"success":false,"error":{"code":"not_registered"}},"ok":{"success":true}}`,
			UpdateOutcome{NotRegistered: []string{"a", "b"}}},
		{"rejected", `{"x":{"success":false,"error":{"code":"invalid_format"}}}`, UpdateOutcome{Rejected: []string{"x"}}},
		{"failure without error", `{"x":{"success":false}}`, UpdateOutcome{Rejected: []string{"x"}}},
		{"mixed", `{"n":{"success":false,"error":{"code":"not_registered"}},"r":{"success":false,"error":{"code":"nope"}}}`,
			UpdateOutcome{NotRegistered: []string{"n"}, Rejected: []string{"r"}}},
		{"entry without success counts as ok", `{"x":{}}`, UpdateOutcome{}},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := ParseUpdate([]byte(tt.body))
			if got.Gone != tt.want.Gone || !reflect.DeepEqual(got.NotRegistered, tt.want.NotRegistered) || !reflect.DeepEqual(got.Rejected, tt.want.Rejected) {
				t.Errorf("got %+v, want %+v", got, tt.want)
			}
			if got.OK() != (!tt.want.Gone && len(tt.want.NotRegistered)+len(tt.want.Rejected) == 0) {
				t.Errorf("OK() = %v for %+v", got.OK(), got)
			}
		})
	}
}

func TestRetryable(t *testing.T) {
	if Retryable(&PermanentError{Err: errString("x")}) {
		t.Error("a permanent error must not be retried")
	}
	if !Retryable(errString("connection refused")) {
		t.Error("a network error should be retried")
	}
	if !strings.Contains((&PermanentError{Err: errString("boom")}).Error(), "boom") {
		t.Error("PermanentError should show its cause")
	}
}

type errString string

func (e errString) Error() string { return string(e) }

func TestHasMobileApp(t *testing.T) {
	tests := []struct {
		body       string
		loaded, ok bool
	}{
		{`{"components":["api","mobile_app"]}`, true, true},
		{`{"components":["api","sensor"]}`, false, true},
		{`{"components":[]}`, false, false},
		{`{}`, false, false},
		{`<html>`, false, false},
		{``, false, false},
	}
	for _, tt := range tests {
		if loaded, ok := HasMobileApp([]byte(tt.body)); loaded != tt.loaded || ok != tt.ok {
			t.Errorf("%q: loaded=%v ok=%v, want %v %v", tt.body, loaded, ok, tt.loaded, tt.ok)
		}
	}
	if got := ConfigURL("http://ha:8123/api/"); got != "http://ha:8123/api/config" {
		t.Errorf("ConfigURL = %q", got)
	}
}
