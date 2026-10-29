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
import com.myfilmcamera.process.NoiseReduction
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
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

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

    /** 選んでいる絵作り。白点・黒点はこの値（ネガ・モノクロは場面に合わせて狭める） */
    @Volatile var tone: ToneParams = ToneParams.STANDARD
        set(value) {
            if (value == field) return
            field = value
            windowH = value.highlightEv
            windowS = value.shadowEv
            shownH = windowH
            shownS = windowS
            curve = ToneCurve(value)
        }
    /** いま使っているトーンカーブ（場面に合わせた窓）。撮影もこのカーブで仕上げる */
    @Volatile var curve: ToneCurve = ToneCurve(ToneParams.STANDARD)
        private set
    private var windowH = ToneParams.STANDARD.highlightEv
    private var windowS = ToneParams.STANDARD.shadowEv
    /**
     * 画面に出している値。測光（6コマごと）で決めた目標へ、毎コマ少しずつ近づける。
     * 6コマごとに段で変えると、高感度で測光が揺れるときに 0.2 秒おきのチラつきになる
     */
    private var shownH = windowH
    private var shownS = windowS
    private var targetGainEv = CameraController.HEADROOM_EV
    private var tintTarget = 1f
    private val shownBlack = FloatArray(6)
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
    /** センサーの ISO（撮影結果から。ノイズリダクションの強さを決める） */
    @Volatile var sensorIso: Int = 0
    /** カメラ映像の大きさ（バッファの画素数）。ノイズリダクションの1画素の大きさに使う */
    @Volatile var textureSize: Pair<Int, Int> = 1440 to 1080
    /** いま使っているノイズのプロファイル（測った値、強さを掛ける前）。null = まだ測っていない */
    @Volatile var noiseProfile: NoiseReduction.Profile? = null
        private set
    /** ノイズの測定1回分（記録用）。プロファイルはなめらかにする前の生の値 */
    class NoiseSample(
        val cam: String, val scale: Float, val iso: Int, val gainEv: Float, val meanEv: Float,
        val strength: Float, val tint: Float, val profile: NoiseReduction.Profile, val width: Int, val height: Int,
    )
    /** ノイズを測るたびに呼ぶ（GLスレッドから） */
    @Volatile var onNoiseSample: ((NoiseSample) -> Unit)? = null

    /** ノイズリダクションの状態（詳細表示で画面に出す。実機での確認用） */
    @Volatile var nrDebug: String = "NR 測定待ち"
        private set
    /** measureNoise を呼んだ回数（表示用。増えなければ測定が動いていない） */
    private var nrCalls = 0
    /** ノイズリダクションの強さ（0〜1、実効 ISO と測ったノイズから） */
    @Volatile var noiseStrength: Float = 0f
        private set
    /** 測定で決めた強さ。表示に使う noiseStrength は毎コマ少しずつこれに近づける（約1秒ごとの段でチラつかないように） */
    private var strengthTarget = 0f
    /**
     * ズームでノイズが引き伸ばされた倍率（NoiseReduction.noiseScale、映像に実際にかかっている倍率から）。
     * 多重解像度の間隔と測るときの間引きをこれに合わせるので、ノイズのプロファイルはセンサーの画素の単位になり、
     * ズームを変えても同じものを使い続けられる（測り直さない）
     */
    @Volatile var noiseScale: Float = 1f
    /**
     * いま映像を撮っている物理カメラ（ズームで広角と超広角が切り替わる）。カメラごとにノイズが違うので、
     * プロファイルはカメラごとに覚えておき、切り替わったらそのカメラのものに替える（初めてなら最初の測定をそのまま使う）
     */
    @Volatile var noiseSource: String = ""
    private var lastSource = ""
    /** ISP のノイズリダクションを使っているか（ノイズの性質が変わるので、覚える単位を分ける） */
    @Volatile var ispNr: Boolean = false
    /** 覚える単位（カメラ｜ISO を 1/3 段で丸めた値｜ISP の NR）ごとの、最近の測定 */
    private val history = HashMap<String, ArrayDeque<NoiseReduction.Profile>>()
    /** 端末に保存してある、覚えたプロファイル（次に起動したときもここから始める） */
    private val learned = java.util.concurrent.ConcurrentHashMap<String, NoiseReduction.Profile>()
    /** 覚えたプロファイルが更新されたら呼ぶ（保存用、GLスレッドから） */
    @Volatile var onLearned: ((String, NoiseReduction.Profile) -> Unit)? = null
    private var lastKey = ""
    private var nLearn = 0

    /** 保存してあった覚えたプロファイルを読み込む */
    fun seedLearned(map: Map<String, NoiseReduction.Profile>) { learned.putAll(map) }

    private fun noiseKey(): String {
        val bin = (3f * kotlin.math.log2(maxOf(sensorIso, 25) / 100f)).roundToInt()
        // ズームの段（1・2・4・8倍）でも分ける。デジタルズームでは本体の拡大・処理でノイズの出方が変わり、
        // 1倍で覚えた値を 5倍で使うと 3〜4 分の1 に小さく見積もってしまう
        val zb = kotlin.math.log2(lastScale.coerceAtLeast(1f)).roundToInt()
        return "${lastSource.ifEmpty { "-" }}|$bin|${if (ispNr) 1 else 0}|z$zb"
    }

    /** その単位の、最近の測定と覚えた値から作る頑健なプロファイル。覚えた値は、測定が貯まるまで重みを持たせる */
    private fun robustFor(key: String): NoiseReduction.Profile? {
        val list = ArrayList<NoiseReduction.Profile>(history[key] ?: emptyList())
        learned[key]?.let { l -> repeat(maxOf(0, LEARN_SEED_WEIGHT - list.size)) { list.add(l) } }
        return if (list.isEmpty()) null else NoiseReduction.robustProfile(list, LEARN_QUANTILE)
    }
    private var cornerFbo = 0
    private var cornerTex = 0
    private val cornerPixels: ByteBuffer = ByteBuffer.allocateDirect(NOISE_N * NOISE_N * 4).order(ByteOrder.nativeOrder())
    private var lastScale = 1f
    /** 倍率が最後に変わった時刻。動いている間と止まった直後は測らない（古い倍率のコマを新しい間引きで測ると大きく狂う） */
    private var scaleChangedAt = 0L
    /** QR・バーコードの読み取り先。null = 読まない */
    @Volatile var scanner: com.myfilmcamera.scan.CodeScanner? = null
    /** AEロック中はゲイン（ハイライト優先の分）と白点・黒点を止める */
    @Volatile var gainLocked: Boolean = false
    /** 測光結果：(素の輝度の平均 [EV], 明るい側の色成分 [EV]（評価測光以外は NaN）) */
    @Volatile var onMeter: ((Float, Float) -> Unit)? = null

    private val _meterInfo = MutableStateFlow(MeterInfo())
    /** ヒストグラムと露出メーター（UI表示用） */
    val meterInfo: StateFlow<MeterInfo> = _meterInfo

    /**
     * アプリで掛けるデジタルゲイン [EV]。撮影時もこの値を使う。
     * = ヘッドルーム（固定 1EV）＋ ハイライト優先で露出を下げた分。
     * 明るさを決めるのはセンサーの露出（CameraController）だけで、ここは測光で追いかけない
     */
    @Volatile var meteredGainEv: Float = CameraController.HEADROOM_EV
        private set
    /** 直近の測光値（素の輝度の対数平均）[EV] */
    @Volatile var lastMeterEv: Float = Float.NaN
        private set

    val digitalGain: Float get() = 2f.pow(meteredGainEv)

    /*
     * 露出の段の打ち消し。アプリが露出（シャッター速度・ISO）を変えると、センサーの明るさは1コマで段になって変わる。
     * 撮影結果の露出量（露出時間 × ISO × 本体のデジタルゲイン）をコマの時刻で照らし合わせ、
     * 段の分をゲインで逆に打ち消してから、毎コマ少しずつ戻す（見た目の明るさはなめらかに変わる）。
     */
    private val expTs = LongArray(EXP_RING)
    private val expLog = FloatArray(EXP_RING)
    /** コマごとのピントの位置 [ディオプター = 1/m]（ブリージングの見積もり） */
    private val expFocus = FloatArray(EXP_RING)
    private val expTime = LongArray(EXP_RING)

    /** そのコマの露出時間 [ns]。分からなければ 0 */
    private fun exposureTimeFor(ts: Long): Long {
        synchronized(expLock) {
            for (i in 0 until EXP_RING) if (expTs[i] != 0L && abs(expTs[i] - ts) < EXP_MATCH_NS) return expTime[i]
        }
        return 0L
    }
    private var curExposureNs = 0L
    /** 時間方向の平均：いまの「今のコマの割合」と、1コマの間の画面の動きの見積もり（確認用） */
    @Volatile var temporalA: Float = 1f
        private set
    @Volatile var motionPx: Float = 0f
        private set

    /** そのコマのピントの位置。分からなければ NaN */
    private fun focusFor(ts: Long): Float {
        synchronized(expLock) {
            for (i in 0 until EXP_RING) if (expTs[i] != 0L && abs(expTs[i] - ts) < EXP_MATCH_NS) return expFocus[i]
        }
        return Float.NaN
    }

    /** 焦点距離 [m]（映しているカメラ） */
    @Volatile var focalM: Float = 0f
    private var lastFocus = Float.NaN
    private var curFocus = Float.NaN

    /** ピントの位置での像の大きさ（無限遠を 1）：薄いレンズの式 1/(1 − f·D) */
    private fun magnification(d: Float): Float {
        val f = focalM
        if (d.isNaN() || f <= 0f) return 1f
        return 1f / (1f - f * d.coerceIn(0f, 20f))
    }
    private var expHead = 0
    private val expLock = Any()
    private var expRef = Float.NaN
    /** 打ち消しのゲイン [EV]（表示・記録用） */
    @Volatile var expCompEv: Float = 0f
        private set
    /** 照らし合わせができたコマの割合（確認用） */
    @Volatile var expMatchRate: Float = 0f
        private set

    /** 撮影結果ごとに呼ぶ（カメラのスレッドから） */
    fun onSensorResult(timestampNs: Long, exposureNs: Long, iso: Int, boost: Int, focusDiopters: Float = 0f) {
        if (exposureNs <= 0 || iso <= 0) return
        val l = kotlin.math.log2(exposureNs.toDouble() * iso * (boost.coerceAtLeast(100) / 100.0)).toFloat()
        synchronized(expLock) {
            expTs[expHead] = timestampNs
            expLog[expHead] = l
            expFocus[expHead] = focusDiopters
            expTime[expHead] = exposureNs
            expHead = (expHead + 1) % EXP_RING
        }
    }

    private fun exposureFor(ts: Long): Float {
        synchronized(expLock) {
            for (i in 0 until EXP_RING) if (expTs[i] != 0L && abs(expTs[i] - ts) < EXP_MATCH_NS) return expLog[i]
            // 照らし合わせがほとんどできない端末（時刻の基準が違う・結果が遅い）では、いちばん新しい結果で代える
            if (expMatchRate < 0.3f) {
                val last = (expHead + EXP_RING - 1) % EXP_RING
                if (expTs[last] != 0L) return expLog[last]
            }
        }
        return Float.NaN
    }

    private fun updateExposureComp(ts: Long) {
        val exact = synchronized(expLock) { (0 until EXP_RING).any { expTs[it] != 0L && abs(expTs[it] - ts) < EXP_MATCH_NS } }
        expMatchRate += ((if (exact) 1f else 0f) - expMatchRate) * 0.02f
        val l = exposureFor(ts)
        // 結果がまだ届いていないコマは、前のコマの打ち消しのまま
        if (l.isNaN()) return
        if (expRef.isNaN() || abs(l - expRef) > EXP_RESET_EV) expRef = l
        else expRef += (l - expRef) * EXP_EASE
        expCompEv = (expRef - l).coerceIn(-EXP_RESET_EV, EXP_RESET_EV)
    }

    private var surfaceTexture: SurfaceTexture? = null
    private var texId = 0
    private var program = 0
    private var meterProgram = 0
    // 黒の底（色ずれ）の測定
    private var blackProgram = 0
    private val blackLoc = HashMap<String, Int>()
    private var blackFbo = 0
    private var blackTex = 0
    private val blackPixels: ByteBuffer = ByteBuffer.allocateDirect(64 * 48 * 4).order(ByteOrder.nativeOrder())
    private val blackLuma = FloatArray(64 * 48)
    /** 黒のずれ：0〜2 = 中央（本体の倍率を掛ける前）、3〜5 = 周辺で増える分（r² = 1 の四隅での値） */
    private val blackOff = FloatArray(6)
    private var blackTick = 0
    private var darkDesatTarget = 0f
    /** 本体の周辺減光の補正の倍率（CameraController.shadingMap）。黒のずれを場所ごとに引くのに使う */
    @Volatile var shading: com.myfilmcamera.process.ShadingMap? = null
    private var shadeTex = 0
    private var uploadedShading: com.myfilmcamera.process.ShadingMap? = null
    private val shadeBuf = FloatArray(3)

    /** アプリのノイズ処理（MENU で切って本体の処理だけと比べられる） */
    @Volatile var nrEnabled: Boolean = true
    /** シャープネスの設定（0 = 切、1 = 弱、2 = 中、3 = 強。process/Sharpen） */
    @Volatile var sharpness: Int = 2
    /** 測った適正値（プレビュー・動画）。キーは Sharpen.key */
    @Volatile var sharpBase: Map<String, Float> = emptyMap()
    /** シャープネスの校正中：シャープネスを切って、中央の斜めの境目から MTF を測る */
    @Volatile var sharpCalib: Boolean = false
    /** 校正の表示（画面に出す） */
    @Volatile var calibInfo: String = ""
        private set
    /** 最近の測定から決めた適正値（校正中だけ）。null = まだ測れていない */
    @Volatile var calibGain: Float? = null
        private set
    private val calibHistory = ArrayDeque<Float>()
    /** いまの映像の Sharpen.key */
    val sharpKey: String get() = com.myfilmcamera.process.Sharpen.key(lastSource, lastScale)
    private val sigN = FloatArray(3)
    /** 露出が端に張り付いて合わせきれない分 [EV]（CameraController.residualEv）。ゲインに足す */
    @Volatile var extraGainEv: Float = 0f
    private var appliedExtraEv = 0f
    /** 描画の時間（1コマの処理）と、実際のコマの間隔 [ms]。重さの確認用 */
    @Volatile var frameMs: Float = 0f
        private set
    @Volatile var frameIntervalMs: Float = 0f
        private set
    private var lastFrameStartNs = 0L
    /** 黒の底の色ずれ（線形 R・G・B）。写真の処理にも同じ値を渡す */
    @Volatile var blackLevel: FloatArray = FloatArray(6)
        private set
    /** 黒の近くで彩度を落とす強さ（0〜1） */
    @Volatile var darkDesat: Float = 0f
        private set
    private var meterFbo = 0
    private var meterTex = 0
    private var noiseProgram = 0
    private var noiseFbo = 0
    private var noiseTex = 0
    private val noiseLoc = HashMap<String, Int>()
    private val noisePixels: ByteBuffer = ByteBuffer.allocateDirect(NOISE_N * NOISE_N * 4).order(ByteOrder.nativeOrder())
    private var scanFbo = 0
    private var scanTex = 0
    private var scanW = 0
    private var scanH = 0
    private var scanPixels: ByteBuffer? = null
    private var atrousProgram = 0
    private val atrousLoc = HashMap<String, Int>()
    /** 多重解像度の中間画像（s0 = Y・色差に分けた元、s4 = いちばん粗い）と、その FBO */
    /** 0〜NR_LEVELS：多重解像度（0 は時間方向で平均した元）、RAW_SLOT：今のコマ、SPARE_SLOT：次の平均の書き込み先 */
    private val nrTex = IntArray(NR_LEVELS + 3)
    private val nrFbo = IntArray(NR_LEVELS + 3)
    private var downProgram = 0
    private val downLoc = HashMap<String, Int>()
    /** 多重解像度の各段の大きさ（細かい段は元のまま、粗い段は縦横 1/2 ずつ） */
    private val nrSizeW = IntArray(NR_LEVELS + 3)
    private val nrSizeH = IntArray(NR_LEVELS + 3)
    private var temporalProgram = 0
    private val temporalLoc = HashMap<String, Int>()
    /** 次のコマで時間方向の平均をやり直す（ズーム・カメラの切り替え、作り直し、NR を止めていた後） */
    private var temporalReset = true

    /*
     * ジャイロで手ぶれを打ち消して、前のコマと重ねる（GyroWarp）。
     * 軸の対応は測光の小さな画像で自動に決め、決まるまでは使わない（従来どおり同じ位置で比べる）
     */
    @Volatile var gyro: GyroWarp? = null
    /** 焦点距離（映像の幅を 1 とした値。ズームの切り出し込み）。0 = 分からない（使わない） */
    @Volatile var gyroFu: Float = 0f
    /** 使ってよいか（本体の手ぶれ補正で映像がすでに動かされているときは使わない） */
    @Volatile var gyroAllowed: Boolean = true
    val axisSolver = GyroWarp.AxisSolver(METER_W, METER_H)
    /** 軸の対応が決まったとき（保存用） */
    @Volatile var onAxisSolved: ((Int) -> Unit)? = null
    private var lastFrameTs = 0L
    private var curFrameTs = 0L
    private val warpMat = FloatArray(9)
    /** ジャイロで重ねたコマの割合（確認用） */
    @Volatile var warpRate: Float = 0f
        private set

    /** カメラの時刻をジャイロと同じ時計（起動からの時間）に */
    private fun toBoot(ts: Long): Long {
        val boot = android.os.SystemClock.elapsedRealtimeNanos()
        val now = System.nanoTime()
        return if (abs(ts - boot) < abs(ts - now)) ts else ts + (boot - now)
    }
    private var nrW = 0
    private var nrH = 0
    private val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    private val sigY = FloatArray(NR_LEVELS)
    private val sigC = FloatArray(NR_LEVELS)
    private val kY = FloatArray(NR_LEVELS) { NoiseReduction.K_LUMA[it] }
    private val kC = FloatArray(NR_LEVELS) { NoiseReduction.K_CHROMA_LEVELS[it] }
    /**
     * 緑〜マゼンタの片寄りの補正（G に掛ける）。ISP のオートホワイトバランスの後に残る緑かぶりを、
     * 白っぽい（無彩色に近い）部分の色度から求めて打ち消す。色温度（青〜アンバー）の方向は ISP のまま（光の雰囲気を残す）
     */
    @Volatile var tintGain: Float = 1f
        private set

    /** 片寄りの推定値（ln G − (ln R + ln B)/2、なめらかにした値）。表示用 */
    private var tintEst = 0f
    /** 緑〜マゼンタの片寄りの推定値（記録用） */
    val tintEstimate: Float get() = tintEst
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
    /** 録画の最初のコマに付けた時刻 [ns]（System.nanoTime の時計。MediaRecorder はここを 0 秒にする） */
    @Volatile var encoderFirstPtsNs: Long = 0L
        private set

    private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = buildProgram(Shaders.VERTEX, Shaders.FRAGMENT)
        meterProgram = buildProgram(Shaders.VERTEX, Shaders.METER_FRAGMENT)
        blackProgram = buildProgram(Shaders.VERTEX, Shaders.BLACK_FRAGMENT)
        blackLoc.clear()
        noiseProgram = buildProgram(Shaders.VERTEX, Shaders.NOISE_FRAGMENT)
        atrousProgram = buildProgram(Shaders.VERTEX, Shaders.ATROUS_FRAGMENT)
        atrousLoc.clear()
        downProgram = buildProgram(Shaders.VERTEX, Shaders.DOWN_FRAGMENT)
        downLoc.clear()
        temporalProgram = buildProgram(Shaders.VERTEX, Shaders.TEMPORAL_FRAGMENT)
        temporalLoc.clear()
        temporalReset = true
        nrW = 0; nrH = 0   // コンテキストが変わったので中間画像を作り直す
        scanW = 0; scanH = 0
        loc.clear()
        meterLoc.clear()
        noiseLoc.clear()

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

        // 黒の底を測るFBO（測光と同じ大きさ）
        GLES30.glGenTextures(1, ids, 0)
        blackTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blackTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, METER_W, METER_H, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glGenFramebuffers(1, ids, 0)
        blackFbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, blackFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, blackTex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        // ノイズ測定用のFBO（中央を等倍で写す）
        GLES30.glGenTextures(1, ids, 0)
        noiseTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, noiseTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, NOISE_N, NOISE_N, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glGenFramebuffers(1, ids, 0)
        noiseFbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, noiseFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, noiseTex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        noiseProfile = null
        history.clear()
        GLES30.glGenTextures(1, ids, 0)
        cornerTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cornerTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, NOISE_N, NOISE_N, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glGenFramebuffers(1, ids, 0)
        cornerFbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, cornerFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, cornerTex, 0)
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
        val start = System.nanoTime()
        if (lastFrameStartNs != 0L) frameIntervalMs += ((start - lastFrameStartNs) / 1e6f - frameIntervalMs) * 0.1f
        lastFrameStartNs = start
        drawFrame()
        frameMs += ((System.nanoTime() - start) / 1e6f - frameMs) * 0.1f
    }

    /** 測光で決めた目標へ、毎コマ少しずつ近づける（段差でチラつかないように） */
    private fun easeParams() {
        val k = EASE_PER_FRAME
        meteredGainEv += (targetGainEv - meteredGainEv) * k
        noiseStrength = if (strengthTarget <= 0f) 0f else noiseStrength + (strengthTarget - noiseStrength) * k
        tintGain += (tintTarget - tintGain) * k
        for (j in 0..5) shownBlack[j] += (blackOff[j] - shownBlack[j]) * k
        blackLevel = shownBlack.copyOf()
        darkDesat += (darkDesatTarget - darkDesat) * k
        if (abs(windowH - shownH) > 0.0005f || abs(windowS - shownS) > 0.0005f) {
            shownH += (windowH - shownH) * k
            shownS += (windowS - shownS) * k
            curve = ToneCurve(SceneWindow.apply(tone, shownH, shownS))
        }
    }

    private fun drawFrame() {
        easeParams()
        val st = surfaceTexture ?: return
        try {
            st.updateTexImage()
        } catch (e: RuntimeException) {
            return // SurfaceTexture がすでに破棄されている
        }
        st.getTransformMatrix(texMatrix)
        updateExposureComp(st.timestamp)
        lastFrameTs = curFrameTs
        curFrameTs = toBoot(st.timestamp)
        lastFocus = curFocus
        curFocus = focusFor(st.timestamp)
        exposureTimeFor(st.timestamp).takeIf { it > 0 }?.let { curExposureNs = it }

        if (frame % METER_EVERY == 0) meter()
        val sc = noiseScale
        if (abs(sc - lastScale) > 0.005f) {
            lastScale = sc; scaleChangedAt = System.nanoTime(); temporalReset = true; tempHistory.clear(); temporalSigma = Float.NaN; tempPrev = null
            robustFor(noiseKey())?.let { noiseProfile = capped(it) }   // ズームの段が変わったら、その段で覚えた値に
        }
        val src = noiseSource
        if (src != lastSource) {
            lastSource = src
            expRef = Float.NaN  // カメラが替わると露出量の基準も違う
            robustFor(noiseKey())?.let { noiseProfile = capped(it) }
            scaleChangedAt = System.nanoTime()
            temporalReset = true
        }
        if (tempPending) measureTemporal()
        if (frame % NOISE_EVERY == 0) measureNoise()
        // 多重解像度の分解は、ノイズリダクションかシャープネスのどちらかを使うときに作る
        val nrOn = (noiseStrength > 0f || (sharpness > 0 && !sharpCalib)) && noiseProfile != null && buildPyramid()
        if (!nrOn) temporalReset = true
        scanner?.let { if (!it.busy && frame % SCAN_EVERY == 0) captureForScan(it) }

        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(program)
        bindCommon(program, loc)

        val c = curve.uniforms()
        GLES30.glUniform1f(u(program, loc, "uGain"), 2f.pow(meteredGainEv + expCompEv))
        GLES30.glUniform1f(u(program, loc, "uTintG"), tintGain)
        blackLevel.let {
            GLES30.glUniform3f(u(program, loc, "uBlack"), it[0], it[1], it[2])
            GLES30.glUniform3f(u(program, loc, "uBlackR"), it.getOrElse(3) { 0f }, it.getOrElse(4) { 0f }, it.getOrElse(5) { 0f })
        }
        GLES30.glUniform1f(u(program, loc, "uAspect"), textureAspect)
        // 露出の段の打ち消し（白飛びしかけた所には掛けない：飽和した空を暗くして色を濁らせない）
        GLES30.glUniform1f(u(program, loc, "uExpComp"), expCompEv)
        bindShading()
        GLES30.glUniform1f(u(program, loc, "uDarkDesat"), darkDesat)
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
        val (tw, th) = textureSize
        GLES30.glUniform2f(u(program, loc, "uTexel"), 1f / tw, 1f / th)
        bindNr(nrOn)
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
        if (encoderFirstPtsNs == 0L) encoderFirstPtsNs = pts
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
                encoderFirstPtsNs = 0L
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
        // ジャイロの軸の対応を決める（NR の座標の向きにそろえる：画面の回転 180° なら上下左右を戻す）
        gyro?.let { g ->
            if (GYRO_ROTATION && axisSolver.map < 0 && gyroAllowed && gyroFu > 0f) {
                val n = METER_W * METER_H
                val flip = ((rotationDegrees % 360) + 360) % 360 == 180
                val img = FloatArray(n) { rawEvs[if (flip) n - 1 - it else it] }
                if (axisSolver.feed(img, curFrameTs, g::rotation, gyroFu, textureSize.first.toFloat() / textureSize.second)) {
                    onAxisSolved?.invoke(axisSolver.map)
                }
            }
        }
        if (!gainLocked) { updateTint(); measureBlack() }
        // 明るい側の色成分（上位 2%）。評価測光のときだけ、白飛びを防ぐのに使う
        val hiEv = if (evaluative) SceneWindow.percentiles(maxEvs, HI_FRACTION).second else Float.NaN
        onMeter?.invoke(meanEv, hiEv)

        // 白飛びを防ぐためにセンサーの露出を下げている分（評価測光）は、ゲインで中間〜暗部の明るさを戻し、
        // 明るい部分は白点を同じだけ広げて肩で受け止める（ハイライト優先）。暗い色が黒に沈まないようにするため
        val headroom = CameraController.HEADROOM_EV
        if (!gainLocked) {
            // 露出が端に張り付いた分をゲインで補っている間は、白飛び防止の持ち上げは重ねない
            val deficit = if (abs(extraGainEv) > 0.05f) 0f
                else if (evaluative && hiEv > CameraController.HI_LIMIT_EV - HI_ACTIVE_MARGIN_EV)
                ((userEv - headroom) - meanEv).coerceIn(0f, CameraController.MAX_PROTECT_EV) else 0f
            protectGainEv += (deficit - protectGainEv) * SMOOTHING
        }
        if (!gainLocked) appliedExtraEv = extraGainEv
        targetGainEv = headroom + protectGainEv + appliedExtraEv

        // 白点・黒点（AEロック中は止める）。白点はハイライト優先の分だけ広げる。
        // ネガ（黒側だけ）・モノクロ（両側）は、画面の輝度の分布から許す割合だけがはみ出す位置まで狭める
        val base = tone
        if (!gainLocked) {
            val widened = if (protectGainEv > 0.01f) base.copy(highlightEv = base.highlightEv + protectGainEv) else base
            val (h, sh) = if (base.clip > 0f || base.clipWhite > 0f) {
                val lo = if (base.clip > 0f) SceneWindow.percentiles(rawEvs, base.clip).first + meteredGainEv else Float.NaN
                val hi = if (base.clipWhite > 0f) SceneWindow.percentiles(rawEvs, base.clipWhite).second + meteredGainEv else Float.NaN
                SceneWindow.window(widened, lo, hi)
            } else widened.highlightEv to widened.shadowEv
            windowH += (h - windowH) * SMOOTHING
            windowS += (sh - windowS) * SMOOTHING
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
        GLES30.glUniform2f(u(p, cache, "uUvScale"), 1f, 1f)
        GLES30.glUniform2f(u(p, cache, "uUvOffset"), 0f, 0f)
    }

    /**
     * ノイズを測り、かける強さを決める（約1秒ごと）。強さは実効 ISO（センサーの ISO × ハイライト優先のゲイン）で決める。
     * ノイズは映像の中央 NOISE_N 四方を等倍・最近傍で写し取り（補間でノイズが薄まらないように）、
     * 静止画と同じ多重解像度の方法で、帯域ごと・明るさごとに測る。
     */
    /*
     * 2コマの差によるノイズの測定：模様（草・葉）を拾わずにノイズだけを測る。measureNoise の次のコマで、同じ切り出しをもう一度読む
     */
    private var tempPrev: NoiseReduction.Plane? = null
    private var tempCn = 0
    private var tempZ = 0f
    private var tempPending = false
    private val tempHistory = ArrayDeque<Float>()
    /** 2コマの差で測った、いちばん細かい帯域の輝度ノイズ（0〜1）。NaN = まだ */
    @Volatile var temporalSigma: Float = Float.NaN
        private set

    /** 使うプロファイル：感度からの上限と、2コマの差で測ったノイズの上限をかける */
    private fun capped(p: NoiseReduction.Profile): NoiseReduction.Profile =
        NoiseReduction.capByTemporal(NoiseReduction.capForIso(p, sensorIso), temporalSigma, sensorIso)

    private fun readCenterY(cn: Int, z: Float): NoiseReduction.Plane {
        val (tw, th) = textureSize
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, noiseFbo)
        GLES30.glViewport(0, 0, cn, cn)
        GLES30.glUseProgram(noiseProgram)
        bindCommon(noiseProgram, noiseLoc)
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uRotation"), 0f)
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uSpeckT"), 0f)
        GLES30.glUniform2f(u(noiseProgram, noiseLoc, "uUvScale"), cn * z / tw, cn * z / th)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        draw(noiseProgram)
        noisePixels.clear()
        GLES30.glReadPixels(0, 0, cn, cn, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, noisePixels)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return NoiseReduction.Plane(cn, cn, FloatArray(cn * cn) { (noisePixels.get(it * 4).toInt() and 0xFF) / 255f })
    }

    private fun measureTemporal() {
        tempPending = false
        val prev = tempPrev ?: return
        val cur = NoiseReduction.band0(readCenterY(tempCn, tempZ))
        val t = NoiseReduction.temporalSigma(cur, prev) ?: return
        tempHistory.addLast(t)
        if (tempHistory.size > 5) tempHistory.removeFirst()
        // 揺れで差が大きく出る回があるので、最近の小さい方
        temporalSigma = tempHistory.sorted()[0]
        noiseProfile?.let { noiseProfile = NoiseReduction.capByTemporal(it, temporalSigma, sensorIso) }
    }

    private fun measureNoise() {
        nrCalls++
        val isoEff = sensorIso * 2f.pow(protectGainEv)
        val kIso = NoiseReduction.strength(isoEff)
        nrDebug = "NR #$nrCalls ISO$sensorIso ×" + "%.2f".format(noiseScale) + " cam${noiseSource.ifEmpty { "-" }} 測定中"
        // 強さ：ISO からと、測ったノイズ（センサーの画素の単位）からの大きい方。ISO が低く出るカメラでも見えるノイズにはかける
        fun updateStrength() {
            val p = noiseProfile
            strengthTarget = if (!nrEnabled) 0f else maxOf(kIso, p?.let { NoiseReduction.strengthFromNoise(it.luma[0] * 255f) } ?: 0f)
            nrDebug = "NR #$nrCalls " + "%.2f".format(strengthTarget) + " ISO$sensorIso ×" + "%.2f".format(lastScale) +
                " tA" + "%.2f".format(temporalA) + "/" + "%.1f".format(motionPx) + "px" + " exp" + "%+.2f".format(expCompEv) + "(" + (expMatchRate * 100).toInt() + "%)" + " tint=" + "%+.3f".format(tintEst) + " cam${lastSource.ifEmpty { "-" }} m=" + "%.2f".format(p?.let { NoiseReduction.boost(it.luma[0] * 255f) } ?: 1f) +
                " " + (p?.toString() ?: "未測定")
        }
        // ズームを動かしている間と止まって間もない間は測らず、それまでのプロファイルを使う
        if (System.nanoTime() - scaleChangedAt < ZOOM_SETTLE_NS) { updateStrength(); return }
        val (tw, th) = textureSize
        // ズーム中は z 画素おきに切り出す（引き伸ばされたノイズをセンサーの画素に戻して測る）
        // 大きくズームしているときは切り出しを小さくし、間引きの間隔をズームの倍率どおりに保つ
        // （NOISE_N のままだと映像からはみ出すので間隔が頭打ちになり、引き伸ばされたむらを細かく測りすぎていた）
        val minDim = minOf(tw, th)
        val cn = (minDim / lastScale).toInt().coerceIn(MIN_NOISE_N, NOISE_N)
        val z = lastScale.coerceAtMost(minDim / cn.toFloat())
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, noiseFbo)
        GLES30.glViewport(0, 0, cn, cn)
        GLES30.glUseProgram(noiseProgram)
        bindCommon(noiseProgram, noiseLoc)
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uRotation"), 0f)
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uSpeckT"), 0f)   // 測るときは元のまま
        GLES30.glUniform2f(u(noiseProgram, noiseLoc, "uUvScale"), cn * z / tw, cn * z / th)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        draw(noiseProgram)
        noisePixels.clear()
        GLES30.glReadPixels(0, 0, cn, cn, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, noisePixels)
        // 四隅：半分の大きさで4か所を1枚に並べて写す（周辺減光の補正で四隅ほどノイズが大きい）
        val hn = NOISE_N / 2
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, cornerFbo)
        GLES30.glUniform2f(u(noiseProgram, noiseLoc, "uUvScale"), hn * z / tw, hn * z / th)
        val o = NoiseReduction.CORNER_OFFSET
        for (q in 0 until 4) {
            GLES30.glViewport((q % 2) * hn, (q / 2) * hn, hn, hn)
            GLES30.glUniform2f(u(noiseProgram, noiseLoc, "uUvOffset"), if (q % 2 == 0) -o else o, if (q / 2 == 0) -o else o)
            draw(noiseProgram)
        }
        cornerPixels.clear()
        GLES30.glReadPixels(0, 0, NOISE_N, NOISE_N, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, cornerPixels)
        GLES30.glUniform2f(u(noiseProgram, noiseLoc, "uUvOffset"), 0f, 0f)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        val n = cn * cn
        fun plane(ch: Int) = NoiseReduction.Plane(cn, cn, FloatArray(n) { (noisePixels.get(it * 4 + ch).toInt() and 0xFF) / 255f })
        val yc = plane(0)
        tempPrev = NoiseReduction.band0(yc); tempCn = cn; tempZ = z; tempPending = true
        val corners = (0 until 4).map { q ->
            val x0 = (q % 2) * hn
            val y0 = (q / 2) * hn
            NoiseReduction.Plane(hn, hn, FloatArray(hn * hn) { (cornerPixels.get(((y0 + it / hn) * NOISE_N + x0 + it % hn) * 4).toInt() and 0xFF) / 255f })
        }
        val cy = (cn - hn) / 2
        val center by lazy { NoiseReduction.Plane(hn, hn, FloatArray(hn * hn) { yc.v[(cy + it / hn) * cn + cy + it % hn] }) }
        val measured = NoiseReduction.measure(yc, plane(1), plane(2), NR_LEVELS, NR_LEVELS, 1f)
        // 四隅の切り出しが映像からはみ出す（大きくズームしている）ときは、四隅の倍率を前のまま使う
        val cornerFits = cn >= hn && hn * z / 2f <= 0.15f * minOf(tw, th)
        val radial = if (cornerFits) NoiseReduction.radialRatio(center, corners) else (noiseProfile?.radial ?: 1f)
        val m = NoiseReduction.Profile(measured.luma, measured.chroma, measured.shape, radial, measured.rawLuma, measured.binSigma, measured.binCount)
        // カメラ・ISO・ISP の NR ごとに測定を貯め、下側 25% をとる（場面の模様・陰影の影響を外す）
        val key = noiseKey()
        val dq = history.getOrPut(key) { ArrayDeque() }
        // 測れなかった回（白飛びで一面が飽和して差が 0、など）は貯めない。0 が 4 分の 1 を超えると NR が切れてしまう
        val valid = m.luma[0] > MIN_VALID_SIGMA && lastMeterEv < MAX_VALID_MEAN_EV
        if (sharpCalib) measureEdge(yc)
        // 校正中（白黒の境目を写している）は、ノイズの学習に使わない
        if (valid && !sharpCalib) {
            dq.addLast(m)
            if (dq.size > HISTORY_MAX) dq.removeFirst()
        }
        lastKey = key
        robustFor(key)?.let { noiseProfile = capped(it) }
        if (valid) nLearn++
        if (valid && nLearn % LEARN_SAVE_EVERY == 0 && dq.size >= LEARN_MIN_SAMPLES) {
            noiseProfile?.let { learned[key] = it; onLearned?.invoke(key, it) }
        }
        updateStrength()
        onNoiseSample?.invoke(NoiseSample(lastSource, lastScale, sensorIso, protectGainEv, lastMeterEv, noiseStrength, tintEst, m, tw, th))
    }

    /**
     * 読み取り用に、映像の輝度を画面と同じ向きで SCAN_LONG 画素幅に縮めて読み戻し、読み取りへ渡す。
     * 画素の行は GL では下から並ぶので、上からに並べ直す
     */
    private fun captureForScan(sc: com.myfilmcamera.scan.CodeScanner) {
        val swap = (rotationDegrees / 90) % 2 == 1
        val aspect = if (swap) 1f / textureAspect else textureAspect
        val w = SCAN_LONG
        val h = (SCAN_LONG / aspect).toInt().coerceAtLeast(16)
        if (w != scanW || h != scanH) {
            val ids = IntArray(1)
            if (scanTex != 0) { ids[0] = scanTex; GLES30.glDeleteTextures(1, ids, 0); ids[0] = scanFbo; GLES30.glDeleteFramebuffers(1, ids, 0) }
            GLES30.glGenTextures(1, ids, 0)
            scanTex = ids[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, scanTex)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glGenFramebuffers(1, ids, 0)
            scanFbo = ids[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scanFbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, scanTex, 0)
            scanW = w; scanH = h
            scanPixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scanFbo)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(noiseProgram)
        bindCommon(noiseProgram, noiseLoc)
        draw(noiseProgram)
        val px = scanPixels!!
        px.clear()
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, px)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        val rgba = ByteArray(w * h * 4)
        px.position(0)
        px.get(rgba)
        val luma = ByteArray(w * h)
        for (y in 0 until h) {
            val src = (h - 1 - y) * w * 4
            val dst = y * w
            for (x in 0 until w) luma[dst + x] = rgba[src + x * 4]
        }
        sc.submit(luma, w, h)
    }

    /** 中間画像（映像と同じ大きさ）を用意する。16bit 浮動小数で描けなければ 8bit */
    private fun ensurePyramid(w: Int, h: Int): Boolean {
        if (w == nrW && h == nrH) return true
        if (nrTex[0] != 0) {
            GLES30.glDeleteTextures(nrTex.size, nrTex, 0)
            GLES30.glDeleteFramebuffers(nrFbo.size, nrFbo, 0)
        }
        GLES30.glGenTextures(nrTex.size, nrTex, 0)
        GLES30.glGenFramebuffers(nrFbo.size, nrFbo, 0)
        var float = true
        for (i in nrTex.indices) {
            // 段 FULL_LEVELS までと、今のコマ・予備は元の大きさ。それより粗い段は1段ごとに縦横 1/2
            if (i in 1..NR_LEVELS && i > NoiseReduction.FULL_LEVELS) {
                nrSizeW[i] = (nrSizeW[i - 1] + 1) / 2; nrSizeH[i] = (nrSizeH[i - 1] + 1) / 2
            } else { nrSizeW[i] = w; nrSizeH[i] = h }
            val lw = nrSizeW[i]
            val lh = nrSizeH[i]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, nrTex[i])
            fun alloc() = if (float) GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, lw, lh, 0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
                else GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, lw, lh, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            alloc()
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, nrFbo[i])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, nrTex[i], 0)
            // 中身は不定（NaN のこともある）なので、確保したら 0 で埋める
            GLES30.glViewport(0, 0, lw, lh)
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                if (!float) { GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0); nrW = 0; return false }
                float = false
                alloc()
                if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0); nrW = 0; return false
                }
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        nrW = w; nrH = h
        temporalReset = true
        Log.i(TAG, "NR pyramid ${w}x$h ${if (float) "RGBA16F" else "RGBA8"}")
        return true
    }

    /**
     * 緑〜マゼンタの片寄りを測る（測光と同じ 64×48）。白っぽい候補：適正付近の明るさ（飽和していない）で、
     * 色温度の方向（R/B）は広く許し、緑〜マゼンタの方向だけ ±0.25 以内のもの。候補が 3% 未満なら変えない
     */
    private fun updateTint() {
        var acc = 0.0
        var n = 0
        for (i in 0 until METER_W * METER_H) {
            val ev = rawEvs[i]
            if (ev < -4f || ev > 1.5f || maxEvs[i] > 2.2f) continue
            val rn = (meterPixels.get(i * 4 + 2).toInt() and 0xFF) / 255f
            val bn = (meterPixels.get(i * 4 + 3).toInt() and 0xFF) / 255f
            val gn = 1f - rn - bn
            if (rn < 0.05f || bn < 0.05f || gn < 0.05f) continue
            val temp = ln(rn / bn)
            val tint = ln(gn) - (ln(rn) + ln(bn)) / 2f
            if (abs(temp) > 0.9f || abs(tint) > 0.25f) continue
            acc += tint
            n++
        }
        if (n < METER_W * METER_H * 0.03f) return
        val t = (acc / n).toFloat()
        tintEst += (t - tintEst) * 0.1f
        // 緑〜マゼンタの片寄りの補正は、高感度で本体の処理が片寄るのを戻すためのもの。低感度では場面の色（草・空）を
        // 片寄りと取り違えて色を変えてしまう（空の青が緑っぽくなる）ので、感度に応じて弱める
        val isoW = smooth(BLACK_ISO_START, BLACK_ISO_FULL, sensorIso.toFloat())
        tintTarget = exp(-(tintEst * TINT_STRENGTH * isoW).coerceIn(-TINT_MAX, TINT_MAX))
    }

    /**
     * 黒の底の色ずれを測る。高感度では、センサーの黒の基準のわずかなずれにホワイトバランスの倍率が掛かり、
     * 黒が赤紫などに持ち上がる。画面で最も暗い 3% のマスの平均色から、いちばん低い成分との差を「ずれ」とみなす。
     * 暗い所が本当に黒に近く（ずれが目立つ所）、感度が高いときだけ使う（暗い色の物を灰色にしないため）
     */
    /** マス i の中心の、画面の中心からの距離の2乗（四隅 = 1。シェーダの r2 と同じ） */
    private fun r2Cell(i: Int): Float {
        val dx = (i % METER_W + 0.5f) / METER_W - 0.5f
        val dy = (i / METER_W + 0.5f) / METER_H - 0.5f
        val a2 = textureAspect * textureAspect
        return (dx * dx * a2 + dy * dy) / (0.25f * a2 + 0.25f)
    }

    private fun measureBlack() {
        // 低感度では使わない（読み戻しも省く）。使っていた分はなめらかに戻す
        if (sensorIso < BLACK_ISO_START) {
            for (j in 0..5) blackOff[j] *= 1f - SMOOTHING
            darkDesatTarget = 0f
            return
        }
        if (++blackTick % 2 != 0) return   // 毎秒 2.5 回で十分
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, blackFbo)
        GLES30.glViewport(0, 0, METER_W, METER_H)
        GLES30.glUseProgram(blackProgram)
        bindCommon(blackProgram, blackLoc)
        GLES30.glUniform1f(u(blackProgram, blackLoc, "uRotation"), 0f)   // マスを映像（センサー）の向きに合わせる
        GLES30.glUniform2f(u(blackProgram, blackLoc, "uCell"), 1f / METER_W, 1f / METER_H)
        draw(blackProgram)
        blackPixels.clear()
        GLES30.glReadPixels(0, 0, METER_W, METER_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, blackPixels)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        val n = METER_W * METER_H
        val tr = transfer
        for (i in 0 until n) {
            val r = tr.decode((blackPixels.get(i * 4).toInt() and 0xFF) / 255f)
            val g = tr.decode((blackPixels.get(i * 4 + 1).toInt() and 0xFF) / 255f)
            val b = tr.decode((blackPixels.get(i * 4 + 2).toInt() and 0xFF) / 255f)
            blackLuma[i] = 0.2126f * r + 0.7152f * g + 0.0722f * b
        }
        val k = maxOf(8, (n * BLACK_FRACTION).toInt())
        val limit = blackLuma.copyOf().also { it.sort() }[k - 1]
        // 本体の倍率が分かれば、その場所の倍率で割って「倍率を掛ける前のずれ」にそろえる（周辺も中央も同じ物差し）
        val sm = shading
        val streamAspect = 1f / textureAspect
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var c = 0
        for (i in 0 until n) {
            if (blackLuma[i] > limit || c >= k) continue
            var gr = 1f; var gg = 1f; var gb = 1f
            if (sm != null) {
                val qx = (i % METER_W + 0.5f) / METER_W
                val qy = 1f - (i / METER_W + 0.5f) / METER_H
                sm.at(qx, qy, streamAspect, shadeBuf)
                gr = shadeBuf[0].coerceAtLeast(0.5f); gg = shadeBuf[1].coerceAtLeast(0.5f); gb = shadeBuf[2].coerceAtLeast(0.5f)
            }
            sr += tr.decode((blackPixels.get(i * 4).toInt() and 0xFF) / 255f) / gr
            sg += tr.decode((blackPixels.get(i * 4 + 1).toInt() and 0xFF) / 255f) / gg
            sb += tr.decode((blackPixels.get(i * 4 + 2).toInt() and 0xFF) / 255f) / gb
            c++
        }
        if (c == 0) return
        val r = (sr / c).toFloat(); val g = (sg / c).toFloat(); val b = (sb / c).toFloat()
        val m = minOf(r, minOf(g, b))
        val yd = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val isoF = smooth(BLACK_ISO_START, BLACK_ISO_FULL, sensorIso.toFloat())
        val nearBlack = 1f - smooth(BLACK_Y_FULL, BLACK_Y_MAX, yd)
        val w = isoF * nearBlack
        val target = floatArrayOf(r - m, g - m, b - m)
        for (j in 0..2) {
            val t = (target[j] * w).coerceIn(0f, BLACK_MAX)
            blackOff[j] += (t - blackOff[j]) * BLACK_SMOOTHING   // 高感度で揺れる測定をゆっくり追う
        }
        // 周辺：本体の倍率で割っても周辺ほどずれが大きく残る（報告される倍率より実際の補正が強い）と、
        // 暗い周辺が赤紫になる。中央と周辺の環（r² で分ける）それぞれの最も暗いマスから、周辺で増える分を求める
        fun ring(lo: Float, hi: Float): FloatArray? {
            val idx = ArrayList<Int>()
            for (i in 0 until n) { val q = r2Cell(i); if (q >= lo && q < hi) idx += i }
            if (idx.size < 40) return null
            val kk = maxOf(6, (idx.size * 0.06f).toInt())
            val sorted = idx.sortedBy { blackLuma[it] }.take(kk)
            val acc = DoubleArray(4)
            for (i in sorted) {
                var gr = 1f; var gg = 1f; var gb = 1f
                if (sm != null) {
                    sm.at((i % METER_W + 0.5f) / METER_W, 1f - (i / METER_W + 0.5f) / METER_H, streamAspect, shadeBuf)
                    gr = shadeBuf[0].coerceAtLeast(0.5f); gg = shadeBuf[1].coerceAtLeast(0.5f); gb = shadeBuf[2].coerceAtLeast(0.5f)
                }
                acc[0] += tr.decode((blackPixels.get(i * 4).toInt() and 0xFF) / 255f) / gr
                acc[1] += tr.decode((blackPixels.get(i * 4 + 1).toInt() and 0xFF) / 255f) / gg
                acc[2] += tr.decode((blackPixels.get(i * 4 + 2).toInt() and 0xFF) / 255f) / gb
                acc[3] += r2Cell(i)
            }
            return FloatArray(4) { (acc[it] / sorted.size).toFloat() }
        }
        val ce = ring(0f, 0.3f)
        val ed = ring(0.6f, 2f)
        for (j in 0..2) {
            var t = 0f
            if (ce != null && ed != null && ed[3] > 0.3f) {
                val mC = minOf(ce[0], minOf(ce[1], ce[2])); val mE = minOf(ed[0], minOf(ed[1], ed[2]))
                val yE = 0.2126f * ed[0] + 0.7152f * ed[1] + 0.0722f * ed[2]
                val wE = isoF * (1f - smooth(BLACK_Y_FULL, BLACK_Y_MAX, yE))
                t = (((ed[j] - mE) - (ce[j] - mC)) / ed[3] * wE).coerceIn(0f, BLACK_MAX)
            }
            blackOff[3 + j] += (t - blackOff[3 + j]) * BLACK_SMOOTHING
        }
        darkDesatTarget = isoF * DARK_DESAT_MAX
    }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** 校正：中央の切り出し（センサーの画素の間隔で間引いたもの）から MTF を測り、適正値を出す */
    private fun measureEdge(yc: NoiseReduction.Plane) {
        // 中央の 3/4 だけ使う（枠の端の物を拾わない）
        val n = yc.w * 3 / 4
        val o = (yc.w - n) / 2
        val img = FloatArray(n * n) { yc.v[(o + it / n) * yc.w + o + it % n] * 255f }
        when (val r = com.myfilmcamera.process.EdgeMtf.analyze(img, n, n)) {
            is com.myfilmcamera.process.EdgeMtf.Failure -> { calibInfo = r.reason; calibGain = null; calibHistory.clear() }
            is com.myfilmcamera.process.EdgeMtf.Result -> {
                val g = com.myfilmcamera.process.EdgeMtf.fitGain(r)
                calibHistory.addLast(g)
                if (calibHistory.size > 5) calibHistory.removeFirst()
                val med = calibHistory.sorted()[calibHistory.size / 2]
                calibGain = if (calibHistory.size >= 3) med else null
                calibInfo = String.format(java.util.Locale.US, "MTF50 %.2f・0.25で%.0f%%・傾き%.1f°・適正 %.2f（%s）%s",
                    r.mtf50, r.at(0.25f) * 100, r.angleDeg, med, sharpKey, if (calibHistory.size < 3) "・測定中" else "")
            }
        }
    }

    /** 映像を Y・色差に分け、à trous で NR_LEVELS 段ならした画像を作る */
    private fun buildPyramid(): Boolean {
        val (tw, th) = textureSize
        if (!ensurePyramid(tw, th)) return false
        GLES30.glViewport(0, 0, tw, th)
        // 1. 今のコマを Y・色差に分ける
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, nrFbo[RAW_SLOT])
        GLES30.glUseProgram(noiseProgram)
        bindCommon(noiseProgram, noiseLoc)
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uRotation"), 0f)
        // 点状のノイズ：1画素のノイズの SPECK_K 倍（下限あり）より飛び出た孤立点を消す
        GLES30.glUniform2f(u(noiseProgram, noiseLoc, "uPix"), 1f / tw, 1f / th)
        val sigPix0 = (noiseProfile?.luma?.get(0) ?: 0f) * PIXEL_SIGMA_FROM_BAND
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uSpeckT"),
            if (noiseStrength > 0f) maxOf(sigPix0 * NoiseReduction.SPECK_K, NoiseReduction.SPECK_MIN / 255f) else 0f)
        val sigC0 = (noiseProfile?.chroma?.get(0) ?: 0f) * PIXEL_SIGMA_FROM_BAND
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uSpeckC"),
            if (noiseStrength > 0f) maxOf(sigC0 * NoiseReduction.SPECK_K, NoiseReduction.SPECK_MIN / 255f) else 0f)
        draw(noiseProgram)
        // 2. 時間方向：前のコマまでの平均（0）と混ぜて予備に書き、0 と入れ替える
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, nrFbo[SPARE_SLOT])
        GLES30.glUseProgram(temporalProgram)
        GLES30.glUniformMatrix4fv(u(temporalProgram, temporalLoc, "uTexMatrix"), 1, false, identity, 0)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uRotation"), 0f)
        GLES30.glUniform2f(u(temporalProgram, temporalLoc, "uScale"), 1f, 1f)
        GLES30.glUniform2f(u(temporalProgram, temporalLoc, "uUvScale"), 1f, 1f)
        GLES30.glUniform2f(u(temporalProgram, temporalLoc, "uUvOffset"), 0f, 0f)
        GLES30.glUniform2f(u(temporalProgram, temporalLoc, "uTexel"), 1f / tw, 1f / th)
        GLES30.glUniform1i(u(temporalProgram, temporalLoc, "uCur"), 1)
        GLES30.glUniform1i(u(temporalProgram, temporalLoc, "uPrev"), 2)
        val sigPix = (noiseProfile?.luma?.get(0) ?: 0f) * PIXEL_SIGMA_FROM_BAND
        // 測ったノイズは本体のノイズ処理で細かい粒が消えた後の値で小さく出るので、感度に応じた下限を設ける
        // （下限がないと、残ったまだらの揺らぎを「動き」と判定して、前のコマと混ぜなくなる）
        val sigFloor = (TEMPORAL_SIG_MIN + (TEMPORAL_SIG_HIGH - TEMPORAL_SIG_MIN) * noiseStrength) / 255f
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uSig"), sigPix.coerceAtLeast(sigFloor))
        // ノイズリダクションを使わない（シャープネスだけの）ときは、前のコマと混ぜない
        // 前のコマまでの平均をどれだけ使うかは、感度・ノイズ・画面の動き・シャッター速度で変える（TemporalWeight）
        val dtNs = (curFrameTs - lastFrameTs).takeIf { lastFrameTs > 0 && it in 1..200_000_000 } ?: 33_333_333L
        var mpx = 0f
        val gw = gyro
        if (gw != null && lastFrameTs > 0 && gyroFu > 0f) {
            gw.rotation(lastFrameTs, curFrameTs)?.let { r ->
                // 光軸まわりの回転は画面の端で効く分を半分ほどとみなす。OIS で打ち消される分も見込む
                val rad = kotlin.math.sqrt(r[0] * r[0] + r[1] * r[1] + 0.25f * r[2] * r[2])
                mpx = rad * gyroFu * tw * com.myfilmcamera.process.TemporalWeight.OIS_RESIDUAL
            }
        }
        motionPx += (mpx - motionPx) * 0.5f
        val expFrac = if (curExposureNs > 0) curExposureNs.toFloat() / dtNs else 0.5f
        temporalA = com.myfilmcamera.process.TemporalWeight.minA(noiseStrength, sensorIso, motionPx, expFrac)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uMinA"), temporalA)
        val sh = noiseProfile?.shape
        if (sh != null && sh.size >= 4) GLES30.glUniform4f(u(temporalProgram, temporalLoc, "uShape"), sh[0], sh[1], sh[2], sh[3])
        else GLES30.glUniform4f(u(temporalProgram, temporalLoc, "uShape"), 1f, 1f, 1f, 1f)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uRadial"), noiseProfile?.radial ?: 1f)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uAspect"), tw.toFloat() / th)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uReset"), if (temporalReset) 1f else 0f)
        // 手ぶれの分だけ前のコマをずらして重ねる
        var warpOn = false
        val g = gyro
        val map = axisSolver.map
        // ピントが動くと像の大きさが変わる（ブリージング）。周辺ほど大きくずれるので、その分も合わせる（ジャイロの軸が未定でも）
        val scale = if (lastFocus.isNaN() || curFocus.isNaN()) 1f else magnification(lastFocus) / magnification(curFocus)
        if (!temporalReset && gyroAllowed && gyroFu > 0f && lastFrameTs > 0) {
            var r: FloatArray? = floatArrayOf(0f, 0f, 0f)
            // 回転は使わない：本体の光学式手ぶれ補正（OIS）がレンズを動かして揺れを打ち消すので、ジャイロの回転は映像のずれにならない
            // （RAWテストで確認）。ずれの大きさだけ（ピントによる像の伸び縮み）を合わせる
            if (GYRO_ROTATION && g != null && map >= 0) r = g.rotation(lastFrameTs, curFrameTs)?.let { GyroWarp.toCamera(it, map) }
            if (r != null) {
                val mag = kotlin.math.sqrt(r[0] * r[0] + r[1] * r[1] + r[2] * r[2])
                val moved = mag > 1e-5f || abs(scale - 1f) > 1e-5f
                if (moved && mag < MAX_WARP_RAD && abs(scale - 1f) < 0.05f) {
                    GyroWarp.homography(r, gyroFu, tw.toFloat() / th, scale).copyInto(warpMat)
                    warpOn = true
                }
            }
        }
        warpRate += ((if (warpOn) 1f else 0f) - warpRate) * 0.02f
        GLES30.glUniform1i(u(temporalProgram, temporalLoc, "uWarpOn"), if (warpOn) 1 else 0)
        if (warpOn) GLES30.glUniformMatrix3fv(u(temporalProgram, temporalLoc, "uWarp"), 1, false, warpMat, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, nrTex[RAW_SLOT])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, nrTex[0])
        draw(temporalProgram)
        temporalReset = false
        nrTex[0] = nrTex[SPARE_SLOT].also { nrTex[SPARE_SLOT] = nrTex[0] }
        nrFbo[0] = nrFbo[SPARE_SLOT].also { nrFbo[SPARE_SLOT] = nrFbo[0] }
        // 3. 多重解像度
        GLES30.glUseProgram(atrousProgram)
        GLES30.glUniformMatrix4fv(u(atrousProgram, atrousLoc, "uTexMatrix"), 1, false, identity, 0)
        GLES30.glUniform1f(u(atrousProgram, atrousLoc, "uRotation"), 0f)
        GLES30.glUniform2f(u(atrousProgram, atrousLoc, "uScale"), 1f, 1f)
        GLES30.glUniform2f(u(atrousProgram, atrousLoc, "uUvScale"), 1f, 1f)
        GLES30.glUniform2f(u(atrousProgram, atrousLoc, "uTexel"), 1f / tw, 1f / th)
        GLES30.glUniform1i(u(atrousProgram, atrousLoc, "uSrc"), 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        val full = minOf(NoiseReduction.FULL_LEVELS, NR_LEVELS)
        for (k in 0 until full) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, nrFbo[k + 1])
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, nrTex[k])
            GLES30.glUniform1f(u(atrousProgram, atrousLoc, "uStep"), lastScale * (1 shl k))
            draw(atrousProgram)
        }
        // 粗い段：縦横 1/2 ずつ縮めながら（間隔はその段の画素で lastScale・2^FULL_LEVELS）
        if (full < NR_LEVELS) {
            GLES30.glUseProgram(downProgram)
            GLES30.glUniformMatrix4fv(u(downProgram, downLoc, "uTexMatrix"), 1, false, identity, 0)
            GLES30.glUniform1f(u(downProgram, downLoc, "uRotation"), 0f)
            GLES30.glUniform2f(u(downProgram, downLoc, "uScale"), 1f, 1f)
            GLES30.glUniform2f(u(downProgram, downLoc, "uUvScale"), 1f, 1f)
            GLES30.glUniform2f(u(downProgram, downLoc, "uUvOffset"), 0f, 0f)
            GLES30.glUniform1i(u(downProgram, downLoc, "uSrc"), 1)
            GLES30.glUniform1f(u(downProgram, downLoc, "uStep"), lastScale * (1 shl NoiseReduction.FULL_LEVELS))
            for (k in full until NR_LEVELS) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, nrFbo[k + 1])
                GLES30.glViewport(0, 0, nrSizeW[k + 1], nrSizeH[k + 1])
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, nrTex[k])
                GLES30.glUniform2f(u(downProgram, downLoc, "uSrcTexel"), 1f / nrSizeW[k], 1f / nrSizeH[k])
                GLES30.glUniform2f(u(downProgram, downLoc, "uDstTexel"), 1f / nrSizeW[k + 1], 1f / nrSizeH[k + 1])
                draw(downProgram)
            }
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return true
    }

    /** 仕上げのシェーダにノイズリダクションの値と中間画像を渡す（使わないときも、標本器の番号は必ず分けておく） */
    private fun bindNr(on: Boolean) {
        for (i in 0..NR_LEVELS) {
            GLES30.glUniform1i(u(program, loc, "uS$i"), 1 + i)
            if (on) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1 + i)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, nrTex[i])
            }
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUniform1i(u(program, loc, "uNr"), if (on) 1 else 0)
        if (!on) return
        val p = noiseProfile ?: return
        val k = noiseStrength
        for (i in 0 until NR_LEVELS) { sigY[i] = p.luma[i] * k; sigC[i] = p.chroma[i] * k }
        GLES30.glUniform1fv(u(program, loc, "uSigY"), NR_LEVELS, sigY, 0)
        GLES30.glUniform1fv(u(program, loc, "uSigC"), NR_LEVELS, sigC, 0)
        // ノイズが目安を超えるほど輝度を強め、粒状感を戻す割合を減らす（超高感度でノイズが残らないように）
        val m = NoiseReduction.boost(p.luma[0] * 255f)
        val kb = NoiseReduction.lumaK(m, NR_LEVELS)
        // 輝度は 4 段（1〜8 画素）まで。追加の 2 段（16・32 画素）は色差だけに使う（輝度の形・陰影を崩さない）
        // 高感度では、輝度の 16 画素の段も（弱めに）かけて、残るまだらを減らす（細部より滑らかさを優先する）
        val lumaLevels = if (sensorIso >= HIGH_ISO_LUMA) LUMA_LEVELS + 1 else LUMA_LEVELS
        for (i in 0 until NR_LEVELS) kY[i] = if (i < lumaLevels) kb[i] else 0f
        GLES30.glUniform1fv(u(program, loc, "uKY"), NR_LEVELS, kY, 0)
        GLES30.glUniform1fv(u(program, loc, "uKC"), NR_LEVELS, kC, 0)
        GLES30.glUniform1f(u(program, loc, "uGrain"), NoiseReduction.GRAIN / m)
        GLES30.glUniform4f(u(program, loc, "uShape"), p.shape[0], p.shape[1], p.shape[2], p.shape[3])
        GLES30.glUniform1f(u(program, loc, "uRadial"), p.radial)
        // vUv0 は映像（テクスチャ）の座標なので、縦横比も映像のまま
        GLES30.glUniform1f(u(program, loc, "uAspect"), textureAspect)
        // シャープネス：測ったノイズ（強さを掛ける前）と、全体の強さ（設定 × ノイズの多さ）
        for (i in 0 until 3) sigN[i] = p.luma.getOrElse(i) { 0f }
        GLES30.glUniform1fv(u(program, loc, "uSigN"), 3, sigN, 0)
        val base = sharpBase[sharpKey] ?: com.myfilmcamera.process.Sharpen.DEFAULT_BASE
        GLES30.glUniform1f(u(program, loc, "uSharp"),
            if (sharpCalib) 0f else com.myfilmcamera.process.Sharpen.gain(sharpness, base) * com.myfilmcamera.process.Sharpen.noiseFactor(p.luma[0] * 255f))
        GLES30.glUniform1f(u(program, loc, "uMotion"), if (k > 0f) 1f else 0f)
    }

    /** 周辺減光の補正の倍率を小さなテクスチャ（8番）にして渡す。変わったときだけ送り直す */
    private fun bindShading() {
        val m = shading
        if (m !== uploadedShading && m != null) {
            if (shadeTex == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                shadeTex = ids[0]
            }
            val buf = ByteBuffer.allocateDirect(m.cols * m.rows * 4 * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until m.cols * m.rows) {
                for (k in 0..2) buf.putShort(android.util.Half.toHalf(m.gains[i * 3 + k]))
                buf.putShort(android.util.Half.toHalf(1f))
            }
            buf.position(0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE8)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadeTex)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, m.cols, m.rows, 0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, buf)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            uploadedShading = m
        }
        val on = m != null && shadeTex != 0
        GLES30.glUniform1i(u(program, loc, "uShadeOn"), if (on) 1 else 0)
        GLES30.glUniform1i(u(program, loc, "uShade"), 8)
        if (!on) return
        GLES30.glActiveTexture(GLES30.GL_TEXTURE8)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadeTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val c = m!!.crop.coerceAtLeast(1f)
        val streamAspect = 1f / textureAspect
        GLES30.glUniform2f(u(program, loc, "uShadeScale"), 1f / c, streamAspect / com.myfilmcamera.process.ShadingMap.SENSOR_ASPECT / c)
        GLES30.glUniform2f(u(program, loc, "uShadeGrid"), m.cols.toFloat(), m.rows.toFloat())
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
        const val HIST_BINS = 48
        /** 評価測光で平均に入れる暗さの下限 [EV]（18%グレー基準）。これより暗い部分は同じ暗さとして数える */
        private const val DARK_FLOOR_EV = -2.5f
        /** 白飛びの判定に使う明るい側の割合 */
        private const val HI_FRACTION = 0.02f
        /** ノイズ測定の大きさと間隔（30fps で約1秒ごと） */
        private const val NOISE_N = 256
        private const val MIN_NOISE_N = 96
        private const val NOISE_EVERY = 30
        /** 覚える単位ごとに貯める測定の数（約40秒分）、覚えた値の重み、保存の間隔と最低数 */
        private const val HISTORY_MAX = 40
        /**
         * 覚えた値から使う分位点。0.25 では、暗いコマ・量子化で小さく出た回に引っ張られて弱くなりすぎた
         * （動画で、使った値が測った値の 0.6〜0.8 倍）。模様に引っ張られない程度に中央へ寄せる
         */
        private const val LEARN_QUANTILE = 0.4f
        private const val LEARN_SEED_WEIGHT = 10
        private const val LEARN_SAVE_EVERY = 10
        private const val LEARN_MIN_SAMPLES = 8
        /** 有効な測定とみなす下限（8bit で 0.05）と、白飛びしすぎた場面の上限（平均の明るさ [EV]） */
        private const val MIN_VALID_SIGMA = 0.05f / 255f
        private const val MAX_VALID_MEAN_EV = 1.5f
        /** ズームが止まってから測り始めるまで（要求がコマに反映されるまでの遅れより十分長く） */
        private const val ZOOM_SETTLE_NS = 700_000_000L
        /** プレビュー・動画の多重解像度の段数（1・2・4・8 画素おき） */
        /** 輝度 4 段（1〜8 画素）＋色差だけ 2 段（16・32 画素。大きな色むら用。輝度はこの2段を縮めない） */
        const val NR_LEVELS = 6
        private const val RAW_SLOT = NR_LEVELS + 1
        private const val SPARE_SLOT = NR_LEVELS + 2
        /** 時間方向：止まっている所で今のコマを混ぜる割合（0.25 なら、ならした後のノイズは約 0.38 倍） */
        private const val TEMPORAL_MIN_A = 0.25f
        /** 測光で決めた値に毎コマ近づける割合（約 0.4 秒で 63%。以前の 6コマごと 0.25 とほぼ同じ速さ） */
        private const val EASE_PER_FRAME = 0.08f
        /** これより大きく向きが変わったコマ（振り回し）は重ねない [rad]（約4°） */
        private const val MAX_WARP_RAD = 0.07f
        /** ジャイロの回転で前のコマをずらすか（OIS のある端末では使わない） */
        private const val GYRO_ROTATION = false
        private const val EXP_RING = 16
        /** コマの時刻と撮影結果の時刻がこれより近ければ同じコマ */
        private const val EXP_MATCH_NS = 2_000_000L
        /** 打ち消した段を戻す速さ（1コマあたり） */
        private const val EXP_EASE = 0.08f
        /** これより大きい段（カメラの切り替えなど）は打ち消さない [EV] */
        private const val EXP_RESET_EV = 1f
        /** 黒のずれの目標の追い方（測るたび。約2秒で 63%） */
        private const val BLACK_SMOOTHING = 0.15f
        /** 時間方向の動き判定に使うノイズの下限 [8bit]：低感度〜高感度 */
        private const val TEMPORAL_SIG_MIN = 0.5f
        private const val TEMPORAL_SIG_HIGH = 1.0f
        /** 黒の底：最も暗い何割のマスで見るか、使い始める・全部使う感度、黒とみなす明るさ（線形）、上限 */
        private const val BLACK_FRACTION = 0.03f
        private const val BLACK_ISO_START = 800f
        private const val BLACK_ISO_FULL = 3200f
        private const val BLACK_Y_FULL = 0.01f
        private const val BLACK_Y_MAX = 0.04f
        private const val BLACK_MAX = 0.03f
        /** 黒の近くの彩度を落とす最大の強さ */
        private const val DARK_DESAT_MAX = 0.7f
        /** いちばん細かい帯域のノイズから 1画素のノイズへの換算（帯域は粗い成分を除いた分だけ小さい） */
        private const val PIXEL_SIGMA_FROM_BAND = 1.6f
        private const val LUMA_LEVELS = 4
        /** この ISO 以上では輝度を 1 段多く（16 画素まで）かける */
        private const val HIGH_ISO_LUMA = 3200
        /** 緑〜マゼンタの補正：打ち消す割合と上限（ln の値。0.15 ≒ 16%） */
        private const val TINT_STRENGTH = 0.8f
        private const val TINT_MAX = 0.15f
        /** 読み取りに使う画像の長辺と間隔（30fps で毎秒約7回。読み取り中は飛ばす） */
        private const val SCAN_LONG = 1280
        private const val SCAN_EVERY = 4
        /** 明るい部分がこの幅まで上限に近ければ、白飛び防止が効いているとみなす */
        private const val HI_ACTIVE_MARGIN_EV = 0.5f
    }
}
