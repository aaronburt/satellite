package uk.co.aaronburt.satellite.reporter

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.GeneralSecurityException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.withContext
import uk.co.aaronburt.satellite.common.coroutines.DispatchersProvider
import uk.co.aaronburt.satellite.model.TlsSettings
import uk.co.aaronburt.satellite.tls.SystemKeys
import uk.co.aaronburt.satellite.tls.TlsFactory
import uk.co.aaronburt.satellite.tls.TlsImportException

/** Outcome of one HTTP attempt. */
internal class PostResult(val code: Int?, val retryAfterMillis: Long = 0, val permanent: Boolean = false) {
    val ok get() = code != null && code in 200..299
    val retryable get() = !ok && !permanent && WebhookDeliveryPolicy.isRetryable(code)
}

/**
 * POSTs JSON with an optional bearer token. Over HTTPS it presents the client
 * certificate and trusts the extra CA from [TlsSettings], if any (mutual TLS).
 *
 * Exceptions are reduced to a retryable/permanent verdict: network trouble is
 * retryable, a malformed URL or unusable certificate never will be.
 */
internal class JsonPoster(
    private val dispatchers: DispatchersProvider,
    private val systemKeys: SystemKeys = SystemKeys.Unavailable
) {

    private var cachedTls: TlsSettings? = null
    private var cachedFactory: SSLSocketFactory? = null

    /** Building the socket factory parses the PKCS#12 file, so reuse it while the settings are unchanged. */
    @Synchronized
    private fun socketFactory(tls: TlsSettings): SSLSocketFactory? {
        if (tls != cachedTls) {
            cachedFactory = TlsFactory.sslSocketFactory(tls, systemKeys)
            cachedTls = tls
        }
        return cachedFactory
    }

    // Exceptions are deliberately reduced to a retryable/permanent verdict.
    @Suppress("SwallowedException", "ReturnCount")
    suspend fun post(url: String, body: String, bearerToken: String?, tls: TlsSettings = TlsSettings.NONE): PostResult =
        withContext(dispatchers.io) {
            val connection = try {
                URL(url).openConnection() as HttpURLConnection
            } catch (e: IOException) {
                return@withContext PostResult(code = null, permanent = true) // malformed URL
            } catch (e: IllegalArgumentException) {
                return@withContext PostResult(code = null, permanent = true)
            }
            try {
                if (connection is HttpsURLConnection) {
                    try {
                        socketFactory(tls)?.let { connection.sslSocketFactory = it }
                    } catch (e: TlsImportException) {
                        // The stored certificate no longer opens: retrying cannot help.
                        return@withContext PostResult(code = null, permanent = true)
                    } catch (e: GeneralSecurityException) {
                        return@withContext PostResult(code = null, permanent = true) // unusable certificate
                    } catch (e: IOException) {
                        return@withContext PostResult(code = null, permanent = true)
                    }
                }
                connection.apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = TIMEOUT_MILLIS
                    readTimeout = TIMEOUT_MILLIS
                    setRequestProperty("Content-Type", "application/json")
                    if (!bearerToken.isNullOrBlank()) {
                        setRequestProperty("Authorization", "Bearer $bearerToken")
                    }
                }
                connection.outputStream.use { it.write(body.toByteArray()) }
                val code = connection.responseCode
                PostResult(code, WebhookDeliveryPolicy.parseRetryAfterMillis(connection.getHeaderField("Retry-After")))
            } catch (e: IllegalArgumentException) {
                PostResult(code = null, permanent = true)
            } catch (e: IOException) {
                PostResult(code = null) // offline, timeout, reset: retryable
            } finally {
                connection.disconnect()
            }
        }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000
    }
}
