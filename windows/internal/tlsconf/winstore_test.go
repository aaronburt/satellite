package tlsconf

import (
	"encoding/json"
	"strings"
	"testing"
	"time"

	"satellite/internal/config"
)

func TestNormalizeThumbprint(t *testing.T) {
	const want = "0123456789ABCDEF0123456789ABCDEF01234567"
	for _, in := range []string{
		want,
		strings.ToLower(want),
		"  " + want + "\n",
		"01 23 45 67 89 AB CD EF 01 23 45 67 89 AB CD EF 01 23 45 67",
		"01:23:45:67:89:ab:cd:ef:01:23:45:67:89:ab:cd:ef:01:23:45:67",
		"‎" + want, // Windows' certificate dialog puts an invisible mark in front of a copied thumbprint
	} {
		got, err := NormalizeThumbprint(in)
		if err != nil || got != want {
			t.Errorf("NormalizeThumbprint(%q) = %q, %v; want %q", in, got, err, want)
		}
	}
	for _, in := range []string{"", "abc", want[:39], want + "0", strings.Repeat("Z", 40), "0123456789ABCDEF0123456789ABCDEF0123456G"} {
		if got, err := NormalizeThumbprint(in); err == nil {
			t.Errorf("NormalizeThumbprint(%q) = %q; want an error", in, got)
		}
	}
}

func TestStoreThumbprintIsOneOfThreeCertificateSources(t *testing.T) {
	const thumb = "0123456789ABCDEF0123456789ABCDEF01234567"
	for name, cfg := range map[string]config.TLSConfig{
		"with a bundle":   {StoreThumbprint: thumb, PKCS12File: "a.p12"},
		"with a PEM pair": {StoreThumbprint: thumb, ClientCertFile: "c.pem", ClientKeyFile: "k.pem"},
		"with a cert":     {StoreThumbprint: thumb, ClientCertFile: "c.pem"},
	} {
		if err := Validate(cfg); err == nil || !strings.Contains(err.Error(), "one certificate source") {
			t.Errorf("%s: err = %v", name, err)
		}
	}

	err := Validate(config.TLSConfig{StoreThumbprint: thumb})
	if StoreSupported() {
		if err != nil {
			t.Errorf("a valid thumbprint on Windows: %v", err)
		}
		if err := Validate(config.TLSConfig{StoreThumbprint: "nope"}); err == nil || !strings.Contains(err.Error(), "40 hexadecimal") {
			t.Errorf("a malformed thumbprint: %v", err)
		}
		if err := Validate(config.TLSConfig{StoreThumbprint: thumb, PKCS12Password: "x"}); err == nil {
			t.Error("a bundle password with no bundle should be refused")
		}
		return
	}
	// Anywhere else a saved thumbprint is an error, never a silent connection without a certificate.
	if err == nil || !strings.Contains(err.Error(), "only available on Windows") {
		t.Errorf("err = %v", err)
	}
	if cert, err := ClientCertificate(config.TLSConfig{StoreThumbprint: thumb}); err == nil || cert != nil {
		t.Errorf("ClientCertificate = %v, %v; must fail rather than connect without a certificate", cert, err)
	}
	if _, err := ClientConfig(config.TLSConfig{StoreThumbprint: thumb}, false); err == nil {
		t.Error("ClientConfig must fail for a store certificate where there is no store")
	}
	if _, err := StoreCertificates(); err == nil {
		t.Error("StoreCertificates must fail where there is no store")
	}
}

func TestStoreThumbprintIsSavedInTheConfigFile(t *testing.T) {
	in := config.TLSConfig{StoreThumbprint: "0123456789ABCDEF0123456789ABCDEF01234567", CAFile: "ca.pem"}
	data, err := json.Marshal(in)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(data), `"store_thumbprint":"0123456789ABCDEF0123456789ABCDEF01234567"`) {
		t.Errorf("json = %s", data)
	}
	var out config.TLSConfig
	if err := json.Unmarshal(data, &out); err != nil || out != in {
		t.Errorf("round trip = %+v, %v", out, err)
	}
	if !(config.TLSConfig{}).IsZero() || (config.TLSConfig{StoreThumbprint: "x"}).IsZero() {
		t.Error("IsZero must count the thumbprint")
	}
}

func TestStoreCertificateUsable(t *testing.T) {
	ok := StoreCertificate{HasPrivateKey: true, ClientAuth: true}
	if !ok.Usable() {
		t.Error("a certificate with its key, allowed for clients and not expired is usable")
	}
	for name, c := range map[string]StoreCertificate{
		"no key":      {ClientAuth: true},
		"server only": {HasPrivateKey: true},
		"expired":     {HasPrivateKey: true, ClientAuth: true, Expired: true, NotAfter: time.Now().Add(-time.Hour)},
	} {
		if c.Usable() {
			t.Errorf("%s should not be usable", name)
		}
	}
}
