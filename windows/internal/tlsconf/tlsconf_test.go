package tlsconf

import (
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	pkcs12 "software.sslmate.com/src/go-pkcs12"

	"satellite/internal/config"
	"satellite/internal/testutil"
)

func write(t *testing.T, dir, name string, data []byte) string {
	t.Helper()
	path := filepath.Join(dir, name)
	if err := os.WriteFile(path, data, 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

// mtlsServer starts an HTTPS server that insists on a client certificate from
// clientCA. It answers with the client's common name.
func mtlsServer(t *testing.T, serverCA, clientCA *testutil.Authority) *httptest.Server {
	t.Helper()
	certPEM, keyPEM, _, _ := serverCA.Issue(t, "server", true, time.Now().Add(time.Hour))
	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		t.Fatal(err)
	}
	clients := x509.NewCertPool()
	clients.AddCert(clientCA.Cert)
	srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = io.WriteString(w, r.TLS.PeerCertificates[0].Subject.CommonName)
	}))
	srv.TLS = &tls.Config{Certificates: []tls.Certificate{pair}, ClientCAs: clients, ClientAuth: tls.RequireAndVerifyClientCert}
	srv.StartTLS()
	t.Cleanup(srv.Close)
	return srv
}

// serverURL swaps 127.0.0.1 for localhost, the name the test certificate holds.
func serverURL(srv *httptest.Server) string {
	return strings.Replace(srv.URL, "127.0.0.1", "localhost", 1)
}

func get(client *http.Client, url string) (string, error) {
	resp, err := client.Get(url)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	return string(body), nil
}

func TestValidate(t *testing.T) {
	tests := []struct {
		name    string
		cfg     config.TLSConfig
		wantErr string
	}{
		{"empty", config.TLSConfig{}, ""},
		{"ca only", config.TLSConfig{CAFile: "ca.pem"}, ""},
		{"pkcs12", config.TLSConfig{PKCS12File: "a.p12", PKCS12Password: "x"}, ""},
		{"pem pair", config.TLSConfig{ClientCertFile: "c.pem", ClientKeyFile: "k.pem"}, ""},
		{"both kinds", config.TLSConfig{PKCS12File: "a.p12", ClientCertFile: "c.pem", ClientKeyFile: "k.pem"}, "not both"},
		{"cert without key", config.TLSConfig{ClientCertFile: "c.pem"}, "needs its private key"},
		{"key without cert", config.TLSConfig{ClientKeyFile: "k.pem"}, "needs its certificate"},
		{"password without file", config.TLSConfig{PKCS12Password: "x"}, "needs a PKCS#12 file"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			err := Validate(tt.cfg)
			if tt.wantErr == "" {
				if err != nil {
					t.Fatalf("unexpected error: %v", err)
				}
				return
			}
			if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
				t.Fatalf("error = %v, want it to contain %q", err, tt.wantErr)
			}
		})
	}
}

func TestMutualTLSWithPKCS12AndCAFile(t *testing.T) {
	ca := testutil.NewAuthority(t, "Home CA")
	srv := mtlsServer(t, ca, ca)
	dir := t.TempDir()
	_, _, leaf, key := ca.Issue(t, "desktop-1", false, time.Now().Add(time.Hour))
	bundle, err := pkcs12.Modern.Encode(key, leaf, []*x509.Certificate{ca.Cert}, "s3cret")
	if err != nil {
		t.Fatal(err)
	}
	cfg := config.TLSConfig{
		PKCS12File:     write(t, dir, "client.p12", bundle),
		PKCS12Password: "s3cret",
		CAFile:         write(t, dir, "ca.pem", ca.PEM),
	}
	client, err := HTTPClient(5*time.Second, cfg)
	if err != nil {
		t.Fatal(err)
	}
	body, err := get(client, serverURL(srv))
	if err != nil {
		t.Fatalf("request failed: %v", err)
	}
	if body != "desktop-1" {
		t.Fatalf("server saw client %q, want desktop-1", body)
	}
}

func TestMutualTLSWithPEMPair(t *testing.T) {
	ca := testutil.NewAuthority(t, "Home CA")
	srv := mtlsServer(t, ca, ca)
	dir := t.TempDir()
	certPEM, keyPEM, _, _ := ca.Issue(t, "pem-client", false, time.Now().Add(time.Hour))
	cfg := config.TLSConfig{
		ClientCertFile: write(t, dir, "c.pem", certPEM),
		ClientKeyFile:  write(t, dir, "k.pem", keyPEM),
		CAFile:         write(t, dir, "ca.pem", ca.PEM),
	}
	tlsCfg, err := ClientConfig(cfg, false)
	if err != nil {
		t.Fatal(err)
	}
	client := &http.Client{Timeout: 5 * time.Second, Transport: &http.Transport{TLSClientConfig: tlsCfg}}
	body, err := get(client, serverURL(srv))
	if err != nil {
		t.Fatalf("request failed: %v", err)
	}
	if body != "pem-client" {
		t.Fatalf("server saw client %q, want pem-client", body)
	}
}

