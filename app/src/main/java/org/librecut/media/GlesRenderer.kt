package org.librecut.media

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import android.util.Log
import org.librecut.nativecore.Clip
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.sin

/**
 * Hardware OpenGL ES 3.0 multi-layer compositor supporting:
 * - Single & dual-input live video rendering (Overlay/PiP + all 13 transitions)
 * - Aspect-preserving Fit/Fill framing & zero-shear rotation
 * - Clip In/Out/Combo animations (Fade, Slide, Zoom, Pop, Spin, Shake)
 * - AI Person Cutout alpha matte upload & compositing
 * - Burned-in RGBA Bitmap overlays (styled Text, Auto-Captions, Vector Badges)
 */
class GlesRenderer(private val context: Context) {
    private var compositeProgram = 0
    private var transitionProgram = 0
    private var overlayProgram = 0

    var texId = 0
        private set
    var secondTexId = 0
        private set
    private var matteTexId = 0
    private var overlayTexId = 0

    // composite uniforms
    private var cTexMatrix = -1
    private var cMvpMatrix = -1
    private var cTexture = -1
    private var cMatteTex = -1
    private var cUseMatte = -1
    private var cViewportAspect = -1
    private var cGrade0 = -1
    private var cGrade1 = -1
    private var cGrade2 = -1
    private var cEffect = -1
    private var cMask0 = -1
    private var cMask1 = -1
    private var cChroma = -1
    private var cKeyRgb = -1
    private var cLutParams = -1

    // transition uniforms
    private var tFromTex = -1
    private var tToTex = -1
    private var tFromMat = -1
    private var tToMat = -1
    private var tMvp = -1
    private var tTexMat = -1
    private var tType = -1
    private var tProgress = -1

