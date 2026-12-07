package homeassistant

import (
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"satellite/internal/config"
	"satellite/internal/testutil"
)

// fakeHA behaves like the parts of Home Assistant's mobile app integration the
// agent talks to, including its quirks: an unknown webhook id is answered with
// an empty 200, and an unknown sensor in update_sensor_states is reported per
// entity as not_registered.
type fakeHA struct {
	t      *testing.T
	srv    *httptest.Server
	token  string
	secret string // appended to webhook ids so a new registration is visibly different

	mu            sync.Mutex
	registrations int
	webhooks      map[string]bool
	sensors       map[string]map[string]any // by unique_id: what register_sensor last said
	states        map[string]any            // by unique_id: the latest state
	calls         []call
	registerCode  int                                               // non-zero: answer registrations with this status
	hookStatus    func(kind string, n int) int                      // optional: force a status for a webhook call
	refuse        map[string]bool                                   // unique_ids update_sensor_states rejects for another reason
	hookHandler   func(w http.ResponseWriter, r *http.Request) bool // optional: take over a webhook request
	cloudhookURL  string
	components    []string // what GET /api/config lists as loaded; nil means the usual set
	hookCount     map[string]int
}

type call struct {
	Path string
	Type string
	Auth string
	Body map[string]any
}

func newFakeHA(t *testing.T) *fakeHA {
	t.Helper()
	f := &fakeHA{t: t, token: "llat-secret", webhooks: map[string]bool{}, sensors: map[string]map[string]any{},
		states: map[string]any{}, refuse: map[string]bool{}, hookCount: map[string]int{}}
	f.srv = httptest.NewServer(http.HandlerFunc(f.serve))
	t.Cleanup(f.srv.Close)
	return f
}

func (f *fakeHA) url() string { return f.srv.URL }

// newFakeHAWithMTLS puts the fake behind a TLS server that only accepts clients
// holding a certificate from ca. It returns the TLS settings of such a client
// (which also trust the server) and of one without a certificate.
func newFakeHAWithMTLS(t *testing.T) (ha *fakeHA, withCert, withoutCert config.TLSConfig) {
	t.Helper()
	ca := testutil.NewAuthority(t, "HA CA")
	certPEM, keyPEM, _, _ := ca.Issue(t, "ha", true, time.Now().Add(time.Hour))
	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		t.Fatal(err)
	}
	clients := x509.NewCertPool()
	clients.AddCert(ca.Cert)

	ha = &fakeHA{t: t, token: "llat-secret", webhooks: map[string]bool{}, sensors: map[string]map[string]any{},
		states: map[string]any{}, refuse: map[string]bool{}, hookCount: map[string]int{}}
	ha.srv = httptest.NewUnstartedServer(http.HandlerFunc(ha.serve))
	ha.srv.Config.ErrorLog = log.New(io.Discard, "", 0)
	ha.srv.TLS = &tls.Config{Certificates: []tls.Certificate{pair}, ClientCAs: clients, ClientAuth: tls.RequireAndVerifyClientCert}
	ha.srv.StartTLS()
	t.Cleanup(ha.srv.Close)

	dir := t.TempDir()
	write := func(name string, data []byte) string {
		path := filepath.Join(dir, name)
		if err := os.WriteFile(path, data, 0o600); err != nil {
			t.Fatal(err)
		}
		return path
	}
	clientCert, clientKey, _, _ := ca.Issue(t, "satellite-desktop", false, time.Now().Add(time.Hour))
	caFile := write("ca.pem", ca.PEM)
	withCert = config.TLSConfig{ClientCertFile: write("c.pem", clientCert), ClientKeyFile: write("c.key", clientKey), CAFile: caFile}
	withoutCert = config.TLSConfig{CAFile: caFile}
	return ha, withCert, withoutCert
}

// localhostURL is the fake's address under the name its certificate holds.
func (f *fakeHA) localhostURL() string {
	return strings.Replace(f.srv.URL, "127.0.0.1", "localhost", 1)
}

func (f *fakeHA) serve(w http.ResponseWriter, r *http.Request) {
	raw, _ := io.ReadAll(r.Body)
	switch {
	case r.URL.Path == "/api/config":
		if r.Header.Get("Authorization") != "Bearer "+f.token {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		components := f.components
		if components == nil {
			components = []string{"api", "mobile_app", "sensor"}
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"version": "2026.1.0", "components": components})
	case r.URL.Path == "/api/mobile_app/registrations":
		f.registrations2(w, r, raw)
	case strings.HasPrefix(r.URL.Path, "/api/webhook/"):
		f.webhook(w, r, raw)
	default:
		http.NotFound(w, r)
	}
}

