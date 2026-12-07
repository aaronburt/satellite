package webui

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"

	"satellite/internal/capabilities"
	"satellite/internal/config"
	"satellite/internal/diagnostics"
	"satellite/internal/homeassistant"
	"satellite/internal/mqtt"
)

// fakeHAConfig answers GET /api/config like Home Assistant does.
func fakeHAConfig(t *testing.T, token string, components ...string) (*httptest.Server, *atomic.Int32) {
	t.Helper()
	var calls atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		if r.URL.Path != "/api/config" || r.Header.Get("Authorization") != "Bearer "+token {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"components": components})
	}))
	t.Cleanup(srv.Close)
	return srv, &calls
}

func TestHomeAssistantSettingsSaveAndTokenIsKeptForTheSameInstance(t *testing.T) {
	_, base, token := startTestServer(t, config.DefaultConfig())

	resp, body := apiRequest(t, "POST", base+"/api/config", token, map[string]interface{}{
		"home_assistant": map[string]interface{}{"enabled": true, "url": " http://ha.local:8123/ ", "access_token": "ha-token-xyz"},
	})
	if resp.StatusCode != 200 {
		t.Fatalf("save: %d %s", resp.StatusCode, body)
	}
	if got := config.Get().HomeAssistant; !got.Enabled || got.URL != "http://ha.local:8123/" || got.AccessToken != "ha-token-xyz" {
		t.Fatalf("saved = %+v", got)
	}

	// The browser never sees the token, so the next save sends a blank one.
	_, got := apiRequest(t, "GET", base+"/api/config", token, nil)
	if strings.Contains(string(got), "ha-token-xyz") {
		t.Fatal("GET /api/config leaked the access token")
	}
	apiRequest(t, "POST", base+"/api/config", token, map[string]interface{}{
		"home_assistant": map[string]interface{}{"enabled": true, "url": "http://ha.local:8123", "access_token": ""},
	})
	if config.Get().HomeAssistant.AccessToken != "ha-token-xyz" {
		t.Fatal("a blank token must keep the saved one for the same instance (a trailing slash is still the same)")
	}

	// A different instance never inherits the old token: it would be sent to a new address.
	apiRequest(t, "POST", base+"/api/config", token, map[string]interface{}{
		"home_assistant": map[string]interface{}{"enabled": true, "url": "http://other.example:8123", "access_token": ""},
	})
	if got := config.Get().HomeAssistant; got.URL != "http://other.example:8123" || got.AccessToken != "" {
		t.Fatalf("the token followed the user to another address: %+v", got)
	}
}

func TestTestHomeAssistantEndpoint(t *testing.T) {
	ha, calls := fakeHAConfig(t, "good-token", "api", "mobile_app")
	cfg := config.DefaultConfig()
	cfg.HomeAssistant = config.HomeAssistantConfig{URL: ha.URL, AccessToken: "good-token"}
	_, base, token := startTestServer(t, cfg)

	post := func(body map[string]interface{}) string {
		_, out := apiRequest(t, "POST", base+"/api/test-home-assistant", token, body)
		return string(out)
	}
	if out := post(map[string]interface{}{"url": ha.URL, "access_token": "good-token"}); !strings.Contains(out, `"success":true`) {
		t.Fatalf("a good token should pass: %s", out)
	}
	// A blank token falls back to the saved one for the saved instance.
	if out := post(map[string]interface{}{"url": ha.URL}); !strings.Contains(out, `"success":true`) {
		t.Fatalf("the saved token should be used for the saved URL: %s", out)
	}
	if out := post(map[string]interface{}{"url": ha.URL, "access_token": "bad"}); strings.Contains(out, `"success":true`) || !strings.Contains(out, "access token") {
		t.Fatalf("a refused token should be explained: %s", out)
	}
	// The saved token must not be sent to an address the user just typed.
	before := calls.Load()
	other, otherCalls := fakeHAConfig(t, "good-token", "api", "mobile_app")
	if out := post(map[string]interface{}{"url": other.URL}); strings.Contains(out, `"success":true`) {
		t.Fatalf("the saved token was sent to a different server: %s", out)
	}
	if otherCalls.Load() != 0 {
		t.Fatal("no request should go to a new address without its own token")
	}
	_ = before
	if resp, _ := apiRequest(t, "GET", base+"/api/test-home-assistant", token, nil); resp.StatusCode != http.StatusMethodNotAllowed {
		t.Errorf("GET should be refused, got %d", resp.StatusCode)
	}
}

func TestDiagnosticsIncludeHomeAssistant(t *testing.T) {
	_, base, token := startTestServer(t, config.DefaultConfig())
	_, body := apiRequest(t, "GET", base+"/api/diagnostics", token, nil)
	var out map[string]diagnostics.Snapshot
	if err := json.Unmarshal(body, &out); err != nil {
		t.Fatal(err)
	}
	if _, ok := out["home_assistant"]; !ok {
		t.Fatalf("diagnostics has no home_assistant entry: %s", body)
	}
}

