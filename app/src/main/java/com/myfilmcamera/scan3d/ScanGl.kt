package com.myfilmcamera.scan3d

import android.opengl.GLES11Ext
import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.min

/**
 * 3D スキャン画面の描画（GL スレッドだけで使う）。
 *  - カメラの映像（ARCore が書く外部テクスチャ）を画面いっぱいに描く
 *  - 範囲の箱（線）と、積み上げた面の点（色付き）を、ARCore のビュー・射影行列で重ねて描く
 */
internal class ScanGl {
    var cameraTexture = 0; private set
    private var bgProg = 0
    private var ovProg = 0
    val quadNdc: FloatBuffer = floats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    val quadUv: FloatBuffer = floats(FloatArray(8))
    private var pointVbo = 0         // 0 なら点なし
    private var scratch: FloatBuffer = floats(FloatArray(1024)) // 線・箱・向きの点の受け渡し用（毎コマ作らない）
    private var pointCount = 0
    private var meshProg = 0
    private var meshVerts: FloatBuffer? = null   // 位置 3・法線 3・色 3・テクスチャ座標 2
    private var meshIdx: java.nio.IntBuffer? = null
    private var meshCount = 0
    private var texProg = 0
    private var meshTex = 0          // 0 なら頂点色で描く

    fun init() {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        cameraTexture = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        bgProg = program(BG_VS, BG_FS)
        ovProg = program(OV_VS, OV_FS)
        meshProg = program(MESH_VS, MESH_FS)
        texProg = program(TEX_VS, TEX_FS)
        pointVbo = 0; pointCount = 0; meshTex = 0 // GL の文脈を作り直したら、前のテクスチャは無い
    }

    private val TEX_ROWS = 64   // 1 度に送る行（4096 幅で 1 MB）

    /** 見る画面のメッシュを差し替える（null で消す） */
    fun setMesh(m: Mesh?, tex: ViewTex? = null) {
        if (meshTex != 0) { GLES20.glDeleteTextures(1, intArrayOf(meshTex), 0); meshTex = 0 }
        if (m == null || m.triangleCount == 0) { meshVerts = null; meshIdx = null; meshCount = 0; return }
        val n = m.vertexCount
        val d = FloatArray(n * 11)
        val uv = tex?.uvs?.takeIf { it.size >= n * 2 }
        for (i in 0 until n) {
            for (c in 0 until 3) { d[i * 11 + c] = m.positions[i * 3 + c]; d[i * 11 + 3 + c] = m.normals[i * 3 + c] }
            val col = m.colors[i]
            d[i * 11 + 6] = ((col shr 16) and 255) / 255f; d[i * 11 + 7] = ((col shr 8) and 255) / 255f; d[i * 11 + 8] = (col and 255) / 255f
            if (uv != null) { d[i * 11 + 9] = uv[i * 2]; d[i * 11 + 10] = uv[i * 2 + 1] }
        }
        if (uv != null && tex.w > 0 && tex.h > 0 && tex.rgb.size >= tex.w * tex.h) {
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); meshTex = t[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, meshTex)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tex.w, tex.h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            // 帯に分けて送る：4096 角を 1 度に送ると、つながった 64 MB が取れずに落ちた（空きは 408 MB あった。v0.138.0 の実機）
            val px = ByteBuffer.allocateDirect(tex.w * min(tex.h, TEX_ROWS) * 4)
            for (y in 0 until tex.h step TEX_ROWS) {
                val rows = min(TEX_ROWS, tex.h - y); px.clear()
                for (i in y * tex.w until (y + rows) * tex.w) { val c = tex.rgb[i]; px.put((c shr 16).toByte()); px.put((c shr 8).toByte()); px.put(c.toByte()); px.put(if (c ushr 24 == ScanVeil.HOLE) 0 else -1) }
                px.position(0)
                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, y, tex.w, rows, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px)
            }
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        meshVerts = floats(d)
        meshIdx = ByteBuffer.allocateDirect(m.indices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().apply { put(m.indices); position(0) }
        meshCount = m.indices.size
    }

