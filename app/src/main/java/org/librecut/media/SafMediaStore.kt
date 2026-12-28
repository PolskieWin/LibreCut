package org.librecut.media

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class ImportedMedia(
    val uriString: String,
    val localPath: String,
    val displayName: String,
    val durationUs: Long,
    val width: Int,
    val height: Int,
    val hasAudio: Boolean,
)

object SafMediaStore {
    fun cacheDir(context: Context): File = File(context.filesDir, "media_cache").apply { mkdirs() }
    fun projectsDir(context: Context): File = File(context.filesDir, "projects").apply { mkdirs() }
    fun exportsTempDir(context: Context): File = File(context.cacheDir, "export_tmp").apply { mkdirs() }

    /**
     * Persists SAF read permission and copies the selected media into app-private cache
     * so the pure-Rust ISOBMFF parser can perform fast random-access zero-reencode slicing.
     */
    fun importMedia(context: Context, uri: Uri): ImportedMedia {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val name = resolveDisplayName(context, uri)
        val safeName = name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val ext = if (safeName.contains('.')) "" else ".mp4"
        val destFile = File(cacheDir(context), "${UUID.randomUUID().toString().take(8)}_${safeName}${ext}")

        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                }
                output.flush()
            }
        } ?: error("Unable to open selected media stream")

        val retriever = MediaMetadataRetriever()
        var durationMs = 0L
        var width = 1080
        var height = 1920
        var hasAudio = false
        try {
            retriever.setDataSource(destFile.absolutePath)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        } finally {
            runCatching { retriever.release() }
        }

        return ImportedMedia(
            uriString = uri.toString(),
            localPath = destFile.absolutePath,
            displayName = name,
            durationUs = (durationMs * 1000L).coerceAtLeast(100_000L),
            width = width.coerceAtLeast(2),
            height = height.coerceAtLeast(2),
            hasAudio = hasAudio,
        )
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    c.getString(idx)?.let { if (it.isNotBlank()) return it }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "clip.mp4"
    }
}
