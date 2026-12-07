//go:build !windows

package tlsconf

import (
	"crypto/tls"
	"errors"
)

var errNoStore = errors.New("the Windows certificate store is only available on Windows")

// StoreSupported reports whether the Windows certificate store can be used.
func StoreSupported() bool { return false }

// StoreCertificates lists the certificates in the current user's Windows
// certificate store. It is only available on Windows.
func StoreCertificates() ([]StoreCertificate, error) { return nil, errNoStore }

func loadFromStore(string) (*tls.Certificate, error) { return nil, errNoStore }
