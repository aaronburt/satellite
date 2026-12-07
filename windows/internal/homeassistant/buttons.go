package homeassistant

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strings"
	"time"

	"satellite/internal/actions"
	"satellite/internal/capabilities"
	"satellite/internal/config"
	"satellite/internal/output"
)

// The mobile app integration can only create sensors, so the one-tap buttons
// for the commands (lock, sleep displays, media) are template button helpers:
// the "Template" helper a person makes under Settings, Devices & services,
// Helpers, attached to this computer's device. Each one calls
// notify.mobile_app_<computer> with the action name, which the command channel
// (listener.go) receives. They are created through Home Assistant's own config
// flow, so the access token's user must be an administrator.
//
// Adding them is safe to repeat: a helper whose name already exists is left
// alone. Removing them is done in Home Assistant, by deleting the helpers.

// Button is one helper: the command it sends and the name it has in Home Assistant.
type Button struct {
	Action string
	Label  string
}

var allButtons = []Button{
	{"lock", "Lock"},
	{"display_sleep", "Sleep displays"},
	{"media_play_pause", "Play/pause"},
	{"media_next", "Next track"},
	{"media_prev", "Previous track"},
	{"media_stop", "Stop"},
	{"volume_mute", "Mute"},
	{"volume_up", "Volume up"},
	{"volume_down", "Volume down"},
}

// WantedButtons are the buttons whose command is switched on and supported: a
// button for a command that is off would do nothing.
func WantedButtons(expose config.ExposeConfig, caps capabilities.PlatformCapabilities) []Button {
	var out []Button
	for _, b := range allButtons {
		if !actions.Allowed(expose, b.Action) {
			continue
		}
		feature := "media_control"
		switch b.Action {
		case "lock":
			feature = "remote_lock"
		case "display_sleep":
			feature = "display_state"
		}
		if caps.IsSupported(feature) {
			out = append(out, b)
		}
	}
	return out
}

// ButtonTitle is the helper's name, which is also how a repeat run recognises it.
func ButtonTitle(deviceName string, b Button) string {
	return strings.TrimSpace(deviceName) + " " + b.Label
}

// NotifyService is Home Assistant's name for this computer's notify service:
// slugify(device name) after mobile_app_. It follows Home Assistant's rule
// closely (ASCII, lower case, runs of anything else become _). The real list of
// services is checked before anything is created, so a name it gets wrong is
// reported instead of producing a button that does nothing.
func NotifyService(deviceName string) string { return "mobile_app_" + slugify(deviceName) }

var accentFolds = map[rune]string{
	'à': "a", 'á': "a", 'â': "a", 'ã': "a", 'ä': "a", 'å': "a", 'æ': "ae", 'ç': "c",
	'è': "e", 'é': "e", 'ê': "e", 'ë': "e", 'ì': "i", 'í': "i", 'î': "i", 'ï': "i",
	'ñ': "n", 'ò': "o", 'ó': "o", 'ô': "o", 'õ': "o", 'ö': "o", 'ø': "o",
	'ù': "u", 'ú': "u", 'û': "u", 'ü': "u", 'ý': "y", 'ÿ': "y", 'ß': "ss", 'ł': "l",
}

func slugify(s string) string {
	var b strings.Builder
	pendingSep := false
	for _, r := range strings.ToLower(s) {
		if r == '\'' || r == '’' {
			continue
		}
		part := ""
		switch {
		case r >= 'a' && r <= 'z', r >= '0' && r <= '9':
			part = string(r)
		default:
			part = accentFolds[r]
		}
		if part == "" {
			pendingSep = b.Len() > 0
			continue
		}
		if pendingSep {
			b.WriteByte('_')
			pendingSep = false
		}
		b.WriteString(part)
	}
	return b.String()
}

// ButtonsResult says how adding the buttons ended.
type ButtonsResult struct {
	Code         string `json:"code"`
	Created      int    `json:"created,omitempty"`
	AlreadyThere int    `json:"already_there,omitempty"`
	Detail       string `json:"detail,omitempty"`
}