func TestDiagnosticTestForHomeAssistant(t *testing.T) {
	ha, _ := fakeHAConfig(t, "good-token", "api", "mobile_app")
	cfg := config.DefaultConfig()
	_, base, token := startTestServer(t, cfg)

	run := func() (int, map[string]interface{}) {
		resp, body := apiRequest(t, "POST", base+"/api/diagnostics/test", token, map[string]string{"transport": "home_assistant"})
		var out map[string]interface{}
		_ = json.Unmarshal(body, &out)
		return resp.StatusCode, out
	}
	if code, _ := run(); code != http.StatusBadRequest {
		t.Fatalf("testing before it is set up should be a 400, got %d", code)
	}
	cfg.HomeAssistant = config.HomeAssistantConfig{Enabled: true, URL: ha.URL, AccessToken: "good-token"}
	if err := config.Save(cfg); err != nil {
		t.Fatal(err)
	}
	if code, out := run(); code != 200 || out["success"] != true || !strings.Contains(out["message"].(string), "registers nothing") {
		t.Fatalf("test failed: %d %v", code, out)
	}
	cfg.HomeAssistant.AccessToken = "revoked"
	_ = config.Save(cfg)
	if _, out := run(); out["success"] != false || out["code"] != "authorization" {
		t.Fatalf("a refused token should be reported as such: %v", out)
	}
}

func TestReportingStatusFollowsTheOutputsInUse(t *testing.T) {
	healthy := diagnostics.Snapshot{Status: "healthy"}
	failed := diagnostics.Snapshot{Status: "failed"}
	waiting := diagnostics.Snapshot{Status: "waiting"}
	disabled := diagnostics.Snapshot{Status: "disabled"}
	conns := func(ha, tw diagnostics.Snapshot) map[string]diagnostics.Snapshot {
		return map[string]diagnostics.Snapshot{"home_assistant": ha, "telemetry_webhook": tw}
	}
	tests := []struct {
		name   string
		mutate func(*config.Config)
		mqtt   mqtt.Status
		conns  map[string]diagnostics.Snapshot
		want   string
	}{
		{"nothing configured", func(c *config.Config) {}, mqtt.StatusDisconnected, conns(disabled, disabled), "none"},
		{"mqtt connected", func(c *config.Config) { c.MQTT.Broker = "tcp://b:1883" }, mqtt.StatusConnected, conns(disabled, disabled), "connected"},
		{"mqtt connecting", func(c *config.Config) { c.MQTT.Broker = "tcp://b:1883" }, mqtt.StatusConnecting, conns(disabled, disabled), "connecting"},
		{"mqtt down", func(c *config.Config) { c.MQTT.Broker = "tcp://b:1883" }, mqtt.StatusDisconnected, conns(disabled, disabled), "disconnected"},
		{"home assistant only is not held back by the unused broker", func(c *config.Config) { c.HomeAssistant = config.HomeAssistantConfig{Enabled: true, URL: "http://ha"} }, mqtt.StatusDisconnected, conns(healthy, disabled), "connected"},
		{"home assistant failing", func(c *config.Config) { c.HomeAssistant = config.HomeAssistantConfig{Enabled: true, URL: "http://ha"} }, mqtt.StatusDisconnected, conns(failed, disabled), "disconnected"},
		{"home assistant not heard from yet", func(c *config.Config) { c.HomeAssistant = config.HomeAssistantConfig{Enabled: true, URL: "http://ha"} }, mqtt.StatusDisconnected, conns(waiting, disabled), "connecting"},
		{"enabled but no URL counts as off", func(c *config.Config) { c.HomeAssistant = config.HomeAssistantConfig{Enabled: true} }, mqtt.StatusDisconnected, conns(waiting, disabled), "none"},
		{"webhook only", func(c *config.Config) {
			c.TelemetryWebhook = config.TelemetryWebhookConfig{Enabled: true, URL: "http://w"}
		}, mqtt.StatusDisconnected, conns(disabled, healthy), "connected"},
		{"one output down and one fine", func(c *config.Config) {
			c.MQTT.Broker = "tcp://b:1883"
			c.TelemetryWebhook = config.TelemetryWebhookConfig{Enabled: true, URL: "http://w"}
		}, mqtt.StatusConnected, conns(disabled, failed), "disconnected"},
		{"one connecting and one fine", func(c *config.Config) {
			c.MQTT.Broker = "tcp://b:1883"
			c.HomeAssistant = config.HomeAssistantConfig{Enabled: true, URL: "http://ha"}
		}, mqtt.StatusConnected, conns(waiting, disabled), "connecting"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			cfg := config.DefaultConfig()
			tt.mutate(&cfg)
			if got := reportingStatus(cfg, tt.mqtt, tt.conns); got != tt.want {
				t.Errorf("reportingStatus = %q, want %q", got, tt.want)
			}
		})
	}
}

