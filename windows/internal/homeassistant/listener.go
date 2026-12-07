package homeassistant

import (
	"context"
	"fmt"
	"strings"
	"sync"
	"time"

	"satellite/internal/actions"
	"satellite/internal/config"
	"satellite/internal/diagnostics"
	"satellite/internal/logger"
)

// backoffFor is how long to wait after the failures-th failure in a row. Tests replace it.
var backoffFor = pushBackoff

var watchInterval = 5 * time.Second // how often a waiting or connected listener notices a settings change

// Listener keeps the push channel open for as long as Home Assistant is set up
// and at least one remote command is switched on, and runs the commands that
// arrive. It connects when it can, waits when it cannot, and reconnects after
// any failure, backing off up to five minutes.
type Listener struct {
	GetConfig func() config.Config
	// Registration returns the registration for the configured instance, if this computer has one yet.
	Registration func(config.Config) (Registration, bool)
	// Execute runs an action (actions.Registry.Execute).
	Execute func(action string) error
	// Dial opens the websocket. Defaults to DialWebsocket.
	Dial Dialer

	ctx    context.Context
	cancel context.CancelFunc
	done   chan struct{}

	commands chan string // commands wait here and run one at a time, in the order they arrived

	mu     sync.Mutex
	state  string
	diag   *diagnostics.Tracker
	failed bool
}

// NewListener returns a started Listener. Close stops it.
func NewListener(getConfig func() config.Config, registration func(config.Config) (Registration, bool), execute func(string) error) *Listener {
	ctx, cancel := context.WithCancel(context.Background())
	l := &Listener{
		GetConfig: getConfig, Registration: registration, Execute: execute, Dial: DialWebsocket,
		ctx: ctx, cancel: cancel, done: make(chan struct{}), commands: make(chan string, commandQueue), diag: diagnostics.New(),
	}
	go l.runCommands()
	go l.run()
	return l
}

// Close stops the listener and waits for it to finish.
func (l *Listener) Close() {
	l.cancel()
	<-l.done
}

// target is what the listener should be connected to, and a key that changes
// whenever it should reconnect.
type target struct {
	url, token, webhookID, key string
	tls                        config.TLSConfig
}

func (l *Listener) target() (target, bool) {
	cfg := l.GetConfig()
	ha := cfg.HomeAssistant
	if !usable(ha) || strings.TrimSpace(ha.AccessToken) == "" || !actions.AcceptsCommands(cfg.Expose) {
		return target{}, false
	}
	reg, ok := l.Registration(cfg)
	if !ok || reg.WebhookID == "" {
		return target{}, false
	}
	t := target{url: WebsocketURL(ha.URL), token: ha.AccessToken, webhookID: reg.WebhookID, tls: cfg.TLS}
	t.key = fmt.Sprintf("%s\x00%s\x00%s\x00%+v", t.url, t.token, t.webhookID, cfg.TLS)
	return t, true
}

func (l *Listener) setState(s string) {
	l.mu.Lock()
	l.state = s
	l.mu.Unlock()
}

func (l *Listener) run() {
	defer close(l.done)
	failures := 0
	for l.ctx.Err() == nil {
		t, ok := l.target()
		if !ok {
			l.setState("waiting")
			failures = 0
			l.pause(watchInterval, "")
			continue
		}
		end := l.connectOnce(t)
		switch {
		case l.ctx.Err() != nil:
			return
		case end.Kind == endUnauthorized || end.Kind == endRefused:
			failures = 100 // waits the longest: only a settings change helps
		case end.Kind == endClosed && end.Subscribed:
			failures = 1 // it worked: reconnect promptly, then back off
		default:
			failures++
		}
		delay := backoffFor(failures)
		l.diag.RetryAt(time.Now().Add(delay))
		l.setState("retrying")
		l.pause(delay, t.key)
		l.diag.RetryAt(time.Time{})
	}
}

// pause waits for d, but returns early if the listener is closed or, when key is
// not empty, the settings it connected with change.
func (l *Listener) pause(d time.Duration, key string) {
	deadline := time.After(d)
	tick := time.NewTicker(watchInterval)
	defer tick.Stop()
	for {
		select {
		case <-l.ctx.Done():
			return
		case <-deadline:
			return
		case <-tick.C:
			if key == "" {
				return
			}
			if t, ok := l.target(); !ok || t.key != key {
				return
			}
		}
	}
}

