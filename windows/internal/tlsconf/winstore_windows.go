//go:build windows

package tlsconf

import (
	"crypto"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rsa"
	"crypto/sha1"
	"crypto/tls"
	"crypto/x509"
	"encoding/asn1"
	"errors"
	"fmt"
	"io"
	"math/big"
	"runtime"
	"strings"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// Windows certificate store support. The certificate and its private key stay
// in Windows (the key may be non-exportable, or live in a TPM or on a smart
// card); the agent only asks Windows to sign, through CNG (ncrypt.dll), the way
// a browser does for a client certificate. No C compiler is needed.
//
// The agent never shows a prompt: a key that needs a PIN or another interaction
// (typically a smart card) cannot be used by an unattended background process,
// and fails with an explanation instead of waiting for someone who is not there.

var (
	ncrypt               = windows.NewLazySystemDLL("ncrypt.dll")
	procNCryptSignHash   = ncrypt.NewProc("NCryptSignHash")
	procNCryptFreeObject = ncrypt.NewProc("NCryptFreeObject")
	crypt32              = windows.NewLazySystemDLL("crypt32.dll")
	procCertGetProperty  = crypt32.NewProc("CertGetCertificateContextProperty")
)

const (
	certKeyProvInfoPropID = 2 // CERT_KEY_PROV_INFO_PROP_ID
	acquireSilent         = 0x00000040
	ncryptSilent          = 0x00000040
	bcryptPadPKCS1        = 0x00000002
	bcryptPadPSS          = 0x00000008
	personalStore         = "MY"
	intermediateStore     = "CA"
	encodingX509ASN       = 0x00000001
	statusNTESilentCtx    = 0x80090022 // NTE_SILENT_CONTEXT: the key needs UI
	statusNTEUserCancel   = 0x80090036
	statusNTENoKey        = 0x8009000D
	statusNTEBadKeyset    = 0x80090016
)

// StoreSupported reports whether the Windows certificate store can be used.
func StoreSupported() bool { return true }

func openStore(name string) (windows.Handle, error) {
	p, err := windows.UTF16PtrFromString(name)
	if err != nil {
		return 0, err
	}
	return windows.CertOpenSystemStore(0, p)
}

// eachCert calls fn for every certificate of the named store until it returns false.
func eachCert(name string, fn func(ctx *windows.CertContext, cert *x509.Certificate) bool) error {
	store, err := openStore(name)
	if err != nil {
		return fmt.Errorf("could not open the Windows %q certificate store: %w", name, err)
	}
	defer windows.CertCloseStore(store, 0)
	var prev *windows.CertContext
	for {
		ctx, err := windows.CertEnumCertificatesInStore(store, prev)
		if ctx == nil {
			// ERROR_NO_MORE_FILES (or any failure) ends the walk: the previous context was freed by the call.
			_ = err
			return nil
		}
		prev = ctx
		der := unsafe.Slice(ctx.EncodedCert, ctx.Length)
		cert, perr := x509.ParseCertificate(append([]byte(nil), der...))
		if perr != nil {
			continue // a certificate Go cannot read cannot be used here either
		}
		if !fn(ctx, cert) {
			// Stop early: the enumeration owns ctx, so release it.
			_ = windows.CertFreeCertificateContext(ctx)
			return nil
		}
	}
}

// hasKeyProvider reports whether the store associates a private key with the certificate.
func hasKeyProvider(ctx *windows.CertContext) bool {
	var size uint32
	r, _, _ := procCertGetProperty.Call(uintptr(unsafe.Pointer(ctx)), certKeyProvInfoPropID, 0, uintptr(unsafe.Pointer(&size)))
	return r != 0 && size > 0
}

func clientAuthAllowed(cert *x509.Certificate) bool {
	if len(cert.ExtKeyUsage) == 0 && len(cert.UnknownExtKeyUsage) == 0 {
		return true
	}
	for _, u := range cert.ExtKeyUsage {
		if u == x509.ExtKeyUsageClientAuth || u == x509.ExtKeyUsageAny {
			return true
		}
	}
	return false
}

func thumbprintOf(cert *x509.Certificate) string {
	sum := sha1.Sum(cert.Raw)
	return strings.ToUpper(fmt.Sprintf("%x", sum[:]))
}

// StoreCertificates lists the certificates in the current user's Personal store.
func StoreCertificates() ([]StoreCertificate, error) {
	var out []StoreCertificate
	now := time.Now()
	err := eachCert(personalStore, func(ctx *windows.CertContext, cert *x509.Certificate) bool {
		out = append(out, StoreCertificate{
			Thumbprint:    thumbprintOf(cert),
			Subject:       cert.Subject.String(),
			Issuer:        cert.Issuer.String(),
			NotBefore:     cert.NotBefore,
			NotAfter:      cert.NotAfter,
			Expired:       now.After(cert.NotAfter),
			HasPrivateKey: hasKeyProvider(ctx),
			ClientAuth:    clientAuthAllowed(cert),
		})
		return true
	})
	return out, err
}

// loadFromStore returns the certificate with the given thumbprint, signing with
// its key in Windows.
func loadFromStore(thumbprint string) (*tls.Certificate, error) {
	want, err := NormalizeThumbprint(thumbprint)
	if err != nil {
		return nil, err
	}
	var (
		found *x509.Certificate
		ctx   *windows.CertContext
	)
	err = eachCert(personalStore, func(c *windows.CertContext, cert *x509.Certificate) bool {
		if thumbprintOf(cert) != want {
			return true
		}
		found, ctx = cert, windows.CertDuplicateCertificateContext(c)
		return false
	})
	if err != nil {
		return nil, err
	}
	if found == nil {
		return nil, fmt.Errorf("no certificate with thumbprint %s in the Windows certificate store (Current User, Personal); choose another certificate in Settings", want)
	}
	if now := time.Now(); now.After(found.NotAfter) {
		_ = windows.CertFreeCertificateContext(ctx)
		return nil, fmt.Errorf("the certificate %q expired on %s; choose a renewed one in Settings", found.Subject.CommonName, found.NotAfter.Format("2006-01-02"))
	}
	signer, err := newStoreSigner(ctx, found)
	if err != nil {
		_ = windows.CertFreeCertificateContext(ctx)
		return nil, err
	}
	chain := [][]byte{found.Raw}
	for _, extra := range intermediatesFor(found) {
		chain = append(chain, extra.Raw)
	}
	return &tls.Certificate{Certificate: chain, PrivateKey: signer, Leaf: found}, nil
}

// intermediatesFor returns the intermediate certificates between cert and a root
// that Windows trusts, so the server can build the chain without having them.
// Best effort: with no chain found the server gets the certificate alone.
func intermediatesFor(cert *x509.Certificate) []*x509.Certificate {
	pool := x509.NewCertPool()
	for _, store := range []string{intermediateStore, personalStore} {
		_ = eachCert(store, func(_ *windows.CertContext, c *x509.Certificate) bool {
			if !c.Equal(cert) {
				pool.AddCert(c)
			}
			return true
		})
	}
	chains, err := cert.Verify(x509.VerifyOptions{Intermediates: pool, KeyUsages: []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth}})
	if err != nil || len(chains) == 0 {
		return nil
	}
	chain := chains[0]
	if len(chain) < 3 {
		return nil // leaf and root only: nothing in between to send
	}
	return chain[1 : len(chain)-1]
}