var registrationFields = []string{"device_id", "app_id", "app_name", "app_version", "device_name", "manufacturer", "model", "os_name", "os_version", "supports_encryption"}

func (f *fakeHA) registrations2(w http.ResponseWriter, r *http.Request, raw []byte) {
	f.mu.Lock()
	defer f.mu.Unlock()
	var body map[string]any
	_ = json.Unmarshal(raw, &body)
	f.calls = append(f.calls, call{Path: r.URL.Path, Type: "register", Auth: r.Header.Get("Authorization"), Body: body})
	if f.registerCode != 0 {
		w.WriteHeader(f.registerCode)
		return
	}
	if r.Header.Get("Authorization") != "Bearer "+f.token {
		w.WriteHeader(http.StatusUnauthorized)
		return
	}
	for _, k := range registrationFields {
		if v, ok := body[k]; !ok || v == "" {
			http.Error(w, fmt.Sprintf("required key not provided: %s", k), http.StatusBadRequest)
			return
		}
	}
	f.registrations++
	id := fmt.Sprintf("hook%d%s", f.registrations, f.secret)
	f.webhooks[id] = true
	reply := map[string]any{"webhook_id": id}
	if f.cloudhookURL != "" {
		reply["cloudhook_url"] = f.cloudhookURL
	}
	w.WriteHeader(http.StatusCreated)
	_ = json.NewEncoder(w).Encode(reply)
}

func (f *fakeHA) webhook(w http.ResponseWriter, r *http.Request, raw []byte) {
	id := strings.TrimPrefix(r.URL.Path, "/api/webhook/")
	var msg struct {
		Type string          `json:"type"`
		Data json.RawMessage `json:"data"`
	}
	_ = json.Unmarshal(raw, &msg)

	f.mu.Lock()
	var body map[string]any
	_ = json.Unmarshal(raw, &body)
	f.calls = append(f.calls, call{Path: r.URL.Path, Type: msg.Type, Auth: r.Header.Get("Authorization"), Body: body})
	f.hookCount[msg.Type]++
	n := f.hookCount[msg.Type]
	status := 0
	if f.hookStatus != nil {
		status = f.hookStatus(msg.Type, n)
	}
	handler := f.hookHandler
	known := f.webhooks[id]
	f.mu.Unlock()

	if handler != nil && handler(w, r) {
		return
	}
	if status != 0 {
		w.WriteHeader(status)
		return
	}
	if !known {
		w.WriteHeader(http.StatusOK) // Home Assistant answers an unknown webhook with an empty 200
		return
	}

	f.mu.Lock()
	defer f.mu.Unlock()
	switch msg.Type {
	case "register_sensor":
		var d map[string]any
		_ = json.Unmarshal(msg.Data, &d)
		for _, k := range []string{"type", "unique_id", "name", "state"} {
			if _, ok := d[k]; !ok {
				http.Error(w, "required key not provided: "+k, http.StatusBadRequest)
				return
			}
		}
		uid := d["unique_id"].(string)
		f.sensors[uid] = d
		f.states[uid] = d["state"]
		w.WriteHeader(http.StatusCreated)
		_, _ = w.Write([]byte(`{"success": true}`))
	case "update_sensor_states":
		var list []map[string]any
		_ = json.Unmarshal(msg.Data, &list)
		reply := map[string]any{}
		for _, s := range list {
			uid, _ := s["unique_id"].(string)
			switch {
			case f.refuse[uid]:
				reply[uid] = map[string]any{"success": false, "error": map[string]any{"code": "invalid_format", "message": "no"}}
			case f.sensors[uid] == nil:
				reply[uid] = map[string]any{"success": false, "error": map[string]any{"code": "not_registered", "message": "Re-register sensor"}}
			default:
				f.states[uid] = s["state"]
				reply[uid] = map[string]any{"success": true}
			}
		}
		_ = json.NewEncoder(w).Encode(reply)
	default: // update_registration, fire_event, ...
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{}`))
	}
}

// forgetRegistrations makes Home Assistant lose every webhook, as deleting the
// device or restoring an old backup would.
func (f *fakeHA) forgetRegistrations() {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.webhooks = map[string]bool{}
}

func (f *fakeHA) count(kind string) int {
	f.mu.Lock()
	defer f.mu.Unlock()
	n := 0
	for _, c := range f.calls {
		if c.Type == kind {
			n++
		}
	}
	return n
}

func (f *fakeHA) state(uid string) (any, bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	v, ok := f.states[uid]
	return v, ok
}

func (f *fakeHA) sensor(uid string) map[string]any {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.sensors[uid]
}

func (f *fakeHA) sensorCount() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return len(f.sensors)
}

func (f *fakeHA) snapshotCalls() []call {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]call(nil), f.calls...)
}
