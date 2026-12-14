package com.vietreader.tts.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Memory-bounded in-RAM cache for book cover thumbnails decoded off the Main thread.
 */
object CoverBitmapCache {
    private const val MAX_CACHED_COVERS = 48
    private val cache = LruCache<String, ImageBitmap>(MAX_CACHED_COVERS)

    fun getCached(path: String?): ImageBitmap? {
        if (path.isNullOrBlank()) return null
        return synchronized(cache) { cache.get(path) }
    }

    fun invalidate(path: String?) {
        if (path.isNullOrBlank()) return
        synchronized(cache) { cache.remove(path) }
    }

    suspend fun loadCover(
        path: String?,
        reqWidth: Int = 360,
        reqHeight: Int = 540
    ): ImageBitmap? {
        if (path.isNullOrBlank()) return null
        getCached(path)?.let { return it }

        return withContext(Dispatchers.IO) {
            getCached(path)?.let { return@withContext it }
            val file = File(path)
            if (!file.exists() || !file.isFile) return@withContext null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

            var sampleSize = 1
            while ((bounds.outWidth / (sampleSize * 2)) >= reqWidth &&
                (bounds.outHeight / (sampleSize * 2)) >= reqHeight
            ) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)?.asImageBitmap()
                ?: return@withContext null

            synchronized(cache) {
                cache.put(path, decoded)
            }
            decoded
        }
    }
}
