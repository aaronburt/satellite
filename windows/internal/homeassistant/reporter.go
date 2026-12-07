package homeassistant

import (
	"context"
	"errors"
	"fmt"
	"math/rand"
	"net/http"
	"sort"
	"strings"
	"sync"
	"time"

	"satellite/internal/capabilities"
	"satellite/internal/config"
	"satellite/internal/diagnostics"
	"satellite/internal/logger"
	"satellite/internal/output"
	"satellite/internal/telemetry"
)

const (
	maxAttempts = 5               // total attempts per snapshot, including the first
	maxAge      = 5 * time.Minute // a snapshot older than this is dropped instead of retried
)

// Reporter delivers snapshots to Home Assistant's mobile app integration. It is
// an output.Sink: it registers this computer on first use, reuses the saved
// registration, and makes a new one when Home Assistant says it is gone or the
// instance URL changed.
//
// Delivery runs in the background so a slow Home Assistant never delays MQTT.
// Only the newest snapshot is kept: a failed one is retried per the shared
// webhook policy until it succeeds, fails for good, runs out of attempts or age,
// or a newer snapshot replaces it.
type Reporter struct {
	GetConfig func() config.Config
	Caps      capabilities.PlatformCapabilities
	Client    *Client
	Store     *Store
	// Device describes this computer to Home Assistant.
	Device func(config.Config) DeviceInfo
	// Buttons adds the one-tap command buttons. Nil means the default installer.
	Buttons *ButtonInstaller

	now    func() time.Time
	after  func(time.Duration) <-chan time.Time
	jitter func() float64

	ctx    context.Context
	cancel context.CancelFunc
	wake   chan struct{}

	mu       sync.Mutex
	pending  *job
	sending  bool
	saved    *Saved // the registration in use, so a failed disk write cannot cause a second device
	lastSnap telemetry.Snapshot
	lastKeys string
	lastSent time.Time
	lastCfg  string
	failing  bool

	infoSent         bool // this run has told Home Assistant the current name and versions
	sensorsRefreshed bool // this run has registered every sensor again, so changed units reach Home Assistant

	diag *diagnostics.Tracker
}

type job struct {
	snap     telemetry.Snapshot
	readings []Reading
	at       time.Time
}

// NewReporter returns a started Reporter. Close stops it.
func NewReporter(getConfig func() config.Config, caps capabilities.PlatformCapabilities, store *Store) *Reporter {
	ctx, cancel := context.WithCancel(context.Background())
	r := &Reporter{
		GetConfig: getConfig,
		Caps:      caps,
		Client:    &Client{TLS: func() config.TLSConfig { return getConfig().TLS }},
		Store:     store,
		Device:    DefaultDeviceInfo,
		now:       time.Now,
		after:     time.After,
		jitter:    rand.Float64,
		ctx:       ctx,
		cancel:    cancel,
		wake:      make(chan struct{}, 1),
		diag:      diagnostics.New(),
	}
	go r.run()
	return r
}

// Name identifies the output in logs.
func (r *Reporter) Name() string { return "home_assistant" }

// Close stops delivery. Publish does nothing afterwards.
func (r *Reporter) Close() { r.cancel() }

// Publish queues the snapshot when it has changed enough, the heartbeat is due,
// or the settings changed. It never blocks.
func (r *Reporter) Publish(snap telemetry.Snapshot) error {
	if r.ctx.Err() != nil {
		return nil
	}
	snap = snap.ApplyPrivacy()
	cfg := r.GetConfig()
	if !usable(cfg.HomeAssistant) {
		return nil
	}
	readings := Readings(snap, cfg.Expose, r.Caps)
	if len(readings) == 0 {
		return nil
	}
	if !r.due(cfg, snap, readings) {
		return nil
	}
	r.mu.Lock()
	r.pending = &job{snap: snap, readings: readings, at: r.now()}
	r.mu.Unlock()
	select {
	case r.wake <- struct{}{}:
	default:
	}
	return nil
}

func usable(ha config.HomeAssistantConfig) bool {
	return ha.Enabled && strings.TrimSpace(ha.URL) != ""
}

func settingsKey(ha config.HomeAssistantConfig) string {
	return strings.TrimSpace(ha.URL) + "\x00" + ha.AccessToken
}

func readingKeys(readings []Reading) string {
	keys := make([]string, 0, len(readings))
	for _, r := range readings {
		keys = append(keys, r.Spec.Key)
	}
	sort.Strings(keys)
	return strings.Join(keys, ",")
}

