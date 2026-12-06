package uk.co.aaronburt.satellite.tls

import android.content.Context
import android.security.KeyChain
import android.security.KeyChainException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton

/** [SystemKeys] backed by Android's [KeyChain]. */
@Singleton
class KeyChainSystemKeys @Inject constructor(@ApplicationContext private val context: Context) : SystemKeys {

    // KeyChain throws when the alias is gone or this app was never granted it; both mean "not available".
    @Suppress("SwallowedException")
    override fun privateKey(alias: String): PrivateKey? = try {
        KeyChain.getPrivateKey(context, alias)
    } catch (e: KeyChainException) {
        null
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    } catch (e: IllegalStateException) {
        null // called on the main thread
    }

    @Suppress("SwallowedException")
    override fun certificateChain(alias: String): Array<X509Certificate>? = try {
        KeyChain.getCertificateChain(context, alias)
    } catch (e: KeyChainException) {
        null
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    } catch (e: IllegalStateException) {
        null
    }
}
