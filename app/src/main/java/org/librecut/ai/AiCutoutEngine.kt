package org.librecut.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer

/**
 * 100% local portrait matting engine backed by ONNX Runtime + quantized MODNet (256x256).
 * Generates soft grayscale alpha matte Bitmaps cached for live preview & export compositing.
 */
object AiCutoutEngine {
    private const val INPUT_SIZE = 256
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var loadedPath: String? = null

    private val matteCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    @Synchronized
    private fun ensureSession(context: Context): OrtSession? {
        if (!AiModelManager.isInstalled(context, AiModelId.MODNET_CUTOUT)) return null
        val path = AiModelManager.modelFile(context, AiModelId.MODNET_CUTOUT).absolutePath
        if (session != null && loadedPath == path) return session
        runCatching { session?.close() }
        return runCatching {
            val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
            val created = env.createSession(path, opts)
            session = created
            loadedPath = path
            created
        }.getOrNull()
    }

    suspend fun computeMatte(context: Context, cacheKey: String, sourceFrame: Bitmap): Bitmap? =
        withContext(Dispatchers.Default) {
            matteCache.get(cacheKey)?.let { return@withContext it }
            val sess = ensureSession(context) ?: return@withContext null

            val scaled = Bitmap.createScaledBitmap(sourceFrame, INPUT_SIZE, INPUT_SIZE, true)
            val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
            scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
            if (scaled !== sourceFrame) scaled.recycle()

            val plane = INPUT_SIZE * INPUT_SIZE
            val data = FloatArray(3 * plane)
            for (i in 0 until plane) {
                val p = pixels[i]
                data[i] = (((p shr 16) and 0xFF) / 127.5f) - 1f
                data[plane + i] = (((p shr 8) and 0xFF) / 127.5f) - 1f
                data[2 * plane + i] = ((p and 0xFF) / 127.5f) - 1f
            }

            val shape = longArrayOf(1L, 3L, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
            val inputName = sess.inputNames.firstOrNull() ?: "input"
            var tensor: OnnxTensor? = null
            var result: OrtSession.Result? = null
            try {
                tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
                result = sess.run(mapOf(inputName to tensor))
                val outVal = result[0].value
                val mattePixels = IntArray(plane)

                @Suppress("UNCHECKED_CAST")
                when (outVal) {
                    is Array<*> -> {
                        // Shape [1][1][H][W]
                        val batch = outVal[0] as Array<Array<FloatArray>>
                        val mask = batch[0]
                        for (y in 0 until INPUT_SIZE) {
                            val row = mask[y]
                            for (x in 0 until INPUT_SIZE) {
                                val a = (row[x].coerceIn(0f, 1f) * 255f).toInt()
                                mattePixels[y * INPUT_SIZE + x] = Color.rgb(a, a, a)
                            }
                        }
                    }
                    else -> return@withContext null
                }

                val matte = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
                matte.setPixels(mattePixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
                matteCache.put(cacheKey, matte)
                matte
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { result?.close() }
                runCatching { tensor?.close() }
            }
        }

    fun release() {
        runCatching { session?.close() }
        session = null
        loadedPath = null
        matteCache.evictAll()
    }
}
