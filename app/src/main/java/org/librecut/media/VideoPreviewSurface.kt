package org.librecut.media

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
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
import androidx.compose.ui.viewinterop.AndroidView
import org.librecut.nativecore.CanvasBackground
import org.librecut.nativecore.Clip
import java.io.File
import kotlin.math.abs

/**
 * Real hardware-accelerated live video + synced audio preview surface.
 * Uses TextureView + dedicated EGL14/GLES30 render thread + GlesRenderer + SurfaceTexture
 * driven by MediaPlayer so importing a clip displays frame 0 immediately, scrubbing shows exact
 * frames, playback plays synced audio + speed + volume, and shader edits update live even while paused.
 */
class VideoPreviewController(private val context: Context) {
    private val glThread = HandlerThread("LibreCut-PreviewGL").apply { start() }
    private val glHandler = Handler(glThread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var renderer: GlesRenderer? = null
    private var videoSurfaceTexture: SurfaceTexture? = null
    private var videoInputSurface: Surface? = null
    private val texMatrix = FloatArray(16)

    private var viewW = 1
    private var viewH = 1
    private var currentClip: Clip? = null
    private var currentBackground: CanvasBackground = CanvasBackground()
    private var currentPlaying = false
    private var currentTimeSec = 0f
    private var currentVideoPath: String? = null
    private var lastScrubMs = -1L

    private var videoPlayer: MediaPlayer? = null
    private var videoPrepared = false
    private var audioPlayer: MediaPlayer? = null
    private var audioPath: String? = null
    private var audioPrepared = false
    private var frameAvailable = false
    @Volatile
    private var released = false

    fun attachTextureView(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        glHandler.post {
            if (released) return@post
            viewW = width.coerceAtLeast(1)
            viewH = height.coerceAtLeast(1)
            teardownEgl()
            initEgl(surfaceTexture)
            currentClip?.let { loadVideoIfNeeded(it) }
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
        glHandler.post {
            teardownPlayers()
            teardownEgl()
        }
    }

    fun updateState(
        videoClip: Clip?,
        extraAudioClip: Clip?,
        background: CanvasBackground,
        playheadUs: Long,
        isPlaying: Boolean,
        videoTrackMuted: Boolean,
        audioTrackMuted: Boolean,
    ) {
        glHandler.post {
            if (released) return@post
            val prevClip = currentClip
            currentClip = videoClip
            currentBackground = background
            currentPlaying = isPlaying
            currentTimeSec = playheadUs / 1_000_000f

            if (videoClip != null && videoClip.sourcePath.isNotBlank() && File(videoClip.sourcePath).exists()) {
                val clipChanged = loadVideoIfNeeded(videoClip)
                val targetMs = computeSourceTimeMs(videoClip, playheadUs)
                videoPlayer?.let { mp ->
                    if (videoPrepared) {
                        val vol = if (videoTrackMuted || videoClip.audio.muted) 0f else videoClip.audio.volume.coerceIn(0f, 1f)
                        runCatching { mp.setVolume(vol, vol) }
                        runCatching {
                            val params = PlaybackParams().setSpeed(videoClip.speed.constantRate.coerceIn(0.25f, 4.0f))
                            if (isPlaying) mp.playbackParams = params
                        }
                        if (isPlaying) {
                            if (!mp.isPlaying) {
                                runCatching { mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
                                runCatching { mp.start() }
                            } else if (clipChanged || abs(mp.currentPosition - targetMs) > 450) {
                                runCatching { mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
                            }
                        } else {
                            if (mp.isPlaying) runCatching { mp.pause() }
                            if (clipChanged || lastScrubMs != targetMs) {
                                lastScrubMs = targetMs
                                runCatching { mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
                            }
                        }
                    }
                }
            } else if (prevClip != null) {
                releaseVideoPlayer()
            }

            syncExtraAudio(extraAudioClip, playheadUs, isPlaying, audioTrackMuted)
            drawCurrentFrame()
        }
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

        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)
        val config = configs[0] ?: return

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        val surfAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, displayTexture, surfAttribs, 0)
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        renderer = GlesRenderer(context)
        val texId = renderer!!.init()
        videoSurfaceTexture = SurfaceTexture(texId).apply {
            setOnFrameAvailableListener({
                frameAvailable = true
                drawCurrentFrame()
            }, glHandler)
        }
        videoInputSurface = Surface(videoSurfaceTexture)
    }

    private fun loadVideoIfNeeded(clip: Clip): Boolean {
        if (currentVideoPath == clip.sourcePath && videoPlayer != null) return false
        if (videoInputSurface == null) return false
        releaseVideoPlayer()
        currentVideoPath = clip.sourcePath
        videoPrepared = false
        lastScrubMs = -1L

        return runCatching {
            val mp = MediaPlayer()
            mp.setDataSource(clip.sourcePath)
            mp.setSurface(videoInputSurface)
            mp.isLooping = false
            mp.setOnPreparedListener { ready ->
                glHandler.post {
                    if (released || videoPlayer !== ready) return@post
                    videoPrepared = true
                    val targetMs = computeSourceTimeMs(currentClip ?: clip, (currentTimeSec * 1_000_000f).toLong())
                    runCatching { ready.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
                    if (currentPlaying) {
                        runCatching { ready.start() }
                    }
                    drawCurrentFrame()
                }
            }
            mp.setOnSeekCompleteListener {
                glHandler.post { drawCurrentFrame() }
            }
            mp.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                true
            }
            mp.prepareAsync()
            videoPlayer = mp
            true
        }.getOrElse { err ->
            Log.e(TAG, "Failed preparing preview player", err)
            false
        }
    }

    private fun syncExtraAudio(audioClip: Clip?, playheadUs: Long, isPlaying: Boolean, muted: Boolean) {
        if (audioClip == null || muted || audioClip.audio.muted || audioClip.sourcePath.isBlank() || !File(audioClip.sourcePath).exists()) {
            releaseAudioPlayer()
            return
        }
        if (audioPath != audioClip.sourcePath || audioPlayer == null) {
            releaseAudioPlayer()
            audioPath = audioClip.sourcePath
            audioPrepared = false
            runCatching {
                val mp = MediaPlayer()
                mp.setDataSource(audioClip.sourcePath)
                mp.setOnPreparedListener { ready ->
                    glHandler.post {
                        if (released || audioPlayer !== ready) return@post
                        audioPrepared = true
                        if (currentPlaying) runCatching { ready.start() }
                    }
                }
                mp.prepareAsync()
                audioPlayer = mp
            }
        }
        val mp = audioPlayer ?: return
        if (!audioPrepared) return
        val vol = audioClip.audio.volume.coerceIn(0f, 1f)
        runCatching { mp.setVolume(vol, vol) }
        val targetMs = computeSourceTimeMs(audioClip, playheadUs)
        if (isPlaying) {
            if (!mp.isPlaying) {
                runCatching { mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
                runCatching { mp.start() }
            }
        } else if (mp.isPlaying) {
            runCatching { mp.pause() }
        }
    }

    private fun drawCurrentFrame() {
        val r = renderer ?: return
        val st = videoSurfaceTexture ?: return
        if (eglDisplay === EGL14.EGL_NO_DISPLAY || eglSurface === EGL14.EGL_NO_SURFACE) return
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        if (frameAvailable) {
            runCatching { st.updateTexImage() }
            frameAvailable = false
        }
        st.getTransformMatrix(texMatrix)
        val clip = currentClip
        r.drawClip(
            texMatrix = texMatrix,
            clip = clip,
            timeSec = currentTimeSec,
            viewportW = viewW,
            viewportH = viewH,
            videoW = clip?.sourceWidth ?: viewW,
            videoH = clip?.sourceHeight ?: viewH,
            fillFrame = currentBackground.mode == "fill",
            clearFirst = true,
        )
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun releaseVideoPlayer() {
        videoPrepared = false
        currentVideoPath = null
        lastScrubMs = -1L
        videoPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        videoPlayer = null
    }

    private fun releaseAudioPlayer() {
        audioPrepared = false
        audioPath = null
        audioPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        audioPlayer = null
    }

    private fun teardownPlayers() {
        releaseVideoPlayer()
        releaseAudioPlayer()
    }

    private fun teardownEgl() {
        videoInputSurface?.release()
        videoInputSurface = null
        videoSurfaceTexture?.release()
        videoSurfaceTexture = null
        renderer?.release()
        renderer = null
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
    extraAudioClip: Clip?,
    background: CanvasBackground,
    playheadUs: Long,
    isPlaying: Boolean,
    videoTrackMuted: Boolean,
    audioTrackMuted: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val controller = remember { VideoPreviewController(context.applicationContext) }

    LaunchedEffect(videoClip, extraAudioClip, background, playheadUs, isPlaying, videoTrackMuted, audioTrackMuted) {
        controller.updateState(
            videoClip = videoClip,
            extraAudioClip = extraAudioClip,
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
