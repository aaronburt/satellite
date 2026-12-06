package uk.co.aaronburt.satellite.model

/**
 * Optional mutual-TLS material shared by every encrypted connection the app
 * makes (MQTT over TLS, HTTPS webhook, direct Home Assistant).
 *
 * @property identity client certificate and private key presented to the server.
 * @property caCertificatesPem extra trusted CA certificate(s), PEM encoded. These
 * are trusted in addition to the system roots, so a private CA or a self-signed
 * server certificate can be used without weakening anything else.
 * @property caLabel short description of [caCertificatesPem] for display.
 */
data class TlsSettings(
    val identity: ClientIdentity? = null,
    val caCertificatesPem: String? = null,
    val caLabel: String? = null
) {
    val isEmpty: Boolean get() = identity == null && caCertificatesPem == null

    companion object {
        val NONE = TlsSettings()
    }
}

/**
 * A client certificate and private key in PKCS#12 form.
 *
 * @property pkcs12 the `.p12` / `.pfx` file contents.
 * @property password password protecting [pkcs12] (may be empty).
 * @property label short description for display, e.g. subject and expiry date.
 */
class ClientIdentity(val pkcs12: ByteArray, val password: String, val label: String) {

    override fun equals(other: Any?): Boolean = other is ClientIdentity &&
        pkcs12.contentEquals(other.pkcs12) && password == other.password && label == other.label

    override fun hashCode(): Int = 31 * (31 * pkcs12.contentHashCode() + password.hashCode()) + label.hashCode()

    // Never print key material or the password.
    override fun toString(): String = "ClientIdentity(label=$label)"
}
