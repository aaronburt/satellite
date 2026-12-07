// Package tlsconf turns the saved mutual-TLS settings into the crypto/tls and
// net/http objects every outgoing connection uses, so MQTT, the webhooks and
// Home Assistant all apply the same rules.
//
// Files are read when a connection is set up. A broken setting (missing file,
// wrong password, key that does not match) is an error rather than a silent
// fallback to a connection without the certificate.
package tlsconf

import (
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"errors"
	"fmt"
	"net/http"
	"os"
	"strings"
	"sync"
	"time"

	pkcs12 "software.sslmate.com/src/go-pkcs12"

	"satellite/internal/config"
)

// Validate checks that cfg is consistent without touching any file.
func Validate(cfg config.TLSConfig) error {
	hasPKCS12 := strings.TrimSpace(cfg.PKCS12File) != ""
	hasCert := strings.TrimSpace(cfg.ClientCertFile) != ""
	hasKey := strings.TrimSpace(cfg.ClientKeyFile) != ""
	hasStore := strings.TrimSpace(cfg.StoreThumbprint) != ""
	if hasStore {
		if hasPKCS12 || hasCert || hasKey {
			return errors.New("choose one certificate source: the Windows certificate store, a PKCS#12 file, or a certificate and key pair")
		}
		if !StoreSupported() {
			return errors.New("the Windows certificate store is only available on Windows")
		}
		if _, err := NormalizeThumbprint(cfg.StoreThumbprint); err != nil {
			return err
		}
		if strings.TrimSpace(cfg.PKCS12Password) != "" {
			return errors.New("a PKCS#12 password needs a PKCS#12 file")
		}
		return nil
	}
	switch {
	case hasPKCS12 && (hasCert || hasKey):
		return errors.New("choose either a PKCS#12 file or a certificate and key pair, not both")
	case hasCert && !hasKey:
		return errors.New("a client certificate needs its private key file")
	case hasKey && !hasCert:
		return errors.New("a client private key needs its certificate file")
	case !hasPKCS12 && strings.TrimSpace(cfg.PKCS12Password) != "":
		return errors.New("a PKCS#12 password needs a PKCS#12 file")
	}
	return nil
}

// ClientCertificate loads the configured client certificate. It returns nil
// and no error when none is configured.
func ClientCertificate(cfg config.TLSConfig) (*tls.Certificate, error) {
	if err := Validate(cfg); err != nil {
		return nil, err
	}
	switch {
	case strings.TrimSpace(cfg.StoreThumbprint) != "":
		return loadFromStore(cfg.StoreThumbprint)
	case strings.TrimSpace(cfg.PKCS12File) != "":
		return loadPKCS12(cfg.PKCS12File, cfg.PKCS12Password)
	case strings.TrimSpace(cfg.ClientCertFile) != "":
		return loadPEMPair(cfg.ClientCertFile, cfg.ClientKeyFile)
	}
	return nil, nil
}

func loadPKCS12(path, password string) (*tls.Certificate, error) {
	data, err := os.ReadFile(strings.TrimSpace(path))
	if err != nil {
		return nil, fmt.Errorf("read PKCS#12 file: %w", err)
	}
	key, leaf, chain, err := pkcs12.DecodeChain(data, password)
	if err != nil {
		if errors.Is(err, pkcs12.ErrIncorrectPassword) {
			return nil, errors.New("PKCS#12 file: incorrect password")
		}
		return nil, fmt.Errorf("PKCS#12 file: %w", err)
	}
	cert := &tls.Certificate{Certificate: [][]byte{leaf.Raw}, PrivateKey: key, Leaf: leaf}
	for _, c := range chain {
		cert.Certificate = append(cert.Certificate, c.Raw)
	}
	return cert, nil
}

func loadPEMPair(certPath, keyPath string) (*tls.Certificate, error) {
	certPEM, err := os.ReadFile(strings.TrimSpace(certPath))
	if err != nil {
		return nil, fmt.Errorf("read client certificate: %w", err)
	}
	keyPEM, err := os.ReadFile(strings.TrimSpace(keyPath))
	if err != nil {
		return nil, fmt.Errorf("read client key: %w", err)
	}
	if strings.Contains(string(keyPEM), "ENCRYPTED") {
		return nil, errors.New("client key is password protected; use a PKCS#12 file or remove the key's passphrase")
	}
	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		return nil, fmt.Errorf("client certificate and key: %w", err)
	}
	if pair.Leaf == nil && len(pair.Certificate) > 0 {
		pair.Leaf, _ = x509.ParseCertificate(pair.Certificate[0])
	}
	return &pair, nil
}

// RootPool returns the system roots plus the authorities in cfg.CAFile, or nil
// when no CA file is set (meaning: use the system roots as they are). The extra
// authorities never replace the system roots.
func RootPool(cfg config.TLSConfig) (*x509.CertPool, error) {
	path := strings.TrimSpace(cfg.CAFile)
	if path == "" {
		return nil, nil
	}
	pem, err := os.ReadFile(path)
	if err != nil {
		return nil, fmt.Errorf("read CA file: %w", err)
	}
	pool, err := x509.SystemCertPool()
	if err != nil || pool == nil {
		pool = x509.NewCertPool()
	}
	if !pool.AppendCertsFromPEM(pem) {
		return nil, errors.New("CA file holds no PEM certificates")
	}
	return pool, nil
}

