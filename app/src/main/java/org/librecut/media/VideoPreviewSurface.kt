package org.librecut.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.librecut.nativecore.CanvasBackground
import org.librecut.nativecore.Clip
import org.librecut.nativecore.TransitionType
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Thread-safe hardware video preview & dual-layer live compositor.
 * Fixes from v1.1.0 audit:
 * - Synchronized detachTextureView() with CountDownLatch(1) (no native ANativeWindow crash)
 * - Initializes texMatrix to identity + tracks hasValidFrame (no green uninitialized frame)
 * - Tears down players on attachTextureView() (no black screen after background/lock)
 * - Coalesces rapid scrubbing seeks (seekInFlight + pendingSeekMs)
 * - Caches speed/volume/clipId (no 60Hz PlaybackParams storms)
 * - Secondary MediaPlayer renders live Overlay/PiP video and dual-input transitions
 */
class VideoPreviewController(private val context: Context) {
    private val glThread = HandlerThread("LibreCut-PreviewGL").apply { start() }
    private val glHandler = Handler(glThread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var renderer: GlesRenderer? = null

    private var mainST: SurfaceTexture? = null
    private var mainSurface: Surface? = null
    private val mainMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private var mainFrameReady = false
    private var mainHasFrame = false

    private var secondST: SurfaceTexture? = null
    private var secondSurface: Surface? = null
    private val secondMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private var secondFrameReady = false
    private var secondHasFrame = false

    private var viewW = 1
    private var viewH = 1
    private var currentClip: Clip? = null
    private var currentOverlayClip: Clip? = null
    private var currentBackground: CanvasBackground = CanvasBackground()
    private var currentPlaying = false
    private var currentTimeUs = 0L
    private var currentMatte: Bitmap? = null

    private var mainPlayer: MediaPlayer? = null
    private var mainPrepared = false
    private var mainPath: String? = null
    private var mainClipId: String? = null
    private var mainAppliedSpeed = -1f
    private var mainAppliedVol = -1f
    private var mainSeekInFlight = false
    private var mainPendingSeekMs = -1L

    private var secondPlayer: MediaPlayer? = null
    private var secondPrepared = false
    private var secondPath: String? = null

    private var extraAudioPlayer: MediaPlayer? = null
    private var extraAudioPrepared = false
    private var extraAudioPath: String? = null

    @Volatile
    private var released = false

    fun attachTextureView(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        glHandler.post {
            if (released) return@post
            viewW = width.coerceAtLeast(1)
            viewH = height.coerceAtLeast(1)
            teardownPlayers()
            teardownEgl()
            initEgl(surfaceTexture)
            currentClip?.let { loadMainIfNeeded(it) }
            drawCurrentFrame()
        }
    }

    fun resize(width: Int, height: Int) {
        glHandler.post {
            viewW = width.coerceAtLeast(1)
            viewH = height.coerceAtLeast(1)
            drawCurrentFrame()
        }
    }

    fun detachTextureView() {
        if (released) return
        val latch = CountDownLatch(1)
        val posted = glHandler.post {
            try {
                teardownPlayers()
                teardownEgl()
            } finally {
                latch.countDown()
            }
        }
        if (posted) {
            runCatching { latch.await(500, TimeUnit.MILLISECONDS) }
        }
    }

    fun updateState(
        videoClip: Clip?,
        overlayClip: Clip?,
        extraAudioClip: Clip?,
        cutoutMatte: Bitmap?,
        background: CanvasBackground,
        playheadUs: Long,
        isPlaying: Boolean,
        videoTrackMuted: Boolean,
        audioTrackMuted: Boolean,
    ) {
        glHandler.post {
            if (released) return@post
            val prevClipId = currentClip?.id
            currentClip = videoClip
            currentOverlayClip = overlayClip
            currentBackground = background
            currentPlaying = isPlaying
            currentTimeUs = playheadUs
            currentMatte = cutoutMatte

            if (videoClip != null && videoClip.sourcePath.isNotBlank() && File(videoClip.sourcePath).exists()) {
                val clipChanged = prevClipId != videoClip.id || mainPath != videoClip.sourcePath
                loadMainIfNeeded(videoClip)
                val targetMs = computeSourceTimeMs(videoClip, playheadUs)
                syncMainPlayer(videoClip, targetMs, clipChanged, isPlaying, videoTrackMuted)
            } else if (prevClipId != null) {
                releaseMainPlayer()
            }

            // Secondary layer renders Overlay/PiP video
            if (overlayClip != null && overlayClip.sourcePath.isNotBlank() && File(overlayClip.sourcePath).exists()) {
                syncSecondPlayer(overlayClip, computeSourceTimeMs(overlayClip, playheadUs), isPlaying)
            } else if (secondPlayer != null) {
                releaseSecondPlayer()
            }

            syncExtraAudio(extraAudioClip, playheadUs, isPlaying, audioTrackMuted)
            drawCurrentFrame()
        }
    }

    private fun syncMainPlayer(clip: Clip, targetMs: Long, clipChanged: Boolean, isPlaying: Boolean, trackMuted: Boolean) {
        val mp = mainPlayer ?: return
        if (!mainPrepared) return

        val vol = if (trackMuted || clip.audio.muted) 0f else clip.audio.volume.coerceIn(0f, 1f)
        if (abs(vol - mainAppliedVol) > 0.01f) {
            mainAppliedVol = vol
            runCatching { mp.setVolume(vol, vol) }
        }

        val stepMode = clip.reversed || clip.isFreezeFrame
        if (isPlaying && !stepMode) {
            val spd = clip.speed.constantRate.coerceIn(0.25f, 4.0f)
            if (abs(spd - mainAppliedSpeed) > 0.02f) {
                mainAppliedSpeed = spd
                runCatching { mp.playbackParams = PlaybackParams().setSpeed(spd) }
            }
            if (!mp.isPlaying) {
                requestMainSeek(targetMs)
                runCatching { mp.start() }
            } else if (clipChanged || abs(mp.currentPosition - targetMs) > 550) {
                requestMainSeek(targetMs)
            }
        } else {
            if (mp.isPlaying) runCatching { mp.pause() }
            requestMainSeek(targetMs)
        }
    }

    private fun requestMainSeek(targetMs: Long) {
        val mp = mainPlayer ?: return
        if (!mainPrepared) return
        if (mainSeekInFlight) {
            mainPendingSeekMs = targetMs
            return
        }
        mainSeekInFlight = true
        mainPendingSeekMs = -1L
        runCatching { mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
            .onFailure { mainSeekInFlight = false }
    }

    private fun computeSourceTimeMs(clip: Clip, playheadUs: Long): Long {
        val localUs = (playheadUs - clip.timelineStartUs).coerceIn(0L, clip.durationUs)
        val srcOff = if (clip.isFreezeFrame) 0L else (localUs * clip.speed.constantRate.coerceIn(0.1f, 100f)).toLong()
        val srcUs = if (clip.reversed && !clip.isFreezeFrame) {
            (clip.sourceOutUs - srcOff).coerceIn(clip.sourceInUs, clip.sourceOutUs)
        } else {
            (clip.sourceInUs + srcOff).coerceIn(clip.sourceInUs, clip.sourceOutUs)
        }
        return (srcUs / 1000L).coerceAtLeast(0L)
    }

    private fun initEgl(displayTexture: SurfaceTexture) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x0040,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0)
        val cfg = configs[0] ?: return

        eglContext = EGL14.eglCreateContext(eglDisplay, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, cfg, displayTexture, intArrayOf(EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        renderer = GlesRenderer(context)
        val mainTex = renderer!!.init()
        mainST = SurfaceTexture(mainTex).apply {
            setOnFrameAvailableListener({
                mainFrameReady = true
                drawCurrentFrame()
            }, glHandler)
        }
        mainSurface = Surface(mainST)

        secondST = SurfaceTexture(renderer!!.secondTexId).apply {
            setOnFrameAvailableListener({
                secondFrameReady = true
                drawCurrentFrame()
            }, glHandler)
        }
        secondSurface = Surface(secondST)
    }

    private fun loadMainIfNeeded(clip: Clip) {
        if (mainPath == clip.sourcePath && mainPlayer != null) {
            mainClipId = clip.id
            return
        }
        if (mainSurface == null) return
        releaseMainPlayer()
        mainPath = clip.sourcePath
        mainClipId = clip.id
        mainPrepared = false

        runCatching {
            val mp = MediaPlayer()
            mp.setDataSource(clip.sourcePath)
            mp.setSurface(mainSurface)
            mp.setOnPreparedListener { ready ->
                glHandler.post {
                    if (released || mainPlayer !== ready) return@post
                    mainPrepared = true
                    val targetMs = computeSourceTimeMs(currentClip ?: clip, currentTimeUs)
                    requestMainSeek(targetMs)
                    if (currentPlaying && currentClip?.reversed != true && currentClip?.isFreezeFrame != true) {
                        runCatching { ready.start() }
                    }
                    drawCurrentFrame()
                }
            }
            mp.setOnSeekCompleteListener {
                glHandler.post {
                    mainSeekInFlight = false
                    if (mainPendingSeekMs >= 0L) {
                        val next = mainPendingSeekMs
                        mainPendingSeekMs = -1L
                        requestMainSeek(next)
                    }
                    drawCurrentFrame()
                }
            }
            mp.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "Main MediaPlayer error what=$what extra=$extra")
                mainSeekInFlight = false
                true
            }
            mp.prepareAsync()
            mainPlayer = mp
        }
    }

