package uk.co.aaronburt.satellite.testing

import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import uk.co.aaronburt.satellite.tls.SystemKeys

/**
 * An in-memory stand-in for the Android credential store. Aliases can be added
 * and removed, as the user can in system settings, and every lookup is recorded.
 */
class FakeSystemKeys : SystemKeys {

    private class Entry(val key: PrivateKey, val chain: Array<X509Certificate>)

    private val entries = mutableMapOf<String, Entry>()

    /** Number of key lookups so far. */
    var lookups = 0
        private set

    /** Installs the first key entry of a PKCS#12 file under [alias]. */
    fun install(alias: String, pkcs12: ByteArray, password: String): FakeSystemKeys = apply {
        val store = KeyStore.getInstance("PKCS12")
        store.load(ByteArrayInputStream(pkcs12), password.toCharArray())
        val name = store.aliases().toList().first { store.isKeyEntry(it) }
        val chain = store.getCertificateChain(name).map { it as X509Certificate }.toTypedArray()
        entries[alias] = Entry(store.getKey(name, password.toCharArray()) as PrivateKey, chain)
    }

    fun remove(alias: String) {
        entries.remove(alias)
    }

    override fun privateKey(alias: String): PrivateKey? {
        lookups++
        return entries[alias]?.key
    }

    override fun certificateChain(alias: String): Array<X509Certificate>? = entries[alias]?.chain
}