// Result codes.
const (
	ButtonsDone              = "done"
	ButtonsNoControls        = "no_controls"
	ButtonsNotConfigured     = "not_configured"
	ButtonsUnreachable       = "unreachable"
	ButtonsRefused           = "refused"
	ButtonsNotAllowed        = "not_allowed"
	ButtonsDeviceNotFound    = "device_not_found"
	ButtonsNotifyUnavailable = "notify_unavailable"
	ButtonsFailed            = "failed"
)

// OK reports whether the buttons are in Home Assistant now.
func (r ButtonsResult) OK() bool { return r.Code == ButtonsDone }

// Message explains the result to a person.
func (r ButtonsResult) Message() string {
	switch r.Code {
	case ButtonsDone:
		switch {
		case r.Created == 0:
			return fmt.Sprintf("All %d buttons are already in Home Assistant.", r.AlreadyThere)
		case r.AlreadyThere == 0:
			return fmt.Sprintf("Added %d buttons to this computer's device in Home Assistant.", r.Created)
		}
		return fmt.Sprintf("Added %d buttons to this computer's device in Home Assistant; %d were already there.", r.Created, r.AlreadyThere)
	case ButtonsNoControls:
		return "Switch on a command first (Remote lock, Display power or Media commands): a button for a command that is off would do nothing."
	case ButtonsNotConfigured:
		return "Save the Home Assistant URL and an access token first."
	case ButtonsNotAllowed:
		return "Home Assistant refused the access token, or its user is not an administrator. Only administrators can create helpers; use a token from an administrator's profile."
	case ButtonsDeviceNotFound:
		return "Home Assistant has no device for this computer yet. It appears after the first report; try again in a minute."
	case ButtonsNotifyUnavailable:
		return "Home Assistant has no " + r.Detail + " service, so a button could not reach this computer. Check that the Mobile App integration lists this computer."
	case ButtonsUnreachable:
		return "Could not reach Home Assistant: " + r.Detail
	case ButtonsRefused:
		return "Home Assistant refused a question: " + r.Detail
	}
	msg := fmt.Sprintf("Home Assistant would not create a button (%d were made first)", r.Created)
	if r.Detail != "" {
		msg += ": " + r.Detail
	}
	return msg + "."
}

// ButtonInstaller adds the buttons.
type ButtonInstaller struct {
	// TLS returns the current mutual TLS settings. Nil means none.
	TLS func() config.TLSConfig
	// Dial opens Home Assistant's websocket. Defaults to DialWebsocket.
	Dial Dialer
}

const buttonsTimeout = 30 * time.Second

// Add creates the buttons that are wanted and missing. device is this computer
// as registered with Home Assistant.
func (b *ButtonInstaller) Add(ctx context.Context, ha config.HomeAssistantConfig, tlsCfg config.TLSConfig, device DeviceInfo, buttons []Button) ButtonsResult {
	switch {
	case !usable(ha) || strings.TrimSpace(ha.AccessToken) == "":
		return ButtonsResult{Code: ButtonsNotConfigured}
	case len(buttons) == 0:
		return ButtonsResult{Code: ButtonsNoControls}
	}
	ctx, cancel := context.WithTimeout(ctx, buttonsTimeout)
	defer cancel()

	service := NotifyService(device.DeviceName)
	facts, failure := b.gather(ctx, ha, tlsCfg, device, service)
	if failure != nil {
		return *failure
	}

	var missing []Button
	for _, btn := range buttons {
		if !facts.existing[ButtonTitle(device.DeviceName, btn)] {
			missing = append(missing, btn)
		}
	}
	client := &Client{TLS: func() config.TLSConfig { return tlsCfg }}
	for created, btn := range missing {
		title := ButtonTitle(device.DeviceName, btn)
		if failure := b.create(ctx, client, ha, title, service, btn, facts.deviceID, created); failure != nil {
			return *failure
		}
	}
	return ButtonsResult{Code: ButtonsDone, Created: len(missing), AlreadyThere: len(buttons) - len(missing)}
}

type haFacts struct {
	deviceID string
	existing map[string]bool
}

