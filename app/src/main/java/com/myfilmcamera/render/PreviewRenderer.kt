package com.myfilmcamera.render

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.Surface
import com.myfilmcamera.camera.CameraController
import com.myfilmcamera.camera.Metering
import com.myfilmcamera.tone.SceneWindow
import com.myfilmcamera.tone.ToneCurve
import com.myfilmcamera.tone.ToneParams
import com.myfilmcamera.tone.Transfer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.pow

/** ヒストグラム（仕上がりの輝度）と、標準露出からのずれ [EV] */
class MeterInfo(val histogram: IntArray = IntArray(0), val offsetEv: Float = 0f)

/**
 * カメラのプレビューを受け取り、撮影と同じトーン処理をかけて表示する。
 * あわせてアプリ側の測光を行い、デジタルゲインを決める。
 *
 * 測光：ISPの出力を線形に戻した輝度の対数平均を測り、それが「18%グレー × 2^露出補正」に
 * 来るようゲインを決める。PixelのAEが暗めに露出を決めても、明るい被写体に引っ張られても、
 * 画面全体の明るさがそろう。ISPの露出は変えないので、ハイライトのヘッドルームは減らない。
 *
 * GLスレッドで SurfaceTexture を作り、onSurfaceTextureReady でメインスレッド側へ渡す。
 *
 * 動画：録画中は、画面に描いたのと同じ仕上がりを録画用のサーフェス（MediaRecorder）にも描く。
 * 4:3 の映像の上下を切り落として 16:9 にする。
 */
