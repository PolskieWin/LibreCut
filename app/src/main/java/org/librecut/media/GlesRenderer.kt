package org.librecut.media

import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import org.librecut.nativecore.Clip
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Hardware OpenGL ES 3.0 shader pipeline sharing exact uniform math with
 * `shaders/vulkan/composite.comp` for live preview and GPU export rendering.
 */
class GlesRenderer(private val context: Context) {
    private var program = 0
    private var texId = 0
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

    fun drawClip(texMatrix: FloatArray, clip: Clip?, timeSec: Float, viewportW: Int, viewportH: Int) {
        GLES30.glViewport(0, 0, viewportW, viewportH)
        GLES30.glClearColor(0.05f, 0.05f, 0.06f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(program)

        Matrix.setIdentityM(mvp, 0)
        val tr = clip?.transform
        if (tr != null) {
            Matrix.translateM(mvp, 0, tr.x, -tr.y, 0f)
            Matrix.rotateM(mvp, 0, tr.rotationDeg, 0f, 0f, 1f)
            val sx = if (tr.flipH) -tr.scale else tr.scale
            val sy = if (tr.flipV) -tr.scale else tr.scale
            Matrix.scaleM(mvp, 0, sx, sy, 1f)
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
        return shader
    }

    companion object {
        private val QUAD_VERTS = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f,
        )
    }
}