// storeSigner is a crypto.Signer whose key lives in Windows.
type storeSigner struct {
	ctx  *windows.CertContext // keeps a key it owns alive; freed with the signer
	key  windows.Handle
	free bool // the key is ours to release
	pub  crypto.PublicKey
}

func newStoreSigner(ctx *windows.CertContext, cert *x509.Certificate) (*storeSigner, error) {
	var (
		key  windows.Handle
		spec uint32
		free bool
	)
	err := windows.CryptAcquireCertificatePrivateKey(ctx, windows.CRYPT_ACQUIRE_ONLY_NCRYPT_KEY_FLAG|acquireSilent, nil, &key, &spec, &free)
	if err != nil {
		return nil, explainKeyError(cert, err)
	}
	s := &storeSigner{ctx: ctx, key: key, free: free, pub: cert.PublicKey}
	runtime.SetFinalizer(s, (*storeSigner).release)
	return s, nil
}

func explainKeyError(cert *x509.Certificate, err error) error {
	name := cert.Subject.CommonName
	if name == "" {
		name = cert.Subject.String()
	}
	var errno windows.Errno
	if errors.As(err, &errno) {
		switch uint32(errno) {
		case statusNTESilentCtx, statusNTEUserCancel:
			return fmt.Errorf("the private key of %q needs a PIN or another prompt (a smart card, or a key protected with a password), which an unattended agent cannot answer; use a certificate whose key needs no prompt", name)
		case statusNTENoKey, statusNTEBadKeyset:
			return fmt.Errorf("Windows has no usable private key for %q (it was imported without one, or the key provider is gone)", name)
		}
	}
	return fmt.Errorf("could not open the private key of %q: %w", name, err)
}