// gather asks Home Assistant, over its websocket, which device is this computer,
// whether its notify service exists and which template helpers exist already.
func (b *ButtonInstaller) gather(ctx context.Context, ha config.HomeAssistantConfig, tlsCfg config.TLSConfig, device DeviceInfo, service string) (*haFacts, *ButtonsResult) {
	dial := b.Dial
	if dial == nil {
		dial = DialWebsocket
	}
	address := WebsocketURL(ha.URL)
	conn, err := dial(ctx, address, tlsCfg)
	if err != nil {
		return nil, &ButtonsResult{Code: ButtonsUnreachable, Detail: Problem(err).Message}
	}
	defer conn.Close()
	// Closing the connection is what makes a blocked Read return when time runs out.
	go func() { <-ctx.Done(); _ = conn.Close() }()
	timedOut := func(step string) *ButtonsResult {
		if ctx.Err() != nil {
			return &ButtonsResult{Code: ButtonsUnreachable, Detail: fmt.Sprintf("no answer from %s within %s while %s", address, buttonsTimeout, step)}
		}
		return &ButtonsResult{Code: ButtonsUnreachable, Detail: fmt.Sprintf("the connection ended while %s", step)}
	}

	if err := authenticate(conn, ha.AccessToken); err != nil {
		if errors.Is(err, errNotAllowed) {
			return nil, &ButtonsResult{Code: ButtonsNotAllowed}
		}
		return nil, timedOut("signing in")
	}
	devices, failure := ask(conn, 1, map[string]any{"type": "config/device_registry/list"}, "asking for the device list", timedOut)
	if failure != nil {
		return nil, failure
	}
	deviceID := findDevice(devices, device.DeviceID)
	if deviceID == "" {
		return nil, &ButtonsResult{Code: ButtonsDeviceNotFound}
	}
	services, failure := ask(conn, 2, map[string]any{"type": "get_services"}, "asking for the service list", timedOut)
	if failure != nil {
		return nil, failure
	}
	if !hasNotifyService(services, service) {
		return nil, &ButtonsResult{Code: ButtonsNotifyUnavailable, Detail: "notify." + service}
	}
	entries, failure := ask(conn, 3, map[string]any{"type": "config_entries/get", "domain": "template"}, "asking for the helper list", timedOut)
	if failure != nil {
		return nil, failure
	}
	return &haFacts{deviceID: deviceID, existing: existingTitles(entries)}, nil
}

var errNotAllowed = errors.New("Home Assistant refused the access token")

// authenticate signs in to the websocket.
func authenticate(conn Conn, token string) error {
	for {
		frame, err := conn.Read()
		if err != nil {
			return err
		}
		switch parseInbound(frame).Kind {
		case inAuthRequired:
			if err := conn.Write(AuthMessage(token)); err != nil {
				return err
			}
		case inAuthOK:
			return nil
		case inAuthInvalid:
			return errNotAllowed
		}
	}
}

// ask sends request under id and returns what Home Assistant answered.
func ask(conn Conn, id int, request map[string]any, step string, ended func(step string) *ButtonsResult) (json.RawMessage, *ButtonsResult) {
	request["id"] = id
	frame, _ := json.Marshal(request)
	if err := conn.Write(frame); err != nil {
		return nil, ended(step)
	}
	for {
		data, err := conn.Read()
		if err != nil {
			return nil, ended(step)
		}
		var reply struct {
			ID      int             `json:"id"`
			Type    string          `json:"type"`
			Success bool            `json:"success"`
			Result  json.RawMessage `json:"result"`
			Error   struct {
				Code string `json:"code"`
			} `json:"error"`
		}
		if json.Unmarshal(data, &reply) != nil || reply.Type != "result" || reply.ID != id {
			continue
		}
		if reply.Success {
			return reply.Result, nil
		}
		// "unauthorized" is Home Assistant saying the token's user is not an administrator.
		if reply.Error.Code == "unauthorized" {
			return nil, &ButtonsResult{Code: ButtonsNotAllowed}
		}
		code := reply.Error.Code
		if code == "" {
			code = "no reason given"
		}
		return nil, &ButtonsResult{Code: ButtonsRefused, Detail: step + ": " + code}
	}
}

// findDevice returns Home Assistant's id of this computer's device: the one
// whose identifiers include mobile_app and the device id sent at registration.
func findDevice(registry json.RawMessage, deviceID string) string {
	var devices []struct {
		ID          string     `json:"id"`
		Identifiers [][]string `json:"identifiers"`
	}
	if json.Unmarshal(registry, &devices) != nil {
		return ""
	}
	for _, d := range devices {
		for _, ident := range d.Identifiers {
			if len(ident) >= 2 && ident[0] == "mobile_app" && ident[1] == deviceID {
				return d.ID
			}
		}
	}
	return ""
}

