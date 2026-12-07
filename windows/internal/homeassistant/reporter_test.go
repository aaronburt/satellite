package homeassistant

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"satellite/internal/config"
	"satellite/internal/output"
	"satellite/internal/telemetry"
)

type harness struct {
	t     *testing.T
	ha    *fakeHA
	r     *Reporter
	store *Store

	mu     sync.Mutex
	cfg    config.Config
	now    time.Time
	delays []time.Duration
}

func newHarness(t *testing.T, ha *fakeHA) *harness {
	t.Helper()
	h := &harness{t: t, ha: ha, now: time.Unix(1_700_000_000, 0)}
	h.cfg = config.DefaultConfig()
	h.cfg.NodeID = "desk"
	h.cfg.Expose = config.ExposeConfig{CPU: true, Memory: true}
	h.cfg.HeartbeatSec = 60
	h.cfg.HomeAssistant = config.HomeAssistantConfig{Enabled: true, URL: ha.url(), AccessToken: ha.token}
	h.store = NewStore(filepath.Join(t.TempDir(), "home_assistant.json"))
	h.start()
	return h
}

// start creates the reporter, as the agent does on launch. Calling it again
// simulates a restart: the new reporter shares the store but nothing else.
func (h *harness) start() {
	if h.r != nil {
		h.r.Close()
	}
	h.r = NewReporter(h.config, allCaps(), h.store)
	h.r.Device = func(c config.Config) DeviceInfo { d := DefaultDeviceInfo(c); d.DeviceName = "Desk PC"; return d }
	h.r.now = func() time.Time { h.mu.Lock(); defer h.mu.Unlock(); return h.now }
	h.r.jitter = func() float64 { return 0 }
	h.r.after = func(d time.Duration) <-chan time.Time {
		h.mu.Lock()
		h.delays = append(h.delays, d)
		h.now = h.now.Add(d)
		h.mu.Unlock()
		c := make(chan time.Time, 1)
		c <- time.Time{}
		return c
	}
	h.t.Cleanup(h.r.Close)
}

func (h *harness) config() config.Config { h.mu.Lock(); defer h.mu.Unlock(); return h.cfg }
func (h *harness) set(fn func(*config.Config)) {
	h.mu.Lock()
	fn(&h.cfg)
	h.mu.Unlock()
}
func (h *harness) advance(d time.Duration) { h.mu.Lock(); h.now = h.now.Add(d); h.mu.Unlock() }
func (h *harness) waited() []time.Duration {
	h.mu.Lock()
	defer h.mu.Unlock()
	return append([]time.Duration(nil), h.delays...)
}

// settle waits until the reporter has nothing queued and nothing in flight.
func (h *harness) settle() {
	h.t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		h.r.mu.Lock()
		idle := h.r.pending == nil && !h.r.sending
		h.r.mu.Unlock()
		if idle {
			return
		}
		time.Sleep(2 * time.Millisecond)
	}
	h.t.Fatal("the reporter never went idle")
}

func (h *harness) publish(snap telemetry.Snapshot) {
	h.t.Helper()
	if err := h.r.Publish(snap); err != nil {
		h.t.Fatal(err)
	}
	h.settle()
}

func cpuSnap(cpu float64) telemetry.Snapshot {
	return telemetry.Snapshot{CPUPercent: f(cpu), MemoryPercent: f(40), MemoryUsedGB: f(6)}
}

