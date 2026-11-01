package com.myfilmcamera.abtest

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.myfilmcamera.render.PreviewRenderer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * A/B 試験の台：合成した高感度の場面（同じ種なら同じノイズ）を、その版の PreviewRenderer（実物のコード）に通す。
 * 同じ場面のノイズなし・NR なしを別のレンダラーに通したものを基準にして、残るノイズ・揺らぎ・細部・残像を数える。
 * 本体（ISP）の処理は再現しない（ノイズの量と、ISP の NR が入ったときに細かい粒が減ることだけを模す）。
 * 版ごとに違うもの（ジャイロ）はリフレクションで触る。
 */

private const val TAG = "AbTest"
private const val W = 1440
private const val H = 1080
private const val EXP_NS = 30_000_000L
private const val FRAME_NS = 33_333_333L
private const val WARM = 45
private const val CROP = 48

private class Egl {
    val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    val cfg: EGLConfig

    init {
        val v = IntArray(2)
        check(EGL14.eglInitialize(dpy, v, 0, v, 1))
        val attr = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT or EGL14.EGL_WINDOW_BIT, EGL14.EGL_NONE,
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(dpy, attr, 0, cfgs, 0, 1, n, 0) && n[0] > 0) { "no EGL config" }
        cfg = cfgs[0]!!
    }

    fun context(): EGLContext = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT,
        intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0).also { check(it != EGL14.EGL_NO_CONTEXT) }
    fun pbuffer(w: Int, h: Int): EGLSurface = EGL14.eglCreatePbufferSurface(dpy, cfg,
        intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
    fun window(s: Surface): EGLSurface = EGL14.eglCreateWindowSurface(dpy, cfg, s, intArrayOf(EGL14.EGL_NONE), 0)
        .also { check(it != EGL14.EGL_NO_SURFACE) { "window surface ${EGL14.eglGetError()}" } }
    fun current(s: EGLSurface, c: EGLContext) = check(EGL14.eglMakeCurrent(dpy, s, s, c)) { "makeCurrent ${EGL14.eglGetError()}" }
}

/** 合成の場面を描く（映像の入力側）。noise = 0 でノイズなし */
private class Producer(val egl: Egl) {
    val ctx = egl.context()
    private val pb = egl.pbuffer(16, 16)
    private var prog = 0
    private val loc = HashMap<String, Int>()

    init {
        egl.current(pb, ctx)
        prog = program(VS, FS)
    }

    private fun u(n: String) = loc.getOrPut(n) { GLES30.glGetUniformLocation(prog, n) }

    fun draw(target: EGLSurface, ts: Long, f: FrameParams, noise: Boolean, isp: Boolean, frame: Int, seed: Int) {
        egl.current(target, ctx)
        GLES30.glViewport(0, 0, W, H)
        GLES30.glUseProgram(prog)
        GLES30.glUniform2f(u("uOff"), f.offX, f.offY)
        GLES30.glUniform1f(u("uSigma"), if (noise) sqrt(f.iso / 100f) / 255f else 0f)
        GLES30.glUniform1f(u("uIsp"), if (isp) 1f else 0f)
        GLES30.glUniform1ui(u("uFrame"), frame)
        GLES30.glUniform1ui(u("uSeed"), seed)
        GLES30.glUniform1f(u("uGain"), f.gain)
        GLES30.glUniform3f(u("uObj"), f.objX, f.objY, if (f.obj) 1f else 0f)
        GLES30.glUniform1f(u("uHi"), if (f.hi) 1f else 0f)
        val a = GLES30.glGetAttribLocation(prog, "aPos")
        GLES30.glEnableVertexAttribArray(a)
        GLES30.glVertexAttribPointer(a, 2, GLES30.GL_FLOAT, false, 0, QUAD)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(a)
        EGLExt.eglPresentationTimeANDROID(egl.dpy, target, ts)
        check(EGL14.eglSwapBuffers(egl.dpy, target)) { "swap ${EGL14.eglGetError()}" }
    }