func hasNotifyService(services json.RawMessage, service string) bool {
	var all map[string]map[string]json.RawMessage
	if json.Unmarshal(services, &all) != nil {
		return false
	}
	_, ok := all["notify"][service]
	return ok
}

func existingTitles(entries json.RawMessage) map[string]bool {
	var list []struct {
		Title string `json:"title"`
	}
	out := map[string]bool{}
	if json.Unmarshal(entries, &list) == nil {
		for _, e := range list {
			out[e.Title] = true
		}
	}
	return out
}

func flowURL(baseURL, flowID string) string {
	u := root(baseURL) + "/api/config/config_entries/flow"
	if flowID != "" {
		u += "/" + flowID
	}
	return u
}

// flowStep reads a config flow answer: its type (menu, form, create_entry,
// abort) and flow id.
func flowStep(body []byte) (kind, flowID string) {
	var s struct {
		Type   string `json:"type"`
		FlowID string `json:"flow_id"`
	}
	_ = json.Unmarshal(body, &s)
	return s.Type, s.FlowID
}

func buttonForm(title, service string, btn Button, haDeviceID string) []byte {
	b, _ := json.Marshal(map[string]any{
		"name":      title,
		"press":     []any{map[string]any{"action": "notify." + service, "data": map[string]any{"message": btn.Action}}},
		"device_id": haDeviceID,
	})
	return b
}

// create runs the template helper's config flow: start, pick "button", submit
// the form. It returns nil when the helper exists now, otherwise why not,
// reporting createdBefore as made so far.
func (b *ButtonInstaller) create(ctx context.Context, c *Client, ha config.HomeAssistantConfig, title, service string, btn Button, haDeviceID string, createdBefore int) *ButtonsResult {
	token := ha.AccessToken
	started, err := c.post(ctx, flowURL(ha.URL, ""), mustJSON(map[string]any{"handler": "template", "show_advanced_options": false}), token)
	if err != nil {
		return buttonFailure(err, createdBefore)
	}
	_, flowID := flowStep(started)
	if flowID == "" {
		return &ButtonsResult{Code: ButtonsFailed, Created: createdBefore, Detail: "Home Assistant did not start the helper flow"}
	}
	flow := flowURL(ha.URL, flowID)
	abandon := func(err error) *ButtonsResult {
		// Close the flow so it does not linger in Home Assistant.
		_, _ = c.do(context.WithoutCancel(ctx), http.MethodDelete, flow, nil, token)
		return buttonFailure(err, createdBefore)
	}

	chosen, err := c.post(ctx, flow, mustJSON(map[string]any{"next_step_id": "button"}), token)
	if err != nil {
		return abandon(err)
	}
	if kind, _ := flowStep(chosen); kind != "form" {
		return abandon(fmt.Errorf("the helper flow answered %q instead of a form", kind))
	}
	submitted, err := c.post(ctx, flow, buttonForm(title, service, btn, haDeviceID), token)
	if err != nil {
		return abandon(err)
	}
	if kind, _ := flowStep(submitted); kind != "create_entry" {
		return abandon(fmt.Errorf("the helper flow answered %q instead of creating the button", kind))
	}
	return nil
}

func mustJSON(v any) []byte {
	b, _ := json.Marshal(v)
	return b
}

// buttonFailure explains a call that did not succeed.
func buttonFailure(err error, createdBefore int) *ButtonsResult {
	var status *output.StatusError
	if errors.As(err, &status) {
		if status.Code == http.StatusUnauthorized || status.Code == http.StatusForbidden {
			return &ButtonsResult{Code: ButtonsNotAllowed, Created: createdBefore}
		}
		return &ButtonsResult{Code: ButtonsFailed, Created: createdBefore, Detail: fmt.Sprintf("HTTP %d", status.Code)}
	}
	var perm *PermanentError
	if errors.As(err, &perm) || strings.Contains(err.Error(), "helper flow") {
		return &ButtonsResult{Code: ButtonsFailed, Created: createdBefore, Detail: err.Error()}
	}
	return &ButtonsResult{Code: ButtonsUnreachable, Created: createdBefore, Detail: Problem(err).Message}
}
