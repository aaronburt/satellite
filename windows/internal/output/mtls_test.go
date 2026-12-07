package output

import (
	"crypto/tls"
	"crypto/x509"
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
	"satellite/internal/telemetry"
	"satellite/internal/testutil"
)

// mtlsEndpoint is an HTTPS endpoint that only accepts clients holding a
// certificate from its CA. It remembers who called.
type mtlsEndpoint struct {
	srv *httptest.Server
	tls config.TLSConfig // what a client needs to reach it

	mu      sync.Mutex
	callers []string
}

func newMTLSEndpoint(t *testing.T) *mtlsEndpoint {
	t.Helper()
	ca := testutil.NewAuthority(t, "Endpoint CA")
	certPEM, keyPEM, _, _ := ca.Issue(t, "endpoint", true, time.Now().Add(time.Hour))
	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		t.Fatal(err)
	}
	clients := x509.NewCertPool()
	clients.AddCert(ca.Cert)

	e := &mtlsEndpoint{}
	e.srv = httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		e.mu.Lock()
		e.callers = append(e.callers, r.TLS.PeerCertificates[0].Subject.CommonName)
		e.mu.Unlock()
		w.WriteHeader(http.StatusNoContent)
	}))
	e.srv.Config.ErrorLog = log.New(io.Discard, "", 0) // rejected handshakes are expected
	e.srv.TLS = &tls.Config{Certificates: []tls.Certificate{pair}, ClientCAs: clients, ClientAuth: tls.RequireAndVerifyClientCert}
	e.srv.StartTLS()
	t.Cleanup(e.srv.Close)

	dir := t.TempDir()
	clientCert, clientKey, _, _ := ca.Issue(t, "satellite-desktop", false, time.Now().Add(time.Hour))
	write := func(name string, data []byte) string {
		path := filepath.Join(dir, name)
		if err := os.WriteFile(path, data, 0o600); err != nil {
			t.Fatal(err)
		}
		return path
	}
	e.tls = config.TLSConfig{
		ClientCertFile: write("client.pem", clientCert),
		ClientKeyFile:  write("client.key", clientKey),
		CAFile:         write("ca.pem", ca.PEM),
	}
	return e
}

// url is the endpoint's address under the name its certificate holds.
func (e *mtlsEndpoint) url() string { return strings.Replace(e.srv.URL, "127.0.0.1", "localhost", 1) }

func (e *mtlsEndpoint) seen() []string {
	e.mu.Lock()
	defer e.mu.Unlock()
	return append([]string(nil), e.callers...)
}

func TestWebhookPresentsClientCertificate(t *testing.T) {
	e := newMTLSEndpoint(t)
	h := newRetryHarness(t, e.url())
	h.cfg.TLS = e.tls

	_ = h.w.Publish(cpu(1))
	waitIdle(t, h.w)

	if got := e.seen(); len(got) != 1 || got[0] != "satellite-desktop" {
		t.Fatalf("endpoint saw callers %v, want one call from satellite-desktop", got)
	}
}

func TestWebhookWithoutCertificateIsRejectedAndReported(t *testing.T) {
	e := newMTLSEndpoint(t)
	h := newRetryHarness(t, e.url())
	h.cfg.TLS = config.TLSConfig{CAFile: e.tls.CAFile} // trusts the server, offers no certificate

	_ = h.w.Publish(cpu(1))
	waitIdle(t, h.w)

	if got := e.seen(); len(got) != 0 {
		t.Fatalf("the endpoint accepted a caller without a certificate: %v", got)
	}
	if h.w.lastError == "" {
		t.Fatal("a rejected delivery should be recorded as an error")
	}
}

func TestWebhookWithBrokenTLSSettingsFailsInsteadOfSendingPlain(t *testing.T) {
	e := newMTLSEndpoint(t)
	h := newRetryHarness(t, e.url())
	h.cfg.TLS = config.TLSConfig{PKCS12File: filepath.Join(t.TempDir(), "missing.p12")}

	_ = h.w.Publish(cpu(1))
	waitIdle(t, h.w)

	if len(e.seen()) != 0 {
		t.Fatal("a delivery went out although the configured certificate could not be loaded")
	}
	if !strings.Contains(h.w.lastError, "TLS settings") {
		t.Fatalf("lastError = %q, want it to blame the TLS settings", h.w.lastError)
	}
}

func TestSendTestUsesTLSSettings(t *testing.T) {
	e := newMTLSEndpoint(t)
	wh := config.TelemetryWebhookConfig{URL: e.url()}

	if err := SendTest(wh, e.tls, "node", telemetry.Snapshot{}); err != nil {
		t.Fatalf("test send with a client certificate failed: %v", err)
	}
	if err := SendTest(wh, config.TLSConfig{CAFile: e.tls.CAFile}, "node", telemetry.Snapshot{}); err == nil {
		t.Fatal("test send without a client certificate was accepted")
	}
	if err := SendTest(wh, config.TLSConfig{PKCS12File: "missing.p12"}, "node", telemetry.Snapshot{}); err == nil {
		t.Fatal("test send with unreadable TLS settings should fail")
	}
}
