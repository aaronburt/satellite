// Package homeassistant reports the desktop to Home Assistant through its
// mobile app integration, the "Native App" API the official companion apps
// use. Registering once gives Home Assistant a device; every sensor is then
// created under it with a stable unique id, so entities are grouped, can be
// renamed or put in areas, keep their history and survive Home Assistant
// restarts. Unlike MQTT it needs no broker.
//
// This file holds the payloads and replies as pure functions so the protocol
// can be tested without a network. It mirrors the Android app's transport.
package homeassistant

import (
	"encoding/json"
	"sort"
	"strings"
)

const (
	appID   = "uk.co.aaronburt.satellite"
	appName = "Satellite"

	notRegisteredCode = "not_registered"
	maxStateLength    = 255
)

// Spec describes one entity. Only read-only sensors and binary sensors can be
// created through the mobile app webhook.
type Spec struct {
	Key            string // stable unique id
	Name           string
	Platform       string // "sensor" or "binary_sensor"
	DeviceClass    string
	Unit           string
	StateClass     string
	EntityCategory string
	Icon           string
}

// Reading is one entity's current value. State is a bool for binary sensors, a
// number or string for sensors.
type Reading struct {
	Spec       Spec
	State      any
	Attributes map[string]any
}

// DeviceInfo identifies this install and computer to Home Assistant.
type DeviceInfo struct {
	DeviceID     string
	DeviceName   string
	AppVersion   string
	Manufacturer string
	Model        string
	OSName       string
	OSVersion    string
}

// Registration is what Home Assistant returned for a registration.
type Registration struct {
	WebhookID    string `json:"webhook_id"`
	CloudhookURL string `json:"cloudhook_url,omitempty"`
}

func root(baseURL string) string {
	u := strings.TrimRight(strings.TrimSpace(baseURL), "/")
	u = strings.TrimSuffix(u, "/api")
	return strings.TrimRight(u, "/")
}

// SameInstance reports whether two configured URLs point at the same Home
// Assistant, ignoring a trailing slash or "/api".
func SameInstance(a, b string) bool { return strings.EqualFold(root(a), root(b)) }

// RegistrationsURL is where to POST, with the access token, to register.
func RegistrationsURL(baseURL string) string { return root(baseURL) + "/api/mobile_app/registrations" }

// WebhookURL is the webhook of a registration. It needs no token: knowing the
// id is the credential.
func WebhookURL(baseURL, webhookID string) string { return root(baseURL) + "/api/webhook/" + webhookID }

// ConfigURL is Home Assistant's configuration endpoint, which needs the token.
func ConfigURL(baseURL string) string { return root(baseURL) + "/api/config" }

// HasMobileApp reads a reply from ConfigURL: whether the Mobile App integration
// is loaded, and whether the reply was Home Assistant's configuration at all.
func HasMobileApp(body []byte) (loaded, ok bool) {
	var cfg struct {
		Components []string `json:"components"`
	}
	if json.Unmarshal(body, &cfg) != nil || len(cfg.Components) == 0 {
		return false, false
	}
	for _, c := range cfg.Components {
		if c == "mobile_app" {
			return true, true
		}
	}
	return false, true
}

func webhook(kind string, data any) []byte {
	b, _ := json.Marshal(map[string]any{"type": kind, "data": data})
	return b
}

// RegistrationBody is the request that creates this computer's device.
func RegistrationBody(info DeviceInfo) []byte {
	b, _ := json.Marshal(map[string]any{
		"device_id":           info.DeviceID,
		"app_id":              appID,
		"app_name":            appName,
		"app_version":         info.AppVersion,
		"device_name":         info.DeviceName,
		"manufacturer":        info.Manufacturer,
		"model":               info.Model,
		"os_name":             info.OSName,
		"os_version":          info.OSVersion,
		"supports_encryption": false,
		"app_data":            appData(),
	})
	return b
}