func TestFirstReportRegistersThenCreatesSensorsAndStates(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)

	h.publish(cpuSnap(10))

	if ha.registrations != 1 {
		t.Fatalf("want one registration, got %d", ha.registrations)
	}
	reg := ha.snapshotCalls()[0]
	if reg.Auth != "Bearer llat-secret" || reg.Body["device_id"] != "desk" || reg.Body["device_name"] != "Desk PC" || reg.Body["app_version"] != config.Version {
		t.Errorf("registration call: %+v", reg)
	}
	for _, uid := range []string{"cpu", "memory_percent", "memory_used"} {
		s := ha.sensor(uid)
		if s == nil {
			t.Fatalf("sensor %s was never created", uid)
		}
	}
	if s := ha.sensor("memory_used"); s["unit_of_measurement"] != "GB" || s["device_class"] != "data_size" || s["name"] != "Memory Used" {
		t.Errorf("sensor metadata: %v", s)
	}
	if v, _ := ha.state("cpu"); v != 10.0 {
		t.Errorf("cpu state = %v", v)
	}
	// The token is for registering only: no webhook call carries it.
	for _, c := range ha.snapshotCalls() {
		if c.Type != "register" && c.Auth != "" {
			t.Errorf("a %s call carried an Authorization header", c.Type)
		}
	}
	if saved := h.store.Load(); saved == nil || saved.WebhookID != "hook1" || saved.URL != ha.url() {
		t.Errorf("the registration was not saved: %+v", saved)
	}
	if s := h.r.Diagnostics(); s.Status != "healthy" || s.Publishes != 1 {
		t.Errorf("diagnostics: %+v", s)
	}
}

func TestLaterReportsUseTheWebhookWithoutTheToken(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))

	h.set(func(c *config.Config) { c.HomeAssistant.AccessToken = "" }) // the token is no longer needed
	h.publish(cpuSnap(55))

	if ha.registrations != 1 {
		t.Fatalf("registered %d times", ha.registrations)
	}
	if v, _ := ha.state("cpu"); v != 55.0 {
		t.Errorf("cpu state = %v, want 55", v)
	}
	if h.r.Diagnostics().Failures != 0 {
		t.Error("a report without a token should work once registered")
	}
}

func TestRestartReusesTheSavedRegistration(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))
	creates := ha.count("register_sensor")

	h.start() // the agent was restarted
	h.publish(cpuSnap(20))

	if ha.registrations != 1 {
		t.Fatalf("a restart must not create a second device; registrations = %d", ha.registrations)
	}
	if v, _ := ha.state("cpu"); v != 20.0 {
		t.Errorf("cpu = %v", v)
	}
	// The first run after a restart tells Home Assistant the current name and
	// versions and registers every sensor again so changed metadata arrives.
	if ha.count("update_registration") != 1 {
		t.Errorf("update_registration sent %d times, want once", ha.count("update_registration"))
	}
	if ha.count("register_sensor") != creates+3 {
		t.Errorf("sensors were registered %d times after the restart, want %d", ha.count("register_sensor")-creates, 3)
	}

	h.advance(2 * time.Minute)
	h.publish(cpuSnap(21))
	if ha.count("update_registration") != 1 || ha.count("register_sensor") != creates+3 {
		t.Error("the refresh must happen once per run, not on every report")
	}
}

func TestRefreshUpdatesAChangedUnitInHomeAssistant(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))
	ha.mu.Lock()
	ha.sensors["memory_used"]["unit_of_measurement"] = "B" // what an older version of the agent registered
	ha.mu.Unlock()

	h.start()
	h.publish(cpuSnap(20))

	if got := ha.sensor("memory_used")["unit_of_measurement"]; got != "GB" {
		t.Fatalf("unit = %v, want GB after the refresh", got)
	}
}

func TestChangedURLRegistersWithTheNewInstance(t *testing.T) {
	first, second := newFakeHA(t), newFakeHA(t)
	h := newHarness(t, first)
	h.publish(cpuSnap(10))

	h.set(func(c *config.Config) { c.HomeAssistant.URL = second.url() })
	h.publish(cpuSnap(11))

	if second.registrations != 1 || first.registrations != 1 {
		t.Fatalf("registrations: first %d, second %d", first.registrations, second.registrations)
	}
	if v, _ := second.state("cpu"); v != 11.0 {
		t.Errorf("the new instance did not get the state: %v", v)
	}
	if saved := h.store.Load(); saved.URL != second.url() {
		t.Errorf("saved registration still points at %s", saved.URL)
	}

	// A trailing slash is the same instance, not a new registration.
	h.set(func(c *config.Config) { c.HomeAssistant.URL = second.url() + "/" })
	h.publish(cpuSnap(12))
	if second.registrations != 1 {
		t.Errorf("a trailing slash registered again (%d)", second.registrations)
	}
}

