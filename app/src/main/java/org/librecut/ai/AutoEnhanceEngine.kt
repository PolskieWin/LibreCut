package org.librecut.ai

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.librecut.media.ThumbnailExtractor
import org.librecut.nativecore.ColorGrading

/**
 * Zero-download local histogram analyzer that produces balanced one-tap Auto Color Enhance grading.
 */
object AutoEnhanceEngine {
    suspend fun analyzeClip(sourcePath: String, sampleTimeUs: Long): ColorGrading =
        withContext(Dispatchers.Default) {
            val bmp = ThumbnailExtractor.getThumbnail(sourcePath, sampleTimeUs, maxEdgePx = 128)
                ?: return@withContext ColorGrading()
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)

            var sumLuma = 0.0
            var sumR = 0.0
            var sumB = 0.0
            var lowCount = 0
            var highCount = 0
            val total = px.size.coerceAtLeast(1)

            for (c in px) {
                val r = ((c shr 16) and 0xFF) / 255.0
                val g = ((c shr 8) and 0xFF) / 255.0
                val b = (c and 0xFF) / 255.0
                val y = 0.2126 * r + 0.7152 * g + 0.0722 * b
                sumLuma += y
                sumR += r
                sumB += b
                if (y < 0.22) lowCount++
                if (y > 0.78) highCount++
            }

            val avgY = (sumLuma / total).toFloat()
            val exposure = ((0.48f - avgY) * 0.9f).coerceIn(-0.45f, 0.45f)
            val shadows = if (lowCount.toFloat() / total > 0.35f) 0.28f else 0.08f
            val highlights = if (highCount.toFloat() / total > 0.20f) -0.22f else 0f
            val contrast = if ((lowCount + highCount).toFloat() / total < 0.15f) 0.18f else 0.08f
            val avgR = (sumR / total).toFloat()
            val avgB = (sumB / total).toFloat()
            val temperature = ((avgB - avgR) * 0.45f).coerceIn(-0.25f, 0.25f)

            ColorGrading(
                exposure = exposure,
                contrast = contrast,
                saturation = 0.12f,
                sharpen = 0.15f,
                highlights = highlights,
                shadows = shadows,
                temperature = temperature,
            )
        }
}