func (s *storeSigner) release() {
	if s.free && s.key != 0 {
		procNCryptFreeObject.Call(uintptr(s.key))
	}
	if s.ctx != nil {
		_ = windows.CertFreeCertificateContext(s.ctx)
	}
	s.key, s.ctx = 0, nil
}

func (s *storeSigner) Public() crypto.PublicKey { return s.pub }

// BCrypt names of the hash algorithms.
func bcryptHashName(h crypto.Hash) (string, error) {
	switch h {
	case crypto.SHA1:
		return "SHA1", nil
	case crypto.SHA256:
		return "SHA256", nil
	case crypto.SHA384:
		return "SHA384", nil
	case crypto.SHA512:
		return "SHA512", nil
	}
	return "", fmt.Errorf("the Windows certificate store cannot sign with %v", h)
}

type pkcs1Padding struct{ algID *uint16 }

type pssPadding struct {
	algID *uint16
	salt  uint32
}

// Sign signs a digest with the key in Windows.
func (s *storeSigner) Sign(_ io.Reader, digest []byte, opts crypto.SignerOpts) ([]byte, error) {
	if s.key == 0 {
		return nil, errors.New("the certificate's key was released")
	}
	hash := opts.HashFunc()
	var (
		padding uintptr
		flags   uint32 = ncryptSilent
		keep    any
	)
	switch pub := s.pub.(type) {
	case *rsa.PublicKey:
		name, err := bcryptHashName(hash)
		if err != nil {
			return nil, err
		}
		alg, err := windows.UTF16PtrFromString(name)
		if err != nil {
			return nil, err
		}
		if pss, ok := opts.(*rsa.PSSOptions); ok {
			salt := pss.SaltLength
			if salt == rsa.PSSSaltLengthEqualsHash || salt == rsa.PSSSaltLengthAuto {
				salt = hash.Size()
			}
			info := &pssPadding{algID: alg, salt: uint32(salt)}
			padding, keep, flags = uintptr(unsafe.Pointer(info)), info, flags|bcryptPadPSS
		} else {
			info := &pkcs1Padding{algID: alg}
			padding, keep, flags = uintptr(unsafe.Pointer(info)), info, flags|bcryptPadPKCS1
		}
		_ = pub
	case *ecdsa.PublicKey:
		// no padding
	default:
		return nil, fmt.Errorf("unsupported key type %T in the Windows certificate store", s.pub)
	}
	defer runtime.KeepAlive(keep)
	defer runtime.KeepAlive(s)

	sign := func(out *byte, size uint32, written *uint32) error {
		var dg *byte
		if len(digest) > 0 {
			dg = &digest[0]
		}
		r, _, _ := procNCryptSignHash.Call(uintptr(s.key), padding, uintptr(unsafe.Pointer(dg)), uintptr(len(digest)),
			uintptr(unsafe.Pointer(out)), uintptr(size), uintptr(unsafe.Pointer(written)), uintptr(flags))
		if r != 0 {
			return windows.Errno(r)
		}
		return nil
	}
	var size uint32
	if err := sign(nil, 0, &size); err != nil {
		return nil, signError(err)
	}
	sig := make([]byte, size)
	if err := sign(&sig[0], size, &size); err != nil {
		return nil, signError(err)
	}
	sig = sig[:size]

	if pub, ok := s.pub.(*ecdsa.PublicKey); ok {
		return ecdsaDER(sig, pub.Curve)
	}
	return sig, nil
}

func signError(err error) error {
	var errno windows.Errno
	if errors.As(err, &errno) && (uint32(errno) == statusNTESilentCtx || uint32(errno) == statusNTEUserCancel) {
		return errors.New("Windows needs a PIN or another prompt to use the certificate's private key, which an unattended agent cannot answer")
	}
	return fmt.Errorf("Windows could not sign with the certificate's private key: %w", err)
}

// ecdsaDER converts Windows' fixed-width r||s into the ASN.1 form crypto/tls expects.
func ecdsaDER(sig []byte, curve elliptic.Curve) ([]byte, error) {
	n := (curve.Params().BitSize + 7) / 8
	if len(sig) != 2*n {
		return nil, fmt.Errorf("unexpected ECDSA signature length %d", len(sig))
	}
	return asn1.Marshal(struct{ R, S *big.Int }{new(big.Int).SetBytes(sig[:n]), new(big.Int).SetBytes(sig[n:])})
}
