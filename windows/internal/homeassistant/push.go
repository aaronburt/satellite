package homeassistant

import (
	"encoding/json"
	"strings"
	"time"

	"satellite/internal/actions"
)

// commandNames are the messages that mean something: the canonical action names.
var commandNames = actions.Commands

// Home Assistant's local push channel is how a remote command reaches this
// computer without opening a port. The agent opens Home Assistant's websocket
// API, signs in with the access token and subscribes with
// mobile_app/push_notification_channel. Every notification sent to
// notify.mobile_app_<this computer> then arrives as an event on that
// connection. The agent does not show them: it reads the message as a command.
//
// The message is the name of the action, exactly as the MQTT command topic
// takes it: lock, display_sleep, media_play_pause, media_next, volume_up and so
// on (see actions.Commands). Anything else is ignored, so an ordinary
// notification can never run something by accident, and aliases such as "next"
// or "stop" are not accepted. A command only runs if its switch is on in the
// settings, the same rule as over MQTT.

// subscriptionID is the request id the subscription is made under; its events
// carry the same id.
const subscriptionID = 1

// WebsocketURL is Home Assistant's websocket endpoint for the instance at baseURL.
func WebsocketURL(baseURL string) string {
	r := root(baseURL)
	switch {
	case strings.HasPrefix(strings.ToLower(r), "https://"):
		r = "wss://" + r[len("https://"):]
	case strings.HasPrefix(strings.ToLower(r), "http://"):
		r = "ws://" + r[len("http://"):]
	}
	return r + "/api/websocket"
}

func jsonString(v map[string]any) []byte {
	b, _ := json.Marshal(v)
	return b
}

// AuthMessage signs in with the long-lived access token.
func AuthMessage(token string) []byte {
	return jsonString(map[string]any{"type": "auth", "access_token": token})
}

// SubscribeMessage opens the channel. support_confirm makes Home Assistant wait
// for a confirmation before it treats a push as delivered.
func SubscribeMessage(webhookID string) []byte {
	return jsonString(map[string]any{
		"id": subscriptionID, "type": "mobile_app/push_notification_channel",
		"webhook_id": webhookID, "support_confirm": true,
	})
}

// ConfirmMessage tells Home Assistant a push arrived. Without it Home Assistant
// gives up on the connection and falls back to other ways of notifying.
func ConfirmMessage(requestID int, webhookID, confirmID string) []byte {
	return jsonString(map[string]any{
		"id": requestID, "type": "mobile_app/push_notification_confirm",
		"webhook_id": webhookID, "confirm_id": confirmID,
	})
}

type inboundKind int

const (
	inIgnored inboundKind = iota
	inAuthRequired
	inAuthOK
	inAuthInvalid
	inResult
	inEvent
)

// inbound is one frame from Home Assistant, reduced to what the agent needs.
type inbound struct {
	Kind      inboundKind
	ID        int
	Success   bool   // inResult
	Message   string // inEvent: the notification text
	ConfirmID string // inEvent
}

func parseInbound(frame []byte) inbound {
	var m struct {
		Type    string `json:"type"`
		ID      int    `json:"id"`
		Success bool   `json:"success"`
		Event   *struct {
			Message   string `json:"message"`
			ConfirmID string `json:"hass_confirm_id"`
		} `json:"event"`
	}
	if json.Unmarshal(frame, &m) != nil {
		return inbound{}
	}
	switch m.Type {
	case "auth_required":
		return inbound{Kind: inAuthRequired}
	case "auth_ok":
		return inbound{Kind: inAuthOK}
	case "auth_invalid":
		return inbound{Kind: inAuthInvalid}
	case "result":
		return inbound{Kind: inResult, ID: m.ID, Success: m.Success}
	case "event":
		if m.Event != nil {
			return inbound{Kind: inEvent, ID: m.ID, Message: m.Event.Message, ConfirmID: m.Event.ConfirmID}
		}
	}
	return inbound{}
}

// CommandFor returns the action a notification message asks for. Only the exact
// canonical action names count; see the note at the top of this file.
func CommandFor(message string) (string, bool) {
	name := strings.ToLower(strings.TrimSpace(message))
	for _, action := range commandNames {
		if name == action {
			return action, true
		}
	}
	return "", false
}

// Conn is one open websocket. Read returns the next text frame and fails when
// the connection ends, for any reason.
type Conn interface {
	Read() ([]byte, error)
	Write(frame []byte) error
	Close() error
}

type endKind int

const (
	// endClosed: the connection ended. subscribed says whether it ever worked, which decides how soon to retry.
	endClosed endKind = iota
	// endUnauthorized: Home Assistant did not accept the token; trying again cannot help.
	endUnauthorized
	// endRefused: Home Assistant refused the subscription (the registration is gone, or is another user's).
	endRefused
)

type sessionEnd struct {
	Kind       endKind
	Subscribed bool
	Err        error
}

// runSession is one connection's conversation, from the greeting to the end:
// sign in, subscribe, then hand every command that arrives to onCommand,
// confirming each push first so Home Assistant knows it got through.
func runSession(conn Conn, token, webhookID string, onSubscribed func(), onCommand func(action string)) sessionEnd {
	subscribed := false
	nextID := subscriptionID + 1
	for {
		frame, err := conn.Read()
		if err != nil {
			return sessionEnd{Kind: endClosed, Subscribed: subscribed, Err: err}
		}
		in := parseInbound(frame)
		switch in.Kind {
		case inAuthRequired:
			if err := conn.Write(AuthMessage(token)); err != nil {
				return sessionEnd{Kind: endClosed, Err: err}
			}
		case inAuthOK:
			if err := conn.Write(SubscribeMessage(webhookID)); err != nil {
				return sessionEnd{Kind: endClosed, Err: err}
			}
		case inAuthInvalid:
			return sessionEnd{Kind: endUnauthorized}
		case inResult:
			if in.ID != subscriptionID {
				continue
			}
			if !in.Success {
				return sessionEnd{Kind: endRefused}
			}
			subscribed = true
			if onSubscribed != nil {
				onSubscribed()
			}
		case inEvent:
			if in.ID != subscriptionID {
				continue
			}
			if in.ConfirmID != "" {
				if err := conn.Write(ConfirmMessage(nextID, webhookID, in.ConfirmID)); err != nil {
					return sessionEnd{Kind: endClosed, Subscribed: subscribed, Err: err}
				}
				nextID++
			}
			if action, ok := CommandFor(in.Message); ok {
				onCommand(action)
			}
		}
	}
}

// pushBackoff is how long to wait before reconnecting after the failures-th
// failure in a row: 2 s, 4 s, 8 s and so on up to five minutes.
func pushBackoff(failures int) time.Duration {
	if failures <= 0 {
		return 0
	}
	const first, max = 2 * time.Second, 5 * time.Minute
	d := first
	for i := 1; i < failures && d < max; i++ {
		d *= 2
	}
	if d > max {
		d = max
	}
	return d
}
