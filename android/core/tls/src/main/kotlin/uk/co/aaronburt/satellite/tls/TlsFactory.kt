package uk.co.aaronburt.satellite.tls

import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import uk.co.aaronburt.satellite.model.TlsSettings

/**
 * Builds the JSSE objects for a [TlsSettings]. Used by both the MQTT client and
 * the HTTP reporters so every connection applies the same mutual-TLS rules.
 */
object TlsFactory {

    /**
     * Key managers presenting the client certificate, or `null` when none is configured.
     * An imported file wins over a [TlsSettings.systemKey]; the app only ever saves one.
     *
     * A system certificate that has been removed, or whose access was revoked, fails
     * with a [TlsImportException] ([TlsImportError.SYSTEM_KEY_UNAVAILABLE]) rather than
     * connecting without it. This looks the key up, so call it off the main thread.
     */
    fun keyManagerFactory(settings: TlsSettings, systemKeys: SystemKeys = SystemKeys.Unavailable): KeyManagerFactory? {
        settings.identity?.let { identity ->
            val store = TlsImport.loadStore(identity.pkcs12, identity.password)
            return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(store, identity.password.toCharArray())
            }
        }
        val ref = settings.systemKey ?: return null
        if (systemKeys.privateKey(ref.alias) == null || systemKeys.certificateChain(ref.alias).isNullOrEmpty()) {
            throw TlsImportException(TlsImportError.SYSTEM_KEY_UNAVAILABLE)
        }
        return SystemKeyManagerFactory(SystemKeyManager(ref.alias, systemKeys))
    }

    /**
     * Trust managers that accept the platform's roots **plus** the custom CA(s),
     * or `null` when no custom CA is configured (use the platform default).
     */
    fun trustManagerFactory(settings: TlsSettings): TrustManagerFactory? {
        val pem = settings.caCertificatesPem ?: return null
        val custom = CertificateFactory.getInstance("X.509")
            .generateCertificates(ByteArrayInputStream(pem.toByteArray()))
            .filterIsInstance<X509Certificate>()

        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        var index = 0
        platformTrustManager().acceptedIssuers.forEach { trusted.setCertificateEntry("system-${index++}", it) }
        custom.forEachIndexed { i, cert -> trusted.setCertificateEntry("custom-$i", cert) }

        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
    }

    /**
     * A socket factory for `HttpsURLConnection`, or `null` when [settings] is
     * empty and the platform default should be used.
     */
    fun sslSocketFactory(settings: TlsSettings, systemKeys: SystemKeys = SystemKeys.Unavailable): SSLSocketFactory? {
        if (settings.isEmpty) return null
        val context = SSLContext.getInstance("TLS")
        context.init(
            keyManagerFactory(settings, systemKeys)?.keyManagers,
            trustManagerFactory(settings)?.trustManagers,
            null,
        )
        return context.socketFactory
    }

    /**
     * The same TLS setup for a client that wants the trust manager as well as the socket factory
     * (OkHttp does), or `null` when [settings] is empty and the platform default should be used.
     */
    fun clientSsl(settings: TlsSettings, systemKeys: SystemKeys = SystemKeys.Unavailable): ClientSsl? {
        if (settings.isEmpty) return null
        val trustManager = trustManagerFactory(settings)?.trustManagers?.filterIsInstance<X509TrustManager>()
            ?.firstOrNull() ?: platformTrustManager()
        val context = SSLContext.getInstance("TLS")
        context.init(keyManagerFactory(settings, systemKeys)?.keyManagers, arrayOf(trustManager), null)
        return ClientSsl(context.socketFactory, trustManager)
    }

    /** What a client needs to speak TLS with [TlsSettings]. */
    class ClientSsl(val socketFactory: SSLSocketFactory, val trustManager: X509TrustManager)

    private fun platformTrustManager(): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
            init(null as KeyStore?)
            trustManagers.filterIsInstance<X509TrustManager>().first()
        }
}