    private fun syncSecondPlayer(clip: Clip, targetMs: Long, isPlaying: Boolean) {
        if (secondSurface == null) return
        if (secondPath != clip.sourcePath || secondPlayer == null) {
            releaseSecondPlayer()
            secondPath = clip.sourcePath
            secondPrepared = false
            runCatching {
                val mp = MediaPlayer()
                mp.setDataSource(clip.sourcePath)
                mp.setSurface(secondSurface)
                mp.setVolume(0f, 0f)
                mp.setOnPreparedListener { ready ->
                    glHandler.post {
                        if (released || secondPlayer !== ready) return@post
                        secondPrepared = true
                        runCatching { ready.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
                        if (currentPlaying) runCatching { ready.start() }
                    }
                }
                mp.setOnErrorListener { _, _, _ -> true }
                mp.prepareAsync()
                secondPlayer = mp
            }
            return
        }
        val mp = secondPlayer ?: return
        if (!secondPrepared) return
        if (isPlaying) {
            if (!mp.isPlaying) {
                runCatching { mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
                runCatching { mp.start() }
            }
        } else {
            if (mp.isPlaying) runCatching { mp.pause() }
            if (abs(mp.currentPosition - targetMs) > 80) runCatching { mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
        }
    }

    private fun syncExtraAudio(audioClip: Clip?, playheadUs: Long, isPlaying: Boolean, muted: Boolean) {
        if (audioClip == null || muted || audioClip.audio.muted || audioClip.sourcePath.isBlank() || !File(audioClip.sourcePath).exists()) {
            releaseExtraAudio()
            return
        }
        if (extraAudioPath != audioClip.sourcePath || extraAudioPlayer == null) {
            releaseExtraAudio()
            extraAudioPath = audioClip.sourcePath
            extraAudioPrepared = false
            runCatching {
                val mp = MediaPlayer()
                mp.setDataSource(audioClip.sourcePath)
                mp.setOnPreparedListener { ready ->
                    glHandler.post {
                        if (released || extraAudioPlayer !== ready) return@post
                        extraAudioPrepared = true
                        if (currentPlaying) runCatching { ready.start() }
                    }
                }
                mp.setOnErrorListener { _, _, _ -> true }
                mp.prepareAsync()
                extraAudioPlayer = mp
            }
        }
        val mp = extraAudioPlayer ?: return
        if (!extraAudioPrepared) return
        val vol = audioClip.audio.volume.coerceIn(0f, 1f)
        runCatching { mp.setVolume(vol, vol) }
        val targetMs = computeSourceTimeMs(audioClip, playheadUs)
        if (isPlaying) {
            if (!mp.isPlaying || abs(mp.currentPosition - targetMs) > 550) {
                runCatching { mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
                runCatching { mp.start() }
            }
        } else if (mp.isPlaying) {
            runCatching { mp.pause() }
        }
    }

    private fun drawCurrentFrame() {
        val r = renderer ?: return
        if (eglDisplay === EGL14.EGL_NO_DISPLAY || eglSurface === EGL14.EGL_NO_SURFACE) return
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        if (mainFrameReady) {
            runCatching { mainST?.updateTexImage() }
            mainST?.getTransformMatrix(mainMatrix)
            mainFrameReady = false
            mainHasFrame = true
        }
        if (secondFrameReady) {
            runCatching { secondST?.updateTexImage() }
            secondST?.getTransformMatrix(secondMatrix)
            secondFrameReady = false
            secondHasFrame = true
        }

        if (!mainHasFrame) {
            r.clearScreen(viewW, viewH)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            return
        }

        val clip = currentClip
        val localUs = if (clip != null) (currentTimeUs - clip.timelineStartUs).coerceAtLeast(0L) else 0L
        val tr = clip?.transitionIn
        if (tr != null && tr.transitionType != TransitionType.NONE && tr.durationUs > 0L && localUs < tr.durationUs && secondHasFrame) {
            val p = (localUs.toFloat() / tr.durationUs.toFloat()).coerceIn(0f, 1f)
            r.drawTransition(r.secondTexId, r.texId, secondMatrix, mainMatrix, tr.transitionType.index, p, viewW, viewH)
        } else {
            r.drawClip(
                texMatrix = mainMatrix,
                clip = clip,
                timeSec = currentTimeUs / 1_000_000f,
                viewportW = viewW,
                viewportH = viewH,
                videoW = clip?.sourceWidth ?: viewW,
                videoH = clip?.sourceHeight ?: viewH,
                fillFrame = currentBackground.mode == "fill",
                clearFirst = true,
                sourceTextureId = r.texId,
                matteBitmap = currentMatte,
            )
            // Composite live Overlay/PiP video on top
            val ov = currentOverlayClip
            if (ov != null && secondHasFrame) {
                r.drawClip(
                    texMatrix = secondMatrix,
                    clip = ov,
                    timeSec = currentTimeUs / 1_000_000f,
                    viewportW = viewW,
                    viewportH = viewH,
                    videoW = ov.sourceWidth,
                    videoH = ov.sourceHeight,
                    fillFrame = false,
                    clearFirst = false,
                    sourceTextureId = r.secondTexId,
                )
            }
        }
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun releaseMainPlayer() {
        mainPrepared = false; mainPath = null; mainClipId = null
        mainAppliedSpeed = -1f; mainAppliedVol = -1f; mainSeekInFlight = false; mainPendingSeekMs = -1L
        mainHasFrame = false
        mainPlayer?.let { runCatching { it.stop() }; runCatching { it.release() } }
        mainPlayer = null
    }

    private fun releaseSecondPlayer() {
        secondPrepared = false; secondPath = null; secondHasFrame = false
        secondPlayer?.let { runCatching { it.stop() }; runCatching { it.release() } }
        secondPlayer = null
    }

    private fun releaseExtraAudio() {
        extraAudioPrepared = false; extraAudioPath = null
        extraAudioPlayer?.let { runCatching { it.stop() }; runCatching { it.release() } }
        extraAudioPlayer = null
    }

    private fun teardownPlayers() {
        releaseMainPlayer()
        releaseSecondPlayer()
        releaseExtraAudio()
    }

    private fun teardownEgl() {
        mainSurface?.release(); mainSurface = null
        mainST?.release(); mainST = null
        secondSurface?.release(); secondSurface = null
        secondST?.release(); secondST = null
        renderer?.release(); renderer = null
        if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface !== EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
            if (eglContext !== EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    fun release() {
        if (released) return
        released = true
        glHandler.post {
            teardownPlayers()
            teardownEgl()
            glThread.quitSafely()
        }
    }

    companion object {
        private const val TAG = "LibreCutPreview"
    }
}

@Composable
fun VideoPreviewSurface(
    videoClip: Clip?,
    overlayClip: Clip?,
    extraAudioClip: Clip?,
    cutoutMatte: Bitmap?,
    background: CanvasBackground,
    playheadUs: Long,
    isPlaying: Boolean,
    videoTrackMuted: Boolean,
    audioTrackMuted: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val controller = remember { VideoPreviewController(context.applicationContext) }

    LaunchedEffect(videoClip, overlayClip, extraAudioClip, cutoutMatte, background, playheadUs, isPlaying, videoTrackMuted, audioTrackMuted) {
        controller.updateState(
            videoClip = videoClip,
            overlayClip = overlayClip,
            extraAudioClip = extraAudioClip,
            cutoutMatte = cutoutMatte,
            background = background,
            playheadUs = playheadUs,
            isPlaying = isPlaying,
            videoTrackMuted = videoTrackMuted,
            audioTrackMuted = audioTrackMuted,
        )
    }

    DisposableEffect(Unit) {
        onDispose { controller.release() }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = true
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        controller.attachTextureView(st, w, h)
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                        controller.resize(w, h)
                    }
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        controller.detachTextureView()
                        return true
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
    )
}