func TestStatusEndpointReportsTheSummary(t *testing.T) {
	_, base, token := startTestServer(t, config.DefaultConfig())
	_, body := apiRequest(t, "GET", base+"/api/status", token, nil)
	var out struct {
		Reporting string                          `json:"reporting_status"`
		Conns     map[string]diagnostics.Snapshot `json:"connections"`
	}
	if err := json.Unmarshal(body, &out); err != nil {
		t.Fatal(err)
	}
	if out.Reporting != "none" {
		t.Errorf("reporting_status = %q, want none with nothing configured", out.Reporting)
	}
	if _, ok := out.Conns["home_assistant"]; !ok {
		t.Error("connections must include home_assistant")
	}
}

func TestPrivacyOverviewListsHomeAssistantWithoutItsToken(t *testing.T) {
	cfg := config.DefaultConfig()
	cfg.HomeAssistant = config.HomeAssistantConfig{Enabled: true, URL: "https://ha.example.net:8123/path", AccessToken: "ha-token-xyz"}
	_, base, token := startTestServer(t, cfg)
	_, body := apiRequest(t, "GET", base+"/api/status", token, nil)
	if strings.Contains(string(body), "ha-token-xyz") {
		t.Fatal("the status endpoint leaked the access token")
	}
	var status struct {
		Privacy struct {
			Outputs []struct {
				Name    string `json:"name"`
				Enabled bool   `json:"enabled"`
				Host    string `json:"host"`
			} `json:"outputs"`
		} `json:"privacy"`
	}
	if err := json.Unmarshal(body, &status); err != nil {
		t.Fatal(err)
	}
	for _, o := range status.Privacy.Outputs {
		if strings.HasPrefix(o.Name, "Home Assistant") {
			if !o.Enabled || o.Host != "ha.example.net" {
				t.Fatalf("output = %+v", o)
			}
			return
		}
	}
	t.Fatalf("no Home Assistant output in the privacy overview: %+v", status.Privacy.Outputs)
}

func TestHomeAssistantButtonsEndpoint(t *testing.T) {
	server, base, token := startTestServer(t, config.DefaultConfig())

	if resp, _ := apiRequest(t, "POST", base+"/api/home-assistant/buttons", "", nil); resp.StatusCode == http.StatusOK {
		t.Fatal("adding buttons accepted an unauthenticated request")
	}
	if resp, _ := apiRequest(t, "GET", base+"/api/home-assistant/buttons", token, nil); resp.StatusCode != http.StatusMethodNotAllowed {
		t.Errorf("GET should be refused, got %d", resp.StatusCode)
	}
	if resp, _ := apiRequest(t, "POST", base+"/api/home-assistant/buttons", token, nil); resp.StatusCode != http.StatusServiceUnavailable {
		t.Errorf("without a Home Assistant output: %d", resp.StatusCode)
	}

	caps := capabilities.PlatformCapabilities{RemoteLock: true}
	reporter := homeassistant.NewReporter(config.Get, caps, nil)
	t.Cleanup(reporter.Close)
	server.SetHomeAssistant(reporter)

	call := func() map[string]any {
		t.Helper()
		resp, body := apiRequest(t, "POST", base+"/api/home-assistant/buttons", token, nil)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status %d: %s", resp.StatusCode, body)
		}
		var out map[string]any
		if err := json.Unmarshal(body, &out); err != nil {
			t.Fatal(err)
		}
		return out
	}

	// Nothing saved yet.
	if out := call(); out["success"] != false || out["code"] != "not_configured" || !strings.Contains(out["message"].(string), "Save the Home Assistant URL") {
		t.Errorf("not configured: %v", out)
	}

	// Saved, but no command is switched on.
	cfg := config.Get()
	cfg.HomeAssistant = config.HomeAssistantConfig{Enabled: true, URL: "http://127.0.0.1:1", AccessToken: "tok"}
	cfg.Expose = config.ExposeConfig{}
	if err := config.Save(cfg); err != nil {
		t.Fatal(err)
	}
	if out := call(); out["code"] != "no_controls" || out["success"] != false {
		t.Errorf("no commands: %v", out)
	}

	// A command is on, but Home Assistant cannot be reached: the answer says so instead of failing the request.
	cfg.Expose = config.ExposeConfig{RemoteLock: true}
	if err := config.Save(cfg); err != nil {
		t.Fatal(err)
	}
	if out := call(); out["code"] != "unreachable" || out["success"] != false || out["message"] == "" {
		t.Errorf("unreachable: %v", out)
	}
}