    /** メッシュを陰影つきで描く（光は視点の方向から。頂点色に陰影を掛ける） */
    fun drawMesh(mvp: FloatArray, model: FloatArray, eyeDir: FloatArray) {
        val v = meshVerts ?: return; val ib = meshIdx ?: return
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        val prog = if (meshTex != 0) texProg else meshProg
        GLES20.glUseProgram(prog)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uModel"), 1, false, model, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uLight"), eyeDir[0], eyeDir[1], eyeDir[2])
        val aPos = GLES20.glGetAttribLocation(prog, "aPos")
        val aNrm = GLES20.glGetAttribLocation(prog, "aNrm")
        val aCol = GLES20.glGetAttribLocation(prog, "aCol")
        val aUv = if (meshTex != 0) GLES20.glGetAttribLocation(prog, "aUv") else -1
        val attrs = intArrayOf(aPos, aNrm, aCol)
        for ((j, a) in attrs.withIndex()) if (a >= 0) { v.position(j * 3); GLES20.glVertexAttribPointer(a, 3, GLES20.GL_FLOAT, false, 44, v); GLES20.glEnableVertexAttribArray(a) }
        if (aUv >= 0) {
            v.position(9); GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 44, v); GLES20.glEnableVertexAttribArray(aUv)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, meshTex)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0)
        }
        ib.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, meshCount, GLES20.GL_UNSIGNED_INT, ib)
        for (a in attrs) if (a >= 0) GLES20.glDisableVertexAttribArray(a)
        if (aUv >= 0) GLES20.glDisableVertexAttribArray(aUv)
        v.position(0)
    }

    fun drawBackground() {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(bgProg)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(bgProg, "uTex"), 0)
        val aPos = GLES20.glGetAttribLocation(bgProg, "aPos")
        val aUv = GLES20.glGetAttribLocation(bgProg, "aUv")
        quadNdc.position(0); quadUv.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quadNdc)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 0, quadUv)
        GLES20.glEnableVertexAttribArray(aPos); GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aUv)
        GLES20.glDepthMask(true)
    }

    /** 点（位置 xyz）を差し替える。v0.100.0：GPU に 1 回だけ送る（以前は最大 12 万点を描くたびに送っていた） */
    fun setPoints(data: FloatArray?) {
        if (data == null || data.isEmpty()) { pointCount = 0; return }
        if (pointVbo == 0) { val t = IntArray(1); GLES20.glGenBuffers(1, t, 0); pointVbo = t[0] }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, pointVbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.size * 4, floats(data), GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        pointCount = data.size / 3
    }

    fun drawPoints(mvp: FloatArray, sizePx: Float) {
        if (pointCount == 0) return
        // v0.93.0：半透明の灰色。奥行きは書かない（後から描く箱・部品の線を隠さない）
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        useOverlay(mvp, sizePx, POINT_TINT)
        val aPos = GLES20.glGetAttribLocation(ovProg, "aPos")
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, pointVbo)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, pointCount)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glDepthMask(true); GLES20.glDisable(GLES20.GL_BLEND)
    }

    /** 範囲の箱（底の中心 bottom、一辺 size）の 12 本の線 */
    fun drawBox(mvp: FloatArray, bottom: FloatArray, size: Float, r: Float, g: Float, b: Float) {
        val h = size / 2
        val x0 = bottom[0] - h; val x1 = bottom[0] + h
        val y0 = bottom[1]; val y1 = bottom[1] + size
        val z0 = bottom[2] - h; val z1 = bottom[2] + h
        val c = floatArrayOf(
            x0, y0, z0, x1, y0, z0, x1, y0, z0, x1, y0, z1, x1, y0, z1, x0, y0, z1, x0, y0, z1, x0, y0, z0,
            x0, y1, z0, x1, y1, z0, x1, y1, z0, x1, y1, z1, x1, y1, z1, x0, y1, z1, x0, y1, z1, x0, y1, z0,
            x0, y0, z0, x0, y1, z0, x1, y0, z0, x1, y1, z0, x1, y0, z1, x1, y1, z1, x0, y0, z1, x0, y1, z1)
        val n = c.size / 3
        val d = FloatArray(n * 6)
        for (i in 0 until n) {
            d[i * 6] = c[i * 3]; d[i * 6 + 1] = c[i * 3 + 1]; d[i * 6 + 2] = c[i * 3 + 2]
            d[i * 6 + 3] = r; d[i * 6 + 4] = g; d[i * 6 + 5] = b
        }
        GLES20.glLineWidth(3f)
        draw(d, n, GLES20.GL_LINES, mvp, 1f)
    }

    /**
     * 写真の向きの升目を、物のまわりの半球（半径 radius）に大きな点で描く（v0.62.0）。
     * 緑＝写真あり、赤＝まだ（低い 3 段だけ。上の 2 段は灰）、白＝いまの位置。点の方向から撮れば埋まる
     */
    /** counts：升目ごとの写真の枚数。欲しい枚数に届いたら緑、途中は黄、足りない升は赤。short：ScanGuide.shortage */
    fun drawDome(mvp: FloatArray, center: FloatArray, radius: Float, counts: IntArray, short: IntArray, camCell: Int, sizePx: Float) {
        val az = ScanParams.COVER_AZ; val el = ScanParams.COVER_EL
        val elMid = floatArrayOf(-15f, 10f, 30f, 50f, 75f)
        val d = FloatArray(az * el * 6)
        for (e in 0 until el) for (a in 0 until az) {
            val i = e * az + a
            val th = ((a + 0.5) / az * 2 * Math.PI - Math.PI); val ph = Math.toRadians(elMid[e].toDouble())
            d[i * 6] = center[0] + (radius * kotlin.math.sin(th) * kotlin.math.cos(ph)).toFloat()
            d[i * 6 + 1] = center[1] + (radius * kotlin.math.sin(ph)).toFloat()
            d[i * 6 + 2] = center[2] + (radius * kotlin.math.cos(th) * kotlin.math.cos(ph)).toFloat()
            val (r, g, b) = when {
                i == camCell -> Triple(1f, 1f, 1f)
                counts[i] > 0 && short[i] == 0 -> Triple(0.24f, 0.85f, 0.35f)
                counts[i] > 0 -> Triple(1f, 0.8f, 0.1f)
                short[i] > 0 -> Triple(1f, 0.2f, 0.2f)
                else -> Triple(0.55f, 0.55f, 0.55f)
            }
            d[i * 6 + 3] = r; d[i * 6 + 4] = g; d[i * 6 + 5] = b
        }
        draw(d, az * el, GLES20.GL_POINTS, mvp, sizePx)
    }

    /** v0.92.0：線分（頂点 xyz・色 rgb を交互に、2 頂点で 1 本） */
    fun drawLines(d: FloatArray, n: Int, mvp: FloatArray, width: Float) {
        if (n < 2) return
        GLES20.glLineWidth(width)
        draw(d, n, GLES20.GL_LINES, mvp, 1f)
    }

    /** v0.101.0：半透明の塗り（頂点は draw と同じ並び、3 頂点で 1 枚）。奥行きは書かない */
    fun drawFill(d: FloatArray, n: Int, mvp: FloatArray, tint: FloatArray = FACE_TINT) {
        if (n < 3) return
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA); GLES20.glDepthMask(false)
        draw(d, n, GLES20.GL_TRIANGLES, mvp, 1f, tint)
        GLES20.glDepthMask(true); GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun useOverlay(mvp: FloatArray, sizePx: Float, tint: FloatArray) {
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glUseProgram(ovProg)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(ovProg, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(ovProg, "uSize"), sizePx)
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(ovProg, "uTint"), 1, tint, 0)
    }

    /** 頂点（位置 xyz・色 rgb を交互に）count 個を描く */
    private fun draw(d: FloatArray, count: Int, mode: Int, mvp: FloatArray, sizePx: Float, tint: FloatArray = NO_TINT) {
        if (scratch.capacity() < d.size) scratch = floats(FloatArray(d.size * 2))
        val buf = scratch; buf.clear(); buf.put(d)
        useOverlay(mvp, sizePx, tint)
        val aPos = GLES20.glGetAttribLocation(ovProg, "aPos")
        val aCol = GLES20.glGetAttribLocation(ovProg, "aCol")
        buf.position(0)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 24, buf)
        buf.position(3)
        GLES20.glVertexAttribPointer(aCol, 3, GLES20.GL_FLOAT, false, 24, buf)
        GLES20.glEnableVertexAttribArray(aPos); GLES20.glEnableVertexAttribArray(aCol)
        GLES20.glDrawArrays(mode, 0, count)
        GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aCol)
        buf.position(0)
    }

    companion object {
        /** 透明な容器の壁 */
        val CLEAR_TINT = floatArrayOf(0.85f, 0.9f, 0.93f, 0.16f)
        private val NO_TINT = floatArrayOf(0f, 0f, 0f, 0f)
        private val FACE_TINT = floatArrayOf(0f, 0.35f, 1f, 0.25f)
        private val POINT_TINT = floatArrayOf(0.85f, 0.85f, 0.85f, 0.35f)
        fun floats(a: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

        private fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
            val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }

        private fun program(vs: String, fs: String): Int {
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(p)
            val ok = IntArray(1); GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "link: " + GLES20.glGetProgramInfoLog(p) }
            return p
        }

        private const val BG_VS = """
attribute vec2 aPos;
attribute vec2 aUv;
varying vec2 vUv;
void main() { vUv = aUv; gl_Position = vec4(aPos, 0.0, 1.0); }
"""
        private const val BG_FS = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES uTex;