func TestServerRejectsClientWithoutCertificate(t *testing.T) {
	ca := testutil.NewAuthority(t, "Home CA")
	srv := mtlsServer(t, ca, ca)
	dir := t.TempDir()
	client, err := HTTPClient(5*time.Second, config.TLSConfig{CAFile: write(t, dir, "ca.pem", ca.PEM)})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := get(client, serverURL(srv)); err == nil {
		t.Fatal("a client with no certificate was accepted by a server that requires one")
	}
}

func TestServerRejectsCertificateFromAnotherAuthority(t *testing.T) {
	trusted := testutil.NewAuthority(t, "Trusted")
	stranger := testutil.NewAuthority(t, "Stranger")
	srv := mtlsServer(t, trusted, trusted)
	dir := t.TempDir()
	certPEM, keyPEM, _, _ := stranger.Issue(t, "intruder", false, time.Now().Add(time.Hour))
	client, err := HTTPClient(5*time.Second, config.TLSConfig{
		ClientCertFile: write(t, dir, "c.pem", certPEM),
		ClientKeyFile:  write(t, dir, "k.pem", keyPEM),
		CAFile:         write(t, dir, "ca.pem", trusted.PEM),
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := get(client, serverURL(srv)); err == nil {
		t.Fatal("a certificate from an unknown authority was accepted")
	}
}

func TestPrivateServerCertificateNeedsItsCA(t *testing.T) {
	ca := testutil.NewAuthority(t, "Home CA")
	srv := mtlsServer(t, ca, ca)
	certPEM, keyPEM, _, _ := ca.Issue(t, "c", false, time.Now().Add(time.Hour))
	dir := t.TempDir()
	// Valid client certificate, but no CAFile: the private server must not be trusted.
	client, err := HTTPClient(5*time.Second, config.TLSConfig{
		ClientCertFile: write(t, dir, "c.pem", certPEM),
		ClientKeyFile:  write(t, dir, "k.pem", keyPEM),
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := get(client, serverURL(srv)); err == nil {
		t.Fatal("a server certificate from an untrusted private CA was accepted")
	}
}

func TestClientCertificateErrors(t *testing.T) {
	ca := testutil.NewAuthority(t, "Home CA")
	dir := t.TempDir()
	certPEM, keyPEM, leaf, key := ca.Issue(t, "c", false, time.Now().Add(time.Hour))
	_, otherKeyPEM, _, _ := ca.Issue(t, "other", false, time.Now().Add(time.Hour))
	bundle, _ := pkcs12.Modern.Encode(key, leaf, nil, "right")
	encrypted := pem.EncodeToMemory(&pem.Block{Type: "ENCRYPTED PRIVATE KEY", Bytes: []byte("x")})

	tests := []struct {
		name    string
		cfg     config.TLSConfig
		wantErr string
	}{
		{"missing p12", config.TLSConfig{PKCS12File: filepath.Join(dir, "none.p12")}, "read PKCS#12"},
		{"wrong password", config.TLSConfig{PKCS12File: write(t, dir, "a.p12", bundle), PKCS12Password: "wrong"}, "incorrect password"},
		{"garbage p12", config.TLSConfig{PKCS12File: write(t, dir, "g.p12", []byte("nope")), PKCS12Password: "x"}, "PKCS#12 file"},
		{"missing cert", config.TLSConfig{ClientCertFile: filepath.Join(dir, "none.pem"), ClientKeyFile: write(t, dir, "k.pem", keyPEM)}, "read client certificate"},
		{"missing key", config.TLSConfig{ClientCertFile: write(t, dir, "c.pem", certPEM), ClientKeyFile: filepath.Join(dir, "none.key")}, "read client key"},
		{"key does not match", config.TLSConfig{ClientCertFile: write(t, dir, "c2.pem", certPEM), ClientKeyFile: write(t, dir, "k2.pem", otherKeyPEM)}, "client certificate and key"},
		{"encrypted key", config.TLSConfig{ClientCertFile: write(t, dir, "c3.pem", certPEM), ClientKeyFile: write(t, dir, "k3.pem", encrypted)}, "password protected"},
		{"CA file without certificates", config.TLSConfig{CAFile: write(t, dir, "empty.pem", []byte("hello"))}, "no PEM certificates"},
		{"missing CA file", config.TLSConfig{CAFile: filepath.Join(dir, "none.pem")}, "read CA file"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if _, err := ClientConfig(tt.cfg, false); err == nil || !strings.Contains(err.Error(), tt.wantErr) {
				t.Fatalf("error = %v, want it to contain %q", err, tt.wantErr)
			}
			if _, err := HTTPClient(time.Second, tt.cfg); err == nil {
				t.Fatal("HTTPClient accepted a broken configuration")
			}
		})
	}
}

func TestClientConfigWithoutSettingsIsPlain(t *testing.T) {
	cfg, err := ClientConfig(config.TLSConfig{}, false)
	if err != nil {
		t.Fatal(err)
	}
	if cfg.GetClientCertificate != nil || cfg.RootCAs != nil || cfg.InsecureSkipVerify {
		t.Fatalf("an empty configuration changed the defaults: %+v", cfg)
	}
	if cfg.MinVersion != tls.VersionTLS12 {
		t.Fatalf("MinVersion = %x, want TLS 1.2", cfg.MinVersion)
	}
	skip, _ := ClientConfig(config.TLSConfig{}, true)
	if !skip.InsecureSkipVerify {
		t.Fatal("insecureSkipVerify was not applied")
	}
	client, err := HTTPClient(time.Second, config.TLSConfig{})
	if err != nil || client.Transport != nil {
		t.Fatalf("empty configuration should give a default client, got transport %v, err %v", client.Transport, err)
	}
}

func TestHTTPClientsShareATransportUntilAFileChanges(t *testing.T) {
	ca := testutil.NewAuthority(t, "Home CA")
	dir := t.TempDir()
	cfg := config.TLSConfig{CAFile: write(t, dir, "ca.pem", ca.PEM)}

	a, _ := HTTPClient(time.Second, cfg)
	b, _ := HTTPClient(time.Second, cfg)
	if a.Transport != b.Transport {
		t.Fatal("two clients for one configuration should share a transport")
	}

	// Replace the CA on disk with a different one and move its timestamp.
	other := testutil.NewAuthority(t, "Renewed CA")
	write(t, dir, "ca.pem", other.PEM)
	later := time.Now().Add(time.Minute)
	if err := os.Chtimes(cfg.CAFile, later, later); err != nil {
		t.Fatal(err)
	}
	c, _ := HTTPClient(time.Second, cfg)
	if c.Transport == a.Transport {
		t.Fatal("a changed CA file must not keep using the old transport")
	}
}

func TestDescribe(t *testing.T) {
	ca := testutil.NewAuthority(t, "Home CA")
	dir := t.TempDir()
	expiry := time.Now().Add(48 * time.Hour).Truncate(time.Second)
	_, _, leaf, key := ca.Issue(t, "desktop-1", false, expiry)
	bundle, _ := pkcs12.Modern.Encode(key, leaf, nil, "pw")
	two := append(append([]byte{}, ca.PEM...), testutil.NewAuthority(t, "Second").PEM...)

	info, err := Describe(config.TLSConfig{
		PKCS12File:     write(t, dir, "c.p12", bundle),
		PKCS12Password: "pw",
		CAFile:         write(t, dir, "ca.pem", two),
	}, time.Now())
	if err != nil {
		t.Fatal(err)
	}
	if !info.HasClientCert || !strings.Contains(info.Subject, "desktop-1") || !strings.Contains(info.Issuer, "Home CA") {
		t.Fatalf("unexpected info: %+v", info)
	}
	if !info.NotAfter.Equal(expiry) || info.Expired || info.ExtraCAs != 2 {
		t.Fatalf("unexpected expiry or CA count: %+v", info)
	}

	expired, _ := Describe(config.TLSConfig{PKCS12File: write(t, dir, "c2.p12", bundle), PKCS12Password: "pw"}, expiry.Add(time.Hour))
	if !expired.Expired {
		t.Fatal("a certificate past its end date should be reported expired")
	}

	if _, err := Describe(config.TLSConfig{PKCS12File: filepath.Join(dir, "none")}, time.Now()); err == nil {
		t.Fatal("Describe should report an unreadable file")
	}
	empty, err := Describe(config.TLSConfig{}, time.Now())
	if err != nil || empty.HasClientCert {
		t.Fatalf("empty config: %+v, %v", empty, err)
	}
}