    fun release() {
        EGL14.eglMakeCurrent(egl.dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(egl.dpy, pb)
        EGL14.eglDestroyContext(egl.dpy, ctx)
    }

    companion object {
        val QUAD = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

        fun program(vs: String, fs: String): Int {
            fun sh(t: Int, s: String): Int {
                val id = GLES30.glCreateShader(t)
                GLES30.glShaderSource(id, s)
                GLES30.glCompileShader(id)
                val ok = IntArray(1)
                GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { "shader: " + GLES30.glGetShaderInfoLog(id) }
                return id
            }
            val p = GLES30.glCreateProgram()
            GLES30.glAttachShader(p, sh(GLES30.GL_VERTEX_SHADER, vs))
            GLES30.glAttachShader(p, sh(GLES30.GL_FRAGMENT_SHADER, fs))
            GLES30.glLinkProgram(p)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "link: " + GLES30.glGetProgramInfoLog(p) }
            return p
        }

        const val VS = """#version 300 es
in vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""
        // 場面（線形の明るさ）：平ら（4段）・草のような細かい模様・縁（市松）と細い線・なだらかな階調・明るい窓。
        // ノイズはセンサーの位置に固定（場面を動かしてもノイズは動かない）：細かい粒（1画素）＋まだら（3画素の格子を補間）。
        // ISP の NR が入ると細かい粒を 0.45 倍、まだらを 0.8 倍に。暗いほどノイズが大きい（エンコード後で）
        const val FS = """#version 300 es
precision highp float;
precision highp int;
uniform vec2 uOff;
uniform float uSigma;
uniform float uIsp;
uniform uint uFrame;
uniform uint uSeed;
uniform float uGain;
uniform vec3 uObj;
uniform float uHi;
out vec4 o;
uint hh(uint x) { x ^= x >> 16; x *= 0x7feb352du; x ^= x >> 15; x *= 0x846ca68bu; x ^= x >> 16; return x; }
float u01(uint x) { return float(hh(x) >> 8) * (1.0 / 16777216.0); }
float gauss(uint k) { float a = u01(k); float b = u01(k ^ 0x9e3779b9u); return sqrt(-2.0 * log(max(a, 1e-7))) * cos(6.2831853 * b); }
uint key(ivec2 q, uint ch) { return hh(uint(q.x) * 73856093u ^ uint(q.y) * 19349663u ^ ch * 83492791u ^ uFrame * 2654435761u ^ uSeed * 97531u); }
float h2(ivec2 q) { return u01(uint(q.x) * 1664525u + uint(q.y) * 1013904223u + 12345u); }
float vn(vec2 p) {
    vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f); ivec2 q = ivec2(i);
    return mix(mix(h2(q), h2(q + ivec2(1, 0)), f.x), mix(h2(q + ivec2(0, 1)), h2(q + ivec2(1, 1)), f.x), f.y);
}
vec3 scene(vec2 p) {
    vec2 m = mod(p, vec2(1600.0, 1200.0));
    float band = floor(m.y / 300.0);
    vec3 c;
    if (m.x < 400.0) {
        float lv = band < 0.5 ? 0.012 : band < 1.5 ? 0.05 : band < 2.5 ? 0.13 : 0.3;
        c = vec3(lv) * vec3(1.0, 0.97, 0.92);
    } else if (m.x < 800.0) {
        float t = 0.5 * vn(m / 2.0) + 0.3 * vn(m / 5.0) + 0.2 * vn(m / 13.0);
        c = vec3(0.05, 0.09, 0.03) * (0.4 + 1.6 * t) * (band < 1.5 ? 1.0 : 2.2);
    } else if (m.x < 1200.0) {
        if (band < 1.5) { float ch = mod(floor(m.x / 24.0) + floor(m.y / 24.0), 2.0); c = vec3(mix(0.03, 0.28, ch)); }
        else { float ln = step(mod(m.x, 6.0), 1.5); c = vec3(mix(0.2, 0.035, ln)) * vec3(1.0, 0.95, 0.9); }
    } else {
        float g = (m.x - 1200.0) / 400.0;
        c = vec3(0.015 + 0.25 * g * g) * vec3(0.9, 1.0, 1.1) + 0.04 * vn(m / 40.0);
        if (uHi > 0.5 && band > 0.5 && band < 1.5 && m.x > 1405.0 && m.y > 320.0 && m.y < 515.0) c = vec3(3.0);
    }
    return c;
}
float enc(float l) { l = clamp(l, 0.0, 1.0); return l <= 0.0031308 ? 12.92 * l : 1.055 * pow(l, 1.0 / 2.4) - 0.055; }
void main() {
    vec2 px = gl_FragCoord.xy - 0.5;
    vec3 lin = scene(px + uOff) * uGain;
    if (uObj.z > 0.5) {
        vec2 d = px - uObj.xy;
        if (dot(d, d) < 80.0 * 80.0) { float ch = mod(floor(d.x / 8.0) + floor(d.y / 8.0), 2.0); lin = vec3(mix(0.04, 0.25, ch)) * vec3(1.0, 0.9, 0.8); }
    }
    vec3 e = vec3(enc(lin.r), enc(lin.g), enc(lin.b));
    if (uSigma > 0.0) {
        ivec2 ip = ivec2(px);
        vec2 g = px / 3.0; ivec2 c0 = ivec2(floor(g)); vec2 f = fract(g);
        float ff = uIsp > 0.5 ? 0.45 : 1.0;
        float fb = uIsp > 0.5 ? 0.8 : 1.0;
        for (int ch = 0; ch < 3; ch++) {
            uint uc = uint(ch);
            float fine = gauss(key(ip, uc));
            float b = mix(mix(gauss(key(c0, uc + 4u)), gauss(key(c0 + ivec2(1, 0), uc + 4u)), f.x),
                          mix(gauss(key(c0 + ivec2(0, 1), uc + 4u)), gauss(key(c0 + ivec2(1, 1), uc + 4u)), f.x), f.y) * 1.6;
            float s = uSigma * (1.3 - 0.6 * e[ch]);
            e[ch] += s * (0.75 * ff * fine + 0.66 * fb * b);
        }
    }
    o = vec4(clamp(e, 0.0, 1.0), 1.0);
}
"""
    }
}

class FrameParams(
    var offX: Float = 0f, var offY: Float = 0f, var iso: Int = 3200, var gain: Float = 1.3f,
    var objX: Float = 0f, var objY: Float = 0f, var obj: Boolean = false, var hi: Boolean = false,
    /** ジャイロの角速度 [rad/s]（端末の軸）。古い版だけが使う */
    var gyro: FloatArray = FloatArray(3),
)

/** 1つのレンダラー（その版のコード）と、その入力（SurfaceTexture）・出力（pbuffer） */
private class Lane(val egl: Egl, view: GLSurfaceView, nr: Boolean, prod: Producer) {
    val ctx = egl.context()
    val pb = egl.pbuffer(W, H)
    val r = PreviewRenderer(view) {}
    val st: SurfaceTexture
    val surface: Surface
    val prodSurf: EGLSurface
    val buf: ByteBuffer = ByteBuffer.allocateDirect(W * H * 4).order(ByteOrder.nativeOrder())
    val gyro: Any?
    var tsMismatch = 0

    init {
        egl.current(pb, ctx)
        r.textureSize = W to H
        r.textureAspect = W.toFloat() / H
        r.rotationDegrees = 0
        r.nrEnabled = nr
        r.sharpness = if (nr) 2 else 0
        r.noiseSource = "0"
        r.noiseScale = 1f
        r.onSurfaceCreated(null, null)
        r.onSurfaceChanged(null, W, H)
        st = PreviewRenderer::class.java.getDeclaredField("surfaceTexture").apply { isAccessible = true }.get(r) as SurfaceTexture
        st.setOnFrameAvailableListener(null)
        st.setDefaultBufferSize(W, H)
        surface = Surface(st)
        prodSurf = egl.window(surface)
        // 古い版：ジャイロ（GyroWarp）を作り、焦点距離の比を入れる（新しい版にはない）
        gyro = runCatching {
            val cls = Class.forName("com.myfilmcamera.render.GyroWarp")
            val g = cls.getConstructor(Context::class.java).newInstance(InstrumentationRegistry.getInstrumentation().targetContext)
            PreviewRenderer::class.java.getMethod("setGyro", cls).invoke(r, g)
            PreviewRenderer::class.java.getMethod("setGyroFu", Float::class.javaPrimitiveType).invoke(r, 0.75f)
            g
        }.getOrNull()
    }

    private val setPanRate = runCatching { PreviewRenderer::class.java.getMethod("setPanRate", Float::class.javaPrimitiveType) }.getOrNull()
    var panRate = 0f
    private var gyroT = 0L
    /** ジャイロの記録に、gyroT から t までの角速度を 200Hz で書き足す（古い版だけ） */
    fun feedGyro(t: Long, w: FloatArray) {
        val g = gyro ?: return
        val cls = g.javaClass
        fun f(n: String) = cls.getDeclaredField(n).apply { isAccessible = true }
        val lock = f("lock").get(g)
        val tsA = f("ts").get(g) as LongArray
        @Suppress("UNCHECKED_CAST") val wA = f("w").get(g) as Array<FloatArray>
        val headF = f("head"); val countF = f("count")
        synchronized(lock!!) {
            var head = headF.getInt(g); var count = countF.getInt(g)
            if (gyroT == 0L) gyroT = t - 100_000_000L
            while (gyroT <= t + 10_000_000L) {
                tsA[head] = gyroT; wA[head][0] = w[0]; wA[head][1] = w[1]; wA[head][2] = w[2]
                head = (head + 1) % tsA.size
                if (count < tsA.size) count++
                gyroT += 5_000_000L
            }
            headF.setInt(g, head); countF.setInt(g, count)
        }
    }

    fun render(ts: Long, iso: Int, isp: Boolean) {
        r.sensorIso = iso
        r.ispNr = isp
        // 新しい版（v0.46.2〜）：振りの速さ（ジャイロ）をそのまま渡す
        setPanRate?.invoke(r, panRate)
        r.onSensorResult(ts, EXP_NS, iso, 100, 0f)
        egl.current(pb, ctx)
        r.onDrawFrame(null)
        if (st.timestamp != ts) tsMismatch++
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        buf.clear()
        GLES30.glReadPixels(0, 0, W, H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
    }

    fun luma(out: IntArray) {
        buf.position(0)
        for (i in 0 until W * H) {
            val rr = buf.get().toInt() and 0xFF; val gg = buf.get().toInt() and 0xFF; val bb = buf.get().toInt() and 0xFF; buf.get()
            out[i] = (77 * rr + 150 * gg + 29 * bb + 128) shr 8
        }
    }

    fun release() {
        egl.current(pb, ctx)
        runCatching { st.release() }
        surface.release()
        EGL14.eglMakeCurrent(egl.dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(egl.dpy, prodSurf)
        EGL14.eglDestroySurface(egl.dpy, pb)
        EGL14.eglDestroyContext(egl.dpy, ctx)
        runCatching { gyro?.javaClass?.getMethod("release")?.invoke(gyro) }
    }
}

/** JSON に入れられない値（NaN・無限大）は null にする */
private fun jn(d: Double): Any = if (d.isNaN() || d.isInfinite()) JSONObject.NULL else d

private class Acc { var n = 0L; var s = 0.0; fun add(v: Double) { s += v; n++ }; fun rms() = if (n > 0) sqrt(s / n) else Double.NaN }

/** 積分画像（(W+1)×(H+1)） */
private fun integral(src: IntArray, sq: Boolean, out: LongArray) {
    val w1 = W + 1
    for (x in 0..W) out[x] = 0
    for (y in 0 until H) {
        var row = 0L
        out[(y + 1) * w1] = 0
        for (x in 0 until W) {
            val v = src[y * W + x].toLong()
            row += if (sq) v * v else v
            out[(y + 1) * w1 + x + 1] = out[y * w1 + x + 1] + row
        }
    }
}

private fun box(I: LongArray, x: Int, y: Int, r: Int): Double {
    val w1 = W + 1
    val x0 = x - r; val y0 = y - r; val x1 = x + r + 1; val y1 = y + r + 1
    val s = I[y1 * w1 + x1] - I[y0 * w1 + x1] - I[y1 * w1 + x0] + I[y0 * w1 + x0]
    return s.toDouble() / ((2 * r + 1) * (2 * r + 1))
}

@RunWith(AndroidJUnit4::class)
class AbTest {
    private val scenes = listOf("static" to 150, "handheld" to 150, "isoramp" to 360, "pan" to 180, "expsteps" to 150)

    private fun plan(scene: String, frames: Int, seed: Int): List<FrameParams> {
        val rnd = java.util.Random(seed * 1000L + scene.hashCode())
        val out = ArrayList<FrameParams>()
        var jx = 0f; var jy = 0f; var gx = 0f; var gy = 0f
        var isoStep = 0f
        for (i in 0 until frames) {
            val f = FrameParams()
            when (scene) {
                "static" -> f.iso = 3200
                "handheld" -> {
                    // 手持ち：OIS の後に残る像の揺れ（約 0.3 px）と、ジャイロの角速度（約 1.5°/s）
                    jx = 0.9f * jx + (rnd.nextGaussian() * 0.13).toFloat(); jy = 0.9f * jy + (rnd.nextGaussian() * 0.13).toFloat()
                    gx = 0.8f * gx + (rnd.nextGaussian() * 0.016).toFloat(); gy = 0.8f * gy + (rnd.nextGaussian() * 0.016).toFloat()
                    f.offX = 300f + jx; f.offY = 100f + jy; f.iso = 3200
                    f.gyro = floatArrayOf(gx, gy, 0.3f * gx)
                }
                "isoramp" -> {
                    // 場面がゆっくり暗くなり、AE が感度を 400 → 6400 → 400 と上げ下げする（明るさは一定）
                    val u = i.toFloat() / (frames - 1)
                    val tri = if (u < 0.5f) u * 2 else (1 - u) * 2
                    f.iso = (400f * 16f.pow(tri)).toInt()
                }
                "pan" -> {
                    // 止まる → 横に振る（6 px/コマ）→ 止まる。物が横切る。明るい窓が出入りし、明部保護が入り切りする
                    val p = when { i < 30 -> 0f; i < 120 -> (i - 30) * 6f; else -> 540f }
                    f.offX = p; f.iso = 1600; f.gain = 0.7f; f.hi = true
                    f.obj = true; f.objX = 100f + i * 7f; f.objY = 540f
                    val rate = if (i in 30 until 120) 6f / (0.75f * W) / (FRAME_NS / 1e9f) else 0f
                    f.gyro = floatArrayOf(0f, rate, 0f)
                }
                "expsteps" -> {
                    // AE が 1/4 EV ずつ行き来する（0.5 秒ごと）。入力の明るさも段で変わる
                    if (i > 0 && i % 15 == 0) isoStep = (isoStep + if (rnd.nextBoolean()) 0.25f else -0.25f).coerceIn(-0.75f, 0.75f)
                    f.iso = (2000f * 2f.pow(isoStep)).toInt()
                    f.gain = 1.3f * 2f.pow(isoStep)
                }
            }
            out += f
        }
        return out
    }

    @Test
    fun run() {
        val args = InstrumentationRegistry.getArguments()
        val ver = args.getString("ver") ?: "x"
        val ispOn = args.getString("ispOn")?.toInt() ?: 1600
        val ispOff = args.getString("ispOff")?.toInt() ?: 1100
        val seeds = args.getString("seeds")?.toInt() ?: 3
        val only = args.getString("scenes")?.takeIf { it != "all" }?.split(",")
        val frameDiv = args.getString("frameDiv")?.toInt() ?: 1
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val outDir = File(ctx.getExternalFilesDir(null), "abtest").apply { mkdirs() }
        var view: GLSurfaceView? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { view = GLSurfaceView(ctx) }
        val egl = Egl()
        val all = JSONArray()
        for ((scene, nFull) in scenes) {
            if (only != null && scene !in only) continue
            val frames = maxOf(WARM + 15, nFull / frameDiv)
            for (seed in 0 until seeds) {
                val t0 = System.currentTimeMillis()
                val res = runOne(egl, view!!, scene, frames, seed, ispOn, ispOff, outDir, ver)
                res.put("ms_per_frame", jn((System.currentTimeMillis() - t0).toDouble() / frames))
                all.put(res)
                File(outDir, "results-$ver.json").writeText(JSONObject().put("ver", ver).put("ispOn", ispOn).put("ispOff", ispOff).put("runs", all).toString())
                Log.i(TAG, "done $scene seed$seed ${res.toString().take(400)}")
            }
        }
    }

    private fun runOne(egl: Egl, view: GLSurfaceView, scene: String, frames: Int, seed: Int, ispOn: Int, ispOff: Int, outDir: File, ver: String): JSONObject {
        val plan = plan(scene, frames, seed)
        val prod = Producer(egl)
        val test = Lane(egl, view, true, prod)
        val ref = Lane(egl, view, false, prod)
        val y = IntArray(W * H); val rr = IntArray(W * H)
        val yp = IntArray(W * H); val rp = IntArray(W * H)
        val rHist = Array(3) { IntArray(W * H) }
        val e = IntArray(W * H)
        val iR = LongArray((W + 1) * (H + 1)); val iR2 = LongArray((W + 1) * (H + 1))
        val iE = LongArray((W + 1) * (H + 1)); val iY = LongArray((W + 1) * (H + 1))
        val noiseMid = Acc(); val noiseDark = Acc(); val texErr = Acc(); val fluctMid = Acc(); val fluctDark = Acc(); val ghost = Acc()
        var sYR = 0.0; var sRR = 0.0; var sYY = 0.0
        val sMeanY = JSONArray(); val sMeanR = JSONArray(); val sStr = JSONArray(); val sY0 = JSONArray(); val sTsig = JSONArray()
        val sGain = JSONArray(); val sIso = JSONArray(); val sIsp = JSONArray(); val sFlat = JSONArray()
        var isp = false
        val base = System.nanoTime()
        val snap = if (scene == "pan") minOf(frames - 1, 75) else frames - 5
        for (i in 0 until frames) {
            val f = plan[i]
            isp = if (isp) f.iso > ispOff else f.iso >= ispOn
            val ts = base + i * FRAME_NS
            val dBoot = android.os.SystemClock.elapsedRealtimeNanos() - System.nanoTime()
            test.feedGyro(ts + dBoot, f.gyro)
            test.panRate = sqrt(f.gyro[0] * f.gyro[0] + f.gyro[1] * f.gyro[1] + 0.25f * f.gyro[2] * f.gyro[2])
            prod.draw(test.prodSurf, ts, f, true, isp, i, seed + 1)
            test.render(ts, f.iso, isp)
            prod.draw(ref.prodSurf, ts, f, false, isp, i, seed + 1)
            ref.render(ts, f.iso, isp)
            test.luma(y); ref.luma(rr)
            sStr.put(jn(test.r.noiseStrength.toDouble()))
            sY0.put(jn(((test.r.shownProfile?.luma?.get(0) ?: 0f) * 255f).toDouble()))
            sTsig.put(jn((test.r.temporalSig * 255f).toDouble()))
            sGain.put(jn((test.r.meteredGainEv + test.r.expCompEv).toDouble()))
            sIso.put(f.iso); sIsp.put(if (isp) 1 else 0)
            // 指標
            for (k in 0 until W * H) e[k] = y[k] - rr[k]
            integral(rr, false, iR); integral(rr, true, iR2); integral(e, false, iE); integral(y, false, iY)
            var my = 0.0; var mr = 0.0; var nm = 0L
            val counted = i >= WARM
            var fm = 0.0; var fn = 0L
            for (yy in CROP until H - CROP) for (xx in CROP until W - CROP) {
                val k = yy * W + xx
                my += y[k]; mr += rr[k]; nm++
                if (!counted) continue
                val m7 = box(iR, xx, yy, 3)
                val sd = sqrt(maxOf(0.0, box(iR2, xx, yy, 3) - m7 * m7))
                val ehp = e[k] - box(iE, xx, yy, 7)
                val rv = rr[k]
                if (sd < 0.8) {
                    val d = ((y[k] - yp[k]) - (rv - rp[k])).toDouble()
                    if (rv < 40) { noiseDark.add(ehp * ehp); fluctDark.add(d * d) }
                    else if (rv <= 200) { noiseMid.add(ehp * ehp); fluctMid.add(d * d); fm += d * d; fn++ }
                } else if (sd > 6) {
                    texErr.add(ehp * ehp)
                    val hY = y[k] - box(iY, xx, yy, 2); val hR = rv - box(iR, xx, yy, 2)
                    sYR += hY * hR; sRR += hR * hR; sYY += hY * hY
                }
                if (abs(rv - rHist[2][k]) > 12) ghost.add((e[k] * e[k]).toDouble())
            }
            sMeanY.put(jn(my / nm)); sMeanR.put(jn(mr / nm)); sFlat.put(jn(if (fn > 0) sqrt(fm / fn) else Double.NaN))
            if (i == snap && seed == 0) saveCrop(test, ref, File(outDir, "$ver-$scene.png"))
            System.arraycopy(y, 0, yp, 0, y.size); System.arraycopy(rr, 0, rp, 0, rr.size)
            val last = rHist[2]; rHist[2] = rHist[1]; rHist[1] = rHist[0]; rHist[0] = last
            System.arraycopy(rr, 0, rHist[0], 0, rr.size)
            if (i % 20 == 0) Log.i(TAG, "$scene seed$seed frame $i/$frames str=${test.r.noiseStrength} y0=${test.r.shownProfile?.luma?.get(0)?.times(255)} tsig=${test.r.temporalSig * 255}")
        }
        val o = JSONObject()
        o.put("scene", scene).put("seed", seed).put("frames", frames)
        o.put("noise_flat_mid", jn(noiseMid.rms())).put("noise_flat_dark", jn(noiseDark.rms())).put("err_texture", jn(texErr.rms()))
        o.put("fluct_flat_mid", jn(fluctMid.rms())).put("fluct_flat_dark", jn(fluctDark.rms())).put("err_moving", jn(ghost.rms()))
        o.put("detail_corr", jn(sYR / sqrt(sRR * sYY))).put("detail_gain", jn(sYR / sRR))
        o.put("ts_mismatch", test.tsMismatch + ref.tsMismatch)
        o.put("s_meanY", sMeanY).put("s_meanR", sMeanR).put("s_strength", sStr).put("s_y0", sY0).put("s_tsig", sTsig)
        o.put("s_gain", sGain).put("s_iso", sIso).put("s_isp", sIsp).put("s_fluct", sFlat)
        test.release(); ref.release(); prod.release()
        return o
    }

    private fun saveCrop(test: Lane, ref: Lane, file: File) {
        val cw = 640; val ch = 400
        val x0 = (W - cw) / 2; val y0 = (H - ch) / 2
        val bmp = Bitmap.createBitmap(cw * 2, ch, Bitmap.Config.ARGB_8888)
        for ((li, lane) in listOf(test, ref).withIndex()) for (yy in 0 until ch) for (xx in 0 until cw) {
            val k = ((H - 1 - (y0 + yy)) * W + x0 + xx) * 4
            val r = lane.buf.get(k).toInt() and 0xFF; val g = lane.buf.get(k + 1).toInt() and 0xFF; val b = lane.buf.get(k + 2).toInt() and 0xFF
            bmp.setPixel(li * cw + xx, yy, (0xFF shl 24) or (r shl 16) or (g shl 8) or b)
        }
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }
}
