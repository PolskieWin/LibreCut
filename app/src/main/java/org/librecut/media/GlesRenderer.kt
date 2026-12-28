package org.librecut.media

import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import android.util.Log
import org.librecut.nativecore.Clip
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Hardware OpenGL ES 3.0 shader pipeline sharing exact uniform math with
 * `shaders/vulkan/composite.comp`. Supports 12 color adjustments, 12 built-in LUT presets,
 * sharpen, 10 effects, 4 feathered masks, Chroma Key, aspect-preserving Fit/Fill framing,
 * and zero-shear rotation.
 */
class GlesRenderer(private val context: Context) {
    private var program = 0
    var texId = 0
        private set

    private var uTexMatrix = -1
    private var uMvpMatrix = -1
    private var uTexture = -1
    private var uGrade0 = -1
    private var uGrade1 = -1
    private var uGrade2 = -1
    private var uEffect = -1
    private var uMask0 = -1
    private var uMask1 = -1
    private var uChroma = -1
    private var uKeyRgb = -1
    private var uLutParams = -1

    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(QUAD_VERTS); position(0) }

    private val mvp = FloatArray(16)

    fun init(): Int {
        val vertSrc = loadAsset("shaders/gles/quad.vert")
        val fragSrc = loadAsset("shaders/gles/composite.frag")
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES30.glGetProgramInfoLog(program)}")
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)

        uTexMatrix = GLES30.glGetUniformLocation(program, "uTexMatrix")
        uMvpMatrix = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        uTexture = GLES30.glGetUniformLocation(program, "uTexture")
        uGrade0 = GLES30.glGetUniformLocation(program, "uGrade0")
        uGrade1 = GLES30.glGetUniformLocation(program, "uGrade1")
        uGrade2 = GLES30.glGetUniformLocation(program, "uGrade2")
        uEffect = GLES30.glGetUniformLocation(program, "uEffect")
        uMask0 = GLES30.glGetUniformLocation(program, "uMask0")
        uMask1 = GLES30.glGetUniformLocation(program, "uMask1")
        uChroma = GLES30.glGetUniformLocation(program, "uChroma")
        uKeyRgb = GLES30.glGetUniformLocation(program, "uKeyRgb")
        uLutParams = GLES30.glGetUniformLocation(program, "uLutParams")

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        texId = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return texId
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
    ) {
        if (program == 0 || viewportW <= 0 || viewportH <= 0) return
        GLES30.glViewport(0, 0, viewportW, viewportH)
        if (clearFirst) {
            GLES30.glClearColor(0.05f, 0.05f, 0.06f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(program)

        val vpAspect = viewportW.toFloat() / viewportH.toFloat()
        val vidAspect = videoW.coerceAtLeast(1).toFloat() / videoH.coerceAtLeast(1).toFloat()
        val baseScaleX: Float
        val baseScaleY: Float
        if (fillFrame) {
            if (vidAspect > vpAspect) {
                baseScaleX = vidAspect / vpAspect
                baseScaleY = 1f
            } else {
                baseScaleX = 1f
                baseScaleY = vpAspect / vidAspect
            }
        } else {
            if (vidAspect > vpAspect) {
                baseScaleX = 1f
                baseScaleY = vpAspect / vidAspect
            } else {
                baseScaleX = vidAspect / vpAspect
                baseScaleY = 1f
            }
        }

        // Aspect-corrected MVP so rotation does not shear non-square viewports.
        val tr = clip?.transform
        Matrix.setIdentityM(mvp, 0)
        if (tr != null) {
            Matrix.translateM(mvp, 0, tr.x, -tr.y, 0f)
            Matrix.scaleM(mvp, 0, 1f / vpAspect, 1f, 1f)
            Matrix.rotateM(mvp, 0, tr.rotationDeg, 0f, 0f, 1f)
            Matrix.scaleM(mvp, 0, vpAspect, 1f, 1f)
            val sx = baseScaleX * (if (tr.flipH) -tr.scale else tr.scale)
            val sy = baseScaleY * (if (tr.flipV) -tr.scale else tr.scale)
            Matrix.scaleM(mvp, 0, sx, sy, 1f)
        } else {
            Matrix.scaleM(mvp, 0, baseScaleX, baseScaleY, 1f)
        }

        GLES30.glUniformMatrix4fv(uMvpMatrix, 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glUniform1i(uTexture, 0)

        val g = clip?.colorGrading
        GLES30.glUniform4f(uGrade0, g?.brightness ?: 0f, g?.contrast ?: 0f, g?.saturation ?: 0f, g?.exposure ?: 0f)
        GLES30.glUniform4f(uGrade1, g?.sharpen ?: 0f, g?.highlights ?: 0f, g?.shadows ?: 0f, g?.temperature ?: 0f)
        GLES30.glUniform4f(uGrade2, g?.tint ?: 0f, g?.vignette ?: 0f, g?.grain ?: 0f, g?.fade ?: 0f)
        GLES30.glUniform2f(uLutParams, lutIdToIndex(g?.lutId).toFloat(), g?.lutIntensity ?: 0f)

        val eff = clip?.effect
        GLES30.glUniform4f(
            uEffect,
            (eff?.effectType?.index ?: 0).toFloat(),
            eff?.intensity ?: 0f,
            timeSec,
            tr?.opacity ?: 1f,
        )

        val m = clip?.mask
        GLES30.glUniform4f(
            uMask0,
            (m?.shape?.index ?: 0).toFloat(),
            m?.centerX ?: 0.5f,
            m?.centerY ?: 0.5f,
            m?.sizeX ?: 0.5f,
        )
        GLES30.glUniform4f(
            uMask1,
            m?.sizeY ?: 0.5f,
            Math.toRadians((m?.rotationDeg ?: 0f).toDouble()).toFloat(),
            m?.feather ?: 0.05f,
            if (m?.invert == true) 1f else 0f,
        )

        val ck = clip?.chromaKey
        GLES30.glUniform4f(
            uChroma,
            if (ck?.enabled == true) 1f else 0f,
            ck?.similarity ?: 0.3f,
            ck?.smoothness ?: 0.1f,
            ck?.spill ?: 0.5f,
        )
        GLES30.glUniform4f(uKeyRgb, ck?.r ?: 0f, ck?.g ?: 1f, ck?.b ?: 0f, (tr?.blendMode?.ordinal ?: 0).toFloat())

        quadBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        quadBuffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    fun release() {
        if (texId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(texId), 0)
            texId = 0
        }
        if (program != 0) {
            GLES30.glDeleteProgram(program)
            program = 0
        }
    }

    private fun loadAsset(path: String): String =
        context.assets.open(path).bufferedReader().use { it.readText() }

    private fun compile(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile failed (type=$type): ${GLES30.glGetShaderInfoLog(shader)}")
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
