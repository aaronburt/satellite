package uk.co.aaronburt.satellite.tls

import java.net.Socket
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Provider
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.KeyManagerFactorySpi
import javax.net.ssl.ManagerFactoryParameters
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/**
 * Presents one client certificate from the system credential store. The key is
 * looked up at handshake time, so a certificate that was removed or whose access
 * was revoked simply stops being offered instead of keeping a stale copy alive.
 */
internal class SystemKeyManager(private val alias: String, private val keys: SystemKeys) : X509ExtendedKeyManager() {

    override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? =
        usableAlias(listOfNotNull(keyType))?.let { arrayOf(it) }

    override fun chooseClientAlias(
        keyTypes: Array<out String>?,
        issuers: Array<out java.security.Principal>?,
        socket: Socket?
    ): String? = usableAlias(keyTypes?.toList().orEmpty())

    override fun chooseEngineClientAlias(
        keyTypes: Array<out String>?,
        issuers: Array<out java.security.Principal>?,
        engine: SSLEngine?
    ): String? = usableAlias(keyTypes?.toList().orEmpty())

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        if (alias == this.alias) keys.certificateChain(alias) else null

    override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == this.alias) keys.privateKey(alias) else null

    override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? = null

    override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: Socket?) =
        null

    /** [alias] if its key is still available and suits one of the key types the server accepts. */
    private fun usableAlias(keyTypes: List<String>): String? {
        val key = keys.privateKey(alias) ?: return null
        if (keys.certificateChain(alias).isNullOrEmpty()) return null
        return alias.takeIf { keyTypes.isEmpty() || keyTypes.any { it.equals(key.algorithm, ignoreCase = true) } }
    }
}

/** A [KeyManagerFactory] wrapper, for APIs (such as the MQTT client's) that insist on one. */
internal class SystemKeyManagerFactory(manager: KeyManager) :
    KeyManagerFactory(Spi(manager), PROVIDER, "SatelliteSystemKeys") {

    private class Spi(private val manager: KeyManager) : KeyManagerFactorySpi() {
        override fun engineInit(keyStore: KeyStore?, password: CharArray?) = Unit

        override fun engineInit(spec: ManagerFactoryParameters?) = Unit

        override fun engineGetKeyManagers(): Array<KeyManager> = arrayOf(manager)
    }

    private companion object {
        @Suppress("DEPRECATION") // the replacement constructor does not exist on Android
        val PROVIDER: Provider = object : Provider(
            "SatelliteSystemKeys",
            1.0,
            "Client certificates from the system store"
        ) {}
    }
}
