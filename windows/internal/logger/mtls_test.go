package logger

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
	"satellite/internal/testutil"
)

func TestLogWebhookPresentsClientCertificate(t *testing.T) {
	ca := testutil.NewAuthority(t, "Log CA")
	certPEM, keyPEM, _, _ := ca.Issue(t, "endpoint", true, time.Now().Add(time.Hour))
	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		t.Fatal(err)
	}
	clients := x509.NewCertPool()
	clients.AddCert(ca.Cert)

	var mu sync.Mutex
	var callers []string
	srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		callers = append(callers, r.TLS.PeerCertificates[0].Subject.CommonName)
		mu.Unlock()
	}))
	srv.Config.ErrorLog = log.New(io.Discard, "", 0)
	srv.TLS = &tls.Config{Certificates: []tls.Certificate{pair}, ClientCAs: clients, ClientAuth: tls.RequireAndVerifyClientCert}
	srv.StartTLS()
	defer srv.Close()
	url := strings.Replace(srv.URL, "127.0.0.1", "localhost", 1)

	dir := t.TempDir()
	clientCert, clientKey, _, _ := ca.Issue(t, "satellite-desktop", false, time.Now().Add(time.Hour))
	write := func(name string, data []byte) string {
		path := filepath.Join(dir, name)
		if err := os.WriteFile(path, data, 0o600); err != nil {
			t.Fatal(err)
		}
		return path
	}
	withCert := config.TLSConfig{
		ClientCertFile: write("c.pem", clientCert),
		ClientKeyFile:  write("c.key", clientKey),
		CAFile:         write("ca.pem", ca.PEM),
	}

	hook := config.WebhookConfig{URL: url}
	if err := SendTestWebhook(hook, withCert, "desk"); err != nil {
		t.Fatalf("webhook with a client certificate failed: %v", err)
	}
	if err := SendTestWebhook(hook, config.TLSConfig{CAFile: withCert.CAFile}, "desk"); err == nil {
		t.Fatal("webhook without a client certificate was accepted")
	}
	if err := SendTestWebhook(hook, config.TLSConfig{PKCS12File: "missing.p12"}, "desk"); err == nil ||
		!strings.Contains(err.Error(), "TLS settings") {
		t.Fatalf("broken TLS settings should be reported, got %v", err)
	}

	// Events sent while the agent runs use the settings given to SetTLS.
	SetTLS(withCert)
	t.Cleanup(func() { SetTLS(config.TLSConfig{}) })
	event := Event{Level: "INFO", Message: "hello"}
	if err := postEvent(url, "", event); err != nil {
		t.Fatalf("event with the configured certificate failed: %v", err)
	}
	mu.Lock()
	defer mu.Unlock()
	if len(callers) != 2 || callers[0] != "satellite-desktop" || callers[1] != "satellite-desktop" {
		t.Fatalf("endpoint saw callers %v, want two calls from satellite-desktop", callers)
	}
}
