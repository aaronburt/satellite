package uk.co.aaronburt.satellite.tls

import java.security.PrivateKey
import java.security.cert.X509Certificate

/**
 * Access to client certificates installed in the system credential store.
 * Lookups can block on a system service, so call them off the main thread.
 */
interface SystemKeys {

    /** The private key for [alias], or `null` if it was removed or this app lost access to it. */
    fun privateKey(alias: String): PrivateKey?

    /** The certificate chain for [alias], leaf first, or `null` if it is not available. */
    fun certificateChain(alias: String): Array<X509Certificate>?

    /** Used where no system store is reachable (tests, JVM tools): every alias is missing. */
    object Unavailable : SystemKeys {
        override fun privateKey(alias: String): PrivateKey? = null

        override fun certificateChain(alias: String): Array<X509Certificate>? = null
    }
}
