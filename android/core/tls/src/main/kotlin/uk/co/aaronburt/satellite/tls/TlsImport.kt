package uk.co.aaronburt.satellite.tls

import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateFactory
import java.security.cert.CertificateNotYetValidException
import java.security.cert.X509Certificate
import java.time.ZoneOffset
import java.util.Base64
import uk.co.aaronburt.satellite.model.ClientIdentity
import uk.co.aaronburt.satellite.model.SystemKeyRef

/** Why a certificate file could not be imported. */
enum class TlsImportError {
    /** The file is not a PKCS#12 archive (or is corrupt). */
    NOT_PKCS12,

    /** The password does not open the PKCS#12 archive. */
    WRONG_PASSWORD,

    /** The archive holds no private key, so it cannot authenticate the app. */
    NO_PRIVATE_KEY,

    /** The client certificate has expired or is not valid yet. */
    CERTIFICATE_EXPIRED,

    /** The file holds no readable X.509 certificate. */
    NOT_A_CERTIFICATE,

    /** The certificate is no longer in the system credential store, or this app may not use it. */
    SYSTEM_KEY_UNAVAILABLE
}

class TlsImportException(val error: TlsImportError, cause: Throwable? = null) : Exception(error.name, cause)

/** A validated CA bundle, normalised to PEM. */
data class CaBundle(val pem: String, val label: String)

/**
 * Validates user-supplied certificate files before they are stored, so a bad
 * file or wrong password is reported at import time and never at connect time.
 */
object TlsImport {

    /**
     * Opens [pkcs12] with [password] and returns a [ClientIdentity] describing
     * the first key entry. Checks that the certificate is currently valid.
     *
     * @param nowMillis clock override for tests.
     */
    fun parseIdentity(
        pkcs12: ByteArray,
        password: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<ClientIdentity> = runCatching {
        val store = loadStore(pkcs12, password)
        val chain = store.aliases().asSequence()
            .filter { store.isKeyEntry(it) }
            .firstNotNullOfOrNull { alias -> store.getCertificateChain(alias) }
            ?: throw TlsImportException(TlsImportError.NO_PRIVATE_KEY)

        val leaf = chain.first() as? X509Certificate
            ?: throw TlsImportException(TlsImportError.NO_PRIVATE_KEY)
        leaf.requireValid(nowMillis)
        ClientIdentity(pkcs12, password, "${leaf.commonName()} · expires ${leaf.expiryDate()}")
    }

    /**
     * Describes the system-store certificate [alias] as a [SystemKeyRef], checking
     * that this app can use its key and that the certificate is currently valid.
     * Looks the key up, so call it off the main thread.
     *
     * @param nowMillis clock override for tests.
     */
    fun describeSystemKey(
        alias: String,
        keys: SystemKeys,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<SystemKeyRef> = runCatching {
        val leaf = keys.certificateChain(alias)?.firstOrNull()
        if (leaf == null || keys.privateKey(alias) == null) {
            throw TlsImportException(TlsImportError.SYSTEM_KEY_UNAVAILABLE)
        }
        leaf.requireValid(nowMillis)
        SystemKeyRef(alias, "${leaf.commonName()} · expires ${leaf.expiryDate()}")
    }

    /**
     * Parses PEM or DER encoded CA certificate(s) and returns them as one PEM
     * bundle. Rejects input with no certificate.
     */
    fun parseCaBundle(bytes: ByteArray): Result<CaBundle> = runCatching {
        val certificates: List<Certificate> = try {
            CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(bytes)).toList()
        } catch (e: CertificateException) {
            throw TlsImportException(TlsImportError.NOT_A_CERTIFICATE, e)
        }
        val x509 = certificates.filterIsInstance<X509Certificate>()
        if (x509.isEmpty()) throw TlsImportException(TlsImportError.NOT_A_CERTIFICATE)

        val label = if (x509.size == 1) x509.single().commonName() else "${x509.size} certificates"
        CaBundle(pem = x509.joinToString("") { it.toPem() }, label = label)
    }

    /** Loads a PKCS#12 store, mapping failures to a [TlsImportException]. */
    internal fun loadStore(pkcs12: ByteArray, password: String): KeyStore {
        val store = KeyStore.getInstance("PKCS12")
        try {
            store.load(ByteArrayInputStream(pkcs12), password.toCharArray())
        } catch (e: IOException) {
            val reason = if (e.isPasswordProblem()) TlsImportError.WRONG_PASSWORD else TlsImportError.NOT_PKCS12
            throw TlsImportException(reason, e)
        } catch (e: java.security.GeneralSecurityException) {
            throw TlsImportException(TlsImportError.NOT_PKCS12, e)
        }
        return store
    }

    // A wrong password surfaces as an IOException caused by an
    // UnrecoverableKeyException (JDK) or a "wrong password" MAC failure (Android's
    // Bouncy Castle provider).
    private fun IOException.isPasswordProblem(): Boolean = generateSequence<Throwable>(this) { it.cause }.any {
        it is UnrecoverableKeyException || it.message?.contains("password", ignoreCase = true) == true
    }

    private fun X509Certificate.requireValid(nowMillis: Long) {
        try {
            checkValidity(java.util.Date(nowMillis))
        } catch (e: CertificateExpiredException) {
            throw TlsImportException(TlsImportError.CERTIFICATE_EXPIRED, e)
        } catch (e: CertificateNotYetValidException) {
            throw TlsImportException(TlsImportError.CERTIFICATE_EXPIRED, e)
        }
    }

    private fun X509Certificate.commonName(): String {
        val dn = subjectX500Principal.getName(javax.security.auth.x500.X500Principal.RFC2253)
        return dn.split(',').map { it.trim() }.firstOrNull { it.startsWith(COMMON_NAME_PREFIX, ignoreCase = true) }
            ?.substring(COMMON_NAME_PREFIX.length)?.takeIf { it.isNotBlank() } ?: dn
    }

    private fun X509Certificate.expiryDate(): String =
        notAfter.toInstant().atZone(ZoneOffset.UTC).toLocalDate().toString()

    private fun X509Certificate.toPem(): String {
        val body = Base64.getMimeEncoder(PEM_LINE_LENGTH, "\n".toByteArray()).encodeToString(encoded)
        return "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"
    }

    private const val PEM_LINE_LENGTH = 64
    private const val COMMON_NAME_PREFIX = "CN="
}