func TestRegistrationLostInHomeAssistantIsRecreatedOnce(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))

	ha.forgetRegistrations() // the device was deleted in Home Assistant
	h.advance(2 * time.Minute)
	h.publish(cpuSnap(30))

	if ha.registrations != 2 {
		t.Fatalf("want a second registration, got %d", ha.registrations)
	}
	if saved := h.store.Load(); saved.WebhookID != "hook2" {
		t.Errorf("the new registration was not saved: %+v", saved)
	}
	if v, _ := ha.state("cpu"); v != 30.0 {
		t.Errorf("the state was lost with the registration: %v", v)
	}
	if h.r.Diagnostics().Status != "healthy" {
		t.Errorf("status = %s", h.r.Diagnostics().Status)
	}
}

func TestRegistrationGoneRightAfterCreatingItIsNotRetriedForever(t *testing.T) {
	ha := newFakeHA(t)
	ha.hookHandler = func(w http.ResponseWriter, r *http.Request) bool {
		w.WriteHeader(http.StatusGone)
		return true
	}
	h := newHarness(t, ha)

	h.publish(cpuSnap(10))

	if ha.registrations != 1 {
		t.Fatalf("registered %d times; a registration that is gone straight away must not loop", ha.registrations)
	}
	if len(h.waited()) != 0 {
		t.Errorf("it should not wait and retry: %v", h.waited())
	}
	if s := h.r.Diagnostics(); s.Status != "failed" || s.CurrentError == nil {
		t.Errorf("diagnostics: %+v", s)
	}
}

func TestRefusedTokenIsPermanentAndExplained(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.set(func(c *config.Config) { c.HomeAssistant.AccessToken = "revoked" })

	h.publish(cpuSnap(10))

	if len(h.waited()) != 0 || ha.count("register") != 1 {
		t.Errorf("a 401 must not be retried: waited %v, registrations attempted %d", h.waited(), ha.count("register"))
	}
	s := h.r.Diagnostics()
	if s.Status != "failed" || s.CurrentError == nil || s.CurrentError.Code != "authorization" {
		t.Fatalf("diagnostics: %+v", s)
	}
	if strings.Contains(s.CurrentError.Message+s.CurrentError.Hint, "revoked") {
		t.Error("the diagnostics must never include the token")
	}
	if h.store.Load() != nil {
		t.Error("nothing should be saved when registering failed")
	}
}

func TestMissingTokenWithNoRegistrationIsReported(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.set(func(c *config.Config) { c.HomeAssistant.AccessToken = "" })
	h.publish(cpuSnap(10))
	if ha.count("register") != 0 {
		t.Error("it must not try to register without a token")
	}
	if s := h.r.Diagnostics(); s.CurrentError == nil || !strings.Contains(s.CurrentError.Message, "access token") {
		t.Errorf("diagnostics: %+v", s)
	}
}

func TestNotHomeAssistantIsReportedAsAddressProblem(t *testing.T) {
	ha := newFakeHA(t)
	ha.registerCode = http.StatusNotFound
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))
	if s := h.r.Diagnostics(); s.CurrentError == nil || s.CurrentError.Code != "not_found" {
		t.Fatalf("diagnostics: %+v", s)
	}
}

func TestServerErrorsAreRetriedWithBackoffThenSucceed(t *testing.T) {
	ha := newFakeHA(t)
	ha.hookStatus = func(kind string, n int) int {
		if kind == "update_sensor_states" && n <= 2 {
			return http.StatusServiceUnavailable
		}
		return 0
	}
	h := newHarness(t, ha)

	h.publish(cpuSnap(10))

	if got := h.waited(); len(got) != 2 || got[0] != time.Second || got[1] != 2*time.Second {
		t.Fatalf("backoff = %v, want 1s then 2s", got)
	}
	if v, _ := ha.state("cpu"); v != 10.0 {
		t.Errorf("the snapshot never arrived: %v", v)
	}
	if ha.registrations != 1 {
		t.Errorf("a retry must reuse the registration, got %d", ha.registrations)
	}
	if s := h.r.Diagnostics(); s.Status != "healthy" || s.Failures != 2 {
		t.Errorf("diagnostics: %+v", s)
	}
}

