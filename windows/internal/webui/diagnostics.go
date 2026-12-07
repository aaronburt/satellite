package webui

import (
	"context"
	"encoding/json"
	"net/http"
	"strings"
	"time"

	"satellite/internal/config"
	"satellite/internal/diagnostics"
	"satellite/internal/homeassistant"
	"satellite/internal/mqtt"
	"satellite/internal/output"
)

func (s *Server) connectionDiagnostics() map[string]diagnostics.Snapshot {
	s.mu.Lock()
	webhook := s.telemetryWebhook
	ha := s.homeAssistant
	commands := s.homeAssistantCommands
	s.mu.Unlock()
	wh := diagnostics.Snapshot{Status: "unavailable", RecentErrors: []diagnostics.Event{}}
	if webhook != nil {
		wh = webhook.Diagnostics()
	}
	haDiag := diagnostics.Snapshot{Status: "unavailable", RecentErrors: []diagnostics.Event{}}
	if ha != nil {
		haDiag = ha.Diagnostics()
	}
	cmdDiag := diagnostics.Snapshot{Status: "unavailable", RecentErrors: []diagnostics.Event{}}
	if commands != nil {
		cmdDiag = commands.Diagnostics()
	}
	return map[string]diagnostics.Snapshot{
		"mqtt":                    s.mqttClient.Diagnostics(),
		"telemetry_webhook":       wh,
		"home_assistant":          haDiag,
		"home_assistant_commands": cmdDiag,
	}
}

// ReportingStatus is the summary shown by the status pill and the tray: see reportingStatus.
func (s *Server) ReportingStatus() string {
	return reportingStatus(config.Get(), s.mqttClient.Status(), s.connectionDiagnostics())
}

// reportingStatus summarises every output that is switched on for the status
// pill: "connected" when all of them work, "connecting" while any is still
// starting or retrying, "disconnected" when any has failed, and "none" when no
// output is configured. An unused MQTT broker never makes the pill red.
func reportingStatus(cfg config.Config, mqttStatus mqtt.Status, connections map[string]diagnostics.Snapshot) string {
	var states []string
	if strings.TrimSpace(cfg.MQTT.Broker) != "" {
		switch mqttStatus {
		case mqtt.StatusConnected:
			states = append(states, "connected")
		case mqtt.StatusConnecting:
			states = append(states, "connecting")
		default:
			states = append(states, "disconnected")
		}
	}
	httpOutputs := []struct {
		on  bool
		key string
	}{
		{cfg.HomeAssistant.Enabled && strings.TrimSpace(cfg.HomeAssistant.URL) != "", "home_assistant"},
		{cfg.TelemetryWebhook.Enabled && strings.TrimSpace(cfg.TelemetryWebhook.URL) != "", "telemetry_webhook"},
	}
	for _, o := range httpOutputs {
		if !o.on {
			continue
		}
		switch connections[o.key].Status {
		case "healthy":
			states = append(states, "connected")
		case "failed":
			states = append(states, "disconnected")
		default: // waiting for the first report, sending, retrying
			states = append(states, "connecting")
		}
	}
	if len(states) == 0 {
		return "none"
	}
	result := "connected"
	for _, st := range states {
		switch {
		case st == "disconnected":
			return "disconnected"
		case st == "connecting":
			result = "connecting"
		}
	}
	return result
}

func (s *Server) handleDiagnostics(w http.ResponseWriter, r *http.Request) {
	if !requireGET(w, r) {
		return
	}
	writeJSON(w, http.StatusOK, s.connectionDiagnostics())
}

func (s *Server) handleDiagnosticTest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		w.Header().Set("Allow", http.MethodPost)
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		Transport string `json:"transport"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeError(w, http.StatusBadRequest, "Choose mqtt, telemetry_webhook or home_assistant for the connection test.")
		return
	}
	cfg := config.Get()
	started := time.Now()
	var err error
	var problem diagnostics.Problem
	var message string
	switch req.Transport {
	case "mqtt":
		if strings.TrimSpace(cfg.MQTT.Broker) == "" {
			writeError(w, http.StatusBadRequest, "Save an MQTT broker address in Settings first.")
			return
		}
		err = mqtt.TestConnection(cfg.MQTT, cfg.TLS)
		if err != nil {
			problem = mqtt.ConnectionProblem(err)
		}
		message = "Broker connection and authentication succeeded. This test does not verify topic permissions or Home Assistant discovery."
	case "home_assistant":
		if !cfg.HomeAssistant.Enabled || strings.TrimSpace(cfg.HomeAssistant.URL) == "" {
			writeError(w, http.StatusBadRequest, "Enable and save Home Assistant reporting in Settings first.")
			return
		}
		client := &homeassistant.Client{TLS: func() config.TLSConfig { return cfg.TLS }}
		ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
		defer cancel()
		err = client.Check(ctx, cfg.HomeAssistant.URL, cfg.HomeAssistant.AccessToken)
		if err != nil {
			problem = homeassistant.Problem(err)
		}
		message = "Home Assistant accepted the access token and the Mobile App integration is loaded. This test registers nothing."
	case "telemetry_webhook":
		if !cfg.TelemetryWebhook.Enabled || strings.TrimSpace(cfg.TelemetryWebhook.URL) == "" {
			writeError(w, http.StatusBadRequest, "Enable and save a telemetry webhook in Settings first.")
			return
		}
		err = output.SendTest(cfg.TelemetryWebhook, cfg.TLS, cfg.NodeID, s.collector.Last())
		if err != nil {
			problem = output.WebhookProblem(err)
		}
		message = "The webhook accepted the test snapshot (HTTP 2xx). This does not verify downstream processing."
	default:
		writeError(w, http.StatusBadRequest, "Choose mqtt, telemetry_webhook or home_assistant for the connection test.")
		return
	}
	result := map[string]interface{}{
		"success":     err == nil,
		"duration_ms": time.Since(started).Milliseconds(),
		"message":     message,
	}
	if err != nil {
		result["message"] = problem.Message
		result["hint"] = problem.Hint
		result["code"] = problem.Code
	}
	writeJSON(w, http.StatusOK, result)
}
