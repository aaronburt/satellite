package webui

import (
	"encoding/json"
	"net/http"
	"reflect"
	"strings"
	"testing"
	"time"

	"satellite/internal/config"
	"satellite/internal/privacy"
	"satellite/internal/screenthumb"
)

func TestTrayPrivacyPauseHidesPreviewsAndPreservesSettings(t *testing.T) {
	t.Cleanup(privacy.Default.Resume)
	cfg := configWith(allExpose())
	srv, base, token := startTestServer(t, cfg)
	srv.SetCapabilities(allCaps())
	store := screenthumb.NewStore()
	store.Set(testJPEG)
	srv.SetThumbnailStore(store)
	before := config.Get()
	srv.PausePrivacy(5 * time.Minute)
	if !reflect.DeepEqual(before, config.Get()) {
		t.Fatal("privacy pause changed saved configuration")
	}
	resp, body := apiRequest(t, http.MethodGet, base+"/api/status?thumb=1", token, nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status response: %d %s", resp.StatusCode, body)
	}
	var status struct {
		Pause   privacy.Status `json:"privacy_pause"`
		Sensors []Sensor       `json:"sensors"`
	}
	if err := json.Unmarshal(body, &status); err != nil {
		t.Fatal(err)
	}
	if !status.Pause.Paused || status.Pause.RemainingSeconds < 299 || status.Pause.RemainingSeconds > 300 {
		t.Fatalf("pause status: %+v", status.Pause)
	}
	for _, sensor := range status.Sensors {
		switch sensor.ID {
		case "user_presence", "session_lock", "media_control", "active_window", "window_title", "microphone", "webcam", "screen_thumbnail":
			t.Errorf("paused sensor was listed: %s", sensor.ID)
		}
	}
	if resp, _ := apiRequest(t, http.MethodGet, base+"/api/screen-thumbnail", token, nil); resp.StatusCode != http.StatusNotFound {
		t.Fatalf("paused preview returned %d", resp.StatusCode)
	}
	srv.PausePrivacy(0)
	if privacy.Default.Status().Paused {
		t.Fatal("early resume did not clear pause")
	}
	if _, _, ok := store.Latest(); ok {
		t.Fatal("resume restored a stale preview")
	}
	store.Set(testJPEG)
	if resp, _ := apiRequest(t, http.MethodGet, base+"/api/screen-thumbnail", token, nil); resp.StatusCode != http.StatusOK {
		t.Fatalf("fresh preview after resume returned %d", resp.StatusCode)
	}
}

func TestPrivacyOverviewSeparatesSavedPausedUnsupportedAndCommands(t *testing.T) {
	cfg := configWith(allExpose())
	caps := allCaps()
	caps.Webcam = false
	report := privacyOverview(cfg, caps, true, false)
	permissions := map[string]privacyPermission{}
	for _, permission := range report["permissions"].([]privacyPermission) {
		permissions[permission.Key] = permission
	}
	if p := permissions["window_title"]; !p.Enabled || !p.Supported || !p.Paused {
		t.Fatalf("window title permission = %+v", p)
	}
	if p := permissions["cpu"]; !p.Enabled || !p.Supported || p.Paused {
		t.Fatalf("CPU permission = %+v", p)
	}
	if p := permissions["webcam"]; !p.Enabled || p.Supported {
		t.Fatalf("webcam permission = %+v", p)
	}
	if !report["media_commands"].(map[string]bool)["media_prev"] {
		t.Fatal("privacy pause incorrectly disabled an allowed media command")
	}
	cfg.Expose.MediaPermissions = &config.MediaPermissions{}
	if privacyOverview(cfg, caps, false, false)["media_commands"].(map[string]bool)["media_prev"] {
		t.Fatal("denied media command reported as allowed")
	}
}

func TestPrivacyOverviewDoesNotExposeDestinationSecrets(t *testing.T) {
	cfg := configWith(allExpose())
	cfg.MQTT.Broker = "mqtts://broker-user:broker-pass@broker.example:8883/private-topic"
	cfg.TelemetryWebhook = config.TelemetryWebhookConfig{Enabled: true, URL: "https://hook-user:hook-pass@hooks.example/private-path?token=private-query#private-fragment", BearerToken: "private-bearer"}
	cfg.Webhook = config.WebhookConfig{Enabled: true, URL: "https://logs.example/private-log-path", Secret: "private-secret"}
	cfg.APIKey = "private-api-key"
	raw, err := json.Marshal(privacyOverview(cfg, allCaps(), false, false))
	if err != nil {
		t.Fatal(err)
	}
	for _, secret := range []string{"broker-user", "broker-pass", "private-topic", "hook-user", "hook-pass", "private-path", "private-query", "private-fragment", "private-bearer", "private-log-path", "private-secret", "private-api-key"} {
		if strings.Contains(string(raw), secret) {
			t.Errorf("privacy overview leaked %q", secret)
		}
	}
	for _, host := range []string{"broker.example", "hooks.example", "logs.example"} {
		if !strings.Contains(string(raw), host) {
			t.Errorf("missing destination %q", host)
		}
	}
}

