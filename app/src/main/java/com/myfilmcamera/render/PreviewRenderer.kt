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
import com.myfilmcamera.process.smoothstep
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
        private set(value) { field = value; noiseProfileIso = sensorIso.coerceAtLeast(25) }
    /** noiseProfile を作ったときの感度（描画用に、いまの感度へ直すのに使う） */
    private var noiseProfileIso = 100
    /** 描画用のプロファイルを ISO 100 にそろえた値（測定の変化だけを、これでなめらかに追う） */
    private var shownNorm: NoiseReduction.Profile? = null
    /**
     * 描画に使うプロファイル。測定（約1秒ごと）で noiseProfile が段で変わっても、毎コマ少しずつ近づける。
     * σ は空間 NR の閾値・時間方向の判定・シャープの効き方を同時に決めるので、段で変えると画面全体が一斉に変わって揺らぐ
     */
    @Volatile var shownProfile: NoiseReduction.Profile? = null
        private set
    /** ノイズの測定1回分（記録用）。プロファイルはなめらかにする前の生の値 */
    class NoiseSample(
        val cam: String, val scale: Float, val iso: Int, val gainEv: Float, val meanEv: Float,
        val strength: Float, val tint: Float, val profile: NoiseReduction.Profile, val width: Int, val height: Int,
    )
    /** ノイズを測るたびに呼ぶ（GLスレッドから） */
    @Volatile var onNoiseSample: ((NoiseSample) -> Unit)? = null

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
    private var nLearn = 0
    /** 覚えた値と測定が大きく違った回が続いた数（単位ごと、GL スレッドだけが触る） */
    private val learnMismatch = HashMap<String, Int>()

    /** 保存してあった覚えたプロファイルを読み込む */
    fun seedLearned(map: Map<String, NoiseReduction.Profile>) { learned.putAll(map) }

    /** ISO の段（1/3 段ごと）の位置（小数）。段 b の中心の ISO は 100 × 2^(b/3) */
    private fun isoPos(iso: Int): Float = 3f * kotlin.math.log2(maxOf(iso, 25) / 100f)
    private fun binCenterIso(bin: Int): Float = 100f * 2f.pow(bin / 3f)

    private fun noiseKey(): String = keyFor(isoPos(sensorIso).roundToInt())

    /** 覚える単位：カメラ｜ISO の段｜ISP の NR｜ズームの段 */
    private fun keyFor(bin: Int): String {
        // ズームの段（1・2・4・8倍）でも分ける。デジタルズームでは本体の拡大・処理でノイズの出方が変わり、
        // 1倍で覚えた値を 5倍で使うと 3〜4 分の1 に小さく見積もってしまう
        val zb = kotlin.math.log2(lastScale.coerceAtLeast(1f)).roundToInt()
        return "${lastSource.ifEmpty { "-" }}|$bin|${if (ispNr) 1 else 0}|z$zb"
    }

    /** ノイズは感度の平方根に比例するとみなして、プロファイルを感度 fromIso から toIso へ直す */
    private fun scaleIso(p: NoiseReduction.Profile, fromIso: Float, toIso: Float): NoiseReduction.Profile {
        val f = kotlin.math.sqrt((toIso / fromIso).coerceIn(0.01f, 100f))
        return NoiseReduction.Profile(FloatArray(p.luma.size) { p.luma[it] * f }, FloatArray(p.chroma.size) { p.chroma[it] * f },
            p.shape, p.radial, p.rawLuma, p.binSigma, p.binCount)
    }

    /**
     * いまの感度・ISP の NR・カメラ・ズームでのプロファイル（強さを掛ける前、上限をかけた値）。
     * 段ごとに覚えた値（段の中心の感度にそろえてある）を、前後の段から対数で補間し、いまの感度に直す。
     * 段の境目で別の値に飛ばないので、AE が ISO を少し動かしても NR の効き方が段で変わらない。
     * ISO・ISP の NR が変わったら、測るのを待たずにこれで先回りして切り替える
     */
    private fun profileNow(): NoiseReduction.Profile? {
        val iso = sensorIso.coerceAtLeast(25)
        val pos = isoPos(iso)
        val b0 = kotlin.math.floor(pos).toInt()
        val t = pos - b0
        val p0 = robustFor(keyFor(b0))?.let { scaleIso(it, binCenterIso(b0), iso.toFloat()) }
        val p1 = robustFor(keyFor(b0 + 1))?.let { scaleIso(it, binCenterIso(b0 + 1), iso.toFloat()) }
        val p = when {
            p0 != null && p1 != null && p0.luma.size == p1.luma.size && p0.chroma.size == p1.chroma.size -> {
                fun mix(a: Float, b: Float) = if (a <= 0f || b <= 0f) a * (1 - t) + b * t else a * (b / a).pow(t)
                NoiseReduction.Profile(FloatArray(p0.luma.size) { mix(p0.luma[it], p1.luma[it]) },
                    FloatArray(p0.chroma.size) { mix(p0.chroma[it], p1.chroma[it]) },
                    if (t < 0.5f) p0.shape else p1.shape, mix(p0.radial, p1.radial), null, null, null)
            }
            else -> p0 ?: p1
        } ?: return null
        profileIso = iso; profileIspNr = ispNr
        return capped(p)
    }
    /** profileNow を最後に作ったときの感度と ISP の NR */
    private var profileIso = 0
    private var profileIspNr = false
    /** 次のコマでノイズを測る（ISP の NR が切り替わったときなど、ノイズの性質が変わったと分かっているとき） */
    private var measureSoon = false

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
    private var lastMeterEv: Float = Float.NaN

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

    private var curExposureNs = 0L
    /** 時間方向の判定に実際に使った1画素のノイズ（0〜1。記録用） */
    @Volatile var temporalSig: Float = 0f
        private set
    /** 時間方向の平均：いまの「今のコマの割合」の下限 */
    private var temporalA: Float = 1f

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
    /** 照らし合わせができたコマの割合（低ければ、いちばん新しい結果で代える） */
    private var expMatchRate: Float = 0f
    /** 時間方向の平均が、どの露出量（log2(露出時間 × ISO × ブースト)）のコマでそろっているか。NaN = 不明 */
    private var histExpLog = Float.NaN
    /** このコマで、前のコマまでの平均を今の露出にそろえる倍率（今 ÷ 平均。1 = 段なし） */
    private var histExpRatio = 1f

    /** 揺らぎの確認用の数（録画の記録に出す）。GL スレッドで数え、記録のたびに取り出して 0 に戻す */
    class FlickerStats {
        private var frames = 0
        private var resets = 0
        private var expSteps = 0
        private var expStepMax = 0f
        @Synchronized fun frame(reset: Boolean, expStepEv: Float) {
            frames++
            if (reset) resets++
            if (expStepEv > 0f) { expSteps++; expStepMax = maxOf(expStepMax, expStepEv) }
        }
        /** (NR を通したコマ数, 平均をやり直したコマ数, 露出をそろえたコマ数, そろえた段の最大 [EV]) */
        @Synchronized fun take(): Snapshot = Snapshot(frames, resets, expSteps, expStepMax).also { frames = 0; resets = 0; expSteps = 0; expStepMax = 0f }
    }
    class Snapshot(val frames: Int, val resets: Int, val expSteps: Int, val expStepMax: Float)
    val flicker = FlickerStats()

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

    /**
     * いま描くコマ（ts）の撮影結果を記録から探し、ピントの位置・露出時間と露出の段の打ち消しを決める（1コマに1回）。
     * 見つからないコマは、ピントは不明、露出時間は前のまま
     */
    private fun applySensorResult(ts: Long) {
        var l = Float.NaN
        var exact = false
        synchronized(expLock) {
            for (i in 0 until EXP_RING) if (expTs[i] != 0L && abs(expTs[i] - ts) < EXP_MATCH_NS) {
                exact = true
                l = expLog[i]
                // 時間方向の平均を今の露出にそろえる倍率（照らし合わせができたコマだけ。代えた値で掛けるとずれる）
                val d = l - histExpLog
                histExpRatio = if (!histExpLog.isNaN() && abs(d) > EXP_STEP_MIN_EV && abs(d) <= EXP_RESET_EV) 2f.pow(d) else 1f
                histExpLog = l
                curFocus = expFocus[i]
                if (expTime[i] > 0) curExposureNs = expTime[i]
                break
            }
            if (!exact) { curFocus = Float.NaN; histExpRatio = 1f }
            expMatchRate += ((if (exact) 1f else 0f) - expMatchRate) * 0.02f
            // 照らし合わせがほとんどできない端末（時刻の基準が違う・結果が遅い）では、いちばん新しい結果で代える
            if (!exact && expMatchRate < 0.3f) {
                val last = (expHead + EXP_RING - 1) % EXP_RING
                if (expTs[last] != 0L) l = expLog[last]
            }
        }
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
    /** マスごとの黒の色（線形、本体の倍率で割った値） */
    private val blackRgb = FloatArray(64 * 48 * 3)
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
    /** ハイライト優先の持ち上げの入り具合（0〜1、測光ごとになめらかに） */
    private var protectGate = 0f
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
    /** 中間画像と FBO。0〜NR_LEVELS：多重解像度（0 は時間方向で平均した元）、RAW_SLOT：今のコマ、SPARE_SLOT：次の平均の書き込み先 */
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
    /** ジャイロを使うか（回転での位置合わせを使うときだけ。いまは使わないので、センサーも止めておく） */
    val usesGyro: Boolean get() = GYRO_ROTATION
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

    /**
     * カメラの時刻を、起動からの時間（スリープ込み。toBoot = true：ジャイロと同じ）か、
     * System.nanoTime（スリープを含まない。false：MediaRecorder の音声と同じ）の時計にそろえる。
     * カメラの時刻がどちらの時計かは端末によるので、近い方とみなす
     */
    private fun cameraTime(ts: Long, toBoot: Boolean): Long {
        val boot = android.os.SystemClock.elapsedRealtimeNanos()
        val now = System.nanoTime()
        val isBoot = abs(ts - boot) < abs(ts - now)
        return when {
            isBoot == toBoot -> ts
            toBoot -> ts + (boot - now)
            else -> ts - (boot - now)
        }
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
        program = Gl.program(Shaders.VERTEX, Shaders.FRAGMENT)
        meterProgram = Gl.program(Shaders.VERTEX, Shaders.METER_FRAGMENT)
        blackProgram = Gl.program(Shaders.VERTEX, Shaders.BLACK_FRAGMENT)
        blackLoc.clear()
        noiseProgram = Gl.program(Shaders.VERTEX, Shaders.NOISE_FRAGMENT)
        atrousProgram = Gl.program(Shaders.VERTEX, Shaders.ATROUS_FRAGMENT)
        atrousLoc.clear()
        downProgram = Gl.program(Shaders.VERTEX, Shaders.DOWN_FRAGMENT)
        downLoc.clear()
        temporalProgram = Gl.program(Shaders.VERTEX, Shaders.TEMPORAL_FRAGMENT)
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
        makeTarget(METER_W, METER_H).let { (t, f) -> meterTex = t; meterFbo = f }

        // 黒の底を測るFBO（測光と同じ大きさ）
        makeTarget(METER_W, METER_H).let { (t, f) -> blackTex = t; blackFbo = f }

        // ノイズ測定用のFBO（中央を等倍で写す）
        makeTarget(NOISE_N, NOISE_N).let { (t, f) -> noiseTex = t; noiseFbo = f }
        noiseProfile = null
        shownProfile = null
        shownNorm = null
        pendingNoise = null
        tempPending = false
        history.clear()
        measureGen++
        makeTarget(NOISE_N, NOISE_N).let { (t, f) -> cornerTex = t; cornerFbo = f }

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

    override fun onDrawFrame(gl: GL10?) = drawFrame()

    /** 測光で決めた目標へ、毎コマ少しずつ近づける（段差でチラつかないように） */
    private fun easeParams() {
        val k = EASE_PER_FRAME
        meteredGainEv += (targetGainEv - meteredGainEv) * k
        // 強さの目標は毎コマ、いまの感度とプロファイルから決め直す（以前は測ったときだけで、感度が下がっても約 1 秒強いままだった）
        updateStrength()
        noiseStrength = if (strengthTarget <= 0f) 0f else noiseStrength + (strengthTarget - noiseStrength) * k
        easeProfile()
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

    /**
     * 描画に使うプロファイル。測定で変わった分は、対数で毎コマ PROFILE_EASE ずつ近づける（σ は倍率で変わるので対数で追う）。
     * 感度で変わる分（ノイズ ∝ √ISO）は待たずにそのコマの感度に合わせる（先回り）。両方を同じ速さで追うと、
     * 明るい所へ振って感度が下がったあと、ノイズの見積もりが 1 秒近く大きいままで、ならしすぎていた
     */
    private fun easeProfile() {
        val target = noiseProfile ?: return
        val iso = sensorIso.coerceAtLeast(25).toFloat()
        val tn = scaleIso(target, noiseProfileIso.toFloat(), 100f)
        val cur = shownNorm
        if (cur == null || cur.luma.size != tn.luma.size || cur.chroma.size != tn.chroma.size || cur.shape.size != tn.shape.size) {
            shownNorm = tn
        } else shownNorm = easeToward(cur, tn)
        shownProfile = scaleIso(shownNorm!!, 100f, iso)
    }

    /** 描画用のプロファイルを、なめらかに追わずにいまの noiseProfile へ切り替える（ズーム・カメラ・本体の NR の切り替え） */
    private fun snapShownProfile() {
        shownNorm = null
        easeProfile()
    }

    private fun easeToward(cur: NoiseReduction.Profile, target: NoiseReduction.Profile): NoiseReduction.Profile {
        fun ease(a: Float, b: Float): Float =
            if (a <= 0f || b <= 0f) b else a * (b / a).pow(PROFILE_EASE)
        var moved = false
        fun easeAll(a: FloatArray, b: FloatArray) = FloatArray(a.size) { i -> ease(a[i], b[i]).also { if (abs(it - a[i]) > 1e-6f) moved = true } }
        val luma = easeAll(cur.luma, target.luma)
        val chroma = easeAll(cur.chroma, target.chroma)
        val shape = easeAll(cur.shape, target.shape)
        val radial = ease(cur.radial, target.radial)
        if (abs(radial - cur.radial) > 1e-6f) moved = true
        return if (moved) NoiseReduction.Profile(luma, chroma, shape, radial, target.rawLuma, target.binSigma, target.binCount) else cur
    }

    private fun drawFrame() {
        while (true) { (measureResults.poll() ?: break).invoke() }
        easeParams()
        val st = surfaceTexture ?: return
        try {
            st.updateTexImage()
        } catch (e: RuntimeException) {
            return // SurfaceTexture がすでに破棄されている
        }
        st.getTransformMatrix(texMatrix)
        lastFrameTs = curFrameTs
        curFrameTs = cameraTime(st.timestamp, toBoot = true)
        lastFocus = curFocus
        applySensorResult(st.timestamp)

        if (frame % METER_EVERY == 0) meter()
        val sc = noiseScale
        if (abs(sc - lastScale) > 0.005f) {
            lastScale = sc; scaleChangedAt = System.nanoTime(); temporalReset = true; tempHistory.clear(); temporalSigma = Float.NaN
            motionHistory.clear(); motionSigma = Float.NaN; motionPhase = 0; coarseHistory.clear(); coarseSigma = Float.NaN
            measureGen++
            profileNow()?.let { noiseProfile = it }   // ズームの段が変わったら、その段で覚えた値に
            snapShownProfile()   // 時間方向の平均もやり直すので、ここは追従させずに切り替える
        }
        val src = noiseSource
        if (src != lastSource) {
            lastSource = src
            measureGen++
            motionHistory.clear(); motionSigma = Float.NaN; motionPhase = 0; coarseHistory.clear(); coarseSigma = Float.NaN
            expRef = Float.NaN  // カメラが替わると露出量の基準も違う
            profileNow()?.let { noiseProfile = it }
            snapShownProfile()   // カメラが替わるとノイズも別物。平均もやり直すので、追従させずに切り替える
            scaleChangedAt = System.nanoTime()
            temporalReset = true
        }
        if (tempPending) measureTemporal()
        if (motionPhase > 0) measureMotionNoise()
        // 感度・ISP の NR が変わったら、測るのを待たずにその条件のプロファイルへ（先回り）。
        // ISP の NR の切り替えはノイズの性質ごと変わるので、すぐ測り直す
        // 本体の NR の切り替えはノイズの粒の性質ごと変わるので、描画用も追従させずに切り替える
        if (ispNr != profileIspNr) { profileIspNr = ispNr; measureSoon = true; profileNow()?.let { noiseProfile = it }; snapShownProfile() }
        else if (noiseProfile != null && abs(isoPos(sensorIso) - isoPos(profileIso)) > ISO_REFRESH_STEP) profileNow()?.let { noiseProfile = it }
        if (frame % NOISE_EVERY == 0 || measureSoon) measureNoise()
        // 多重解像度の分解は、ノイズリダクションかシャープネスのどちらかを使うときに作る
        val nrOn = (noiseStrength > 0f || (sharpness > 0 && !sharpCalib)) && shownProfile != null && buildPyramid()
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
        // ディザは場所だけで決める（毎コマ変えると、時間方向でならした揺れを 1 LSB 分足し直し、64 コマごとに同じ模様が戻っていた）
        GLES30.glUniform1f(u(program, loc, "uSeed"), 0f)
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
        val pts = cameraTime(timestampNs, toBoot = false)
        if (encoderFirstPtsNs == 0L) encoderFirstPtsNs = pts
        EGLExt.eglPresentationTimeANDROID(dpy, enc.surface, pts)
        EGL14.eglSwapBuffers(dpy, enc.surface)
        EGL14.eglMakeCurrent(dpy, draw, read, ctx)
        GLES30.glViewport(0, 0, viewW, viewH)
    }

    /** 録画を始める：surface（MediaRecorder の入力）を録画先にする。結果は GL スレッドから返す */
    fun attachEncoder(surface: Surface, width: Int, height: Int, onResult: (Boolean) -> Unit) {
        // 前の録画の値を、録画先を付ける前に消しておく（記録の最初の行が前の録画の時刻で数えられていた）
        encoderFirstFrameMs = 0L
        encoderFirstFrameTs = 0L
        encoderFirstPtsNs = 0L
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
        // AEロック中は、ゲイン（ハイライト優先・張り付いた分）と白点・黒点を止める
        if (!gainLocked) {
            // 露出が端に張り付いた分をゲインで補っている間は、白飛び防止の持ち上げは重ねない
            // 持ち上げを使うか（ハイライトが上限に近いか）は、なめらかに入り切りする。明るい部分の測定（上位 2%）は振ると
            // 測るたびに上限をまたぐので、入り切りを段にすると、持ち上げが 0 と 0.9 EV を行き来して明るさが脈打っていた（v0.45.0）
            val hiLimit = CameraController.HI_LIMIT_EV - HI_ACTIVE_MARGIN_EV
            val gate = if (abs(extraGainEv) > 0.05f || !evaluative || hiEv.isNaN()) 0f
                else smoothstep(hiLimit - HI_GATE_WIDTH_EV, hiLimit + HI_GATE_WIDTH_EV, hiEv)
            protectGate += (gate - protectGate) * SMOOTHING
            // 持ち上げる量は、露出を下げた分にそのまま合わせる。露出の段は露出の段の打ち消し（expCompEv）がその場で戻し、
            // 毎コマ EXP_EASE で手放す。表示のゲインは同じ割合（EASE_PER_FRAME）でこの値に近づくので、二つの和は一定
            protectGainEv = ((userEv - headroom) - meanEv).coerceIn(0f, CameraController.MAX_PROTECT_EV) * protectGate
            appliedExtraEv = extraGainEv

            // 白点・黒点。白点はハイライト優先の分だけ広げる。
            // ネガ（黒側だけ）・モノクロ（両側）は、画面の輝度の分布から許す割合だけがはみ出す位置まで狭める
            val base = tone
            val widened = if (protectGainEv > 0.01f) base.copy(highlightEv = base.highlightEv + protectGainEv) else base
            val (h, sh) = if (base.clip > 0f || base.clipWhite > 0f) {
                val lo = if (base.clip > 0f) SceneWindow.percentiles(rawEvs, base.clip).first + meteredGainEv else Float.NaN
                val hi = if (base.clipWhite > 0f) SceneWindow.percentiles(rawEvs, base.clipWhite).second + meteredGainEv else Float.NaN
                SceneWindow.window(widened, lo, hi)
            } else widened.highlightEv to widened.shadowEv
            // 絵の形（白点・黒点）は明るさの追従（約 0.4 秒）より 5 倍ほど遅く（約 2 秒）。速さが近いと互いに追い合ってうねる
            windowH += (h - windowH) * WINDOW_SMOOTHING
            windowS += (sh - windowS) * WINDOW_SMOOTHING
        }
        targetGainEv = headroom + protectGainEv + appliedExtraEv

        // ヒストグラム：仕上がり（トーンカーブ後）の輝度で数える
        val c = curve
        val bins = IntArray(HIST_BINS)
        val g = meteredGainEv
        for (i in 0 until METER_W * METER_H) {
            val out = c.outputEncoded(0.18f * 2f.pow(rawEvs[i] + g))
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

    /** センサーの 1 画素が映像の何画素か（ズームの倍率を丸めた値、1 以上。静止画の NoiseReduction.reduce と同じ丸め） */
    private fun sensorStep(): Float = lastScale.roundToInt().coerceAtLeast(1).toFloat()

    /** 中間画像どうしの処理：p を使い、座標をそのまま（回転・拡大・ずらしなし）にする */
    private fun usePlain(p: Int, cache: HashMap<String, Int>) {
        GLES30.glUseProgram(p)
        GLES30.glUniformMatrix4fv(u(p, cache, "uTexMatrix"), 1, false, identity, 0)
        GLES30.glUniform1f(u(p, cache, "uRotation"), 0f)
        GLES30.glUniform2f(u(p, cache, "uScale"), 1f, 1f)
        GLES30.glUniform2f(u(p, cache, "uUvScale"), 1f, 1f)
        GLES30.glUniform2f(u(p, cache, "uUvOffset"), 0f, 0f)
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
    private var tempPending = false
    /** 時間方向の判定の物差しのノイズを測る2コマの読み戻し（1 = 1枚目を読む、2 = 2枚目を読んで計算へ） */
    private var motionPhase = 0
    private var motionA: ByteArray? = null
    private var motionN = 0
    private val motionHistory = ArrayDeque<Float>()
    /**
     * 時間方向の判定に使う1画素のノイズ（ならした2コマの差から。エンコード後の 0〜1）。NaN = まだ。
     * 帯域で測る σ は、高感度で端末の NR が細かい粒を消すと小さく出て、残る粗いむらの揺れを「動き」と取り違える
     */
    @Volatile var motionSigma: Float = Float.NaN
        private set
    private val coarseHistory = ArrayDeque<Float>()
    /** 粗く見た（20 画素の平均の）1コマのノイズ。大きな物の動きはこの物差しで見分ける。NaN = まだ */
    @Volatile var coarseSigma: Float = Float.NaN
        private set
    /*
     * ノイズの測定の計算（多重解像度で帯域ごとに測る・2コマの差・四隅の比）は重いので、GL スレッドでは読み戻しだけ行い、
     * 計算は裏のスレッドで行う。GL スレッドで計算すると、約1秒ごとに描画が 2〜4 コマ止まり、録画にコマ落ちが出ていた。
     * 結果は measureResults に入れ、次に描くコマで GL スレッドが反映する（history・noiseProfile は GL スレッドだけが触る）
     */
    private val measureResults = java.util.concurrent.ConcurrentLinkedQueue<() -> Unit>()
    @Volatile private var measureBusy = false
    /** ズーム・カメラの切り替え、作り直しで増やす。古い条件で測った結果は反映しない */
    @Volatile private var measureGen = 0
    /** 測定で読んだコマ（次のコマと合わせて裏で計算する）。GL スレッドだけが触る */
    private class PendingNoise(
        val center: ByteArray, val corners: ByteArray, val cn: Int, val z: Float, val gen: Int, val key: String,
        val meterEv: Float, val calib: Boolean, val prevRadial: Float, val source: String, val scale: Float, val iso: Int,
        val gainEv: Float, val tint: Float, val tw: Int, val th: Int,
    )
    private var pendingNoise: PendingNoise? = null
    private val tempHistory = ArrayDeque<Float>()
    /** 2コマの差で測った、いちばん細かい帯域の輝度ノイズ（0〜1）。NaN = まだ */
    @Volatile var temporalSigma: Float = Float.NaN
        private set

    /** 使うプロファイル：感度からの上限と、2コマの差で測ったノイズの上限をかける */
    private fun capped(p: NoiseReduction.Profile): NoiseReduction.Profile =
        NoiseReduction.capByTemporal(NoiseReduction.capForIso(p, sensorIso), temporalSigma, sensorIso)

    /** 映像（外部テクスチャ）を最近傍で読む（補間でノイズが薄まらないように）。終わったら線形に戻す */
    private inline fun <T> sampleNearest(block: () -> T): T {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        try {
            return block()
        } finally {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /** 映像の中央 cn 四方を z 画素おきに noisePixels へ読む（sampleNearest の中で呼ぶ。noiseProgram を使ったまま返る） */
    private fun readCenter(cn: Int, z: Float) {
        val (tw, th) = textureSize
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, noiseFbo)
        GLES30.glViewport(0, 0, cn, cn)
        GLES30.glUseProgram(noiseProgram)
        bindCommon(noiseProgram, noiseLoc)
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uRotation"), 0f)
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uSpeckT"), 0f)   // 測るときは元のまま
        GLES30.glUniform2f(u(noiseProgram, noiseLoc, "uUvScale"), cn * z / tw, cn * z / th)
        draw(noiseProgram)
        noisePixels.clear()
        GLES30.glReadPixels(0, 0, cn, cn, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, noisePixels)
    }

    /** 中央を読み戻して、画素の値（RGBA）をそのまま写し取る（計算は裏のスレッドで） */
    private fun readCenterBytes(cn: Int, z: Float): ByteArray {
        sampleNearest { readCenter(cn, z) }
        return ByteArray(cn * cn * 4).also { noisePixels.position(0); noisePixels.get(it) }
    }

    /**
     * 測定の次のコマで同じ所を読み、2コマを合わせて裏で計算する：
     *  - 場面が動いていたか（NoiseReduction.isMoving）。動いていた回の測定は、模様の動きを拾って大きく出るので、
     *    覚えない・使わない（振りながら ISO が上がる所で、ノイズの見積もりが感度の上限に張り付き、ならしすぎていた）
     *  - 2コマの差によるノイズ（模様を拾わない上限）
     *  - 1コマで測る帯域ごとのノイズ・四隅の比
     */
    private fun measureTemporal() {
        tempPending = false
        val pn = pendingNoise ?: return
        pendingNoise = null
        val cur = readCenterBytes(pn.cn, pn.z)
        measureBusy = true
        MEASURE_EXEC.execute {
            try {
                val cn = pn.cn
                val hn = NOISE_N / 2
                val yc = plane(pn.center, cn, 0)
                val yn = plane(cur, cn, 0)
                val moving = NoiseReduction.isMoving(yc, yn, NoiseReduction.isoCapLsb(pn.iso) * PIXEL_SIGMA_FROM_BAND / 255f)
                val t = if (moving) null else runCatching {
                    NoiseReduction.temporalSigma(NoiseReduction.band0(yn), NoiseReduction.band0(yc))
                }.getOrNull()
                val corners = (0 until 4).map { q -> plane(pn.corners, NOISE_N, 0, NOISE_N, (q % 2) * hn, (q / 2) * hn, hn) }
                val cy = (cn - hn) / 2
                val center by lazy { NoiseReduction.Plane(hn, hn, FloatArray(hn * hn) { yc.v[(cy + it / hn) * cn + cy + it % hn] }) }
                val measured = NoiseReduction.measure(yc, plane(pn.center, cn, 1), plane(pn.center, cn, 2), NR_LEVELS, NR_LEVELS, 1f)
                // 四隅の切り出しが映像からはみ出す（大きくズームしている）ときは、四隅の倍率を前のまま使う
                val cornerFits = cn >= hn && hn * pn.z / 2f <= 0.15f * minOf(pn.tw, pn.th)
                val radial = if (cornerFits && !moving) NoiseReduction.radialRatio(center, corners) else pn.prevRadial
                val m = NoiseReduction.Profile(measured.luma, measured.chroma, measured.shape, radial, measured.rawLuma, measured.binSigma, measured.binCount)
                if (pn.calib) measureEdge(yc)
                // 測れなかった回（白飛びで一面が飽和して差が 0、など）と、場面が動いていた回は貯めない
                val valid = m.luma[0] > MIN_VALID_SIGMA && pn.meterEv < MAX_VALID_MEAN_EV && !moving
                measureResults.add {
                    if (t != null && pn.gen == measureGen) {
                        tempHistory.addLast(t)
                        if (tempHistory.size > 5) tempHistory.removeFirst()
                        // 揺れで差が大きく出る回があるので、最近の小さい方
                        temporalSigma = tempHistory.sorted()[0]
                        noiseProfile?.let { noiseProfile = NoiseReduction.capByTemporal(it, temporalSigma, sensorIso) }
                    }
                    if (moving) movingCount++
                    applyMeasurement(pn.gen, pn.key, m, valid && !pn.calib, pn.source, pn.scale, pn.iso, pn.gainEv, pn.meterEv, pn.tint, pn.tw, pn.th)
                }
            } catch (e: Exception) {
                Log.w(TAG, "measureNoise", e)
            } finally {
                measureBusy = false
            }
        }
    }

    /** 場面が動いていて使わなかった測定の数（記録用。取り出すと 0 に戻す） */
    @Volatile private var movingCount = 0
    fun takeMovingCount(): Int = movingCount.also { movingCount = 0 }

    /**
     * 続けて2コマ、中央を映像の画素のまま（間引かず）読み、ならした差の揺れを裏で測る。
     * 時間方向の判定（Shaders.TEMPORAL_FRAGMENT）と同じく、映像の画素で [1,2,1]² にならした値の差で測る
     */
    private fun measureMotionNoise() {
        if (motionPhase == 1) {
            val (tw, th) = textureSize
            motionN = minOf(NOISE_N, tw, th)
            motionA = readCenterBytes(motionN, 1f)
            motionPhase = 2
            return
        }
        motionPhase = 0
        val a = motionA ?: return
        motionA = null
        val n = motionN
        val b = readCenterBytes(n, 1f)
        val gen = measureGen
        MEASURE_EXEC.execute {
            val pa = plane(a, n, 0); val pb = plane(b, n, 0)
            val d = runCatching { NoiseReduction.smoothedDiffSigma(pa, pb) }.getOrNull() ?: return@execute
            val coarse = runCatching { NoiseReduction.coarseDiffSigma(pa, pb) }.getOrNull()
            val pix = d * NoiseReduction.PIXEL_SIGMA_FROM_SMOOTHED_DIFF
            measureResults.add {
                if (gen != measureGen) return@add
                // 揺れ・ピントの動きで大きく出る回があるので、小さい方から2番目（1回だけの外れも避ける）
                fun push(q: ArrayDeque<Float>, v: Float): Float {
                    q.addLast(v)
                    if (q.size > 5) q.removeFirst()
                    val sorted = q.sorted()
                    return sorted[minOf(1, sorted.size - 1)]
                }
                motionSigma = push(motionHistory, pix)
                if (coarse != null && coarse > 0f) coarseSigma = push(coarseHistory, coarse)
            }
        }
    }

    /** 読み戻した RGBA の1チャンネルを 0〜1 の面にする */
    private fun plane(px: ByteArray, n: Int, ch: Int, stride: Int = n, x0: Int = 0, y0: Int = 0, w: Int = n): NoiseReduction.Plane =
        NoiseReduction.Plane(w, w, FloatArray(w * w) { (px[((y0 + it / w) * stride + x0 + it % w) * 4 + ch].toInt() and 0xFF) / 255f })

    /** 強さ：ISO からと、測ったノイズ（センサーの画素の単位）からの大きい方。ISO が低く出るカメラでも見えるノイズにはかける */
    private fun updateStrength() {
        val kIso = NoiseReduction.strength(sensorIso * 2f.pow(protectGainEv))
        val p = noiseProfile
        strengthTarget = if (!nrEnabled) 0f else maxOf(kIso, p?.let { NoiseReduction.strengthFromNoise(it.luma[0] * 255f) } ?: 0f)
    }

    private fun measureNoise() {
        // ズームを動かしている間と止まって間もない間、前の計算が終わっていない間は測らず、それまでのプロファイルを使う
        if (System.nanoTime() - scaleChangedAt < ZOOM_SETTLE_NS || measureBusy || pendingNoise != null) return
        measureSoon = false
        val (tw, th) = textureSize
        // ズーム中は z 画素おきに切り出す（引き伸ばされたノイズをセンサーの画素に戻して測る）
        // 大きくズームしているときは切り出しを小さくし、間引きの間隔をズームの倍率どおりに保つ
        // （NOISE_N のままだと映像からはみ出すので間隔が頭打ちになり、引き伸ばされたむらを細かく測りすぎていた）
        val minDim = minOf(tw, th)
        val cn = (minDim / lastScale).toInt().coerceIn(MIN_NOISE_N, NOISE_N)
        val z = lastScale.coerceAtMost(minDim / cn.toFloat())
        // 四隅：半分の大きさで4か所を1枚に並べて写す（周辺減光の補正で四隅ほどノイズが大きい）
        val hn = NOISE_N / 2
        val cornerBytes = ByteArray(NOISE_N * NOISE_N * 4)
        val centerBytes = sampleNearest {
            readCenter(cn, z)
            val c = ByteArray(cn * cn * 4).also { noisePixels.position(0); noisePixels.get(it) }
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
            cornerPixels.position(0); cornerPixels.get(cornerBytes)
            c
        }
        tempPending = true
        motionPhase = 1
        // 測った時の条件（反映するときには変わっていることがある）。計算は次のコマを読んでから（measureTemporal）
        pendingNoise = PendingNoise(centerBytes, cornerBytes, cn, z, measureGen, noiseKey(), lastMeterEv, sharpCalib,
            noiseProfile?.radial ?: 1f, lastSource, lastScale, sensorIso, protectGainEv, tintEst, tw, th)
    }

    /** 裏で測った結果を反映する（GL スレッド） */
    private fun applyMeasurement(gen: Int, key: String, m: NoiseReduction.Profile, learn: Boolean, source: String, scale: Float, iso: Int,
        gainEv: Float, meterEv: Float, tint: Float, tw: Int, th: Int) {
        // カメラ・ISO・ISP の NR ごとに測定を貯め、下側をとる（場面の模様・陰影の影響を外す）。
        // 校正中（白黒の境目を写している）は、ノイズの学習に使わない
        val dq = history.getOrPut(key) { ArrayDeque() }
        // 段の中心の感度にそろえて貯める（段の中のどの感度で測っても同じ物差しになり、補間できる）
        val bin = key.split('|').getOrNull(1)?.toIntOrNull() ?: isoPos(iso).roundToInt()
        val mc = scaleIso(m, iso.coerceAtLeast(25).toFloat(), binCenterIso(bin))
        if (learn) {
            dq.addLast(mc)
            if (dq.size > HISTORY_MAX) dq.removeFirst()
            nLearn++
            // 覚えた値（前の撮影）が、いまの測定と LEARN_MISMATCH 倍以上違う回が続いたら、覚えた値を捨てて測定から作り直す。
            // 覚えた値は測定が貯まるまで重く使うので、古い値が実態の 1/3 だと、追いつくまで 10 秒近く NR が弱かった
            val l = learned[key]
            val now = mc.luma[0]
            val off = l != null && now > 0f && l.luma[0] > 0f &&
                maxOf(now / l.luma[0], l.luma[0] / now) > LEARN_MISMATCH
            val c = if (off) (learnMismatch[key] ?: 0) + 1 else 0
            learnMismatch[key] = c
            if (c >= LEARN_MISMATCH_COUNT) {
                learnMismatch[key] = 0
                learned.remove(key)
                robustFor(key)?.let { fresh -> learned[key] = fresh; onLearned?.invoke(key, fresh) }
            }
        }
        // 測ってから条件が変わった（ズーム・カメラ・ISO の段・ISP の NR）ら、今のプロファイルは変えない
        if (gen == measureGen && key == noiseKey()) {
            profileNow()?.let { noiseProfile = it }
            if (learn && nLearn % LEARN_SAVE_EVERY == 0 && dq.size >= LEARN_MIN_SAMPLES) {
                robustFor(key)?.let { learned[key] = it; onLearned?.invoke(key, it) }
            }
        }
        updateStrength()
        onNoiseSample?.invoke(NoiseSample(source, scale, iso, gainEv, meterEv, noiseStrength, tint, m, tw, th))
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
            if (scanTex != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(scanTex), 0)
                GLES30.glDeleteFramebuffers(1, intArrayOf(scanFbo), 0)
            }
            makeTarget(w, h).let { (t, f) -> scanTex = t; scanFbo = f }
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
        val isoW = smoothstep(BLACK_ISO_START, BLACK_ISO_FULL, sensorIso.toFloat())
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
        // マスごとの線形の RGB を、本体の倍率が分かればその場所の倍率で割って「倍率を掛ける前のずれ」にそろえる
        // （周辺も中央も同じ物差し）。明るさ（暗いマスを選ぶ）は割る前の値で決める
        val sm = shading
        val streamAspect = 1f / textureAspect
        for (i in 0 until n) {
            val r = tr.decode((blackPixels.get(i * 4).toInt() and 0xFF) / 255f)
            val g = tr.decode((blackPixels.get(i * 4 + 1).toInt() and 0xFF) / 255f)
            val b = tr.decode((blackPixels.get(i * 4 + 2).toInt() and 0xFF) / 255f)
            blackLuma[i] = 0.2126f * r + 0.7152f * g + 0.0722f * b
            var gr = 1f; var gg = 1f; var gb = 1f
            if (sm != null) {
                sm.at((i % METER_W + 0.5f) / METER_W, 1f - (i / METER_W + 0.5f) / METER_H, streamAspect, shadeBuf)
                gr = shadeBuf[0].coerceAtLeast(0.5f); gg = shadeBuf[1].coerceAtLeast(0.5f); gb = shadeBuf[2].coerceAtLeast(0.5f)
            }
            blackRgb[i * 3] = r / gr; blackRgb[i * 3 + 1] = g / gg; blackRgb[i * 3 + 2] = b / gb
        }
        val k = maxOf(8, (n * BLACK_FRACTION).toInt())
        val limit = blackLuma.copyOf().also { it.sort() }[k - 1]
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var c = 0
        for (i in 0 until n) {
            if (blackLuma[i] > limit || c >= k) continue
            sr += blackRgb[i * 3]; sg += blackRgb[i * 3 + 1]; sb += blackRgb[i * 3 + 2]
            c++
        }
        if (c == 0) return
        val r = (sr / c).toFloat(); val g = (sg / c).toFloat(); val b = (sb / c).toFloat()
        val m = minOf(r, minOf(g, b))
        val yd = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val isoF = smoothstep(BLACK_ISO_START, BLACK_ISO_FULL, sensorIso.toFloat())
        val nearBlack = 1f - smoothstep(BLACK_Y_FULL, BLACK_Y_MAX, yd)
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
                for (j in 0..2) acc[j] += blackRgb[i * 3 + j]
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
                val wE = isoF * (1f - smoothstep(BLACK_Y_FULL, BLACK_Y_MAX, yE))
                t = (((ed[j] - mE) - (ce[j] - mC)) / ed[3] * wE).coerceIn(0f, BLACK_MAX)
            }
            blackOff[3 + j] += (t - blackOff[3 + j]) * BLACK_SMOOTHING
        }
        darkDesatTarget = isoF * DARK_DESAT_MAX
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
        // 周りを見る距離はセンサーの画素に合わせる（ズームで引き伸ばされた点は 1 画素より大きく、映像の画素で見ると孤立して見えない）
        val step = sensorStep()
        GLES30.glUniform2f(u(noiseProgram, noiseLoc, "uPix"), step / tw, step / th)
        val sigPix0 = (shownProfile?.luma?.get(0) ?: 0f) * PIXEL_SIGMA_FROM_BAND
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uSpeckT"),
            if (noiseStrength > 0f) maxOf(sigPix0 * NoiseReduction.SPECK_K, NoiseReduction.SPECK_MIN / 255f) else 0f)
        val sigC0 = (shownProfile?.chroma?.get(0) ?: 0f) * PIXEL_SIGMA_FROM_BAND
        GLES30.glUniform1f(u(noiseProgram, noiseLoc, "uSpeckC"),
            if (noiseStrength > 0f) maxOf(sigC0 * NoiseReduction.SPECK_K, NoiseReduction.SPECK_MIN / 255f) else 0f)
        draw(noiseProgram)
        // 2. 時間方向：前のコマまでの平均（0）と混ぜて予備に書き、0 と入れ替える
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, nrFbo[SPARE_SLOT])
        usePlain(temporalProgram, temporalLoc)
        GLES30.glUniform2f(u(temporalProgram, temporalLoc, "uTexel"), 1f / tw, 1f / th)
        GLES30.glUniform1i(u(temporalProgram, temporalLoc, "uCur"), 1)
        GLES30.glUniform1i(u(temporalProgram, temporalLoc, "uPrev"), 2)
        val sigPix = (shownProfile?.luma?.get(0) ?: 0f) * PIXEL_SIGMA_FROM_BAND
        // 測ったノイズは本体のノイズ処理で細かい粒が消えた後の値で小さく出るので、感度に応じた下限を設ける
        // （下限がないと、残ったまだらの揺らぎを「動き」と判定して、前のコマと混ぜなくなる）
        val sigFloor = (TEMPORAL_SIG_MIN + (TEMPORAL_SIG_HIGH - TEMPORAL_SIG_MIN) * noiseStrength) / 255f
        // 判定と同じ物差し（ならした2コマの差）で測った値があれば、それを下回らないようにする
        // 手持ちで画面全体が動いていると差が大きく出るので、感度から見込む上限で抑える（低感度で残像を出さない）
        val sigMotion = (motionSigma.takeIf { !it.isNaN() } ?: 0f)
            .coerceAtMost(NoiseReduction.isoCapLsb(sensorIso) * PIXEL_SIGMA_FROM_BAND / 255f)
        temporalSig = maxOf(sigPix, sigFloor, sigMotion)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uSig"), temporalSig)
        // 粗い物差しの動きの判定（測れていなければ 0 = しない）
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uSigCoarse"), coarseSigma.takeIf { !it.isNaN() } ?: 0f)
        // ノイズリダクションを使わない（シャープネスだけの）ときは、前のコマと混ぜない
        // 前のコマまでの平均をどれだけ使うかは、感度・ノイズ・画面の動き・シャッター速度で変える（TemporalWeight）
        val dtNs = (curFrameTs - lastFrameTs).takeIf { lastFrameTs > 0 && it in 1..200_000_000 } ?: 33_333_333L
        // 動きは画素ごとに、3×3 と粗い物差しの2つで見分ける（シェーダ）。以前はジャイロの大きさで画面全体の平均の割合を
        // 下げていたが、OIS で像が止まっていても手の揺れで平均が減り（0.39.0 の不具合）、画素ごとの判定とも二重だった
        val expFrac = if (curExposureNs > 0) curExposureNs.toFloat() / dtNs else 0.5f
        temporalA = com.myfilmcamera.process.TemporalWeight.minA(noiseStrength, sensorIso, 0f, expFrac)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uMinA"), temporalA)
        val sh = shownProfile?.shape
        if (sh != null && sh.size >= 4) GLES30.glUniform4f(u(temporalProgram, temporalLoc, "uShape"), sh[0], sh[1], sh[2], sh[3])
        else GLES30.glUniform4f(u(temporalProgram, temporalLoc, "uShape"), 1f, 1f, 1f, 1f)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uRadial"), shownProfile?.radial ?: 1f)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uAspect"), tw.toFloat() / th)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uReset"), if (temporalReset) 1f else 0f)
        GLES30.glUniform1f(u(temporalProgram, temporalLoc, "uExpRatio"), if (temporalReset) 1f else histExpRatio)
        GLES30.glUniform1i(u(temporalProgram, temporalLoc, "uTransfer"), transfer.glslId)
        // 1コマだけの暗い点の判定：NR を強くかける高感度だけ（低感度では小さな暗い被写体を消さないように）
        val impulse = noiseStrength > 0f && sensorIso >= IMPULSE_ISO
        GLES30.glUniform2f(u(temporalProgram, temporalLoc, "uImpulseR"),
            if (impulse) 2f * step / tw else 0f, if (impulse) 2f * step / th else 0f)
        flicker.frame(reset = temporalReset, expStepEv = if (temporalReset || histExpRatio == 1f) 0f else abs(kotlin.math.log2(histExpRatio)))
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
        usePlain(atrousProgram, atrousLoc)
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
            usePlain(downProgram, downLoc)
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
        val p = shownProfile ?: return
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
        // 2コマの差で測った揺れが、帯域で測ったノイズ（1画素）の何倍か。平均の効いていない所の空間 NR をこの分強める（1〜3 倍）
        val bandPix = p.luma[0] * PIXEL_SIGMA_FROM_BAND
        val fresh = if (motionSigma.isNaN() || bandPix <= 0f) 1f else (motionSigma / bandPix).coerceIn(1f, FRESH_BOOST_MAX)
        GLES30.glUniform1f(u(program, loc, "uFreshBoost"), fresh)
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

    /** 読み戻し用の描き先（RGBA8 のテクスチャと FBO、最近傍）を作る。(テクスチャ, FBO) */
    private fun makeTarget(w: Int, h: Int): Pair<Int, Int> {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val tex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glGenFramebuffers(1, ids, 0)
        val fbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return tex to fbo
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

    companion object {
        private const val TAG = "PreviewRenderer"
        /** ノイズの測定の計算をするスレッド（画面の作り直しでレンダラーが替わっても1本） */
        private val MEASURE_EXEC = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "NoiseMeasure").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }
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
        /** 覚えた値を捨てる、測定との食い違い（倍）と、それが続いた回数 */
        private const val LEARN_MISMATCH = 1.5f
        private const val LEARN_MISMATCH_COUNT = 2
        /** 有効な測定とみなす下限（8bit で 0.05）と、白飛びしすぎた場面の上限（平均の明るさ [EV]） */
        private const val MIN_VALID_SIGMA = 0.05f / 255f
        private const val MAX_VALID_MEAN_EV = 1.5f
        /** ズームが止まってから測り始めるまで（要求がコマに反映されるまでの遅れより十分長く） */
        private const val ZOOM_SETTLE_NS = 700_000_000L
        /** 多重解像度の段数：輝度 4 段（1〜8 画素）＋色差だけ 2 段（16・32 画素。大きな色むら用。輝度はこの2段を縮めない） */
        const val NR_LEVELS = 6
        private const val RAW_SLOT = NR_LEVELS + 1
        private const val SPARE_SLOT = NR_LEVELS + 2
        /** 測光で決めた値に毎コマ近づける割合（約 0.4 秒で 63%。以前の 6コマごと 0.25 とほぼ同じ速さ） */
        private const val EASE_PER_FRAME = 0.08f
        /**
         * 白点・黒点（場面に合わせた窓）の追い方（測光ごと＝6コマごと。約 2 秒で 63%）。
         * 制御の速さの段：露出の段の打ち消し・ゲイン（約 0.4 秒）＜ 本体の AE への補正（約 1〜2 秒）＜ 窓・色かぶり・黒の補正（約 2〜3 秒）
         */
        private const val WINDOW_SMOOTHING = 0.1f
        /** プロファイルを感度に合わせて作り直す、感度の変化（段＝1/3 EV の単位。0.25 段 ≒ 1/12 EV） */
        private const val ISO_REFRESH_STEP = 0.25f
        /** これより大きく向きが変わったコマ（振り回し）は重ねない [rad]（約4°） */
        private const val MAX_WARP_RAD = 0.07f
        /** ジャイロの回転で前のコマをずらすか（OIS のある端末では使わない） */
        private const val GYRO_ROTATION = false
        private const val EXP_RING = 16
        /** コマの時刻と撮影結果の時刻がこれより近ければ同じコマ */
        private const val EXP_MATCH_NS = 2_000_000L
        /** 打ち消した段を戻す速さ（1コマあたり） */
        private const val EXP_EASE = EASE_PER_FRAME
        /** 時間方向の平均を露出にそろえる最小の段 [EV]（これより小さい差は同じ露出とみなす） */
        private const val EXP_STEP_MIN_EV = 0.01f
        /** 1コマだけの暗い点を前の平均に寄せる感度（黒の補正と同じく、これより下では使わない） */
        private const val IMPULSE_ISO = 800
        /** 平均の効いていない所で空間 NR を強める倍率の上限 */
        private const val FRESH_BOOST_MAX = 3f
        /** 描画に使うノイズのプロファイルを測定値へ近づける割合（1コマあたり。約 0.7 秒で 63%） */
        private const val PROFILE_EASE = 0.05f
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
        /** 持ち上げの入り切りをなめらかにする幅（明るい部分の測定の ± [EV]） */
        private const val HI_GATE_WIDTH_EV = 0.25f
    }
}