    // overlay uniforms
    private var oMvp = -1
    private var oTexMat = -1
    private var oTex = -1

    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(QUAD_VERTS); position(0) }

    private val mvp = FloatArray(16)
    private val identity = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    fun init(): Int {
        val vertSrc = loadAsset("shaders/gles/quad.vert")
        compositeProgram = buildProgram(vertSrc, loadAsset("shaders/gles/composite.frag"))
        transitionProgram = buildProgram(vertSrc, loadAsset("shaders/gles/transition_oes.frag"))
        overlayProgram = buildProgram(vertSrc, loadAsset("shaders/gles/overlay.frag"))

        if (compositeProgram != 0) {
            cTexMatrix = GLES30.glGetUniformLocation(compositeProgram, "uTexMatrix")
            cMvpMatrix = GLES30.glGetUniformLocation(compositeProgram, "uMvpMatrix")
            cTexture = GLES30.glGetUniformLocation(compositeProgram, "uTexture")
            cMatteTex = GLES30.glGetUniformLocation(compositeProgram, "uMatteTex")
            cUseMatte = GLES30.glGetUniformLocation(compositeProgram, "uUseMatte")
            cViewportAspect = GLES30.glGetUniformLocation(compositeProgram, "uViewportAspect")
            cGrade0 = GLES30.glGetUniformLocation(compositeProgram, "uGrade0")
            cGrade1 = GLES30.glGetUniformLocation(compositeProgram, "uGrade1")
            cGrade2 = GLES30.glGetUniformLocation(compositeProgram, "uGrade2")
            cEffect = GLES30.glGetUniformLocation(compositeProgram, "uEffect")
            cMask0 = GLES30.glGetUniformLocation(compositeProgram, "uMask0")
            cMask1 = GLES30.glGetUniformLocation(compositeProgram, "uMask1")
            cChroma = GLES30.glGetUniformLocation(compositeProgram, "uChroma")
            cKeyRgb = GLES30.glGetUniformLocation(compositeProgram, "uKeyRgb")
            cLutParams = GLES30.glGetUniformLocation(compositeProgram, "uLutParams")
        }

        if (transitionProgram != 0) {
            tFromTex = GLES30.glGetUniformLocation(transitionProgram, "uFromTex")
            tToTex = GLES30.glGetUniformLocation(transitionProgram, "uToTex")
            tFromMat = GLES30.glGetUniformLocation(transitionProgram, "uFromMatrix")
            tToMat = GLES30.glGetUniformLocation(transitionProgram, "uToMatrix")
            tMvp = GLES30.glGetUniformLocation(transitionProgram, "uMvpMatrix")
            tTexMat = GLES30.glGetUniformLocation(transitionProgram, "uTexMatrix")
            tType = GLES30.glGetUniformLocation(transitionProgram, "uTransitionType")
            tProgress = GLES30.glGetUniformLocation(transitionProgram, "uProgress")
        }

        if (overlayProgram != 0) {
            oMvp = GLES30.glGetUniformLocation(overlayProgram, "uMvpMatrix")
            oTexMat = GLES30.glGetUniformLocation(overlayProgram, "uTexMatrix")
            oTex = GLES30.glGetUniformLocation(overlayProgram, "uOverlayTex")
        }

        texId = createExternalOesTex()
        secondTexId = createExternalOesTex()
        matteTexId = create2DTex()
        overlayTexId = create2DTex()
        return texId
    }

    fun clearScreen(viewportW: Int, viewportH: Int, r: Float = 0.03f, g: Float = 0.03f, b: Float = 0.04f) {
        GLES30.glViewport(0, 0, viewportW, viewportH)
        GLES30.glClearColor(r, g, b, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    fun drawClip(
        texMatrix: FloatArray,
        clip: Clip?,
        timeSec: Float,
        viewportW: Int,
        viewportH: Int,
        videoW: Int = viewportW,
        videoH: Int = viewportH,
        fillFrame: Boolean = false,
        clearFirst: Boolean = true,
        sourceTextureId: Int = texId,
        matteBitmap: Bitmap? = null,
    ) {
        if (compositeProgram == 0 || viewportW <= 0 || viewportH <= 0) return
        GLES30.glViewport(0, 0, viewportW, viewportH)
        if (clearFirst) clearScreen(viewportW, viewportH)

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(compositeProgram)

        // Evaluate clip animation deltas (In / Out / Combo)
        var animX = 0f
        var animY = 0f
        var animScale = 1f
        var animRot = 0f
        var animAlpha = 1f
        if (clip != null) {
            val localUs = ((timeSec * 1_000_000f).toLong() - clip.timelineStartUs).coerceAtLeast(0L)
            val durUs = clip.durationUs.coerceAtLeast(1L)
            val anim = clip.animation
            if (anim.inType != "none" && localUs < anim.inDurationUs) {
                val p = (localUs.toFloat() / anim.inDurationUs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                val e = p * p * (3f - 2f * p)
                when (anim.inType) {
                    "fade" -> animAlpha *= e
                    "slide_up" -> { animY += (1f - e) * 0.45f; animAlpha *= e }
                    "slide_left" -> { animX += (1f - e) * 0.65f; animAlpha *= e }
                    "zoom_in" -> { animScale *= 0.65f + 0.35f * e; animAlpha *= e }
                    "pop" -> { animScale *= 0.5f + 0.5f * e + sin(p * PI.toFloat()) * 0.14f }
                    "spin" -> { animRot += (1f - e) * -90f; animScale *= 0.7f + 0.3f * e }
                }
            }
            val remUs = durUs - localUs
            if (anim.outType != "none" && remUs < anim.outDurationUs) {
                val p = (remUs.toFloat() / anim.outDurationUs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                val e = p * p * (3f - 2f * p)
                when (anim.outType) {
                    "fade" -> animAlpha *= e
                    "zoom_out" -> { animScale *= 0.65f + 0.35f * e; animAlpha *= e }
                    "slide_up" -> { animY -= (1f - e) * 0.45f; animAlpha *= e }
                    "slide_left" -> { animX -= (1f - e) * 0.65f; animAlpha *= e }
                }
            }
            when (anim.comboType) {
                "pulse" -> animScale *= 1f + sin(timeSec * 4.5f) * 0.05f
                "shake" -> { animX += sin(timeSec * 36f) * 0.02f; animY += sin(timeSec * 29f) * 0.02f }
            }
        }

        val vpAspect = viewportW.toFloat() / viewportH.toFloat()
        val vidAspect = videoW.coerceAtLeast(1).toFloat() / videoH.coerceAtLeast(1).toFloat()
        val baseScaleX: Float
        val baseScaleY: Float
        if (fillFrame) {
            if (vidAspect > vpAspect) { baseScaleX = vidAspect / vpAspect; baseScaleY = 1f }
            else { baseScaleX = 1f; baseScaleY = vpAspect / vidAspect }
        } else {
            if (vidAspect > vpAspect) { baseScaleX = 1f; baseScaleY = vpAspect / vidAspect }
            else { baseScaleX = vidAspect / vpAspect; baseScaleY = 1f }
        }

        val tr = clip?.transform
        Matrix.setIdentityM(mvp, 0)
        val tx = (tr?.x ?: 0f) + animX
        val ty = (tr?.y ?: 0f) + animY
        val rot = (tr?.rotationDeg ?: 0f) + animRot
        val sc = (tr?.scale ?: 1f) * animScale
        Matrix.translateM(mvp, 0, tx, -ty, 0f)
        Matrix.scaleM(mvp, 0, 1f / vpAspect, 1f, 1f)
        Matrix.rotateM(mvp, 0, rot, 0f, 0f, 1f)
        Matrix.scaleM(mvp, 0, vpAspect, 1f, 1f)
        val sx = baseScaleX * (if (tr?.flipH == true) -sc else sc)
        val sy = baseScaleY * (if (tr?.flipV == true) -sc else sc)
        Matrix.scaleM(mvp, 0, sx, sy, 1f)

        GLES30.glUniformMatrix4fv(cMvpMatrix, 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(cTexMatrix, 1, false, texMatrix, 0)
        GLES30.glUniform1f(cViewportAspect, vpAspect)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, sourceTextureId)
        GLES30.glUniform1i(cTexture, 0)

        val useMatte = matteBitmap != null && clip?.aiCutoutEnabled == true
        if (useMatte && matteBitmap != null) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, matteTexId)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, matteBitmap, 0)
            GLES30.glUniform1i(cMatteTex, 1)
        }
        GLES30.glUniform1f(cUseMatte, if (useMatte) 1f else 0f)

        val g = clip?.colorGrading
        GLES30.glUniform4f(cGrade0, g?.brightness ?: 0f, g?.contrast ?: 0f, g?.saturation ?: 0f, g?.exposure ?: 0f)
        GLES30.glUniform4f(cGrade1, g?.sharpen ?: 0f, g?.highlights ?: 0f, g?.shadows ?: 0f, g?.temperature ?: 0f)
        GLES30.glUniform4f(cGrade2, g?.tint ?: 0f, g?.vignette ?: 0f, g?.grain ?: 0f, g?.fade ?: 0f)
        GLES30.glUniform2f(cLutParams, lutIdToIndex(g?.lutId).toFloat(), g?.lutIntensity ?: 0f)

        val eff = clip?.effect
        GLES30.glUniform4f(cEffect, (eff?.effectType?.index ?: 0).toFloat(), eff?.intensity ?: 0f, timeSec, (tr?.opacity ?: 1f) * animAlpha)

        val m = clip?.mask
        GLES30.glUniform4f(cMask0, (m?.shape?.index ?: 0).toFloat(), m?.centerX ?: 0.5f, m?.centerY ?: 0.5f, m?.sizeX ?: 0.5f)
        GLES30.glUniform4f(cMask1, m?.sizeY ?: 0.5f, Math.toRadians((m?.rotationDeg ?: 0f).toDouble()).toFloat(), m?.feather ?: 0.05f, if (m?.invert == true) 1f else 0f)

        val ck = clip?.chromaKey
        GLES30.glUniform4f(cChroma, if (ck?.enabled == true) 1f else 0f, ck?.similarity ?: 0.3f, ck?.smoothness ?: 0.1f, ck?.spill ?: 0.5f)
        GLES30.glUniform4f(cKeyRgb, ck?.r ?: 0f, ck?.g ?: 1f, ck?.b ?: 0f, (tr?.blendMode?.ordinal ?: 0).toFloat())

        drawQuad()
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    fun drawTransition(
        fromTex: Int,
        toTex: Int,
        fromMatrix: FloatArray,
        toMatrix: FloatArray,
        transitionTypeIndex: Int,
        progress: Float,
        viewportW: Int,
        viewportH: Int,
    ) {
        if (transitionProgram == 0 || viewportW <= 0 || viewportH <= 0) return
        GLES30.glViewport(0, 0, viewportW, viewportH)
        GLES30.glUseProgram(transitionProgram)
        GLES30.glUniformMatrix4fv(tMvp, 1, false, identity, 0)
        GLES30.glUniformMatrix4fv(tTexMat, 1, false, identity, 0)
        GLES30.glUniformMatrix4fv(tFromMat, 1, false, fromMatrix, 0)
        GLES30.glUniformMatrix4fv(tToMat, 1, false, toMatrix, 0)
        GLES30.glUniform1i(tType, transitionTypeIndex)
        GLES30.glUniform1f(tProgress, progress.coerceIn(0f, 1f))

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, fromTex)
        GLES30.glUniform1i(tFromTex, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, toTex)
        GLES30.glUniform1i(tToTex, 1)

        drawQuad()
    }

    fun drawOverlayBitmap(bitmap: Bitmap, viewportW: Int, viewportH: Int) {
        if (overlayProgram == 0 || viewportW <= 0 || viewportH <= 0) return
        GLES30.glViewport(0, 0, viewportW, viewportH)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(overlayProgram)
        GLES30.glUniformMatrix4fv(oMvp, 1, false, identity, 0)
        GLES30.glUniformMatrix4fv(oTexMat, 1, false, identity, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, overlayTexId)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glUniform1i(oTex, 0)
        drawQuad()
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawQuad() {
        quadBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        quadBuffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() {
        val texs = intArrayOf(texId, secondTexId, matteTexId, overlayTexId).filter { it != 0 }.toIntArray()
        if (texs.isNotEmpty()) GLES30.glDeleteTextures(texs.size, texs, 0)
        texId = 0; secondTexId = 0; matteTexId = 0; overlayTexId = 0
        if (compositeProgram != 0) GLES30.glDeleteProgram(compositeProgram)
        if (transitionProgram != 0) GLES30.glDeleteProgram(transitionProgram)
        if (overlayProgram != 0) GLES30.glDeleteProgram(overlayProgram)
        compositeProgram = 0; transitionProgram = 0; overlayProgram = 0
    }

    private fun createExternalOesTex(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun create2DTex(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun loadAsset(path: String): String =
        context.assets.open(path).bufferedReader().use { it.readText() }

    private fun buildProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES30.glDeleteShader(vs)
            if (fs != 0) GLES30.glDeleteShader(fs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compile(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile failed (type=$type): ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        private const val TAG = "LibreCutGLES"
        private val QUAD_VERTS = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f,
        )

        fun lutIdToIndex(lutId: String?): Int = when (lutId) {
            "cinema_warm" -> 1
            "teal_orange" -> 2
            "nordic_cold" -> 3
            "kodak_gold" -> 4
            "matte_fade" -> 5
            "noir_bw" -> 6
            "contrast_bw" -> 7
            "bleach_bypass" -> 8
            "golden_hour" -> 9
            "cyber_dusk" -> 10
            "pastel_soft" -> 11
            "fuji_vivid" -> 12
            else -> 0
        }
    }
}