// UpdateRegistrationBody refreshes the device's name and versions after the app
// or the device name changed.
func UpdateRegistrationBody(info DeviceInfo) []byte {
	return webhook("update_registration", map[string]any{
		"app_version":  info.AppVersion,
		"device_name":  info.DeviceName,
		"manufacturer": info.Manufacturer,
		"model":        info.Model,
		"os_version":   info.OSVersion,
		"app_data":     appData(),
	})
}

// appData tells Home Assistant this computer can receive notifications over its
// websocket (local push), which is how remote commands reach it. Saying so is
// harmless when commands are off: a command is only run if its switch is on.
func appData() map[string]any { return map[string]any{"push_websocket_channel": true} }

// sensorData is the part shared by register_sensor and update_sensor_states.
func sensorData(r Reading) map[string]any {
	d := map[string]any{
		"type":      r.Spec.Platform,
		"unique_id": r.Spec.Key,
		"state":     r.State,
	}
	if r.Spec.Icon != "" {
		d["icon"] = r.Spec.Icon
	}
	if len(r.Attributes) > 0 {
		d["attributes"] = r.Attributes
	}
	return d
}

// RegisterSensorBody creates the entity in Home Assistant, with its current state.
func RegisterSensorBody(r Reading) []byte {
	d := sensorData(r)
	d["name"] = r.Spec.Name
	if r.Spec.DeviceClass != "" {
		d["device_class"] = r.Spec.DeviceClass
	}
	if r.Spec.Unit != "" {
		d["unit_of_measurement"] = r.Spec.Unit
	}
	if r.Spec.StateClass != "" {
		d["state_class"] = r.Spec.StateClass
	}
	if r.Spec.EntityCategory != "" {
		d["entity_category"] = r.Spec.EntityCategory
	}
	return webhook("register_sensor", d)
}

// UpdateStatesBody carries every current state in one request.
func UpdateStatesBody(readings []Reading) []byte {
	list := make([]map[string]any, 0, len(readings))
	for _, r := range readings {
		list = append(list, sensorData(r))
	}
	return webhook("update_sensor_states", list)
}

// ParseRegistration extracts the registration from Home Assistant's reply, or
// reports false if it carries no webhook id.
func ParseRegistration(body []byte) (Registration, bool) {
	var reg Registration
	if json.Unmarshal(body, &reg) != nil || strings.TrimSpace(reg.WebhookID) == "" {
		return Registration{}, false
	}
	return reg, true
}

// UpdateOutcome is what Home Assistant did with an update_sensor_states request
// that came back with a success status.
type UpdateOutcome struct {
	// Gone means the webhook no longer exists (the integration entry was
	// removed, or Home Assistant restarted without it): register again.
	Gone bool
	// NotRegistered are entities Home Assistant does not know yet.
	NotRegistered []string
	// Rejected are entities refused for a reason registering cannot fix.
	Rejected []string
}

// OK reports whether every entity was updated.
func (o UpdateOutcome) OK() bool { return !o.Gone && len(o.NotRegistered) == 0 && len(o.Rejected) == 0 }

// ParseUpdate reads the reply to update_sensor_states. An unknown webhook id is
// answered with an empty body, which is how a registration that was deleted
// shows up.
func ParseUpdate(body []byte) UpdateOutcome {
	if strings.TrimSpace(string(body)) == "" {
		return UpdateOutcome{Gone: true}
	}
	var results map[string]struct {
		Success *bool `json:"success"`
		Error   *struct {
			Code string `json:"code"`
		} `json:"error"`
	}
	if json.Unmarshal(body, &results) != nil {
		return UpdateOutcome{Gone: true}
	}
	var out UpdateOutcome
	for id, r := range results {
		if r.Success == nil || *r.Success {
			continue
		}
		if r.Error != nil && r.Error.Code == notRegisteredCode {
			out.NotRegistered = append(out.NotRegistered, id)
		} else {
			out.Rejected = append(out.Rejected, id)
		}
	}
	sort.Strings(out.NotRegistered)
	sort.Strings(out.Rejected)
	return out
}
