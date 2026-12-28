package org.librecut.media

import android.content.ContentValues
import android.content.Context
import android.content.Intent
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
 * Real 3-tier LibreCut export engine:
 * 1) Pure Lossless: pure-Rust ISOBMFF stream copy (preserves rotation matrix, zero re-encode).
 * 2) Smart Cut: hardware transcodes ONLY partial edge GOPs, stream-copies interior GOPs via Rust,
 *    concatenates losslessly; falls back honestly to Tier 3 if container config differs.
 * 3) Full GPU Render: hardware MediaCodec decode -> EGL14 + GlesRenderer (applies grading, LUTs,
 *    effects, masks, chroma, transforms, resolution/FPS/bitrate/HEVC) -> MediaCodec Surface encode
 *    + remuxed audio -> MediaMuxer -> Movies/LibreCut.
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

        startFgs(context, 5, "Analyzing cuts")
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
                    onProgress(0.15f, "Lossless stream copy")
                    startFgs(context, 15, "Lossless stream copy")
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
                                val pct = 0.15f + 0.55f * (idx.toFloat() / mainClips.size)
                                onProgress(pct, "Slicing clip ${idx + 1}/${mainClips.size}")
                                startFgs(context, (pct * 100).toInt(), "Slicing clip ${idx + 1}/${mainClips.size}")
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
                            onProgress(0.82f, "Joining lossless clips")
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
                    onProgress(0.1f, "Smart Cut (${(plan.losslessCopyRatio * 100).toInt()}% copy)")
                    val segFiles = mutableListOf<String>()
                    var smartOk = true
                    try {
                        plan.segments.forEachIndexed { idx, seg ->
                            val frac = 0.1f + 0.7f * (idx.toFloat() / plan.segments.size)
                            val segOut = File(tmpDir, "seg_${System.nanoTime()}_$idx.mp4")
                            if (seg.kind == "stream_copy") {
                                onProgress(frac, "Copying GOP ${idx + 1}/${plan.segments.size}")
                                val stats = NativeCore.safeLosslessCut(
                                    seg.sourcePath,
                                    segOut.absolutePath,
                                    listOf(TimeRangeUs(seg.inUs, seg.outUs)),
                                    snapToKeyframe = true,
                                )
                                if (stats.error != null) {
                                    smartOk = false
                                    return@forEachIndexed
                                }
                            } else {
                                onProgress(frac, "Re-encoding edge GOP ${idx + 1}/${plan.segments.size}")
                                val srcClip = mainClips.firstOrNull { it.sourcePath == seg.sourcePath } ?: mainClips[0]
                                transcodeSingleClipGpu(
                                    context = context,
                                    clip = srcClip.copy(sourceInUs = seg.trimInUs, sourceOutUs = seg.trimOutUs),
                                    dstPath = segOut.absolutePath,
                                    options = options,
                                    aspectRatio = project.aspectRatio,
                                    fillFrame = project.background.mode == "fill",
                                )
                            }
                            segFiles.add(segOut.absolutePath)
                        }
                        if (smartOk && segFiles.isNotEmpty()) {
                            onProgress(0.85f, "Stitching Smart Cut output")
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
                        onProgress(0.15f, "Container differs — GPU rendering")
                        transcodeClipsGpu(context, project, mainClips, rawOut.absolutePath, options) { p ->
                            val frac = 0.15f + p * 0.75f
                            onProgress(frac, "GPU render ${(p * 100).toInt()}%")
                            startFgs(context, (frac * 100).toInt(), "GPU render ${(p * 100).toInt()}%")
                        }
                        effectiveStrategy = ExportStrategy.FULL_GPU_RENDER
                        effectiveRatio = 0f
                    }
                }

                else -> {
                    onProgress(0.1f, "GPU shader render")
                    transcodeClipsGpu(context, project, mainClips, rawOut.absolutePath, options) { p ->
                        val frac = 0.1f + p * 0.8f
                        onProgress(frac, "GPU render ${(p * 100).toInt()}%")
                        startFgs(context, (frac * 100).toInt(), "GPU render ${(p * 100).toInt()}%")
                    }
                    effectiveStrategy = ExportStrategy.FULL_GPU_RENDER
                    effectiveRatio = 0f
                }
            }

            if (!rawOut.exists() || rawOut.length() == 0L) {
                error("Export produced an empty file")
            }

            onProgress(0.94f, "Saving to Movies/LibreCut")
            val displayName = "${project.name.replace(Regex("[^a-zA-Z0-9_-]"), "_")}_${System.currentTimeMillis()}.mp4"
            val savedUri = publishToGallery(context, rawOut, displayName)
            val outBytes = rawOut.length()
            onProgress(1.0f, "Export complete")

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

    private fun transcodeSingleClipGpu(
        context: Context,
        clip: Clip,
        dstPath: String,
        options: ExportOptions,
        aspectRatio: AspectRatio,
        fillFrame: Boolean,
    ) {
        val dummy = Project(id = "tmp", name = "tmp", createdAtMs = 0L, updatedAtMs = 0L, aspectRatio = aspectRatio)
        transcodeClipsGpu(context, dummy, listOf(clip), dstPath, options.copy(resolutionShortEdge = minOf(options.resolutionShortEdge, 1080))) {}
    }

    /**
     * Hardware MediaCodec decode -> EGL14 + GlesRenderer -> MediaCodec Surface encode -> MediaMuxer.
     * Applies grading, LUTs, effects, masks, chroma key, transforms, target resolution, FPS, bitrate,
     * and HEVC/AVC codec selection, preserving source audio monotonically.
     */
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

        val encoder = MediaCodec.createEncoderByType(mime)
        encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = encoder.createInputSurface()
        encoder.start()

        val egl = OffscreenEglSurface(inputSurface)
        egl.makeCurrent()
        val renderer = GlesRenderer(context)
        val texId = renderer.init()
        val st = SurfaceTexture(texId)
        val decoderOutSurface = Surface(st)
        val texMatrix = FloatArray(16)

        val muxer = MediaMuxer(dstPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var videoTrackOut = -1
        var audioTrackOut = -1
        var muxerStarted = false
        var videoSamplesWritten = 0
        val encInfo = MediaCodec.BufferInfo()
        val audioBuf = ByteBuffer.allocateDirect(2 * 1024 * 1024)
        var timeOffsetUs = 0L

        fun drainEncoder(endOfStream: Boolean) {
            if (endOfStream) encoder.signalEndOfInputStream()
            while (true) {
                val outIdx = encoder.dequeueOutputBuffer(encInfo, if (endOfStream) 10_000 else 0)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) break
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            videoTrackOut = muxer.addTrack(encoder.outputFormat)
                            // Try adding audio format from first clip containing audio.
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

        try {
            var lastVideoPtsUs = -1L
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

                    val vMime = vFmt.getString(MediaFormat.KEY_MIME)!!
                    decoder = MediaCodec.createDecoderByType(vMime)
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
                                if (read < 0 || pts > clip.sourceOutUs + 250_000L) {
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
                            val keep = decInfo.size > 0 && pts >= clip.sourceInUs && pts <= clip.sourceOutUs
                            decoder.releaseOutputBuffer(outIdx, keep)
                            if (keep) {
                                runCatching { st.updateTexImage() }
                                st.getTransformMatrix(texMatrix)
                                val relUs = (pts - clip.sourceInUs)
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
                                )
                                egl.setPresentationTime(outPtsUs * 1000L)
                                egl.swapBuffers()

                                val clipFrac = (relUs.toFloat() / spanUs.toFloat()).coerceIn(0f, 1f)
                                onProgress((clipIdx + clipFrac) / clips.size.coerceAtLeast(1))
                            }
                            if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 || pts > clip.sourceOutUs) {
                                outDone = true
                            }
                        }
                    }

                    // Remux clip audio segment after muxer started.
                    if (muxerStarted && audioTrackOut >= 0 && !clip.audio.muted) {
                        copyAudioRange(clip.sourcePath, clip.sourceInUs, clip.sourceOutUs, timeOffsetUs, muxer, audioTrackOut, audioBuf)
                    }
                    timeOffsetUs += clip.durationUs
                } finally {
                    runCatching { decoder?.stop() }
                    runCatching { decoder?.release() }
                    extractor.release()
                }
            }

            drainEncoder(true)
            if (videoSamplesWritten == 0) error("No video frames were encoded")
        } finally {
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
            decoderOutSurface.release()
            st.release()
            renderer.release()
            egl.release()
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            inputSurface.release()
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
        muxer: MediaMuxer,
        dstTrack: Int,
        buf: ByteBuffer,
    ) {
        val ext = MediaExtractor()
        val info = MediaCodec.BufferInfo()
        try {
            ext.setDataSource(path)
            val aIdx = (0 until ext.trackCount).firstOrNull {
                (ext.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")
            } ?: return
            ext.selectTrack(aIdx)
            ext.seekTo(inUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var lastPts = -1L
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
            // Audio stream copy failure should not corrupt already-encoded video.
        } finally {
            ext.release()
        }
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

    private fun startFgs(context: Context, progress: Int, label: String) {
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
            EGL14.eglInitialize(display, version, 0, version, 1)
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, 0x0040,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0)
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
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
                EGL14.eglDestroySurface(display, eglSurface)
                EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
                display = EGL14.EGL_NO_DISPLAY
            }
        }
    }
}