varying vec2 vUv;
void main() { gl_FragColor = texture2D(uTex, vUv); }
"""
        private const val MESH_VS = """
uniform mat4 uMvp;
uniform mat4 uModel;
attribute vec3 aPos;
attribute vec3 aNrm;
attribute vec3 aCol;
varying vec3 vCol;
varying vec3 vNrm;
void main() { vCol = aCol; vNrm = mat3(uModel) * aNrm; gl_Position = uMvp * vec4(aPos, 1.0); }
"""
        private const val MESH_FS = """
precision mediump float;
uniform vec3 uLight;
varying vec3 vCol;
varying vec3 vNrm;
void main() {
  float d = abs(dot(normalize(vNrm), normalize(uLight)));
  gl_FragColor = vec4(vCol * (0.8 + 0.2 * d), 1.0);
}
"""
        /** v0.70.0：写真を貼った面（保存した GLB と同じく照明は弱く、陰影は 0.8＋0.2） */
        private const val TEX_VS = """
uniform mat4 uMvp;
uniform mat4 uModel;
attribute vec3 aPos;
attribute vec3 aNrm;
attribute vec2 aUv;
varying vec2 vUv;
varying vec3 vNrm;
void main() { vUv = aUv; vNrm = mat3(uModel) * aNrm; gl_Position = uMvp * vec4(aPos, 1.0); }
"""
        private const val TEX_FS = """
precision mediump float;
uniform vec3 uLight;
uniform sampler2D uTex;
varying vec2 vUv;
varying vec3 vNrm;
void main() {
  float d = abs(dot(normalize(vNrm), normalize(uLight)));
  vec4 c = texture2D(uTex, vUv);
  if (c.a < 0.5) discard; // 透ける層のすき間
  gl_FragColor = vec4(c.rgb * (0.8 + 0.2 * d), 1.0);
}
"""
        private const val OV_VS = """
uniform mat4 uMvp;
uniform float uSize;
attribute vec3 aPos;
attribute vec3 aCol;
varying vec3 vCol;
void main() { vCol = aCol; gl_Position = uMvp * vec4(aPos, 1.0); gl_PointSize = uSize; }
"""
        private const val OV_FS = """
precision mediump float;
varying vec3 vCol;
uniform vec4 uTint;
void main() { gl_FragColor = uTint.a > 0.0 ? uTint : vec4(vCol, 1.0); }
"""
    }
}
