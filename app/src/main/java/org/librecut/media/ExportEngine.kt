package org.librecut.media

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.view.Surface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.librecut.nativecore.AspectRatio
import org.librecut.nativecore.Clip
import org.librecut.nativecore.CutPlan
import org.librecut.nativecore.ExportOptions
import org.librecut.nativecore.ExportStrategy
import org.librecut.nativecore.NativeCore
import org.librecut.nativecore.Project
import org.librecut.nativecore.TimeRangeUs
import org.librecut.nativecore.TrackKind
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import kotlin.math.max

data class ExportResult(
    val uri: Uri,
    val displayName: String,
    val strategy: ExportStrategy,
    val losslessRatio: Float,
    val outputBytes: Long,
    val elapsedMs: Long,
)

/**
 * Hardened 3-tier LibreCut export engine fixing all v1.1.0 audit issues:
 * - Synchronized OnFrameAvailableListener on dedicated HandlerThread (no decoder->SurfaceTexture race)
 * - Bounded drainEncoder(true) retries + Surface-mode keep without dropping size==0 frames
 * - Global monotonic audio PTS + deferred audio muxing after muxerStarted
 * - Source-matched Smart Cut edge GOPs + early abort & temp cleanup before honest Tier 3 fallback
 * - Burns styled Text, Auto-Captions & Vector Badges onto video during GPU export via overlay.frag
 * - Throttled notification updates (<=4 Hz) after single startForegroundService call
 */
object ExportEngine {
    suspend fun exportProject(
        context: Context,
        project: Project,
        options: ExportOptions,
        onProgress: (Float, String) -> Unit,
    ): ExportResult = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val tmpDir = SafMediaStore.exportsTempDir(context)
        val rawOut = File(tmpDir, "librecut_${System.currentTimeMillis()}.mp4")
        val mainTrack = project.tracks.firstOrNull { it.kind == TrackKind.MAIN_VIDEO && !it.muted }
        val mainClips = mainTrack?.clips.orEmpty()
        require(mainClips.isNotEmpty()) { "Add at least one clip before exporting" }

        var lastNotifMs = 0L
        fun emitProgress(frac: Float, label: String) {
            onProgress(frac, label)
            val now = System.currentTimeMillis()
            if (now - lastNotifMs >= 250L || frac >= 0.99f) {
                lastNotifMs = now
                ExportForegroundService.updateProgressNotification(context, (frac * 100).toInt(), label)
            }
        }