class PreviewRenderer(
    private val view: GLSurfaceView,
    private val onSurfaceTextureReady: (SurfaceTexture) -> Unit,
) : GLSurfaceView.Renderer {

    /** 選んでいる絵作り。白点・黒点は場面に合わせてこの値から狭める */
    @Volatile var tone: ToneParams = ToneParams.STANDARD
        set(value) {
            if (value == field) return
            field = value
            windowH = value.highlightEv
            windowS = value.shadowEv
            curve = ToneCurve(value)
        }
    /** いま使っているトーンカーブ（場面に合わせた窓）。撮影もこのカーブで仕上げる */
    @Volatile var curve: ToneCurve = ToneCurve(ToneParams.STANDARD)
        private set
    private var windowH = ToneParams.STANDARD.highlightEv
    private var windowS = ToneParams.STANDARD.shadowEv
    @Volatile var transfer: Transfer = Transfer.SRGB
    @Volatile var rotationDegrees: Int = 0
    /** ユーザーの露出補正 [EV]。測光の目標に足す */
    @Volatile var userEv: Float = 0f

    /** 測光モード */
    @Volatile var metering: Metering = Metering.EVALUATIVE
    /** プレビュー映像の縦横比（横÷縦、画面の向き）。4:3、電子手ぶれ補正の動画では 16:9 */
    @Volatile var textureAspect: Float = 4f / 3f
    /** タッチした位置（映像全体に対する 0〜1、左上原点）。そこを重く測る。null = 測光モードどおり */
    @Volatile var meterPoint: Pair<Float, Float>? = null
    /** M モードなど、ゲインを測光で動かさず固定するときの値 [EV]。null = 測光で決める */
    @Volatile var fixedGainEv: Float? = null
    /** AEロック中はゲインを止める */
    @Volatile var gainLocked: Boolean = false
    /** 測光のたびに素の輝度の対数平均 [EV] を渡す（GLスレッドから呼ぶ） */
    /** 測光結果：(素の輝度の平均 [EV], 明るい側の色成分 [EV]（評価測光以外は NaN）) */
    @Volatile var onMeter: ((Float, Float) -> Unit)? = null

    private val _meterInfo = MutableStateFlow(MeterInfo())
    /** ヒストグラムと露出メーター（UI表示用） */
    val meterInfo: StateFlow<MeterInfo> = _meterInfo

    /** 測光で決めたデジタルゲイン [EV]。撮影時もこの値を使う */
    @Volatile var meteredGainEv: Float = INITIAL_GAIN_EV
        private set
    /** 直近の測光値（素の輝度の対数平均）[EV] */
    @Volatile var lastMeterEv: Float = Float.NaN
        private set

    val digitalGain: Float get() = 2f.pow(meteredGainEv)

    private var surfaceTexture: SurfaceTexture? = null
    private var texId = 0
    private var program = 0
    private var meterProgram = 0
    private var meterFbo = 0
    private var meterTex = 0
    private val rawEvs = FloatArray(METER_W * METER_H)
    private val maxEvs = FloatArray(METER_W * METER_H)
    /** ハイライト優先で足しているゲイン [EV] */
    private var protectGainEv = 0f
    private val meterPixels: ByteBuffer = ByteBuffer.allocateDirect(METER_W * METER_H * 4).order(ByteOrder.nativeOrder())
    private var viewW = 1
    private var viewH = 1
    private val texMatrix = FloatArray(16)
    private var frame = 0
    private val loc = HashMap<String, Int>()
    private val meterLoc = HashMap<String, Int>()

    /** 録画先（MediaRecorder の入力）。GLスレッドだけが触る */
    private class Encoder(val surface: EGLSurface, val width: Int, val height: Int)
    private var encoder: Encoder? = null
    /** 録画の最初のコマを描いた時刻（端末の時計 [ms]）。0 = まだ描いていない。タイムコードの起点 */
    @Volatile var encoderFirstFrameMs: Long = 0L
        private set
    /** 録画の最初のコマのカメラのタイムスタンプ [ns]（ジャイロの記録と合わせる） */
    @Volatile var encoderFirstFrameTs: Long = 0L
        private set

    private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = buildProgram(Shaders.VERTEX, Shaders.FRAGMENT)
        meterProgram = buildProgram(Shaders.VERTEX, Shaders.METER_FRAGMENT)
        loc.clear()
        meterLoc.clear()

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        texId = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        // 測光用の小さなFBO
        GLES30.glGenTextures(1, ids, 0)
        meterTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, meterTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, METER_W, METER_H, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glGenFramebuffers(1, ids, 0)
        meterFbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, meterFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, meterTex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        encoder = null   // コンテキストが作り直されたので、以前の録画先は使えない

        surfaceTexture?.release()
        val st = SurfaceTexture(texId)
        st.setOnFrameAvailableListener { view.requestRender() }
        surfaceTexture = st
        view.post { onSurfaceTextureReady(st) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width
        viewH = height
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

        if (frame % METER_EVERY == 0) meter()

        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(program)
        bindCommon(program, loc)

        val c = curve.uniforms()
        GLES30.glUniform1f(u(program, loc, "uGain"), digitalGain)
        GLES30.glUniform1f(u(program, loc, "uH"), c[0])
        GLES30.glUniform1f(u(program, loc, "uS"), c[1])
        GLES30.glUniform1f(u(program, loc, "uLb"), c[2])
        GLES30.glUniform1f(u(program, loc, "uLw"), c[3])
        GLES30.glUniform1f(u(program, loc, "uT0"), c[4])
        GLES30.glUniform1f(u(program, loc, "uM"), c[5])
        GLES30.glUniform1f(u(program, loc, "uKToe"), c[6])
        GLES30.glUniform1f(u(program, loc, "uKMid"), c[7])
        GLES30.glUniform1f(u(program, loc, "uKShoulder"), c[8])
        GLES30.glUniform1f(u(program, loc, "uSat"), c[9])
        GLES30.glUniform3f(u(program, loc, "uLuma"), c[10], c[11], c[12])
        GLES30.glUniform1f(u(program, loc, "uSeed"), (frame % 64).toFloat())
        draw(program)
        encoder?.let {
            if (encoderFirstFrameMs == 0L) {
                encoderFirstFrameMs = System.currentTimeMillis()
                encoderFirstFrameTs = st.timestamp
            }
            drawToEncoder(it, st.timestamp)
        }
        frame++
    }

    /** 画面と同じ仕上がりを録画先にも描く（4:3 の上下を切り落として録画の縦横比に合わせる） */
    private fun drawToEncoder(enc: Encoder, timestampNs: Long) {
        val dpy = EGL14.eglGetCurrentDisplay()
        val ctx = EGL14.eglGetCurrentContext()
        val draw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val read = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        if (!EGL14.eglMakeCurrent(dpy, enc.surface, enc.surface, ctx)) return
        GLES30.glViewport(0, 0, enc.width, enc.height)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val sy = (enc.width.toFloat() / enc.height) / textureAspect
        GLES30.glUniform2f(u(program, loc, "uScale"), 1f, sy)
        draw(program)
        GLES30.glUniform2f(u(program, loc, "uScale"), 1f, 1f)
        // カメラの時刻は「起動からの時間（スリープ込み）」、MediaRecorder の音声は「スリープを含まない時計」。
        // そのまま渡すと映像だけが何日も後ろにずれるので、映像の時刻を音声と同じ時計に直す
        val now = System.nanoTime()
        val boot = android.os.SystemClock.elapsedRealtimeNanos()
        val pts = if (abs(timestampNs - boot) < abs(timestampNs - now)) timestampNs - (boot - now) else timestampNs
        EGLExt.eglPresentationTimeANDROID(dpy, enc.surface, pts)
        EGL14.eglSwapBuffers(dpy, enc.surface)
        EGL14.eglMakeCurrent(dpy, draw, read, ctx)
        GLES30.glViewport(0, 0, viewW, viewH)
    }

    /** 録画を始める：surface（MediaRecorder の入力）を録画先にする。結果は GL スレッドから返す */
    fun attachEncoder(surface: Surface, width: Int, height: Int, onResult: (Boolean) -> Unit) {
        view.queueEvent {
            val ok = runCatching {
                val dpy = EGL14.eglGetCurrentDisplay()
                // 画面用と同じ設定（録画可能な設定を選んである）でサーフェスを作る
                val id = IntArray(1)
                EGL14.eglQueryContext(dpy, EGL14.eglGetCurrentContext(), EGL14.EGL_CONFIG_ID, id, 0)
                val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
                val num = IntArray(1)
                EGL14.eglChooseConfig(dpy, intArrayOf(EGL14.EGL_CONFIG_ID, id[0], EGL14.EGL_NONE), 0, configs, 0, 1, num, 0)
                val cfg = configs[0] ?: error("EGLの設定が見つかりません")
                val es = EGL14.eglCreateWindowSurface(dpy, cfg, surface, intArrayOf(EGL14.EGL_NONE), 0)
                if (es == null || es == EGL14.EGL_NO_SURFACE) error("録画用サーフェスを作れません（${EGL14.eglGetError()}）")
                encoderFirstFrameMs = 0L
                encoderFirstFrameTs = 0L
                encoder = Encoder(es, width, height)
            }.onFailure { Log.e(TAG, "attachEncoder", it) }.isSuccess
            onResult(ok)
        }
    }

    /** 録画を止める：録画先への描画をやめてサーフェスを捨てる。終わったらラッチが下りる */
    fun detachEncoder(): CountDownLatch {
        val latch = CountDownLatch(1)
        view.queueEvent {
            encoder?.let { runCatching { EGL14.eglDestroySurface(EGL14.eglGetCurrentDisplay(), it.surface) } }
            encoder = null
            latch.countDown()
        }
        return latch
    }

    /** 小さなFBOに素の輝度（EV）を描き、読み戻して対数平均を求め、ゲインをなめらかに追従させる */
    private fun meter() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, meterFbo)
        GLES30.glViewport(0, 0, METER_W, METER_H)
        GLES30.glUseProgram(meterProgram)
        bindCommon(meterProgram, meterLoc)
        draw(meterProgram)

        meterPixels.clear()
        GLES30.glReadPixels(0, 0, METER_W, METER_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, meterPixels)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        val point = meterPoint
        val evaluative = metering == Metering.EVALUATIVE && point == null
        val weights = weightsFor(metering, point)
        var sum = 0f
        var wsum = 0f
        for (i in 0 until METER_W * METER_H) {
            val v = (meterPixels.get(i * 4).toInt() and 0xFF) / 255f
            val ev = v * 14f - 10f
            rawEvs[i] = ev
            maxEvs[i] = (meterPixels.get(i * 4 + 1).toInt() and 0xFF) / 255f * 14f - 10f
            // 評価測光：真っ黒な部分（黒い服など）は「影」として数え、平均を引き下げすぎないようにする。
            // そうしないと黒が画面を占めるほど露出が上がり、明るい部分が白飛びする
            val e = if (evaluative) maxOf(ev, DARK_FLOOR_EV) else ev
            sum += e * weights[i]
            wsum += weights[i]
        }
        val meanEv = sum / wsum
        lastMeterEv = meanEv
        // 明るい側の色成分（上位 2%）。評価測光のときだけ、白飛びを防ぐのに使う
        val hiEv = if (evaluative) SceneWindow.percentiles(maxEvs, HI_FRACTION).second else Float.NaN
        onMeter?.invoke(meanEv, hiEv)

        val fixed = fixedGainEv
        if (fixed != null) {
            // 白飛びを防ぐためにセンサーの露出を下げている分（評価測光）は、ゲインで中間〜暗部の明るさを戻し、
            // 明るい部分は白点を同じだけ広げて肩で受け止める（ハイライト優先）。暗い色が黒に沈まないようにするため
            if (!gainLocked) {
                val deficit = if (evaluative && hiEv > CameraController.HI_LIMIT_EV - HI_ACTIVE_MARGIN_EV)
                    ((userEv - fixed) - meanEv).coerceIn(0f, CameraController.MAX_PROTECT_EV) else 0f
                protectGainEv += (deficit - protectGainEv) * SMOOTHING
            }
            meteredGainEv = fixed + protectGainEv
        } else if (!gainLocked) {
            val target = (userEv - meanEv).coerceIn(MIN_GAIN_EV, MAX_GAIN_EV)
            meteredGainEv += (target - meteredGainEv) * SMOOTHING
        }

        // 白点・黒点：画面全体の輝度の分布から、許す割合だけがはみ出す位置を探す（AEロック中は止める）
        val base = tone
        if (base.clip > 0f && !gainLocked) {
            val (lo, hi) = SceneWindow.percentiles(rawEvs, base.clip)
            val widened = if (protectGainEv > 0.01f) base.copy(highlightEv = base.highlightEv + protectGainEv) else base
            val (h, sh) = SceneWindow.window(widened, lo + meteredGainEv, hi + meteredGainEv)
            windowH += (h - windowH) * SMOOTHING
            windowS += (sh - windowS) * SMOOTHING
            curve = ToneCurve(SceneWindow.apply(base, windowH, windowS))
        }

        // ヒストグラム：仕上がり（トーンカーブ後）の輝度で数える
        val c = curve
        val bins = IntArray(HIST_BINS)
        val g = meteredGainEv
        for (i in 0 until METER_W * METER_H) {
            val ev = (meterPixels.get(i * 4).toInt() and 0xFF) / 255f * 14f - 10f
            val out = c.outputEncoded(0.18f * 2f.pow(ev + g))
            bins[(out * HIST_BINS).toInt().coerceIn(0, HIST_BINS - 1)]++
        }
        _meterInfo.value = MeterInfo(
            histogram = bins,
            offsetEv = meanEv + g - userEv,
        )
    }

    private var weightCache: Pair<Pair<Metering, Pair<Float, Float>?>, FloatArray>? = null

    /**
     * 測光モードごとの重み（FBOの画素ごと）。画面の中心＝FBOの中心。
     * タッチした位置があれば、そこを中心に重く測る（AF枠と測光を連動させる）。FBOの行は下から上。
     */
    private fun weightsFor(m: Metering, point: Pair<Float, Float>?): FloatArray {
        val key = m to point
        weightCache?.let { if (it.first == key) return it.second }
        if (point != null) {
            val px = point.first - 0.5f
            val py = (1f - point.second) - 0.5f
            val w = FloatArray(METER_W * METER_H) { i ->
                val x = (i % METER_W + 0.5f) / METER_W - 0.5f
                val y = ((i / METER_W) + 0.5f) / METER_H - 0.5f
                val dx = (x - px) * METER_W / METER_H
                val dy = y - py
                kotlin.math.exp(-(dx * dx + dy * dy) / (2 * 0.12f * 0.12f)) + 0.03f
            }
            weightCache = key to w
            return w
        }
        val w = FloatArray(METER_W * METER_H) { i ->
            val x = (i % METER_W + 0.5f) / METER_W - 0.5f
            val y = ((i / METER_W) + 0.5f) / METER_H - 0.5f
            val dx = x * METER_W / METER_H // 縦横比をそろえた距離
            val d2 = dx * dx + y * y
            when (m) {
                Metering.EVALUATIVE -> 1f
                Metering.CENTER -> kotlin.math.exp(-d2 / (2 * 0.22f * 0.22f)) + 0.05f
                Metering.SPOT -> if (d2 < 0.06f * 0.06f) 1f else 0f
            }
        }
        weightCache = key to w
        return w
    }

    private fun bindCommon(p: Int, cache: HashMap<String, Int>) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glUniform1i(u(p, cache, "uTex"), 0)
        GLES30.glUniformMatrix4fv(u(p, cache, "uTexMatrix"), 1, false, texMatrix, 0)
        GLES30.glUniform1f(u(p, cache, "uRotation"), Math.toRadians(rotationDegrees.toDouble()).toFloat())
        GLES30.glUniform1i(u(p, cache, "uTransfer"), transfer.glslId)
        GLES30.glUniform2f(u(p, cache, "uScale"), 1f, 1f)
    }

    private fun draw(p: Int) {
        val aPos = GLES30.glGetAttribLocation(p, "aPos")
        GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(aPos)
    }

    private fun u(p: Int, cache: HashMap<String, Int>, name: String): Int =
        cache.getOrPut(name) { GLES30.glGetUniformLocation(p, name) }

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
        private const val METER_W = 64
        private const val METER_H = 48
        private const val METER_EVERY = 6        // 30fps で毎秒5回
        private const val SMOOTHING = 0.25f      // 1秒ほどで追従
        private const val INITIAL_GAIN_EV = 1.5f
        private const val MIN_GAIN_EV = -1f
        private const val MAX_GAIN_EV = 4f       // 暗い場面でノイズを持ち上げすぎない上限
        const val HIST_BINS = 48
        /** 評価測光で平均に入れる暗さの下限 [EV]（18%グレー基準）。これより暗い部分は同じ暗さとして数える */
        private const val DARK_FLOOR_EV = -2.5f
        /** 白飛びの判定に使う明るい側の割合 */
        private const val HI_FRACTION = 0.02f
        /** 明るい部分がこの幅まで上限に近ければ、白飛び防止が効いているとみなす */
        private const val HI_ACTIVE_MARGIN_EV = 0.5f
    }
}