func TestRateLimitWaitsForRetryAfter(t *testing.T) {
	ha := newFakeHA(t)
	ha.hookHandler = func(w http.ResponseWriter, r *http.Request) bool {
		ha.mu.Lock()
		n := ha.hookCount["update_sensor_states"]
		ha.mu.Unlock()
		if n == 1 {
			w.Header().Set("Retry-After", "30")
			w.WriteHeader(http.StatusTooManyRequests)
			return true
		}
		return false
	}
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))
	if got := h.waited(); len(got) != 1 || got[0] != 30*time.Second {
		t.Fatalf("waited %v, want the server's 30s", got)
	}
}

func TestGivesUpAfterTheAttemptLimit(t *testing.T) {
	ha := newFakeHA(t)
	ha.hookStatus = func(kind string, n int) int { return http.StatusInternalServerError }
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))
	if got := ha.count("update_sensor_states"); got != maxAttempts {
		t.Fatalf("tried %d times, want %d", got, maxAttempts)
	}
	if s := h.r.Diagnostics(); s.Status != "failed" {
		t.Errorf("status = %s", s.Status)
	}
}

func TestStopsRetryingWhenTheSnapshotIsTooOld(t *testing.T) {
	ha := newFakeHA(t)
	ha.hookStatus = func(kind string, n int) int { return http.StatusInternalServerError }
	h := newHarness(t, ha)
	h.r.after = func(d time.Duration) <-chan time.Time { // each wait takes ten minutes
		h.advance(10 * time.Minute)
		c := make(chan time.Time, 1)
		c <- time.Time{}
		return c
	}
	h.publish(cpuSnap(10))
	if got := ha.count("update_sensor_states"); got != 1 {
		t.Fatalf("an out-of-date snapshot was resent %d times", got)
	}
}

func TestANewerSnapshotReplacesOneThatIsWaitingToRetry(t *testing.T) {
	ha := newFakeHA(t)
	failing := true
	ha.hookStatus = func(kind string, n int) int {
		if kind == "update_sensor_states" && failing {
			return http.StatusServiceUnavailable
		}
		return 0
	}
	h := newHarness(t, ha)
	gate := make(chan time.Time)
	h.r.after = func(d time.Duration) <-chan time.Time { return gate } // never fires: the retry is parked

	_ = h.r.Publish(cpuSnap(10))
	waitFor(t, "the first attempt to fail", func() bool { return h.r.Diagnostics().Status == "retrying" })

	ha.mu.Lock()
	failing = false
	ha.mu.Unlock()
	h.set(func(c *config.Config) {}) // nothing changes; the new snapshot is what matters
	_ = h.r.Publish(cpuSnap(90))     // failing flag makes the next one due immediately
	h.settle()

	if v, _ := ha.state("cpu"); v != 90.0 {
		t.Fatalf("the newer snapshot must win, cpu = %v", v)
	}
}

func waitFor(t *testing.T, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(2 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", what)
}

func TestRejectedEntitiesAreNotRetried(t *testing.T) {
	ha := newFakeHA(t)
	ha.refuse["cpu"] = true
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))
	if len(h.waited()) != 0 {
		t.Errorf("a refusal that registering cannot fix must not be retried: %v", h.waited())
	}
	s := h.r.Diagnostics()
	if s.Status != "failed" || s.CurrentError == nil || !strings.Contains(s.CurrentError.Message, "cpu") {
		t.Errorf("diagnostics: %+v", s)
	}
}

func TestNewSensorsAreCreatedWhenTheUserSwitchesThemOn(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))
	if ha.sensor("local_ip") != nil {
		t.Fatal("a sensor that is off must not exist")
	}

	h.set(func(c *config.Config) { c.Expose.LocalIP = true })
	snap := cpuSnap(10)
	snap.LocalIP = "10.0.0.7"
	h.publish(snap) // not due by time or by change in readings, only because the set of sensors changed

	if v, ok := ha.state("local_ip"); !ok || v != "10.0.0.7" {
		t.Fatalf("local_ip = %v %v", v, ok)
	}
	if ha.registrations != 1 {
		t.Error("switching a sensor on must not register again")
	}
}