        startFgsOnce(context, 5, "Analyzing cuts")
        try {
            val plan: CutPlan = if (options.preferLossless) {
                NativeCore.safePlanSmartCut(project)
            } else {
                CutPlan(strategy = ExportStrategy.FULL_GPU_RENDER)
            }

            var effectiveStrategy: ExportStrategy
            var effectiveRatio: Float

            when {
                plan.strategy == ExportStrategy.PURE_LOSSLESS && NativeCore.isLoaded -> {
                    emitProgress(0.15f, "Lossless stream copy")
                    val pieceFiles = mutableListOf<String>()
                    try {
                        if (mainClips.size == 1) {
                            val c = mainClips[0]
                            val stats = NativeCore.safeLosslessCut(
                                c.sourcePath,
                                rawOut.absolutePath,
                                listOf(TimeRangeUs(c.sourceInUs, c.sourceOutUs)),
                                snapToKeyframe = true,
                            )
                            if (stats.error != null) error(stats.error)
                        } else {
                            mainClips.forEachIndexed { idx, c ->
                                emitProgress(0.15f + 0.55f * (idx.toFloat() / mainClips.size), "Slicing clip ${idx + 1}/${mainClips.size}")
                                val p = File(tmpDir, "part_${System.nanoTime()}_$idx.mp4")
                                val stats = NativeCore.safeLosslessCut(
                                    c.sourcePath,
                                    p.absolutePath,
                                    listOf(TimeRangeUs(c.sourceInUs, c.sourceOutUs)),
                                    snapToKeyframe = true,
                                )
                                if (stats.error != null) error(stats.error)
                                pieceFiles.add(p.absolutePath)
                            }
                            emitProgress(0.82f, "Joining lossless clips")
                            val concatStats = NativeCore.safeLosslessConcat(pieceFiles, rawOut.absolutePath)
                            if (concatStats.error != null) error(concatStats.error)
                        }
                        effectiveStrategy = ExportStrategy.PURE_LOSSLESS
                        effectiveRatio = 1.0f
                    } finally {
                        pieceFiles.forEach { File(it).delete() }
                    }
                }

                plan.strategy == ExportStrategy.SMART_CUT && NativeCore.isLoaded && plan.segments.isNotEmpty() -> {
                    emitProgress(0.1f, "Smart Cut (${(plan.losslessCopyRatio * 100).toInt()}% copy)")
                    val segFiles = mutableListOf<String>()
                    var smartOk = true
                    try {
                        for ((idx, seg) in plan.segments.withIndex()) {
                            val frac = 0.1f + 0.7f * (idx.toFloat() / plan.segments.size)
                            val segOut = File(tmpDir, "seg_${System.nanoTime()}_$idx.mp4")
                            if (seg.kind == "stream_copy") {
                                emitProgress(frac, "Copying GOP ${idx + 1}/${plan.segments.size}")
                                val stats = NativeCore.safeLosslessCut(
                                    seg.sourcePath,
                                    segOut.absolutePath,
                                    listOf(TimeRangeUs(seg.inUs, seg.outUs)),
                                    snapToKeyframe = true,
                                )
                                if (stats.error != null) {
                                    smartOk = false
                                    break
                                }
                            } else {
                                emitProgress(frac, "Encoding edge GOP ${idx + 1}/${plan.segments.size}")
                                val srcClip = mainClips.firstOrNull { it.sourcePath == seg.sourcePath } ?: mainClips[0]
                                val dummy = project.copy(tracks = listOf(mainTrack!!.copy(clips = listOf(srcClip.copy(sourceInUs = seg.trimInUs, sourceOutUs = seg.trimOutUs)))))
                                transcodeClipsGpu(context, dummy, listOf(srcClip.copy(sourceInUs = seg.trimInUs, sourceOutUs = seg.trimOutUs)), segOut.absolutePath, options.copy(resolutionShortEdge = minOf(srcClip.sourceWidth, srcClip.sourceHeight))) {}
                            }
                            segFiles.add(segOut.absolutePath)
                        }
                        if (smartOk && segFiles.isNotEmpty()) {
                            emitProgress(0.85f, "Stitching Smart Cut output")
                            val joined = NativeCore.safeLosslessConcat(segFiles, rawOut.absolutePath)
                            smartOk = joined.error == null
                        }
                    } catch (_: Throwable) {
                        smartOk = false
                    } finally {
                        segFiles.forEach { File(it).delete() }
                    }

                    if (smartOk) {
                        effectiveStrategy = ExportStrategy.SMART_CUT
                        effectiveRatio = plan.losslessCopyRatio
                    } else {
                        rawOut.delete()
                        emitProgress(0.15f, "Container mismatch — GPU rendering")
                        transcodeClipsGpu(context, project, mainClips, rawOut.absolutePath, options) { p ->
                            emitProgress(0.15f + p * 0.75f, "GPU render ${(p * 100).toInt()}%")
                        }
                        effectiveStrategy = ExportStrategy.FULL_GPU_RENDER
                        effectiveRatio = 0f
                    }
                }

                else -> {
                    emitProgress(0.1f, "GPU shader render")
                    transcodeClipsGpu(context, project, mainClips, rawOut.absolutePath, options) { p ->
                        emitProgress(0.1f + p * 0.8f, "GPU render ${(p * 100).toInt()}%")
                    }
                    effectiveStrategy = ExportStrategy.FULL_GPU_RENDER
                    effectiveRatio = 0f
                }
            }

            if (!rawOut.exists() || rawOut.length() == 0L) error("Export produced an empty file")

            emitProgress(0.94f, "Saving to Movies/LibreCut")
            val displayName = "${project.name.replace(Regex("[^a-zA-Z0-9_-]"), "_")}_${System.currentTimeMillis()}.mp4"
            val savedUri = publishToGallery(context, rawOut, displayName)
            val outBytes = rawOut.length()
            emitProgress(1.0f, "Export complete")

            ExportResult(
                uri = savedUri,
                displayName = displayName,
                strategy = effectiveStrategy,
                losslessRatio = effectiveRatio,
                outputBytes = outBytes,
                elapsedMs = System.currentTimeMillis() - startedAt,
            )
        } finally {
            rawOut.delete()
            stopFgs(context)
        }
    }

    private fun targetDimensions(ratio: AspectRatio, shortEdge: Int): Pair<Int, Int> {
        fun even(v: Float): Int = ((v / 2f).toInt() * 2).coerceAtLeast(2)
        val s = shortEdge.coerceIn(480, 2160).toFloat()
        return when (ratio) {
            AspectRatio.PORTRAIT_9_16 -> even(s) to even(s * 16f / 9f)
            AspectRatio.LANDSCAPE_16_9 -> even(s * 16f / 9f) to even(s)
            AspectRatio.SQUARE_1_1 -> even(s) to even(s)
            AspectRatio.PORTRAIT_4_5 -> even(s) to even(s * 5f / 4f)
            AspectRatio.CLASSIC_4_3 -> even(s * 4f / 3f) to even(s)
            AspectRatio.CINEMA_21_9 -> even(s * 21f / 9f) to even(s)
        }
    }

    private fun transcodeClipsGpu(
        context: Context,
        project: Project,
        clips: List<Clip>,
        dstPath: String,
        options: ExportOptions,
        onProgress: (Float) -> Unit,
    ) {
        val (outW, outH) = targetDimensions(project.aspectRatio, options.resolutionShortEdge)
        val mime = if (options.useHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val encFormat = MediaFormat.createVideoFormat(mime, outW, outH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, options.bitrateMbps.coerceIn(2, 60) * 1_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, options.fps.coerceIn(24, 60))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val frameThread = HandlerThread("LibreCut-ExportFrame").apply { start() }
        val frameHandler = Handler(frameThread.looper)
        val frameLock = Object()
        var frameAvailable = false

        var encoder: MediaCodec? = null
        var inputSurface: Surface? = null
        var egl: OffscreenEglSurface? = null
        var renderer: GlesRenderer? = null
        var st: SurfaceTexture? = null
        var decoderOutSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var overlayBmp: Bitmap? = null
        var muxerStarted = false

        try {
            encoder = MediaCodec.createEncoderByType(mime)
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = encoder.createInputSurface()
            encoder.start()

            egl = OffscreenEglSurface(inputSurface)
            egl.makeCurrent()
            renderer = GlesRenderer(context)
            val texId = renderer.init()
            st = SurfaceTexture(texId).apply {
                setOnFrameAvailableListener({
                    synchronized(frameLock) {
                        frameAvailable = true
                        frameLock.notifyAll()
                    }
                }, frameHandler)
            }
            decoderOutSurface = Surface(st)
            muxer = MediaMuxer(dstPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val texMatrix = FloatArray(16)
            val encInfo = MediaCodec.BufferInfo()
            val audioBuf = ByteBuffer.allocateDirect(2 * 1024 * 1024)
            var videoTrackOut = -1
            var audioTrackOut = -1
            var videoSamplesWritten = 0
            var timeOffsetUs = 0L
            var lastVideoPtsUs = -1L
            val textClips = project.tracks.firstOrNull { it.kind == TrackKind.TEXT && !it.muted }?.clips.orEmpty()
            val stickerClips = project.tracks.firstOrNull { it.kind == TrackKind.STICKER && !it.muted }?.clips.orEmpty()
            val pendingAudioJobs = mutableListOf<Triple<String, Pair<Long, Long>, Long>>()

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) runCatching { encoder.signalEndOfInputStream() }
                var retries = 0
                while (retries < 120) {
                    val outIdx = encoder.dequeueOutputBuffer(encInfo, if (endOfStream) 10_000 else 0)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                            retries++
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                videoTrackOut = muxer.addTrack(encoder.outputFormat)
                                clips.firstOrNull()?.let { c ->
                                    findAudioFormat(c.sourcePath)?.let { afmt ->
                                        audioTrackOut = muxer.addTrack(afmt)
                                    }
                                }
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            retries = 0
                            val encoded = encoder.getOutputBuffer(outIdx)!!
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) encInfo.size = 0
                            if (encInfo.size > 0 && muxerStarted) {
                                encoded.position(encInfo.offset)
                                encoded.limit(encInfo.offset + encInfo.size)
                                muxer.writeSampleData(videoTrackOut, encoded, encInfo)
                                videoSamplesWritten++
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            if (textClips.isNotEmpty() || stickerClips.isNotEmpty()) {
                overlayBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            }
            val overlayCanvas = overlayBmp?.let { Canvas(it) }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)

            clips.forEachIndexed { clipIdx, clip ->
                val extractor = MediaExtractor()
                var decoder: MediaCodec? = null
                try {
                    extractor.setDataSource(clip.sourcePath)
                    var vIn = -1
                    var vFmt: MediaFormat? = null
                    for (t in 0 until extractor.trackCount) {
                        val f = extractor.getTrackFormat(t)
                        if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) {
                            vIn = t
                            vFmt = f
                            break
                        }
                    }
                    if (vIn < 0 || vFmt == null) return@forEachIndexed
                    extractor.selectTrack(vIn)
                    extractor.seekTo(clip.sourceInUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

                    decoder = MediaCodec.createDecoderByType(vFmt.getString(MediaFormat.KEY_MIME)!!)
                    decoder.configure(vFmt, decoderOutSurface, null, 0)
                    decoder.start()

                    val decInfo = MediaCodec.BufferInfo()
                    var inDone = false
                    var outDone = false
                    val spanUs = max(1L, clip.sourceOutUs - clip.sourceInUs)

                    while (!outDone) {
                        drainEncoder(false)
                        if (!inDone) {
                            val inIdx = decoder.dequeueInputBuffer(5000)
                            if (inIdx >= 0) {
                                val buf = decoder.getInputBuffer(inIdx)!!
                                val read = extractor.readSampleData(buf, 0)
                                val pts = extractor.sampleTime
                                if (read < 0 || pts > clip.sourceOutUs + 600_000L) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inDone = true
                                } else {
                                    decoder.queueInputBuffer(inIdx, 0, read, pts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                        val outIdx = decoder.dequeueOutputBuffer(decInfo, 5000)
                        if (outIdx >= 0) {
                            val pts = decInfo.presentationTimeUs
                            val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            val keep = !isEos && pts >= clip.sourceInUs && pts <= clip.sourceOutUs
                            if (keep) {
                                synchronized(frameLock) { frameAvailable = false }
                            }
                            decoder.releaseOutputBuffer(outIdx, keep)
                            if (keep) {
                                synchronized(frameLock) {
                                    if (!frameAvailable) frameLock.wait(500)
                                    frameAvailable = false
                                }
                                runCatching { st.updateTexImage() }
                                st.getTransformMatrix(texMatrix)
                                val relUs = pts - clip.sourceInUs
                                val speedAdjustedUs = (relUs.toDouble() / clip.speed.constantRate.coerceIn(0.1f, 100f)).toLong()
                                val outPtsUs = max(lastVideoPtsUs + 1L, timeOffsetUs + speedAdjustedUs)
                                lastVideoPtsUs = outPtsUs

                                renderer.drawClip(
                                    texMatrix = texMatrix,
                                    clip = clip,
                                    timeSec = outPtsUs / 1_000_000f,
                                    viewportW = outW,
                                    viewportH = outH,
                                    videoW = clip.sourceWidth,
                                    videoH = clip.sourceHeight,
                                    fillFrame = project.background.mode == "fill",
                                    clearFirst = true,
                                    sourceTextureId = texId,
                                )

                                // Burn active styled Text / Auto-Captions / Vector Badges onto frame
                                if (overlayBmp != null && overlayCanvas != null) {
                                    val activeT = textClips.filter { outPtsUs in it.timelineStartUs..it.timelineEndUs }
                                    val activeS = stickerClips.filter { outPtsUs in it.timelineStartUs..it.timelineEndUs }
                                    if (activeT.isNotEmpty() || activeS.isNotEmpty()) {
                                        overlayBmp.eraseColor(Color.TRANSPARENT)
                                        activeT.forEachIndexed { ti, tc ->
                                            val cfg = tc.text ?: return@forEachIndexed
                                            textPaint.color = cfg.colorArgb.toInt()
                                            textPaint.textSize = cfg.sizeSp * (outW / 360f)
                                            val y = outH * 0.84f - ti * (textPaint.textSize * 1.45f)
                                            val tw = textPaint.measureText(cfg.text)
                                            if (cfg.backgroundArgb != 0L) {
                                                bgPaint.color = cfg.backgroundArgb.toInt()
                                                overlayCanvas.drawRoundRect(
                                                    RectF(outW / 2f - tw / 2f - 24f, y - textPaint.textSize, outW / 2f + tw / 2f + 24f, y + textPaint.textSize * 0.35f),
                                                    18f, 18f, bgPaint,
                                                )
                                            }
                                            overlayCanvas.drawText(cfg.text, outW / 2f, y, textPaint)
                                        }
                                        activeS.forEachIndexed { si, sc ->
                                            val badge = sc.sticker ?: return@forEachIndexed
                                            textPaint.color = Color.WHITE
                                            textPaint.textSize = 14f * (outW / 360f)
                                            bgPaint.color = Color.argb(210, 40, 32, 22)
                                            val bx = outW - 90f * (outW / 360f)
                                            val by = 64f * (outW / 360f) + si * 48f
                                            overlayCanvas.drawRoundRect(RectF(bx - 52f, by - 30f, bx + 52f, by + 16f), 14f, 14f, bgPaint)
                                            overlayCanvas.drawText(badge.label, bx, by, textPaint)
                                        }
                                        renderer.drawOverlayBitmap(overlayBmp, outW, outH)
                                    }
                                }

                                egl.setPresentationTime(outPtsUs * 1000L)
                                egl.swapBuffers()

                                val clipFrac = (relUs.toFloat() / spanUs.toFloat()).coerceIn(0f, 1f)
                                onProgress((clipIdx + clipFrac) / clips.size.coerceAtLeast(1))
                            }
                            if (isEos || pts > clip.sourceOutUs) outDone = true
                        }
                    }

                    if (!clip.audio.muted && kotlin.math.abs(clip.speed.constantRate - 1f) < 0.05f) {
                        pendingAudioJobs.add(Triple(clip.sourcePath, clip.sourceInUs to clip.sourceOutUs, timeOffsetUs))
                    }
                    timeOffsetUs += clip.durationUs
                } finally {
                    runCatching { decoder?.stop() }
                    runCatching { decoder?.release() }
                    extractor.release()
                }
            }

            drainEncoder(true)

            // Deferred audio copy with global monotonic PTS after muxerStarted is guaranteed.
            if (muxerStarted && audioTrackOut >= 0) {
                var globalLastAudioPts = -1L
                for ((path, range, offsetUs) in pendingAudioJobs) {
                    globalLastAudioPts = copyAudioRange(path, range.first, range.second, offsetUs, globalLastAudioPts, muxer, audioTrackOut, audioBuf)
                }
            }
            if (videoSamplesWritten == 0) error("No video frames were encoded")
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            overlayBmp?.recycle()
            decoderOutSurface?.release()
            st?.release()
            renderer?.release()
            egl?.release()
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            inputSurface?.release()
            frameThread.quitSafely()
        }
    }

    private fun findAudioFormat(path: String): MediaFormat? {
        val ext = MediaExtractor()
        return try {
            ext.setDataSource(path)
            (0 until ext.trackCount).firstNotNullOfOrNull { i ->
                val f = ext.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) f else null
            }
        } catch (_: Throwable) {
            null
        } finally {
            ext.release()
        }
    }

    private fun copyAudioRange(
        path: String,
        inUs: Long,
        outUs: Long,
        timeOffsetUs: Long,
        initialLastPts: Long,
        muxer: MediaMuxer,
        dstTrack: Int,
        buf: ByteBuffer,
    ): Long {
        var lastPts = initialLastPts
        val ext = MediaExtractor()
        val info = MediaCodec.BufferInfo()
        try {
            ext.setDataSource(path)
            val aIdx = (0 until ext.trackCount).firstOrNull {
                (ext.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")
            } ?: return lastPts
            ext.selectTrack(aIdx)
            ext.seekTo(inUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            while (true) {
                buf.clear()
                val n = ext.readSampleData(buf, 0)
                if (n < 0) break
                val pts = ext.sampleTime
                if (pts > outUs) break
                if (pts >= inUs) {
                    val outPts = max(lastPts + 1L, timeOffsetUs + (pts - inUs))
                    lastPts = outPts
                    info.offset = 0
                    info.size = n
                    info.presentationTimeUs = outPts
                    info.flags = 0
                    muxer.writeSampleData(dstTrack, buf, info)
                }
                ext.advance()
            }
        } catch (_: Throwable) {
        } finally {
            ext.release()
        }
        return lastPts
    }

    private fun publishToGallery(context: Context, srcFile: File, displayName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/LibreCut")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create MediaStore export entry")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(srcFile).use { input ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            } ?: error("Failed writing exported MP4")
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    private fun startFgsOnce(context: Context, progress: Int, label: String) {
        runCatching {
            val intent = Intent(context, ExportForegroundService::class.java).apply {
                putExtra(ExportForegroundService.EXTRA_PROGRESS, progress)
                putExtra(ExportForegroundService.EXTRA_LABEL, label)
            }
            context.startForegroundService(intent)
        }
    }

    private fun stopFgs(context: Context) {
        runCatching {
            val intent = Intent(context, ExportForegroundService::class.java).apply {
                action = ExportForegroundService.ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private class OffscreenEglSurface(surface: Surface) {
        private var display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private var context: EGLContext
        private var eglSurface: EGLSurface

        init {
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL init failed" }
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            val attribsRecordable = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, 0x3142, 1, EGL14.EGL_NONE,
            )
            if (!EGL14.eglChooseConfig(display, attribsRecordable, 0, configs, 0, 1, num, 0) || num[0] == 0 || configs[0] == null) {
                val fallback = intArrayOf(
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, 0x0040, EGL14.EGL_NONE,
                )
                check(EGL14.eglChooseConfig(display, fallback, 0, configs, 0, 1, num, 0) && num[0] > 0 && configs[0] != null) {
                    "No EGL config found"
                }
            }
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            check(context !== EGL14.EGL_NO_CONTEXT) { "EGL context creation failed" }
            eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(eglSurface !== EGL14.EGL_NO_SURFACE) { "EGL window surface creation failed" }
        }

        fun makeCurrent() {
            EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)
        }

        fun setPresentationTime(nsecs: Long) {
            EGLExt.eglPresentationTimeANDROID(display, eglSurface, nsecs)
        }

        fun swapBuffers() {
            EGL14.eglSwapBuffers(display, eglSurface)
        }

        fun release() {
            if (display !== EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface !== EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                if (context !== EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
                display = EGL14.EGL_NO_DISPLAY
            }
        }
    }
}