// connectOnce makes one connection and runs it to its end.
func (l *Listener) connectOnce(t target) sessionEnd {
	l.setState("connecting")
	l.diag.Attempt()
	ctx, cancel := context.WithCancel(l.ctx)
	defer cancel()

	conn, err := l.Dial(ctx, t.url, t.tls)
	if err != nil {
		l.noteFailure("connect", err, endClosed)
		return sessionEnd{Kind: endClosed, Err: err}
	}
	defer conn.Close()

	// Closing the connection is what makes a blocked Read return.
	go func() {
		tick := time.NewTicker(watchInterval)
		defer tick.Stop()
		for {
			select {
			case <-ctx.Done():
				_ = conn.Close()
				return
			case <-tick.C:
				if now, ok := l.target(); !ok || now.key != t.key {
					cancel() // the settings changed: connect again with the new ones
				}
			}
		}
	}()

	end := runSession(conn, t.token, t.webhookID, func() {
		l.setState("connected")
		l.diag.Connected()
		l.mu.Lock()
		recovered := l.failed
		l.failed = false
		l.mu.Unlock()
		if recovered {
			logger.Info("home_assistant", "Home Assistant remote commands are listening again")
		}
	}, l.runCommand)
	if ctx.Err() == nil {
		l.noteFailure("connect", end.Err, end.Kind)
	}
	if end.Subscribed {
		l.diag.Disconnected()
	}
	return end
}

func (l *Listener) noteFailure(op string, err error, kind endKind) {
	var problem diagnostics.Problem
	switch {
	case kind == endUnauthorized:
		problem = diagnostics.Problem{Code: "authorization", Message: "Home Assistant refused the access token for remote commands.",
			Hint: "Create a new long-lived access token in your Home Assistant profile and save it in Settings."}
	case kind == endRefused:
		problem = diagnostics.Problem{Code: "rejected", Message: "Home Assistant refused to send commands to this computer.",
			Hint: "The registration may have been removed in Home Assistant, or belongs to another user. Remove it and let the agent register again."}
	case err != nil:
		problem = diagnostics.Explain(err)
	default:
		return
	}
	l.diag.Failed(op, problem)
	l.mu.Lock()
	first := !l.failed
	l.failed = true
	l.mu.Unlock()
	if first {
		logger.Warn("home_assistant", "Home Assistant remote commands are not working: "+problem.Message)
	}
}

// commandQueue is how many commands can wait while one runs. Home Assistant
// does not send commands in bursts, so a full queue means something is stuck.
const commandQueue = 32

// runCommand queues one command if its switch is on. Commands run in the order
// they arrived, but not on the connection's read loop, so a slow action cannot
// make the connection time out.
func (l *Listener) runCommand(action string) {
	if !actions.Allowed(l.GetConfig().Expose, action) {
		logger.Warn("home_assistant", fmt.Sprintf("Ignoring remote command %q: not enabled in settings", action))
		return
	}
	select {
	case l.commands <- action:
	default:
		logger.Warn("home_assistant", fmt.Sprintf("Dropping remote command %q: too many are waiting", action))
	}
}

func (l *Listener) runCommands() {
	for {
		select {
		case <-l.ctx.Done():
			return
		case action := <-l.commands:
			// The switch may have been turned off while the command waited.
			if !actions.Allowed(l.GetConfig().Expose, action) {
				logger.Warn("home_assistant", fmt.Sprintf("Ignoring remote command %q: not enabled in settings", action))
				continue
			}
			logger.Info("home_assistant", fmt.Sprintf("Received remote command from Home Assistant: %s", action))
			if err := l.Execute(action); err != nil {
				logger.Warn("home_assistant", fmt.Sprintf("Remote command %q failed: %v", action, err))
			}
		}
	}
}

// Diagnostics reports the health of the command channel for the Diagnostics tab.
func (l *Listener) Diagnostics() diagnostics.Snapshot {
	cfg := l.GetConfig()
	l.mu.Lock()
	state := l.state
	l.mu.Unlock()
	status := state
	switch {
	case !cfg.HomeAssistant.Enabled || !actions.AcceptsCommands(cfg.Expose):
		status = "disabled"
	case state == "" || state == "waiting":
		status = "waiting"
	}
	s := l.diag.Snapshot(status)
	if status == "retrying" && s.CurrentError != nil {
		s.Status = "failed"
	}
	return s
}
