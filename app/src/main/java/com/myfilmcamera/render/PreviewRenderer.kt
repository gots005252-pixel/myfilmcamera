package com.myfilmcamera.render

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import com.myfilmcamera.tone.ToneCurve
import com.myfilmcamera.tone.Transfer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * カメラのプレビューを受け取り、撮影と同じトーン処理をかけて表示する。
 *
 * GLスレッドで SurfaceTexture を作り、onSurfaceTextureReady でメインスレッド側へ渡す。
 * GLSurfaceView が一時停止→再開するとEGLコンテキストが作り直されるので、そのたびに新しい
 * SurfaceTexture が渡される（カメラはそれを使って開き直す）。
 */
class PreviewRenderer(
    private val view: GLSurfaceView,
    private val onSurfaceTextureReady: (SurfaceTexture) -> Unit,
) : GLSurfaceView.Renderer {

    @Volatile var curve: ToneCurve = ToneCurve(com.myfilmcamera.tone.ToneParams.STANDARD_NEGA)
    @Volatile var transfer: Transfer = Transfer.SRGB
    @Volatile var digitalGain: Float = 1f
    @Volatile var rotationDegrees: Int = 0

    private var surfaceTexture: SurfaceTexture? = null
    private var texId = 0
    private var program = 0
    private val texMatrix = FloatArray(16)
    private var frame = 0
    private val loc = HashMap<String, Int>()

    private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = buildProgram(Shaders.VERTEX, Shaders.FRAGMENT)
        loc.clear()

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        texId = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        surfaceTexture?.release()
        val st = SurfaceTexture(texId)
        st.setOnFrameAvailableListener { view.requestRender() }
        surfaceTexture = st
        view.post { onSurfaceTextureReady(st) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture ?: return
        try {
            st.updateTexImage()
        } catch (e: RuntimeException) {
            return // SurfaceTexture がすでに破棄されている
        }
        st.getTransformMatrix(texMatrix)

        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(program)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glUniform1i(u("uTex"), 0)
        GLES30.glUniformMatrix4fv(u("uTexMatrix"), 1, false, texMatrix, 0)
        GLES30.glUniform1f(u("uRotation"), Math.toRadians(rotationDegrees.toDouble()).toFloat())

        val c = curve.uniforms()
        GLES30.glUniform1i(u("uTransfer"), transfer.glslId)
        GLES30.glUniform1f(u("uGain"), digitalGain)
        GLES30.glUniform1f(u("uH"), c[0])
        GLES30.glUniform1f(u("uS"), c[1])
        GLES30.glUniform1f(u("uLb"), c[2])
        GLES30.glUniform1f(u("uLw"), c[3])
        GLES30.glUniform1f(u("uT0"), c[4])
        GLES30.glUniform1f(u("uM"), c[5])
        GLES30.glUniform1f(u("uKToe"), c[6])
        GLES30.glUniform1f(u("uKMid"), c[7])
        GLES30.glUniform1f(u("uKShoulder"), c[8])
        GLES30.glUniform1f(u("uSat"), c[9])
        GLES30.glUniform1f(u("uSeed"), (frame++ % 64).toFloat())

        val aPos = GLES30.glGetAttribLocation(program, "aPos")
        GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(aPos)
    }

    private fun u(name: String): Int = loc.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }

    private fun buildProgram(vs: String, fs: String): Int {
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v)
        GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(p)
            throw IllegalStateException("シェーダのリンクに失敗: $log")
        }
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(s)
            Log.e(TAG, log)
            throw IllegalStateException("シェーダのコンパイルに失敗: $log")
        }
        return s
    }

    companion object {
        private const val TAG = "PreviewRenderer"
    }
}
