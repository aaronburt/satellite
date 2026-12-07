//go:build windows

package tlsconf

import (
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"math/big"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	pkcs12 "software.sslmate.com/src/go-pkcs12"

	"satellite/internal/config"
	"satellite/internal/testutil"
)

// These tests put real certificates into the current user's Personal store and
// take them out again, so they only run where that is expected: CI, or when
// SATELLITE_TEST_WINSTORE is set.
func requireStoreTests(t *testing.T) {
	t.Helper()
	if os.Getenv("CI") == "" && os.Getenv("SATELLITE_TEST_WINSTORE") == "" {
		t.Skip("set SATELLITE_TEST_WINSTORE=1 to import test certificates into your Windows certificate store")
	}
}

func powershell(t *testing.T, script string) string {
	t.Helper()
	out, err := exec.Command("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", script).CombinedOutput()
	if err != nil {
		t.Fatalf("powershell failed: %v\n%s", err, out)
	}
	return string(out)
}

// importIdentity puts the certificate and key in the Personal store (the key is
// created by Windows and marked non-exportable) and removes them when the test ends.
func importIdentity(t *testing.T, leaf *x509.Certificate, key crypto.PrivateKey) string {
	t.Helper()
	const password = "test-password"
	pfx, err := pkcs12.LegacyRC2.Encode(key, leaf, nil, password)
	if err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(t.TempDir(), "identity.pfx")
	if err := os.WriteFile(path, pfx, 0o600); err != nil {
		t.Fatal(err)
	}
	thumb := thumbprintOf(leaf)
	powershell(t, `Import-PfxCertificate -FilePath '`+path+`' -CertStoreLocation Cert:\CurrentUser\My -Password (ConvertTo-SecureString -String '`+password+`' -AsPlainText -Force) | Out-Null`)
	t.Cleanup(func() {
		_ = exec.Command("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
			`Get-Item Cert:\CurrentUser\My\`+thumb+` -ErrorAction SilentlyContinue | Remove-Item -DeleteKey -ErrorAction SilentlyContinue`).Run()
	})
	return thumb
}

// rsaLeaf issues an RSA client certificate from ca.
func rsaLeaf(t *testing.T, ca *testutil.Authority, cn string, notAfter time.Time) (*x509.Certificate, *rsa.PrivateKey) {
	t.Helper()
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	tpl := &x509.Certificate{
		SerialNumber: big.NewInt(time.Now().UnixNano()),
		Subject:      pkix.Name{CommonName: cn},
		NotBefore:    time.Now().Add(-time.Hour),
		NotAfter:     notAfter,
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, tpl, ca.Cert, &key.PublicKey, ca.Key)
	if err != nil {
		t.Fatal(err)
	}
	leaf, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	return leaf, key
}

func caFile(t *testing.T, ca *testutil.Authority) string {
	t.Helper()
	return write(t, t.TempDir(), "ca.pem", ca.PEM)
}

func TestStoreListsAnImportedCertificate(t *testing.T) {
	requireStoreTests(t)
	ca := testutil.NewAuthority(t, "Store Test CA")
	leaf, key := rsaLeaf(t, ca, "satellite-store-list", time.Now().Add(time.Hour))
	thumb := importIdentity(t, leaf, key)

	certs, err := StoreCertificates()
	if err != nil {
		t.Fatal(err)
	}
	var found *StoreCertificate
	for i := range certs {
		if certs[i].Thumbprint == thumb {
			found = &certs[i]
		}
	}
	if found == nil {
		t.Fatalf("%s is not listed among %d certificates", thumb, len(certs))
	}
	if !found.HasPrivateKey || !found.ClientAuth || found.Expired || !found.Usable() || !strings.Contains(found.Subject, "satellite-store-list") {
		t.Errorf("listed as %+v", *found)
	}
	if found.Issuer == "" || found.NotAfter.IsZero() {
		t.Errorf("missing details: %+v", *found)
	}
}

func TestStoreCertificateAuthenticatesAConnection(t *testing.T) {
	requireStoreTests(t)
	ca := testutil.NewAuthority(t, "Store Test CA")
	rsaCert, rsaKey := rsaLeaf(t, ca, "satellite-store-rsa", time.Now().Add(time.Hour))
	_, _, ecCert, ecKey := ca.Issue(t, "satellite-store-ec", false, time.Now().Add(time.Hour))

	for name, id := range map[string]struct {
		cert *x509.Certificate
		key  crypto.PrivateKey
	}{"RSA": {rsaCert, rsaKey}, "ECDSA": {ecCert, ecKey}} {
		t.Run(name, func(t *testing.T) {
			thumb := importIdentity(t, id.cert, id.key)
			srv := mtlsServer(t, ca, ca)

			cfg := config.TLSConfig{StoreThumbprint: strings.ToLower(thumb), CAFile: caFile(t, ca)}
			client, err := HTTPClient(5*time.Second, cfg)
			if err != nil {
				t.Fatal(err)
			}
			got, err := get(client, serverURL(srv))
			if err != nil || got != id.cert.Subject.CommonName {
				t.Fatalf("the server saw %q, %v; want %q", got, err, id.cert.Subject.CommonName)
			}

			// Both signature schemes TLS uses with an RSA key: PKCS#1 in TLS 1.2 and PSS in TLS 1.3.
			for _, version := range []uint16{tls.VersionTLS12, tls.VersionTLS13} {
				conf, err := ClientConfig(cfg, false)
				if err != nil {
					t.Fatal(err)
				}
				conf.MinVersion, conf.MaxVersion, conf.ServerName = version, version, "localhost"
				conn, err := tls.Dial("tcp", srv.Listener.Addr().String(), conf)
				if err != nil {
					t.Fatalf("TLS %x: %v", version, err)
				}
				conn.Close()
			}

			info, err := Describe(cfg, time.Now())
			if err != nil || !info.HasClientCert || !strings.Contains(info.Subject, id.cert.Subject.CommonName) || info.Expired {
				t.Errorf("Describe = %+v, %v", info, err)
			}
		})
	}
}

func TestStoreCertificateWithoutItsAuthorityIsRejectedByTheServer(t *testing.T) {
	requireStoreTests(t)
	ca, other := testutil.NewAuthority(t, "Store Test CA"), testutil.NewAuthority(t, "Another CA")
	leaf, key := rsaLeaf(t, other, "satellite-store-foreign", time.Now().Add(time.Hour))
	thumb := importIdentity(t, leaf, key)
	srv := mtlsServer(t, ca, ca)
	client, err := HTTPClient(5*time.Second, config.TLSConfig{StoreThumbprint: thumb, CAFile: caFile(t, ca)})
	if err != nil {
		t.Fatal(err)
	}
	if got, err := get(client, serverURL(srv)); err == nil {
		t.Fatalf("a certificate from another authority was accepted: %q", got)
	}
}

func TestStoreCertificateErrors(t *testing.T) {
	requireStoreTests(t)
	const missing = "0123456789ABCDEF0123456789ABCDEF01234567"
	if _, err := ClientCertificate(config.TLSConfig{StoreThumbprint: missing}); err == nil || !strings.Contains(err.Error(), "no certificate with thumbprint") {
		t.Errorf("a thumbprint that is not in the store: %v", err)
	}
	if _, err := ClientConfig(config.TLSConfig{StoreThumbprint: missing}, false); err == nil {
		t.Error("ClientConfig must fail rather than connect without the certificate")
	}

	ca := testutil.NewAuthority(t, "Store Test CA")
	_, _, expired, key := ca.Issue(t, "satellite-store-expired", false, time.Now().Add(-time.Minute))
	thumb := importIdentity(t, expired, key)
	if _, err := ClientCertificate(config.TLSConfig{StoreThumbprint: thumb}); err == nil || !strings.Contains(err.Error(), "expired") {
		t.Errorf("an expired certificate: %v", err)
	}
	certs, err := StoreCertificates()
	if err != nil {
		t.Fatal(err)
	}
	for _, c := range certs {
		if c.Thumbprint == thumb && (!c.Expired || c.Usable()) {
			t.Errorf("an expired certificate is listed as %+v", c)
		}
	}
}

func TestStoreSignerSignsWithBothPaddingModes(t *testing.T) {
	requireStoreTests(t)
	ca := testutil.NewAuthority(t, "Store Test CA")
	leaf, key := rsaLeaf(t, ca, "satellite-store-sign", time.Now().Add(time.Hour))
	thumb := importIdentity(t, leaf, key)
	cert, err := ClientCertificate(config.TLSConfig{StoreThumbprint: thumb})
	if err != nil {
		t.Fatal(err)
	}
	signer := cert.PrivateKey.(crypto.Signer)
	pub := signer.Public().(*rsa.PublicKey)

	digest := make([]byte, 32)
	for i := range digest {
		digest[i] = byte(i)
	}
	sig, err := signer.Sign(rand.Reader, digest, crypto.SHA256)
	if err != nil || rsa.VerifyPKCS1v15(pub, crypto.SHA256, digest, sig) != nil {
		t.Errorf("PKCS#1 signature: %v", err)
	}
	opts := &rsa.PSSOptions{SaltLength: rsa.PSSSaltLengthEqualsHash, Hash: crypto.SHA256}
	sig, err = signer.Sign(rand.Reader, digest, opts)
	if err != nil || rsa.VerifyPSS(pub, crypto.SHA256, digest, sig, opts) != nil {
		t.Errorf("PSS signature: %v", err)
	}
	if _, err := signer.Sign(rand.Reader, digest, crypto.MD5); err == nil {
		t.Error("an unsupported hash must be refused")
	}
}
