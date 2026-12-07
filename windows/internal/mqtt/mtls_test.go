package mqtt

import (
	"crypto/tls"
	"crypto/x509"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"satellite/internal/config"
	"satellite/internal/testutil"
)

// mtlsBroker starts a broker that only talks to clients holding a certificate
// signed by ca, and returns its ssl:// address together with the TLS settings
// of a client that holds one.
func mtlsBroker(t *testing.T) (broker string, client config.TLSConfig) {
	t.Helper()
	ca := testutil.NewAuthority(t, "Broker CA")
	certPEM, keyPEM, _, _ := ca.Issue(t, "broker", true, time.Now().Add(time.Hour))
	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		t.Fatal(err)
	}
	clients := x509.NewCertPool()
	clients.AddCert(ca.Cert)
	b := startBrokerTLS(t, "", "", &tls.Config{
		Certificates: []tls.Certificate{pair},
		ClientCAs:    clients,
		ClientAuth:   tls.RequireAndVerifyClientCert,
	})
	_, port, _ := net.SplitHostPort(b.addr)

	dir := t.TempDir()
	clientCert, clientKey, _, _ := ca.Issue(t, "satellite-desktop", false, time.Now().Add(time.Hour))
	write := func(name string, data []byte) string {
		path := filepath.Join(dir, name)
		if err := os.WriteFile(path, data, 0o600); err != nil {
			t.Fatal(err)
		}
		return path
	}
	client = config.TLSConfig{
		ClientCertFile: write("client.pem", clientCert),
		ClientKeyFile:  write("client.key", clientKey),
		CAFile:         write("ca.pem", ca.PEM),
	}
	return "ssl://localhost:" + port, client
}

func TestTestConnectionPresentsTheClientCertificate(t *testing.T) {
	broker, clientTLS := mtlsBroker(t)
	cfg := config.MQTTConfig{Broker: broker}

	if err := TestConnection(cfg, clientTLS); err != nil {
		t.Fatalf("a client with a valid certificate was refused: %v", err)
	}

	noCert := config.TLSConfig{CAFile: clientTLS.CAFile}
	if err := TestConnection(cfg, noCert); err == nil {
		t.Fatal("the broker accepted a client with no certificate")
	}

	stranger := testutil.NewAuthority(t, "Stranger CA")
	dir := t.TempDir()
	certPEM, keyPEM, _, _ := stranger.Issue(t, "intruder", false, time.Now().Add(time.Hour))
	certPath, keyPath := filepath.Join(dir, "c.pem"), filepath.Join(dir, "k.pem")
	if err := os.WriteFile(certPath, certPEM, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(keyPath, keyPEM, 0o600); err != nil {
		t.Fatal(err)
	}
	wrong := config.TLSConfig{ClientCertFile: certPath, ClientKeyFile: keyPath, CAFile: clientTLS.CAFile}
	if err := TestConnection(cfg, wrong); err == nil {
		t.Fatal("the broker accepted a certificate from an authority it does not trust")
	}
}

func TestBrokenTLSSettingsFailBeforeConnecting(t *testing.T) {
	broker, clientTLS := mtlsBroker(t)
	clientTLS.ClientKeyFile = filepath.Join(t.TempDir(), "missing.key")
	err := TestConnection(config.MQTTConfig{Broker: broker}, clientTLS)
	if err == nil {
		t.Fatal("expected an error for a missing key file")
	}
	if got := err.Error(); !strings.Contains(got, "TLS settings") {
		t.Fatalf("error %q does not say the TLS settings are at fault", got)
	}
}

func TestPlainBrokerIgnoresTLSSettings(t *testing.T) {
	b := startBroker(t, "", "")
	broken := config.TLSConfig{PKCS12File: filepath.Join(t.TempDir(), "missing.p12")}
	if err := TestConnection(config.MQTTConfig{Broker: b.addr}, broken); err != nil {
		t.Fatalf("TLS settings must not affect a broker that does not use TLS: %v", err)
	}
}

func TestLiveClientConnectsWithClientCertificate(t *testing.T) {
	broker, clientTLS := mtlsBroker(t)
	cfg := config.DefaultConfig()
	cfg.NodeID = "node1"
	cfg.MQTT.Broker = broker
	cfg.MQTT.ClientID = "node1-client"
	cfg.TLS = clientTLS
	startClient(t, cfg) // waits for StatusConnected
}
