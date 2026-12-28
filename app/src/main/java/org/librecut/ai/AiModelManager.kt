package org.librecut.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class AiModelId(
    val fileName: String,
    val displayName: String,
    val sizeLabel: String,
    val url: String,
    val sha256: String,
) {
    WHISPER_TINY(
        fileName = "ggml-tiny-q5_1.bin",
        displayName = "Whisper Tiny (Auto-Captions)",
        sizeLabel = "31 MB",
        url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin",
        sha256 = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7",
    ),
    MODNET_CUTOUT(
        fileName = "person_cutout_modnet.onnx",
        displayName = "MODNet (Person Cutout)",
        sizeLabel = "6.5 MB",
        url = "https://huggingface.co/Xenova/modnet/resolve/main/onnx/model_quantized.onnx",
        sha256 = "92e49898c3e05a6d7a944fc67a8cb87c4aad754ffb6ebd949528c7d1105fee3a",
    ),
}

/**
 * Manages optional, user-triggered, SHA-256 verified offline AI models in app-private storage.
 * Zero background uploads, zero telemetry, 100% local inference after download.
 */
object AiModelManager {
    fun modelsDir(context: Context): File = File(context.filesDir, "models").apply { mkdirs() }

    fun modelFile(context: Context, id: AiModelId): File = File(modelsDir(context), id.fileName)

    fun isInstalled(context: Context, id: AiModelId): Boolean {
        val f = modelFile(context, id)
        return f.exists() && f.length() > 1024L * 100L
    }

    fun deleteModel(context: Context, id: AiModelId) {
        val f = modelFile(context, id)
        if (f.exists()) runCatching { f.delete() }
    }

    suspend fun downloadAndVerify(
        context: Context,
        id: AiModelId,
        onProgress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dest = modelFile(context, id)
        val tmp = File(modelsDir(context), "${id.fileName}.tmp")
        var conn: HttpURLConnection? = null
        try {
            var currentUrl = id.url
            var redirects = 0
            while (redirects < 6) {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: error("Redirect missing location")
                    conn.disconnect()
                    currentUrl = loc
                    redirects++
                } else {
                    break
                }
            }
            val active = conn ?: error("Connection failed")
            if (active.responseCode !in 200..299) error("Download failed (HTTP ${active.responseCode})")

            val totalBytes = active.contentLengthLong.coerceAtLeast(1L)
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L

            active.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                        downloaded += n
                        onProgress((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f))
                    }
                    output.flush()
                }
            }

            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualSha.equals(id.sha256, ignoreCase = true)) {
                tmp.delete()
                error("SHA-256 verification failed for ${id.displayName}")
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            onProgress(1f)
            dest
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        } finally {
            conn?.disconnect()
        }
    }
}
