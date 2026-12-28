package org.librecut.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Bounded 24 MB LRU cache reusing a single MediaMetadataRetriever per filmstrip request.
 */
object ThumbnailExtractor {
    private const val MAX_CACHE_BYTES = 24 * 1024 * 1024
    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    suspend fun getThumbnail(path: String, timeUs: Long, maxEdgePx: Int = 160): Bitmap? {
        if (path.isBlank() || !File(path).exists()) return null
        val bucketMs = (timeUs.coerceAtLeast(0L) / 250_000L) * 250L
        val key = "$path@$bucketMs@$maxEdgePx"
        cache.get(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            cache.get(key)?.let { return@withContext it }
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(path)
                val bmp = grabScaled(retriever, bucketMs * 1000L, maxEdgePx)
                if (bmp != null) cache.put(key, bmp)
                bmp
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    suspend fun getFilmstrip(path: String, startUs: Long, endUs: Long, count: Int): List<Bitmap> {
        if (count <= 0 || path.isBlank() || !File(path).exists()) return emptyList()
        return withContext(Dispatchers.IO) {
            val span = (endUs - startUs).coerceAtLeast(100_000L)
            val out = ArrayList<Bitmap>(count)
            var retriever: MediaMetadataRetriever? = null
            try {
                for (i in 0 until count) {
                    val frac = if (count == 1) 0f else i.toFloat() / (count - 1).toFloat()
                    val t = startUs + (span * frac).toLong()
                    val bucketMs = (t.coerceAtLeast(0L) / 250_000L) * 250L
                    val key = "$path@$bucketMs@128"
                    val cached = cache.get(key)
                    if (cached != null) {
                        out.add(cached)
                    } else {
                        if (retriever == null) {
                            retriever = MediaMetadataRetriever().apply { setDataSource(path) }
                        }
                        val bmp = grabScaled(retriever, bucketMs * 1000L, 128)
                        if (bmp != null) {
                            cache.put(key, bmp)
                            out.add(bmp)
                        }
                    }
                }
            } catch (_: Throwable) {
                // Return any frames already extracted.
            } finally {
                runCatching { retriever?.release() }
            }
            out
        }
    }

    private fun grabScaled(retriever: MediaMetadataRetriever, timeUs: Long, maxEdgePx: Int): Bitmap? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxEdgePx, maxEdgePx)
        } else {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }
    }
}