func (r *Reporter) due(cfg config.Config, snap telemetry.Snapshot, readings []Reading) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.lastSent.IsZero() || r.failing || settingsKey(cfg.HomeAssistant) != r.lastCfg || readingKeys(readings) != r.lastKeys {
		return true
	}
	heartbeat := time.Duration(cfg.HeartbeatSec) * time.Second
	if heartbeat <= 0 {
		heartbeat = time.Minute
	}
	return r.now().Sub(r.lastSent) >= heartbeat || telemetry.HasSignificantDelta(r.lastSnap, snap)
}

func (r *Reporter) takePending() *job {
	r.mu.Lock()
	defer r.mu.Unlock()
	j := r.pending
	r.pending = nil
	if j != nil {
		r.sending = true // in the same step, so nothing can see "no pending job and not sending" while one is being taken
	}
	return j
}

func (r *Reporter) hasPending() bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.pending != nil
}

func (r *Reporter) run() {
	for {
		select {
		case <-r.ctx.Done():
			return
		case <-r.wake:
		}
		for {
			j := r.takePending()
			if j == nil {
				break
			}
			r.deliver(j)
			r.setSending(false)
		}
	}
}

func (r *Reporter) setSending(v bool) {
	r.mu.Lock()
	r.sending = v
	r.mu.Unlock()
}

// deliver sends one snapshot and retries it until it is done with.
func (r *Reporter) deliver(j *job) {
	for attempt := 1; ; attempt++ {
		cfg := r.GetConfig()
		if !usable(cfg.HomeAssistant) || r.ctx.Err() != nil {
			return
		}
		r.diag.Attempt()
		err := r.send(cfg, j)
		if err == nil {
			r.diag.Published()
			r.recordSuccess(cfg, j)
			return
		}
		if r.ctx.Err() != nil {
			return
		}
		r.recordFailure(err)
		if !Retryable(err) || attempt >= maxAttempts || r.hasPending() {
			return
		}
		delay := output.RetryDelay(attempt+1, err, r.jitter())
		r.diag.RetryAt(r.now().Add(delay))
		select {
		case <-r.ctx.Done():
			return
		case <-r.wake: // a newer snapshot arrived: it replaces this one
			r.diag.RetryAt(time.Time{})
			return
		case <-r.after(delay):
		}
		r.diag.RetryAt(time.Time{})
		if r.now().Sub(j.at) > maxAge {
			return
		}
	}
}

func (r *Reporter) recordSuccess(cfg config.Config, j *job) {
	r.mu.Lock()
	recovered := r.failing
	r.failing = false
	r.lastSnap, r.lastKeys, r.lastSent = j.snap, readingKeys(j.readings), r.now()
	r.lastCfg = settingsKey(cfg.HomeAssistant)
	r.mu.Unlock()
	if recovered {
		logger.Info("home_assistant", "Home Assistant reporting recovered")
	}
}

func (r *Reporter) recordFailure(err error) {
	problem := Problem(err)
	r.diag.Failed("publish", problem)
	r.mu.Lock()
	first := !r.failing
	r.failing = true
	r.mu.Unlock()
	if first {
		logger.Warn("home_assistant", fmt.Sprintf("Home Assistant reporting failed: %s", problem.Message))
	}
}

// registration returns the registration for the configured instance, registering
// first if there is none.
func (r *Reporter) registration(cfg config.Config) (reg Registration, fresh bool, err error) {
	ha := cfg.HomeAssistant
	r.mu.Lock()
	saved := r.saved
	r.mu.Unlock()
	if saved == nil && r.Store != nil {
		saved = r.Store.Load()
	}
	if saved != nil && SameInstance(saved.URL, ha.URL) {
		r.mu.Lock()
		r.saved = saved
		r.mu.Unlock()
		return saved.Registration, false, nil
	}
	return r.register(cfg)
}

// AddButtons adds one-tap buttons for the switched-on commands to this
// computer's device in Home Assistant, using the saved URL and token. The token's
// user must be an administrator. See ButtonInstaller.
func (r *Reporter) AddButtons(ctx context.Context) ButtonsResult {
	cfg := r.GetConfig()
	installer := r.Buttons
	if installer == nil {
		installer = &ButtonInstaller{}
	}
	return installer.Add(ctx, cfg.HomeAssistant, cfg.TLS, r.Device(cfg), WantedButtons(cfg.Expose, r.Caps))
}

// CurrentRegistration returns the saved registration for the configured
// instance, without registering. ok is false until the first report has
// registered this computer.
func (r *Reporter) CurrentRegistration(cfg config.Config) (Registration, bool) {
	r.mu.Lock()
	saved := r.saved
	r.mu.Unlock()
	if saved == nil && r.Store != nil {
		saved = r.Store.Load()
	}
	if saved != nil && SameInstance(saved.URL, cfg.HomeAssistant.URL) {
		return saved.Registration, true
	}
	return Registration{}, false
}