func TestPrivacyStatusUsesJSONDatasetWithoutEnablingJSON(t *testing.T) {
	srv, base, token := startTestServer(t, configWith(allExpose()))
	srv.SetJSONEnabled(false)
	resp, body := apiRequest(t, http.MethodGet, base+"/api/status", token, nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status: %d %s", resp.StatusCode, body)
	}
	var status struct {
		Telemetry json.RawMessage `json:"telemetry"`
		Privacy   struct {
			Outputs []struct {
				Name    string `json:"name"`
				Enabled bool   `json:"enabled"`
			} `json:"outputs"`
		} `json:"privacy"`
	}
	if err := json.Unmarshal(body, &status); err != nil {
		t.Fatal(err)
	}
	expected, err := json.Marshal(srv.collector.Last())
	if err != nil {
		t.Fatal(err)
	}
	if string(expected) != string(status.Telemetry) {
		t.Fatalf("privacy dataset differs from collector: %s", status.Telemetry)
	}
	if len(status.Privacy.Outputs) != 5 {
		t.Fatalf("outputs = %+v", status.Privacy.Outputs)
	}
	for _, output := range status.Privacy.Outputs {
		if output.Name == "JSON API" && output.Enabled {
			t.Fatal("JSON API reported as enabled")
		}
	}
	if resp, _ := apiRequest(t, http.MethodGet, base+"/json", token, nil); resp.StatusCode != http.StatusNotFound {
		t.Fatalf("JSON API unexpectedly enabled: %d", resp.StatusCode)
	}
}

func pauseReply(t *testing.T, body []byte) privacy.Status {
	t.Helper()
	var reply struct {
		Success bool           `json:"success"`
		Pause   privacy.Status `json:"privacy_pause"`
	}
	if err := json.Unmarshal(body, &reply); err != nil {
		t.Fatalf("reply %s: %v", body, err)
	}
	if !reply.Success {
		t.Fatalf("reply did not report success: %s", body)
	}
	return reply.Pause
}

func TestPrivacyPauseEndpointStartsReplacesAndResumes(t *testing.T) {
	t.Cleanup(privacy.Default.Resume)
	srv, base, token := startTestServer(t, configWith(allExpose()))
	srv.SetCapabilities(allCaps())
	store := screenthumb.NewStore()
	store.Set(testJPEG)
	srv.SetThumbnailStore(store)
	endpoint := base + "/api/privacy/pause"

	resp, body := apiRequest(t, http.MethodPost, endpoint, token, `{"duration_seconds":900}`)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("pause: %d %s", resp.StatusCode, body)
	}
	if p := pauseReply(t, body); !p.Paused || p.RemainingSeconds < 899 || p.RemainingSeconds > 900 {
		t.Fatalf("pause reply = %+v", p)
	}
	if !privacy.Default.Status().Paused {
		t.Fatal("the reply said paused but the sensors were not")
	}
	if _, _, ok := store.Latest(); ok {
		t.Fatal("a screen picture from before the pause was kept")
	}

	resp, body = apiRequest(t, http.MethodPost, endpoint, token, `{"duration_seconds":300}`)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("replace: %d %s", resp.StatusCode, body)
	}
	if p := pauseReply(t, body); p.RemainingSeconds < 299 || p.RemainingSeconds > 300 {
		t.Fatalf("a new pause must replace the old one, not add to it: %+v", p)
	}

	resp, body = apiRequest(t, http.MethodPost, endpoint, token, `{"duration_seconds":0}`)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("resume: %d %s", resp.StatusCode, body)
	}
	if p := pauseReply(t, body); p.Paused || p.RemainingSeconds != 0 {
		t.Fatalf("resume reply = %+v", p)
	}
	if privacy.Default.Status().Paused {
		t.Fatal("resume did not end the pause")
	}
}

func TestPrivacyPauseEndpointRejectsBadRequestsWithoutChangingThePause(t *testing.T) {
	t.Cleanup(privacy.Default.Resume)
	_, base, token := startTestServer(t, configWith(allExpose()))
	endpoint := base + "/api/privacy/pause"
	privacy.Default.Pause(10 * time.Minute)
	before := privacy.Default.Status().Until

	for name, body := range map[string]string{
		"empty body":        ``,
		"missing duration":  `{}`,
		"null duration":     `{"duration_seconds":null}`,
		"negative":          `{"duration_seconds":-1}`,
		"over a day":        `{"duration_seconds":86401}`,
		"would overflow":    `{"duration_seconds":9223372036854775807}`,
		"fraction":          `{"duration_seconds":1.5}`,
		"text":              `{"duration_seconds":"900"}`,
		"not an object":     `900`,
		"not JSON":          `duration_seconds=900`,
		"misspelled option": `{"minutes":15}`,
	} {
		resp, reply := apiRequest(t, http.MethodPost, endpoint, token, body)
		if resp.StatusCode != http.StatusBadRequest || !strings.Contains(string(reply), `"success":false`) {
			t.Errorf("%s: %d %s", name, resp.StatusCode, reply)
		}
	}
	if resp, _ := apiRequest(t, http.MethodGet, endpoint, token, nil); resp.StatusCode != http.StatusMethodNotAllowed || resp.Header.Get("Allow") != http.MethodPost {
		t.Errorf("GET: %d, Allow %q", resp.StatusCode, resp.Header.Get("Allow"))
	}
	if resp, _ := apiRequest(t, http.MethodPost, endpoint, "wrong", `{"duration_seconds":0}`); resp.StatusCode != http.StatusUnauthorized {
		t.Errorf("wrong token: %d", resp.StatusCode)
	}
	if after := privacy.Default.Status(); !after.Paused || !after.Until.Equal(before) {
		t.Fatalf("a rejected request changed the pause: %+v", after)
	}

	if resp, body := apiRequest(t, http.MethodPost, endpoint, token, `{"duration_seconds":86400}`); resp.StatusCode != http.StatusOK {
		t.Errorf("exactly 24 hours should be accepted: %d %s", resp.StatusCode, body)
	}
}
