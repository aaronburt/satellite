package actions

import (
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"sync"
	"time"

	"satellite/internal/config"
	"satellite/internal/logger"
	"satellite/internal/telemetry"
)

var ErrActionNotFound = errors.New("action not recognized")

var ErrLockCooldown = errors.New("lock cooldown active")

type Handler func() error

type StatusProvider func() string

type Executor interface {
	LockWorkstation() error
	TogglePlayPause() error
	NextTrack() error
	PreviousTrack() error
	Stop() error
	ToggleMute() error
	VolumeUp() error
	VolumeDown() error
	SleepDisplays() error
}

type systemExecutor struct{}

func (systemExecutor) LockWorkstation() error {
	return LockWorkstation()
}

func (systemExecutor) TogglePlayPause() error {
	return TogglePlayPause()
}

func (systemExecutor) NextTrack() error {
	return NextTrack()
}

func (systemExecutor) PreviousTrack() error {
	return PreviousTrack()
}

func (systemExecutor) Stop() error {
	return Stop()
}

func (systemExecutor) ToggleMute() error {
	return ToggleMute()
}

func (systemExecutor) VolumeUp() error {
	return VolumeUp()
}

func (systemExecutor) VolumeDown() error {
	return VolumeDown()
}

func (systemExecutor) SleepDisplays() error {
	return telemetry.SleepDisplays()
}

type Registry struct {
	lockMu         sync.Mutex
	lastLock       time.Time
	lockCooldown   func() time.Duration
	now            func() time.Time
	mu             sync.RWMutex
	handlers       map[string]Handler
	statusProvider StatusProvider
	executor       Executor
}

type CommandMessage struct {
	Action  string `json:"action"`
	Command string `json:"command"`
}

func NewRegistry() *Registry {
	return NewRegistryWithExecutor(systemExecutor{})
}

func NewRegistryWithExecutor(exec Executor) *Registry {
	if exec == nil {
		exec = systemExecutor{}
	}
	return &Registry{
		lockCooldown: func() time.Duration { return time.Duration(config.Get().LockCooldownSeconds()) * time.Second },
		now:          time.Now,
		handlers:     make(map[string]Handler),
		executor:     exec,
	}
}

func (r *Registry) getExecutor() Executor {
	if r.executor != nil {
		return r.executor
	}
	return systemExecutor{}
}

func (r *Registry) SetStatusProvider(sp StatusProvider) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.statusProvider = sp
}

func (r *Registry) getStatus() string {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if r.statusProvider != nil {
		return r.statusProvider()
	}
	return ""
}

func normalizeAction(name string) string {
	key := strings.ToLower(strings.TrimSpace(name))
	switch key {
	case "lock", "lock_workstation":
		return "lock"
	case "media_play_pause", "play_pause":
		return "media_play_pause"
	case "media_play", "play":
		return "media_play"
	case "media_pause", "pause":
		return "media_pause"
	case "media_next", "next_track", "next":
		return "media_next"
	case "media_prev", "media_previous", "previous_track", "prev_track", "prev", "previous":
		return "media_prev"
	case "media_stop", "stop":
		return "media_stop"
	case "volume_mute", "mute":
		return "volume_mute"
	case "volume_up":
		return "volume_up"
	case "volume_down":
		return "volume_down"
	case "display_sleep", "sleep_displays", "monitor_off":
		return "display_sleep"
	default:
		return key
	}
}

func (r *Registry) Register(name string, handler Handler) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.handlers[normalizeAction(name)] = handler
}

func (r *Registry) Execute(actionName string) error {
	key := normalizeAction(actionName)
	if key == "lock" {
		r.lockMu.Lock()
		now := r.now()
		cooldown := r.lockCooldown()
		if !r.lastLock.IsZero() && now.Sub(r.lastLock) < cooldown {
			remaining := cooldown - now.Sub(r.lastLock)
			r.lockMu.Unlock()
			return fmt.Errorf("%w: try again in %s", ErrLockCooldown, ((remaining+time.Second-1)/time.Second)*time.Second)
		}
		r.lastLock = now
		r.lockMu.Unlock()
	}

	r.mu.RLock()
	customHandler, hasCustom := r.handlers[key]
	r.mu.RUnlock()

	if hasCustom {
		return customHandler()
	}

	logger.Info("action", fmt.Sprintf("Executing action: %s", key))

	var err error
	exec := r.getExecutor()
	switch key {
	case "lock":
		err = exec.LockWorkstation()
	case "media_play_pause":
		err = exec.TogglePlayPause()
	case "media_play":
		if strings.ToLower(r.getStatus()) != "playing" {
			err = exec.TogglePlayPause()
		}
	case "media_pause":
		if strings.ToLower(r.getStatus()) == "playing" {
			err = exec.TogglePlayPause()
		}
	case "media_next":
		err = exec.NextTrack()
	case "media_prev":
		err = exec.PreviousTrack()
	case "media_stop":
		err = exec.Stop()
	case "volume_mute":
		err = exec.ToggleMute()
	case "volume_up":
		err = exec.VolumeUp()
	case "volume_down":
		err = exec.VolumeDown()
	case "display_sleep":
		err = exec.SleepDisplays()
	default:
		logger.Warn("action", fmt.Sprintf("Unrecognized action requested: %s", actionName))
		return fmt.Errorf("%w: %s", ErrActionNotFound, actionName)
	}

	if err != nil {
		logger.Error("action", fmt.Sprintf("Action %s failed: %v", key, err))
	}
	return err
}

// Canonical returns the canonical name for an action or one of its aliases,
// e.g. "next_track" -> "media_next". Unknown names are lower-cased and trimmed.
func Canonical(name string) string {
	return normalizeAction(name)
}

// ParsePayload extracts the canonical action name from a command payload,
// which is either plain text ("lock") or JSON ({"action":"lock"} or
// {"command":"lock"}).
func ParsePayload(raw []byte) (string, error) {
	trimmed := strings.TrimSpace(string(raw))
	if trimmed == "" {
		return "", errors.New("empty command payload")
	}

	var msg CommandMessage
	if err := json.Unmarshal(raw, &msg); err == nil {
		action := msg.Action
		if action == "" {
			action = msg.Command
		}
		if action != "" {
			return normalizeAction(action), nil
		}
	}
	return normalizeAction(trimmed), nil
}

func (r *Registry) ExecutePayload(raw []byte) error {
	action, err := ParsePayload(raw)
	if err != nil {
		return err
	}
	return r.Execute(action)
}

// Commands lists every action a remote command can ask for, by canonical name.
var Commands = []string{
	"lock", "display_sleep",
	"media_play_pause", "media_play", "media_pause", "media_next", "media_prev", "media_stop",
	"volume_mute", "volume_up", "volume_down",
}

// Allowed reports whether the settings let a remote command run. It is the one
// rule for every way a command can arrive (MQTT, Home Assistant): an action is
// refused unless its switch is on, and unknown actions are always refused.
func Allowed(e config.ExposeConfig, action string) bool {
	switch action {
	case "lock":
		return e.RemoteLock
	case "display_sleep":
		return e.DisplayState
	case "media_play_pause", "media_play", "media_pause", "media_next", "media_prev",
		"media_stop", "volume_mute", "volume_up", "volume_down":
		return e.MediaActionAllowed(action)
	}
	return false
}

// AcceptsCommands reports whether any remote command is switched on.
func AcceptsCommands(e config.ExposeConfig) bool {
	return e.RemoteLock || e.MediaCommandsEnabled() || e.DisplayState
}