// ClientConfig builds the tls.Config for one connection: the client
// certificate (if configured), the system roots plus any CA file, and
// insecureSkipVerify for the existing "skip verification" MQTT option.
func ClientConfig(cfg config.TLSConfig, insecureSkipVerify bool) (*tls.Config, error) {
	cert, err := ClientCertificate(cfg)
	if err != nil {
		return nil, err
	}
	roots, err := RootPool(cfg)
	if err != nil {
		return nil, err
	}
	out := &tls.Config{MinVersion: tls.VersionTLS12, InsecureSkipVerify: insecureSkipVerify, RootCAs: roots}
	if cert != nil {
		// Always offer the certificate when asked. Certificates would be skipped
		// whenever the server's list of accepted authorities does not name ours,
		// which proxies in front of Home Assistant commonly get wrong.
		out.GetClientCertificate = func(*tls.CertificateRequestInfo) (*tls.Certificate, error) { return cert, nil }
	}
	return out, nil
}

// Info describes what a configuration loads, for the "test certificate" button.
type Info struct {
	HasClientCert bool      `json:"has_client_cert"`
	Subject       string    `json:"subject,omitempty"`
	Issuer        string    `json:"issuer,omitempty"`
	NotAfter      time.Time `json:"not_after,omitempty"`
	Expired       bool      `json:"expired,omitempty"`
	ExtraCAs      int       `json:"extra_cas"`
}

// Describe loads cfg and reports what it found, or why it cannot be used.
func Describe(cfg config.TLSConfig, now time.Time) (Info, error) {
	var info Info
	cert, err := ClientCertificate(cfg)
	if err != nil {
		return info, err
	}
	if cert != nil {
		info.HasClientCert = true
		if cert.Leaf != nil {
			info.Subject = cert.Leaf.Subject.String()
			info.Issuer = cert.Leaf.Issuer.String()
			info.NotAfter = cert.Leaf.NotAfter
			info.Expired = now.After(cert.Leaf.NotAfter)
		}
	}
	if _, err := RootPool(cfg); err != nil {
		return info, err
	}
	if path := strings.TrimSpace(cfg.CAFile); path != "" {
		pem, _ := os.ReadFile(path)
		info.ExtraCAs = countCertificates(pem)
	}
	return info, nil
}

func countCertificates(data []byte) int {
	n := 0
	for {
		var block *pem.Block
		block, data = pem.Decode(data)
		if block == nil {
			return n
		}
		if block.Type == "CERTIFICATE" {
			n++
		}
	}
}

// transports holds one http.Transport per distinct configuration, so
// connections are reused. The key includes each file's modification time:
// replacing a certificate or CA on disk starts a fresh transport.
var transports = struct {
	sync.Mutex
	m map[transportKey]*http.Transport
}{m: map[transportKey]*http.Transport{}}

type transportKey struct {
	cfg   config.TLSConfig
	mtime [3]int64 // PKCS#12 or certificate, key, CA
}

func fileTime(path string) int64 {
	path = strings.TrimSpace(path)
	if path == "" {
		return 0
	}
	info, err := os.Stat(path)
	if err != nil {
		return -1
	}
	return info.ModTime().UnixNano()
}

// HTTPClient returns a client with the given timeout that applies cfg. With no
// TLS settings it is an ordinary client. Clients for the same configuration
// share a transport.
func HTTPClient(timeout time.Duration, cfg config.TLSConfig) (*http.Client, error) {
	if cfg.IsZero() {
		return &http.Client{Timeout: timeout}, nil
	}
	first := cfg.PKCS12File
	if strings.TrimSpace(first) == "" {
		first = cfg.ClientCertFile
	}
	key := transportKey{cfg: cfg, mtime: [3]int64{fileTime(first), fileTime(cfg.ClientKeyFile), fileTime(cfg.CAFile)}}

	transports.Lock()
	defer transports.Unlock()
	if t, ok := transports.m[key]; ok {
		return &http.Client{Timeout: timeout, Transport: t}, nil
	}
	tlsConfig, err := ClientConfig(cfg, false)
	if err != nil {
		return nil, err
	}
	base, _ := http.DefaultTransport.(*http.Transport)
	var t *http.Transport
	if base != nil {
		t = base.Clone()
	} else {
		t = &http.Transport{}
	}
	t.TLSClientConfig = tlsConfig
	for old := range transports.m { // a changed file or setting makes the previous transport unreachable
		if old.cfg == cfg || len(transports.m) > 8 {
			transports.m[old].CloseIdleConnections()
			delete(transports.m, old)
		}
	}
	transports.m[key] = t
	return &http.Client{Timeout: timeout, Transport: t}, nil
}