func TestCloudhookIsUsedWhenTheInstanceCannotBeReached(t *testing.T) {
	cloud := newFakeHA(t)
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.publish(cpuSnap(10)) // registers with the instance
	saved := h.store.Load()

	// The cloud endpoint serves the same webhook id; the instance stops answering.
	cloud.mu.Lock()
	cloud.webhooks[saved.WebhookID] = true
	cloud.sensors = ha.sensors
	cloud.mu.Unlock()
	saved.CloudhookURL = cloud.url() + "/api/webhook/" + saved.WebhookID
	if err := h.store.Save(*saved); err != nil {
		t.Fatal(err)
	}
	ha.hookHandler = func(w http.ResponseWriter, r *http.Request) bool {
		hj := w.(http.Hijacker)
		conn, _, _ := hj.Hijack()
		conn.Close() // the connection drops without an answer
		return true
	}
	h.start()
	h.publish(cpuSnap(77))

	if cloud.count("update_sensor_states") == 0 {
		t.Fatal("the cloudhook was never used")
	}
	if v, _ := cloud.state("cpu"); v != 77.0 {
		t.Errorf("cpu via cloudhook = %v", v)
	}
}

func TestDisabledOrUnconfiguredReportsNothing(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.set(func(c *config.Config) { c.HomeAssistant.Enabled = false })
	h.publish(cpuSnap(10))
	if len(ha.snapshotCalls()) != 0 {
		t.Error("a disabled reporter must not contact Home Assistant")
	}
	if h.r.Diagnostics().Status != "disabled" {
		t.Errorf("status = %s", h.r.Diagnostics().Status)
	}
	h.set(func(c *config.Config) { c.HomeAssistant = config.HomeAssistantConfig{Enabled: true} })
	h.publish(cpuSnap(10))
	if len(ha.snapshotCalls()) != 0 || h.r.Diagnostics().Status != "unconfigured" {
		t.Errorf("an enabled reporter without a URL must wait: %s", h.r.Diagnostics().Status)
	}
}

func TestOnlyChangedOrDueSnapshotsAreSent(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))
	n := ha.count("update_sensor_states")

	h.publish(cpuSnap(10.2)) // too small a change
	if ha.count("update_sensor_states") != n {
		t.Error("an unchanged snapshot was sent again before the heartbeat")
	}
	h.publish(cpuSnap(80)) // a real change
	if ha.count("update_sensor_states") != n+1 {
		t.Error("a significant change was not sent")
	}
	h.advance(61 * time.Second)
	h.publish(cpuSnap(80)) // the heartbeat
	if ha.count("update_sensor_states") != n+2 {
		t.Error("the heartbeat was not sent")
	}
}

func TestChangedAccessTokenIsSentAgainImmediately(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.publish(cpuSnap(10))
	n := ha.count("update_sensor_states")
	h.set(func(c *config.Config) { c.HomeAssistant.AccessToken = "new-token" })
	h.publish(cpuSnap(10))
	if ha.count("update_sensor_states") != n+1 {
		t.Error("changed settings should be applied at once")
	}
}

func TestNothingToReportSendsNothing(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.set(func(c *config.Config) { c.Expose = config.ExposeConfig{} })
	h.publish(cpuSnap(10))
	if len(ha.snapshotCalls()) != 0 {
		t.Error("with no sensors switched on there is nothing to register or send")
	}
}

func TestCloseStopsDelivery(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.r.Close()
	if err := h.r.Publish(cpuSnap(10)); err != nil {
		t.Fatal(err)
	}
	time.Sleep(20 * time.Millisecond)
	if len(ha.snapshotCalls()) != 0 {
		t.Error("a closed reporter must not send")
	}
}

func TestProblemExplanations(t *testing.T) {
	tests := []struct {
		err  error
		code string
	}{
		{&output.StatusError{Code: 401}, "authorization"},
		{&output.StatusError{Code: 403}, "authorization"},
		{&output.StatusError{Code: 404}, "not_found"},
		{&output.StatusError{Code: 429}, "rate_limit"},
		{&output.StatusError{Code: 503}, "server"},
		{&PermanentError{Err: errString("bad")}, "rejected"},
	}
	for _, tt := range tests {
		if got := Problem(tt.err); got.Code != tt.code || got.Message == "" || got.Hint == "" {
			t.Errorf("%v: %+v, want code %s with a message and hint", tt.err, got, tt.code)
		}
	}
}

