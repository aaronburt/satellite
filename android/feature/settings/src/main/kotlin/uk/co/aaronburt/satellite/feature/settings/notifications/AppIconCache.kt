package uk.co.aaronburt.satellite.feature.settings.notifications

import android.content.Context
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/** Launcher icons, drawn once at the size the picker shows them and kept for the life of the process. */
internal object AppIconCache {

    private const val CAPACITY = 128
    private val cache = LruCache<String, ImageBitmap>(CAPACITY)

    fun get(packageName: String): ImageBitmap? = cache.get(packageName)

    /**
     * Loads [packageName]'s icon as a square of [sizePx], or `null` if the app is gone.
     * Blocking: not for the main thread.
     */
    fun load(context: Context, packageName: String, sizePx: Int): ImageBitmap? = runCatching {
        context.packageManager.getApplicationIcon(packageName).toBitmap(sizePx, sizePx).asImageBitmap()
    }.getOrNull()?.also { cache.put(packageName, it) }
}
