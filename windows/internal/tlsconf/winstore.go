package tlsconf

import (
	"encoding/hex"
	"errors"
	"strings"
	"time"
)

// StoreCertificate describes a certificate in the Windows certificate store, for
// the picker in settings.
type StoreCertificate struct {
	Thumbprint string    `json:"thumbprint"` // SHA-1, 40 upper-case hex digits
	Subject    string    `json:"subject"`
	Issuer     string    `json:"issuer"`
	NotBefore  time.Time `json:"not_before"`
	NotAfter   time.Time `json:"not_after"`
	Expired    bool      `json:"expired,omitempty"`
	// HasPrivateKey says the store holds the key. Only such a certificate can authenticate a connection.
	HasPrivateKey bool `json:"has_private_key"`
	// ClientAuth says the certificate may be used to authenticate a client (its extended key usage allows it, or has none).
	ClientAuth bool `json:"client_auth"`
}

// Usable reports whether the certificate can be selected: it has its private key, may sign in as a client and has not expired.
func (c StoreCertificate) Usable() bool { return c.HasPrivateKey && c.ClientAuth && !c.Expired }

// NormalizeThumbprint returns the 40 upper-case hex digits of a SHA-1 thumbprint
// written the way Windows shows it (with spaces) or others do (with colons).
func NormalizeThumbprint(s string) (string, error) {
	cleaned := strings.ToUpper(strings.NewReplacer(" ", "", ":", "", "‎", "", "‏", "", "\t", "").Replace(strings.TrimSpace(s)))
	if len(cleaned) != 40 {
		return "", errors.New("a certificate thumbprint is 40 hexadecimal digits (SHA-1)")
	}
	if _, err := hex.DecodeString(cleaned); err != nil {
		return "", errors.New("a certificate thumbprint is 40 hexadecimal digits (SHA-1)")
	}
	return cleaned, nil
}