func TestEveryCallPresentsTheClientCertificate(t *testing.T) {
	ha, withCert, _ := newFakeHAWithMTLS(t)
	h := newHarness(t, ha)
	h.set(func(c *config.Config) { c.HomeAssistant.URL = ha.localhostURL(); c.TLS = withCert })

	h.publish(cpuSnap(10))

	if ha.registrations != 1 {
		t.Fatalf("registration through mutual TLS failed: %+v", h.r.Diagnostics().CurrentError)
	}
	if v, _ := ha.state("cpu"); v != 10.0 {
		t.Errorf("states did not arrive through mutual TLS: %v", v)
	}
}

func TestWithoutTheClientCertificateNothingGetsThrough(t *testing.T) {
	ha, _, withoutCert := newFakeHAWithMTLS(t)
	h := newHarness(t, ha)
	h.set(func(c *config.Config) { c.HomeAssistant.URL = ha.localhostURL(); c.TLS = withoutCert })

	h.publish(cpuSnap(10))

	if len(ha.snapshotCalls()) != 0 {
		t.Fatal("Home Assistant behind mutual TLS answered a client with no certificate")
	}
	if s := h.r.Diagnostics(); s.Status != "failed" || s.CurrentError == nil {
		t.Errorf("diagnostics: %+v", s)
	}
}

func TestBrokenTLSSettingsAreReportedInsteadOfConnectingPlain(t *testing.T) {
	ha := newFakeHA(t)
	h := newHarness(t, ha)
	h.set(func(c *config.Config) {
		c.TLS = config.TLSConfig{PKCS12File: filepath.Join(t.TempDir(), "missing.p12")}
	})
	h.publish(cpuSnap(10))
	if len(ha.snapshotCalls()) != 0 {
		t.Fatal("a call went out although the configured certificate could not be loaded")
	}
	if s := h.r.Diagnostics(); s.CurrentError == nil || s.CurrentError.Code != "tls" {
		t.Errorf("diagnostics: %+v", s)
	}
}

func TestCheckVerifiesAddressTokenAndIntegration(t *testing.T) {
	ha := newFakeHA(t)
	c := &Client{}
	ctx := context.Background()

	if err := c.Check(ctx, ha.url(), ha.token); err != nil {
		t.Fatalf("a good URL and token failed: %v", err)
	}
	if ha.registrations != 0 || ha.sensorCount() != 0 {
		t.Error("checking must not register or create anything")
	}
	if err := c.Check(ctx, ha.url()+"/api/", ha.token); err != nil {
		t.Errorf("a pasted /api suffix should work: %v", err)
	}

	var status *output.StatusError
	if err := c.Check(ctx, ha.url(), "wrong"); !errors.As(err, &status) || status.Code != 401 {
		t.Errorf("a refused token should surface as 401, got %v", err)
	}
	if err := c.Check(ctx, ha.url(), "  "); err == nil || Retryable(err) {
		t.Errorf("a blank token is a permanent, local error, got %v", err)
	}
	if err := c.Check(ctx, "", ha.token); err == nil || Retryable(err) {
		t.Errorf("a blank URL is a permanent, local error, got %v", err)
	}

	ha.components = []string{"api", "sensor"}
	if err := c.Check(ctx, ha.url(), ha.token); err == nil || !strings.Contains(err.Error(), "Mobile App") || Retryable(err) {
		t.Errorf("a missing integration must be explained, got %v", err)
	}

	notHA := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { _, _ = w.Write([]byte("<html>router login</html>")) }))
	defer notHA.Close()
	if err := c.Check(ctx, notHA.URL, "x"); err == nil || !strings.Contains(err.Error(), "not Home Assistant") {
		t.Errorf("a page that is not Home Assistant must be recognised, got %v", err)
	}
	if err := c.Check(ctx, "http://127.0.0.1:1", "x"); err == nil || !Retryable(err) {
		t.Errorf("an unreachable server is a retryable error, got %v", err)
	}
}
