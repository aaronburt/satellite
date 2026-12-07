package webui

import (
	"encoding/json"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	pkcs12 "software.sslmate.com/src/go-pkcs12"

	"satellite/internal/config"
	"satellite/internal/testutil"
)

func tlsFiles(t *testing.T) (p12, password, caFile string) {
	t.Helper()
	ca := testutil.NewAuthority(t, "UI CA")
	_, _, leaf, key := ca.Issue(t, "desktop-ui", false, time.Now().Add(72*time.Hour))
	bundle, err := pkcs12.Modern.Encode(key, leaf, nil, "p12-pass-xyz")
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	p12 = filepath.Join(dir, "client.p12")
	caFile = filepath.Join(dir, "ca.pem")
	if err := os.WriteFile(p12, bundle, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(caFile, ca.PEM, 0o600); err != nil {
		t.Fatal(err)
	}
	return p12, "p12-pass-xyz", caFile
}

func TestConfigSavesTLSAndKeepsPasswordWhenOmitted(t *testing.T) {
	p12, password, caFile := tlsFiles(t)
	_, base, token := startTestServer(t, config.DefaultConfig())

	resp, body := apiRequest(t, "POST", base+"/api/config", token, map[string]interface{}{
		"tls": map[string]interface{}{"pkcs12_file": p12, "pkcs12_password": password, "ca_file": caFile},
	})
	if resp.StatusCode != 200 {
		t.Fatalf("save: %d %s", resp.StatusCode, body)
	}
	if got := config.Get().TLS; got.PKCS12File != p12 || got.PKCS12Password != password || got.CAFile != caFile {
		t.Fatalf("saved TLS = %+v", got)
	}

	// The browser never sees the password, so its next save sends a blank one.
	_, got := apiRequest(t, "GET", base+"/api/config", token, nil)
	if strings.Contains(string(got), password) {
		t.Fatal("GET /api/config leaked the PKCS#12 password")
	}
	resp, body = apiRequest(t, "POST", base+"/api/config", token, map[string]interface{}{
		"tls": map[string]interface{}{"pkcs12_file": p12, "pkcs12_password": "", "ca_file": caFile},
	})
	if resp.StatusCode != 200 {
		t.Fatalf("save: %d %s", resp.StatusCode, body)
	}
	if config.Get().TLS.PKCS12Password != password {
		t.Fatal("a blank password must keep the saved one while the file is unchanged")
	}

	// A different file must not inherit the old file's password.
	other := filepath.Join(t.TempDir(), "other.p12")
	resp, body = apiRequest(t, "POST", base+"/api/config", token, map[string]interface{}{
		"tls": map[string]interface{}{"pkcs12_file": other, "pkcs12_password": ""},
	})
	if resp.StatusCode != 200 {
		t.Fatalf("save: %d %s", resp.StatusCode, body)
	}
	if got := config.Get().TLS; got.PKCS12File != other || got.PKCS12Password != "" {
		t.Fatalf("the old password followed a different file: %+v", got)
	}
}

func TestConfigRejectsInconsistentTLS(t *testing.T) {
	cases := map[string]struct {
		tls  map[string]interface{}
		want string
	}{
		"both kinds":       {map[string]interface{}{"pkcs12_file": "a.p12", "client_cert_file": "c.pem", "client_key_file": "k.pem"}, "not both"},
		"cert without key": {map[string]interface{}{"client_cert_file": "c.pem"}, "private key"},
		"key without cert": {map[string]interface{}{"client_key_file": "k.pem"}, "certificate file"},
	}
	for name, tc := range cases {
		t.Run(name, func(t *testing.T) {
			_, base, token := startTestServer(t, config.DefaultConfig())
			resp, body := apiRequest(t, "POST", base+"/api/config", token, map[string]interface{}{"tls": tc.tls})
			if resp.StatusCode != 400 || !strings.Contains(string(body), tc.want) {
				t.Fatalf("got %d %s, want 400 mentioning %q", resp.StatusCode, body, tc.want)
			}
			if !config.Get().TLS.IsZero() {
				t.Fatalf("a rejected save changed the configuration: %+v", config.Get().TLS)
			}
		})
	}
}

func TestTestTLSEndpoint(t *testing.T) {
	p12, password, caFile := tlsFiles(t)
	_, base, token := startTestServer(t, config.DefaultConfig())

	resp, body := apiRequest(t, "POST", base+"/api/test-tls", token, map[string]interface{}{
		"pkcs12_file": p12, "pkcs12_password": password, "ca_file": caFile,
	})
	var ok struct {
		Success bool `json:"success"`
		Info    struct {
			HasClientCert bool   `json:"has_client_cert"`
			Subject       string `json:"subject"`
			ExtraCAs      int    `json:"extra_cas"`
		} `json:"info"`
	}
	if err := json.Unmarshal(body, &ok); err != nil || resp.StatusCode != 200 {
		t.Fatalf("%d %s (%v)", resp.StatusCode, body, err)
	}
	if !ok.Success || !ok.Info.HasClientCert || !strings.Contains(ok.Info.Subject, "desktop-ui") || ok.Info.ExtraCAs != 1 {
		t.Fatalf("unexpected result: %s", body)
	}

	_, body = apiRequest(t, "POST", base+"/api/test-tls", token, map[string]interface{}{
		"pkcs12_file": p12, "pkcs12_password": "wrong",
	})
	if !strings.Contains(string(body), "incorrect password") || strings.Contains(string(body), `"success":true`) {
		t.Fatalf("a wrong password should be reported: %s", body)
	}
}

func TestTestTLSUsesSavedPasswordOnlyForSavedFile(t *testing.T) {
	p12, password, _ := tlsFiles(t)
	cfg := config.DefaultConfig()
	cfg.TLS = config.TLSConfig{PKCS12File: p12, PKCS12Password: password}
	_, base, token := startTestServer(t, cfg)

	_, body := apiRequest(t, "POST", base+"/api/test-tls", token, map[string]interface{}{"pkcs12_file": p12})
	if !strings.Contains(string(body), `"success":true`) {
		t.Fatalf("the saved password should unlock the saved file: %s", body)
	}

	// Copy the bundle somewhere else: the saved password must not be tried on it.
	data, _ := os.ReadFile(p12)
	moved := filepath.Join(t.TempDir(), "copy.p12")
	if err := os.WriteFile(moved, data, 0o600); err != nil {
		t.Fatal(err)
	}
	_, body = apiRequest(t, "POST", base+"/api/test-tls", token, map[string]interface{}{"pkcs12_file": moved})
	if strings.Contains(string(body), `"success":true`) {
		t.Fatalf("the saved password was applied to a different file: %s", body)
	}
}

func TestSettingsPageHasTheTLSForm(t *testing.T) {
	_, base, token := startTestServer(t, config.DefaultConfig())
	resp, err := testClient.Get(base + "/?token=" + token)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	page, _ := io.ReadAll(resp.Body)
	for _, want := range []string{`id="tls_p12"`, `id="tls_p12_pass"`, `id="tls_cert"`, `id="tls_key"`, `id="tls_ca"`, `id="btn-test-tls"`, `/api/test-tls`, `tls: readTLS()`} {
		if !strings.Contains(string(page), want) {
			t.Errorf("settings page is missing %s", want)
		}
	}
}