func (r *Reporter) register(cfg config.Config) (Registration, bool, error) {
	ha := cfg.HomeAssistant
	if strings.TrimSpace(ha.AccessToken) == "" {
		return Registration{}, false, &PermanentError{errors.New("a Home Assistant access token is needed to register this computer")}
	}
	reg, err := r.Client.Register(r.ctx, ha.URL, ha.AccessToken, r.Device(cfg))
	if err != nil {
		return Registration{}, false, err
	}
	saved := &Saved{URL: strings.TrimSpace(ha.URL), Registration: reg}
	// Held in memory first: losing it would register a second device on the next send.
	r.mu.Lock()
	r.saved = saved
	r.infoSent, r.sensorsRefreshed = true, true // a new registration creates sensors with their current metadata
	r.mu.Unlock()
	if r.Store != nil {
		if err := r.Store.Save(*saved); err != nil {
			logger.Warn("home_assistant", fmt.Sprintf("Could not save the Home Assistant registration: %v", err))
		}
	}
	logger.Info("home_assistant", "Registered this computer with Home Assistant")
	return reg, true, nil
}

func (r *Reporter) forget() {
	r.mu.Lock()
	r.saved = nil
	r.mu.Unlock()
	if r.Store != nil {
		_ = r.Store.Clear()
	}
}

// send makes one attempt: register if needed, send, and register again (once) if
// Home Assistant has lost the registration.
func (r *Reporter) send(cfg config.Config, j *job) error {
	reg, fresh, err := r.registration(cfg)
	if err != nil {
		return err
	}
	for {
		r.mu.Lock()
		refresh := !r.sensorsRefreshed
		r.mu.Unlock()
		err = r.Client.Sync(r.ctx, cfg.HomeAssistant.URL, reg, j.readings, refresh)
		if !errors.Is(err, ErrRegistrationGone) {
			break
		}
		if fresh {
			// A registration that is gone straight after being created will not improve by waiting.
			return &PermanentError{err}
		}
		// Removed in Home Assistant (or its restart forgot it): make a new one, once.
		r.forget()
		if reg, fresh, err = r.register(cfg); err != nil {
			return err
		}
	}
	if err != nil {
		return err
	}
	r.mu.Lock()
	r.sensorsRefreshed = true
	tell := !r.infoSent
	r.infoSent = true
	r.mu.Unlock()
	if tell {
		_ = r.Client.UpdateRegistration(r.ctx, cfg.HomeAssistant.URL, reg, r.Device(cfg))
	}
	return nil
}

// Diagnostics reports the health of the connection for the Diagnostics tab.
func (r *Reporter) Diagnostics() diagnostics.Snapshot {
	ha := r.GetConfig().HomeAssistant
	s := r.diag.Snapshot("waiting")
	r.mu.Lock()
	defer r.mu.Unlock()
	switch {
	case !ha.Enabled:
		s.Status = "disabled"
	case strings.TrimSpace(ha.URL) == "":
		s.Status = "unconfigured"
	case s.NextRetry != nil:
		s.Status = "retrying"
	case r.sending:
		s.Status = "sending"
	case s.CurrentError != nil:
		s.Status = "failed"
	case s.LastPublished != nil:
		s.Status = "healthy"
	}
	return s
}

// Problem explains a delivery error in terms of what the user can do about it.
func Problem(err error) diagnostics.Problem {
	var status *output.StatusError
	if errors.As(err, &status) {
		switch status.Code {
		case http.StatusUnauthorized, http.StatusForbidden:
			return diagnostics.Problem{Code: "authorization", Message: fmt.Sprintf("Home Assistant refused the access token (HTTP %d).", status.Code),
				Hint: "Create a new long-lived access token in your Home Assistant profile and save it in Settings. A token is only needed to register."}
		case http.StatusNotFound:
			return diagnostics.Problem{Code: "not_found", Message: "Home Assistant has no mobile app endpoint at this address (HTTP 404).",
				Hint: "Check the URL, and that the Mobile App integration is loaded (it is part of default_config)."}
		}
		problem := diagnostics.HTTPProblem(status.Code)
		problem.Message = fmt.Sprintf("%s (HTTP %d)", problem.Message, status.Code)
		return problem
	}
	var permanent *PermanentError
	if errors.As(err, &permanent) {
		return diagnostics.Problem{Code: "rejected", Message: permanent.Error(), Hint: "Check the Home Assistant URL and access token in Settings."}
	}
	return diagnostics.Explain(err)
}
