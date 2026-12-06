package uk.co.aaronburt.satellite.feature.settings

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Certificate files are a few kilobytes; anything near this size is not one. */
internal const val MAX_CERTIFICATE_FILE_BYTES = 1 shl 20

/** Reads a file picked with the system file picker, or `null` if it is unreadable or implausibly large. */
internal suspend fun readCertificateFile(context: Context, uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_CERTIFICATE_FILE_BYTES) return@use null
            }
            out.toByteArray()
        }
    }.getOrNull()
}

private const val BUFFER_BYTES = 8 * 1024
