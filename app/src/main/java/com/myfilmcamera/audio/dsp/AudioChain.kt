package com.myfilmcamera.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * アプリの音声処理（48 kHz・2ch・浮動小数点）。録音のスレッドから同じ大きさの入出力で呼ぶ。
 *
 * 順番：低域カット・ハム → STFT（校正・塞ぎ・操作音・風・定常雑音・指向性・声）→ 音量 → リミッター。
 * 周波数の処理は 1024 点・ずらし 256 点・平方根ハン窓で、どの強さも左右に同じだけ掛ける（定位を崩さない）。
 * 出力は入力より [delay] サンプル遅れる（一定）。
 *
 * どの段も「測った量で強さを決め、強さはなめらかに変える」。測った値は [Stats] で読める（記録・画面用）。
 */
class AudioChain(private val fs: Int = 48_000, calibDb: FloatArray? = null) {

    // ------------------------------------------------------------ 設定（ブロックの間に変えてよい）

    var params = AudioParams()
        set(v) { if (v.lowCutHz != field.lowCutHz) setLowCut(v.lowCutHz); field = v }
    /** 外部マイク（配置が分からないので、指向性・校正・塞ぎの検出をしない） */
    var externalMic = false
    /** 縦位置などでモノラルにする */
    var forceMono = false
    /** ズーム連動の位置（0 = 広角端、1 = 5 倍） */
    var zoom01 = 0f
    /** 2 本のマイクの間隔 [m] */
    var micSpacing = 0.15
        set(v) { field = v.coerceIn(0.05, 0.3); updateGeometry() }
    /** 処理が間に合わないときに外す段（0 = 全部、1 = 雑音を外す、2 = ＋指向性、3 = ＋風） */
    var degrade = 0

    companion object {
        const val N = 1024
        const val H = 256
        /** リミッターの先読み [サンプル] */
        const val LOOKAHEAD = 240
        /** MS：S の持ち上げの上限（×2 = +6 dB）と、それを弱め始める低さ [Hz]。v0.54.1 まで ×4・80 Hz */
        const val S_EQ_MAX = 2.0
        const val S_FADE_HZ = 150.0
        /** MS：持ち上げた S は M のこの倍まで */
        const val S_MAX_OF_M = 0.7f
        /** 風「自動」：風の帯域で下げる深さの上限（そろえる段と合わせて。0.71 ≈ −3 dB） */
        const val WIND_FLOOR_AUTO = 0.71f
        /** 風「自動」：片方だけ大きいマイクを小さい方にそろえる割合（dB で） */
        const val WIND_MATCH_AUTO = 0.6f
        const val DELAY = N + LOOKAHEAD
        private const val C = 343.0
        private const val EPS = 1e-12f
        private const val CEIL = 0.891f   // −1 dBFS
        /** 校正の帯域（1/3 オクターブ、100 Hz〜12.7 kHz） */
        const val BANDS = 22
        /** 最小値の追跡は平均より低く出るので、その分を戻す（白色雑音で合わせた） */
        private const val NOISE_BIAS = 3.0f

        fun levelDb(power: Double): Float = (10 * log10(power + 1e-20) + 3.01).toFloat()
        fun smoothstep(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3 - 2 * t) }
    }

    val delay: Int get() = DELAY

    /** 読み取り用の値（スレッドをまたいで読むので @Volatile） */
    class Stats {
        @Volatile var windLevel = 0f
        @Volatile var noiseDb = -100f
        @Volatile var nsDepthDb = 0f
        @Volatile var gainDb = 0f
        @Volatile var occluded = 0     // 0 = なし、1 = 左、2 = 右
        @Volatile var monoInput = false
        @Volatile var humHz = 0
        @Volatile var calibSeconds = 0f
        /** いまのリミッターの抑圧 [dB]（画面の表示用） */
        @Volatile var grNow = 0f
        /** MS のまま（左 = M・右 = S）で出している */
        @Volatile var msRawOut = false
        private var grMax = 0f
        private var clicks = 0
        @Synchronized fun addGr(db: Float) { if (db > grMax) grMax = db }
        @Synchronized fun takeGr(): Float { val v = grMax; grMax = 0f; return v }
        @Synchronized fun addClick() { clicks++ }
        @Synchronized fun takeClicks(): Int { val v = clicks; clicks = 0; return v }
    }
    val stats = Stats()

    // ------------------------------------------------------------ 内部の状態

    private val half = N / 2
    private val K = half + 1
    private val fft = Fft(N)
    private val win = FloatArray(N) { sqrt(0.5 * (1 - cos(2 * PI * it / N))).toFloat() }
    private val hz = FloatArray(K) { it * fs.toFloat() / N }
    private val alphaFast = exp(-H / (fs * 0.05)).toFloat()      // 50 ms
    private val alphaSlow = exp(-H / (fs * 0.1)).toFloat()       // 100 ms
    private val alphaSec = exp(-H / (fs * 1.0)).toFloat()        // 1 s
    private val framesPerSec = fs.toFloat() / H

    private val hp = Array(2) { Biquad() }
    private val hum = HumRemover(fs.toDouble())

    // STFT の入出力
    private val inL = FloatArray(N); private val inR = FloatArray(N)
    private var fill = 0
    private val olaL = FloatArray(N); private val olaR = FloatArray(N)
    private val tmp = FloatArray(N)
    private val reL = FloatArray(K); private val imL = FloatArray(K)
    private val reR = FloatArray(K); private val imR = FloatArray(K)
    /** STFT の出力の待ち行列（最初に H 個の 0 を入れ、入力と同じ数を毎回出せるようにする） */
    private val qL = FloatArray(4 * N); private val qR = FloatArray(4 * N)
    private var qHead = 0; private var qCount = H
    private var inCount = 0L

    // 測定
    private val pll = FloatArray(K); private val prr = FloatArray(K); private val plrR = FloatArray(K); private val plrI = FloatArray(K)
    private val sll = FloatArray(K); private val srr = FloatArray(K); private val slrR = FloatArray(K); private val slrI = FloatArray(K)
    private val gamma = FloatArray(K)
    /**
     * MS の S の持ち上げ：2 本の差は、真横の音でも 2·sin(π f d / c) の大きさしか出ない。
     * その逆数で平らにする（c/2d ≒ 1.2 kHz より上は 1、最大 +12 dB、80 Hz より下は S を絞る）
     */
    private val sEq = FloatArray(K)

    private var fAlias = 1143f
    /** 風を扱う一番上のビン：拡散音でも 2 本がまだ似ている（gamma ≥ 0.3）所まで。15 cm なら約 600 Hz */
    private var kWindTop = 0

    // 定常雑音の推定（最小値の追跡、約 1.5 秒）
    private val psm = FloatArray(K)
    private val noise = FloatArray(K)
    private val subWin = 36; private val nSub = 8
    private val subMins = Array(nSub) { FloatArray(K) { Float.MAX_VALUE } }
    private val curMin = FloatArray(K) { Float.MAX_VALUE }
    private var subFrame = 0; private var subIdx = 0
    private var framesSeen = 0
    private val prevClean = FloatArray(K)
    private val sortTmp = FloatArray(K)
    private val nsGain = FloatArray(K) { 1f }

    // 風
    private var wind = 0f
    private var lfPrevDb = 0f; private var lfFluct = 0f

    // 指向性・声
    private val dirGain = FloatArray(K) { 1f }
    private val revHist = Array(10) { FloatArray(K) }
    private var revIdx = 0
    private val revGain = FloatArray(K) { 1f }
    private val voiceEq = FloatArray(K) { k ->
        val f = max(hz[k], 1f)
        val shelf = -3f / (1 + (f / 200f).pow(2))
        val l2 = ln(f / 3000f) / ln(2f)
        val bell = 3f * exp(-(l2 * l2) / (2 * 0.6f * 0.6f))
        10f.pow((shelf + bell) / 20f)
    }

    // 操作音
    private val events = java.util.concurrent.ConcurrentLinkedQueue<Long>()
    private val refL = FloatArray(K); private val refR = FloatArray(K)
    private var clickFrames = 0
    private var clickEvent = Long.MIN_VALUE
    private var clickCounted = Long.MIN_VALUE

    // 塞ぎ
    private var occL = 0f; private var occR = 0f
    private var occCount = 0; private var occRelease = 0; private var occBlend = 0f; private var occSide = 0

    // 左右が同じ（モノラルの入力）かどうか
    private var diffPow = 0f; private var sumPow = 1f

    // 校正（左右の比 [dB]、1/3 オクターブ）
    private val band = IntArray(K) { k ->
        val f = max(hz[k], 1f).toDouble()
        (Math.round(3 * ln(f / 1000.0) / ln(2.0)).toInt() + 10).coerceIn(0, BANDS - 1)
    }
    val calibration = FloatArray(BANDS).also { a -> calibDb?.copyInto(a, 0, 0, min(BANDS, calibDb.size)) }
    private val calibStart = calibDb != null
    private var calibFrames = 0
    private val bandL = DoubleArray(BANDS); private val bandR = DoubleArray(BANDS)
    private var calibApplied = false
    private val bandGl = FloatArray(BANDS) { 1f }; private val bandGr = FloatArray(BANDS) { 1f }

    // 音量・リミッター
    private var agcMs = 0.0
    private var gainDbNow = 0f
    private var gainLin = 1f
    private var gainTarget = 1f
    private val laL = FloatArray(LOOKAHEAD); private val laR = FloatArray(LOOKAHEAD)
    private var laPos = 0
    private val cap = LOOKAHEAD + 2
    private val dqIdx = LongArray(cap); private val dqVal = FloatArray(cap)
    private var dqHead = 0; private var dqN = 0
    private val box = FloatArray(LOOKAHEAD + 1); private var boxSum = 0.0; private var boxPos = 0
    private var env = 1f
    private var sampleIdx = 0L
    private var l1 = 0f; private var l2 = 0f; private var l3 = 0f
    private var r1 = 0f; private var r2 = 0f; private var r3 = 0f
    private val relCoef = 1f - exp(-1.0 / (0.2 * fs)).toFloat()
    private val agcA = exp(-1.0 / (0.3 * fs))
    private val optA = exp(-1.0 / (10.0 * fs))
    private var optMs = 0.0
    private var blockPeak = 0f
    private var peakHold = 0f
    private var peakAge = 0
    /** 6 dB/s で下がる（256 サンプルごと） */
    private val peakDecay = 10f.pow(-6f * 256f / fs / 20f)
    private var oL = 0f; private var oR = 0f

    init {
        setLowCut(params.lowCutHz)
        updateGeometry()
        box.fill(1f); boxSum = (LOOKAHEAD + 1).toDouble()
    }

    private fun setLowCut(hzCut: Int) {
        val fc = max(20, hzCut).toDouble()
        hp.forEach { it.highPass(fc, fs.toDouble()) }
    }

    private fun updateGeometry() {
        for (k in 0 until K) {
            val x = PI * hz[k] * micSpacing / C
            val e = if (x >= PI / 2) 1.0 else min(S_EQ_MAX, 1.0 / max(sin(x), 1e-6))
            val fade = (hz[k] / S_FADE_HZ).coerceAtMost(1.0).let { it * it }
            sEq[k] = (e * fade).toFloat()
        }
        for (k in 0 until K) {
            val x = 2 * PI * hz[k] * micSpacing / C
            val s = if (x < 1e-6) 1.0 else sin(x) / x
            gamma[k] = (s * s).toFloat()
        }
        fAlias = (C / (2 * micSpacing)).toFloat()
        kWindTop = ((1 until K).firstOrNull { gamma[it] < 0.3f } ?: K) - 1
    }

    /** 操作・衝撃の時刻（入力の何サンプル目か）。その前後の急な音を抑える */
    fun addEvent(inputIndex: Long) { events.add(inputIndex) }

    /**
     * n サンプルを処理する。out は入力より [delay] サンプル遅れた音。
     * in と out は同じ配列でもよい。
     */
    fun process(l: FloatArray, r: FloatArray, n: Int, outL: FloatArray, outR: FloatArray) {
        // 低域カット（20 Hz 以下は常に）とハム
        for (i in 0 until n) { l[i] = hp[0].process(l[i]); r[i] = hp[1].process(r[i]) }
        hum.process(l, r, n, params.noise != NoiseMode.OFF)
        stats.humHz = hum.activeHz

        var i = 0
        var o = 0
        while (i < n) {
            val take = min(H - fill, n - i)
            System.arraycopy(l, i, inL, N - H + fill, take)
            System.arraycopy(r, i, inR, N - H + fill, take)
            fill += take; i += take; inCount += take
            if (fill == H) { frame(); fill = 0 }
            // 出せる分を出す（入力と同じ数）
            while (o < i && qCount > 0) {
                post(qL[qHead], qR[qHead])
                outL[o] = oL; outR[o] = oR
                qHead = (qHead + 1) % qL.size; qCount--; o++
            }
        }
    }

    // ------------------------------------------------------------ 1 フレーム

    private fun frame() {
        for (j in 0 until N) tmp[j] = inL[j] * win[j]
        fft.forward(tmp, reL, imL)
        for (j in 0 until N) tmp[j] = inR[j] * win[j]
        fft.forward(tmp, reR, imR)
        spectral()
        fft.inverse(reL, imL, tmp)
        for (j in 0 until N) olaL[j] += tmp[j] * win[j] * 0.5f
        fft.inverse(reR, imR, tmp)
        for (j in 0 until N) olaR[j] += tmp[j] * win[j] * 0.5f
        var w = (qHead + qCount) % qL.size
        for (j in 0 until H) { qL[w] = olaL[j]; qR[w] = olaR[j]; w = (w + 1) % qL.size }
        qCount += H
        System.arraycopy(olaL, H, olaL, 0, N - H); java.util.Arrays.fill(olaL, N - H, N, 0f)
        System.arraycopy(olaR, H, olaR, 0, N - H); java.util.Arrays.fill(olaR, N - H, N, 0f)
        System.arraycopy(inL, H, inL, 0, N - H)
        System.arraycopy(inR, H, inR, 0, N - H)
    }

    private fun spectral() {
        framesSeen++
        val p = params
        val internalStereo = !externalMic && !stats.monoInput
        val center = inCount - N / 2

        // --- 生の大きさ・左右の差（モノラルの入力の判定）・校正の学習用の帯域の大きさ
        var dSum = 0f; var sSum = 0f
        for (k in 1 until K) {
            val dr = reL[k] - reR[k]; val di = imL[k] - imR[k]
            val sr = reL[k] + reR[k]; val si = imL[k] + imR[k]
            dSum += dr * dr + di * di; sSum += sr * sr + si * si
        }
        diffPow = alphaSec * diffPow + (1 - alphaSec) * dSum
        sumPow = alphaSec * sumPow + (1 - alphaSec) * sSum
        stats.monoInput = diffPow < 1e-5f * sumPow

        // --- 校正（内蔵の 2 本の感度・特性の差）
        calibApplied = internalStereo && (calibStart || calibFrames > 3 * framesPerSec)
        if (calibApplied) {
            for (b in 0 until BANDS) { val c = calibration[b].coerceIn(-6f, 6f); bandGl[b] = 10f.pow(-c / 40f); bandGr[b] = 10f.pow(c / 40f) }
            for (k in 1 until K) {
                val gl = bandGl[band[k]]; val gr = bandGr[band[k]]
                reL[k] *= gl; imL[k] *= gl; reR[k] *= gr; imR[k] *= gr
            }
        }

        // --- 測定（速い 50 ms・遅い 100 ms の左右の相関）と雑音の床
        var pSum = 0.0; var nSum = 0.0
        for (k in 0 until K) {
            val pl = reL[k] * reL[k] + imL[k] * imL[k]
            val pr = reR[k] * reR[k] + imR[k] * imR[k]
            val cr = reL[k] * reR[k] + imL[k] * imR[k]
            val ci = imL[k] * reR[k] - reL[k] * imR[k]
            pll[k] = alphaFast * pll[k] + (1 - alphaFast) * pl
            prr[k] = alphaFast * prr[k] + (1 - alphaFast) * pr
            plrR[k] = alphaFast * plrR[k] + (1 - alphaFast) * cr
            plrI[k] = alphaFast * plrI[k] + (1 - alphaFast) * ci
            sll[k] = alphaSlow * sll[k] + (1 - alphaSlow) * pl
            srr[k] = alphaSlow * srr[k] + (1 - alphaSlow) * pr
            slrR[k] = alphaSlow * slrR[k] + (1 - alphaSlow) * cr
            slrI[k] = alphaSlow * slrI[k] + (1 - alphaSlow) * ci
            val pm = 0.5f * (pl + pr)
            psm[k] = if (framesSeen == 1) pm else 0.8f * psm[k] + 0.2f * pm
            if (psm[k] < curMin[k]) curMin[k] = psm[k]
            var m = curMin[k]
            for (s in 0 until nSub) if (subMins[s][k] < m) m = subMins[s][k]
            noise[k] = if (framesSeen < 20) psm[k] else min(m * NOISE_BIAS, psm[k].coerceAtLeast(m))
            if (k >= 2) { pSum += pm; nSum += noise[k] }
        }
        if (++subFrame >= subWin) {
            subFrame = 0
            curMin.copyInto(subMins[subIdx]); subIdx = (subIdx + 1) % nSub
            curMin.fill(Float.MAX_VALUE)
        }
        // 広い帯域の雑音の床：中央値の 10 倍より突き出たビンは頭を切る（続いている音そのもの＝音楽の持続音や声の
        // 伸ばしが最小値の追跡に残っても、背景の雑音とみなさない。背景の雑音は全帯域に広がり、音は一部の帯域に集まる）
        noise.copyInto(sortTmp, 0, 2, K); java.util.Arrays.sort(sortTmp, 0, K - 2)
        val cap = 10f * sortTmp[(K - 2) / 2]
        var nRobust = 0.0
        for (k in 2 until K) nRobust += min(noise[k], cap)
        val noiseDb = levelDb(4.0 * nRobust / (N.toDouble() * N))
        stats.noiseDb = noiseDb
        val quiet = pSum < 2.0 * nSum

        // --- 塞ぎ（片方だけ 1〜4 kHz が 12 dB 以上低い状態が 1 秒）
        if (internalStereo) occlusion(pSum > 4 * nSum)
        else { occSide = 0; occBlend = 0f }
        stats.occluded = occSide

        // --- 操作音・衝撃音（その時刻の前後の急な音だけ）
        if (p.clickSuppress) clicks(center)

        // --- 風
        val windStrength = if (degrade >= 3) 0f else when (p.wind) { WindMode.OFF -> 0f; WindMode.AUTO -> 1f; WindMode.STRONG -> 1.5f }
        windDetect(internalStereo)
        stats.windLevel = wind
        val strong = p.wind == WindMode.STRONG
        val windOn = windStrength > 0f && wind > 0.02f
        // 抑える深さの上限：「自動」は −3 dB まで（風を消し切らず、低い音を残す）、「強」は −30 dB まで
        val windFloor = if (strong) 0.03f else WIND_FLOOR_AUTO
        val windMatch = if (strong) 1f else WIND_MATCH_AUTO
        val fcUser = max(p.lowCutHz.toFloat(), 20f)
        // 風の間に低域カットを上げる（最大 300 Hz）のは「強」だけ。「自動」は 2 本で似ていない分（風）だけを抑え、
        // 車・エンジンのような本当の低い音（2 本で似ている）は残す
        val fcW = if (strong) fcUser + wind * (300f - fcUser) else 0f

        // --- 定常雑音
        // 雑音除去の強さは、音量を掛けた後の雑音の床で決める（音量で持ち上げる雑音を見落とさない）
        // 「弱」はマイクのサーッという音（−60 dBFS より下の床）だけが相手。それより大きい床は車の音・街の音なので消さない
        val ambient = if (p.noise == NoiseMode.LOW) 1f - smoothstep(-62f, -54f, noiseDb) else 1f
        val depth = if (degrade >= 1) 0f else p.noise.depthDb * smoothstep(-76f, -64f, noiseDb + max(0f, gainDbNow)) * ambient
        stats.nsDepthDb = depth
        val gMin = 10f.pow(-depth / 20f)
        if (depth > 0.01f) noiseGains(gMin) else nsGain.fill(1f)

        // --- 指向性
        // 広がり（0 = モノラル、1 = そのまま、2 = 広い）と前の絞り（0〜1）。ズーム連動ならズームで動かす
        val focus = p.effectiveFocus(zoom01)
        var width = if (forceMono) 0f else p.effectiveWidth(zoom01)
        var latDepth = AudioParams.lateralDepth(focus)
        var diffFloor = AudioParams.diffuseFloor(focus)
        val ms = p.stereo == StereoMode.MS && width > 0f
        // MS のまま書くのは、左右の差が意味を持つ（モノラルの入力でない）ときだけ
        val msRaw = ms && p.msRaw && !stats.monoInput
        stats.msRawOut = msRaw
        if (degrade >= 2) { latDepth = 0f; diffFloor = 1f; if (!ms && width > 0f) width = 1f }
        if (!internalStereo) { latDepth = 0f; diffFloor = 1f }
        val kLo = (300f / (fs.toFloat() / N)).toInt()
        val kHi = (8000f / (fs.toFloat() / N)).toInt()
        if (latDepth > 0f || diffFloor < 1f) directivityGains(kLo, kHi, latDepth, diffFloor) else dirGain.fill(1f)

        // --- 声（残響を少し抑える）
        if (p.voice) reverbGains() else revGain.fill(1f)

        // --- 掛ける
        for (k in 0 until K) {
            // 風を扱うビン：内蔵の 2 本で、拡散音でも似ているはずの低い帯域（似ていない分を風とみなせる所）
            val windBin = windOn && internalStereo && k <= kWindTop
            // 2 本の似かた（風と MS の S の持ち上げで使う）
            val msc = if (windBin || (ms && internalStereo && sEq[k] > 1f)) coherence(k, fast = true) else 1f
            // 風：片方だけに当たる突風は、小さい方のマイクの大きさにそろえる
            var matched = 1f   // そろえたことで減った大きさ（2 本の合計の比）
            if (windBin) {
                val a = min(1f, windStrength * wind) * windMatch
                val ml = sqrt(reL[k] * reL[k] + imL[k] * imL[k]) + EPS
                val mr = sqrt(reR[k] * reR[k] + imR[k] * imR[k]) + EPS
                val before = ml * ml + mr * mr
                // 2 本の合計が windFloor より小さくならない所までしかそろえない（v0.53.4：上限がこの段に効いておらず、
                // 片方だけに入った低い音を −12 dB 削っていた）
                val f2 = windFloor * windFloor
                val hi = max(ml, mr); val lo = min(ml, mr)
                val sMin = sqrt(max(0f, (f2 * before - lo * lo) / (hi * hi)))
                val s = max((lo / hi).pow(a), sMin).coerceAtMost(1f)
                if (ml > mr) { reL[k] *= s; imL[k] *= s } else { reR[k] *= s; imR[k] *= s }
                matched = sqrt((hi * hi * s * s + lo * lo) / before)
            }
            // MS では指向（dirGain）は M にだけ掛ける
            var g = nsGain[k] * (if (ms) 1f else dirGain[k]) * revGain[k]
            if (p.voice) g *= voiceEq[k]
            if (windOn) {
                if (windBin) {
                    // 似ていない分のうち、周りから来る音（拡散音）でも似ない分（gamma）を超えた所だけを風とみなす。
                    // 15 cm 離れた 2 本では、拡散音も 500 Hz 付近から似なくなる。それを風と取り違えて街の音を削っていた（v0.53.3）
                    val excess = ((gamma[k] - msc) / gamma[k]).coerceIn(0f, 1f)
                    // 2 つの段（そろえる・似ていない分を抑える）を合わせて windFloor より深くは下げない
                    g *= max(min(1f, windFloor / matched), 1f - min(1f, windStrength * wind * excess))
                }
                if (fcW > fcUser + 1f) {
                    // 風の間だけ低域カットを上げる（2 次のバターワースの大きさの比）
                    val x2 = (hz[k] / fcW).pow(2); val u2 = (hz[k] / fcUser).pow(2)
                    val hw = x2 / sqrt(1 + x2 * x2); val hu = u2 / sqrt(1 + u2 * u2)
                    if (hu > 1e-6f) g *= min(1f, hw / hu)
                }
            }
            if (ms) {
                // MS：M = (L+R)/2、S = (L−R)/2。内蔵の 2 本では S を −90° 回して低域を持ち上げ、
                // 横向きの 8 の字にそろえる（デコードした左右が位相差でなく大きさの差で定位する）
                var mr = 0.5f * (reL[k] + reR[k]); var mi = 0.5f * (imL[k] + imR[k])
                var sr = 0.5f * (reL[k] - reR[k]); var si = 0.5f * (imL[k] - imR[k])
                val dg = dirGain[k]; mr *= dg; mi *= dg
                if (internalStereo) {
                    // S を持ち上げるのは、2 本で似た音（空気を伝わって来た音）だけ。似ていない音（風・マイクのサーッという音）は
                    // S にそのまま入るので、持ち上げると風を左右に最大 12 dB 増やしてしまう（v0.53.5）
                    val e0 = sEq[k]
                    var e = if (e0 > 1f) 1f + (e0 - 1f) * smoothstep(0.2f, 0.5f, msc) else e0
                    // 持ち上げた S は M の S_MAX_OF_M 倍まで。空気を伝わって来た音なら、正しく持ち上げても S は M を超えない
                    // （真横の音で同じ、響きで約 0.58 倍）。超える分は 2 本の感度の差や雑音が S に漏れたもので、持ち上げると
                    // 正面の声の低い成分が左右に逆向きに広がり、こもって聞こえる（v0.54.1。実測で S が M より 4 dB 大きかった）
                    if (e > 1f) {
                        val pm = sll[k] + srr[k] + 2 * slrR[k]; val ps = sll[k] + srr[k] - 2 * slrR[k]
                        if (ps > EPS) e = min(e, max(1f, S_MAX_OF_M * sqrt(max(pm, 0f) / ps)))
                    }
                    val r0 = sr
                    sr = si * e; si = -r0 * e
                }
                val w = if (msRaw) 1f else width
                sr *= w; si *= w
                if (msRaw) { reL[k] = mr; imL[k] = mi; reR[k] = sr; imR[k] = si }
                else { reL[k] = mr + sr; imL[k] = mi + si; reR[k] = mr - sr; imR[k] = mi - si }
                reL[k] *= g; imL[k] *= g; reR[k] *= g; imR[k] *= g
                continue
            }
            // 広がり（M/S）。広げるのは 200 Hz より上だけ（低い音を広げると位相が崩れる）
            val wk = if (width > 1f && hz[k] < 200f) 1f else width
            if (wk != 1f) {
                val mr = 0.5f * (reL[k] + reR[k]); val mi = 0.5f * (imL[k] + imR[k])
                val sr = 0.5f * (reL[k] - reR[k]) * wk; val si = 0.5f * (imL[k] - imR[k]) * wk
                reL[k] = mr + sr; imL[k] = mi + si; reR[k] = mr - sr; imR[k] = mi - si
            }
            reL[k] *= g; imL[k] *= g; reR[k] *= g; imR[k] *= g
        }
        // 直流と最高のビンは捨てる（虚部が入らないように）
        imL[0] = 0f; imR[0] = 0f; imL[half] = 0f; imR[half] = 0f

        // --- 校正の学習（静かで、風も操作音もない、拡散した背景の間だけ）
        if (internalStereo && quiet && wind < 0.1f && occSide == 0 && clickFrames == 0) learnCalibration()
    }

    private fun coherence(k: Int, fast: Boolean): Float {
        val a = if (fast) pll[k] else sll[k]
        val b = if (fast) prr[k] else srr[k]
        val cr = if (fast) plrR[k] else slrR[k]
        val ci = if (fast) plrI[k] else slrI[k]
        return ((cr * cr + ci * ci) / (a * b + EPS)).coerceIn(0f, 1f)
    }

    // ------------------------------------------------------------ 風

    private fun windDetect(internalStereo: Boolean) {
        val kDet = (500f / (fs.toFloat() / N)).toInt()
        var raw: Float
        if (internalStereo) {
            // 低い音なのに左右で似ていない（拡散音なら似ているはずの帯域）
            var num = 0f; var den = 0f
            for (k in 1..kDet) {
                if (gamma[k] < 0.5f) continue
                val pk = 0.5f * (pll[k] + prr[k])
                val loud = smoothstep(2f, 8f, pk / (noise[k] + EPS))
                val wk = ((gamma[k] - coherence(k, fast = true)) / (gamma[k] - 0.2f)).coerceIn(0f, 1f) * loud
                num += wk * pk; den += pk
            }
            raw = if (den > 0f) num / den else 0f
        } else {
            // 1ch：低域が中域よりずっと強く、短い時間で大きく揺れる
            var lf = 0f; var mf = 0f
            val k150 = (150f / (fs.toFloat() / N)).toInt(); val k3k = (3000f / (fs.toFloat() / N)).toInt()
            for (k in 1..k150) lf += 0.5f * (pll[k] + prr[k])
            for (k in k150 + 1..k3k) mf += 0.5f * (pll[k] + prr[k])
            val lfDb = 10f * log10(lf + 1e-20f)
            lfFluct = 0.8f * lfFluct + 0.2f * abs(lfDb - lfPrevDb)
            lfPrevDb = lfDb
            raw = smoothstep(2f, 8f, lf / (mf + EPS)) * smoothstep(1.5f, 4f, lfFluct)
        }
        val rel = exp(-H / (fs * 0.4)).toFloat()
        wind = if (raw > wind) 0.5f * wind + 0.5f * raw else rel * wind + (1 - rel) * raw
    }

    // ------------------------------------------------------------ 定常雑音

    private fun noiseGains(gMin: Float) {
        val a = 0.98f
        for (k in 0 until K) {
            val pk = 0.5f * (reL[k] * reL[k] + imL[k] * imL[k] + reR[k] * reR[k] + imR[k] * imR[k])
            val nk = noise[k] + EPS
            val post = pk / nk
            val xi = a * prevClean[k] / nk + (1 - a) * max(post - 1f, 0f)
            var g = xi / (1 + xi)
            if (g < gMin) g = gMin
            // 揺らぎを出さない：上げるのは速く、下げるのはゆっくり
            val gs = nsGain[k]
            nsGain[k] = if (g > gs) gs + 0.6f * (g - gs) else gs + 0.3f * (g - gs)
            prevClean[k] = nsGain[k] * nsGain[k] * pk
        }
        smoothFreq(nsGain)
    }

    private fun smoothFreq(g: FloatArray) {
        var prev = g[0]
        for (k in 1 until K - 1) {
            val cur = g[k]
            g[k] = 0.25f * prev + 0.5f * cur + 0.25f * g[k + 1]
            prev = cur
        }
    }

    // ------------------------------------------------------------ 指向性

    private fun directivityGains(kLo: Int, kHi: Int, latDepth: Float, diffFloor: Float) {
        val tauMax = (micSpacing / C).toFloat()
        for (k in 0 until K) {
            var g = 1f
            if (k in kLo..kHi) {
                // 真横から来る音：位相の差（エイリアスより下）か、左右の大きさの差（上）
                val lat = if (hz[k] < fAlias) {
                    val phi = atan2(slrI[k], slrR[k])
                    abs(phi / (2 * PI.toFloat() * hz[k])) / tauMax
                } else {
                    abs(10f * log10((sll[k] + EPS) / (srr[k] + EPS))) / 8f
                }
                g *= 1f - latDepth * smoothstep(0.35f, 0.85f, lat)
                // 周りに広がった音（拡散音）：拡散音の理論値に近いほど弱める
                if (diffFloor < 1f && gamma[k] < 0.5f) {
                    val msc = coherence(k, fast = false)
                    val d = ((msc - gamma[k]) / (1f - gamma[k] + EPS)).coerceIn(0f, 1f)
                    g *= diffFloor + (1f - diffFloor) * sqrt(d)
                }
            }
            dirGain[k] = 0.7f * dirGain[k] + 0.3f * g
        }
        smoothFreq(dirGain)
    }

    // ------------------------------------------------------------ 声（遅れて届く残響を少し抑える）

    private fun reverbGains() {
        val old = revHist[(revIdx + 1) % revHist.size]   // 約 50 ms 前（9 フレーム前）
        val cur = revHist[revIdx]
        // 残響時間 0.5 秒を仮定：50 ms で 2·6.9/0.5·0.05 だけ減る
        val decay = exp(-2.0 * 6.908 / 0.5 * 0.05).toFloat()
        for (k in 0 until K) {
            val pk = 0.5f * (reL[k] * reL[k] + imL[k] * imL[k] + reR[k] * reR[k] + imR[k] * imR[k])
            cur[k] = pk
            val late = decay * old[k]
            val g = max(0.5f, 1f - 0.7f * late / (pk + EPS))
            revGain[k] = 0.7f * revGain[k] + 0.3f * g
        }
        revIdx = (revIdx + 1) % revHist.size
    }

    // ------------------------------------------------------------ 操作音

    private fun clicks(center: Long) {
        val pre = (0.02 * fs).toLong(); val post = (0.15 * fs).toLong()
        while (true) { val e = events.peek() ?: break; if (e < center - post - fs) events.poll() else break }
        var active = Long.MIN_VALUE
        for (e in events) if (center >= e - pre && center <= e + post) { active = e; break }
        val k200 = (200f / (fs.toFloat() / N)).toInt(); val k10k = (10000f / (fs.toFloat() / N)).toInt()
        var e = 0f; var re = 0f
        for (k in k200..k10k) {
            e += 0.5f * (reL[k] * reL[k] + imL[k] * imL[k] + reR[k] * reR[k] + imR[k] * imR[k])
            re += 0.5f * (refL[k] + refR[k])
        }
        if (active != Long.MIN_VALUE && framesSeen > 20) {
            if (active != clickEvent) { clickEvent = active; clickFrames = 0 }
            if (e > 4f * re && clickFrames < 15) {
                for (k in 2 until K) {
                    val pl = reL[k] * reL[k] + imL[k] * imL[k]
                    val pr = reR[k] * reR[k] + imR[k] * imR[k]
                    val sl = sqrt(min(1f, refL[k] / (pl + EPS))); val sr = sqrt(min(1f, refR[k] / (pr + EPS)))
                    reL[k] *= sl; imL[k] *= sl; reR[k] *= sr; imR[k] *= sr
                }
                clickFrames++
                if (clickCounted != active) { clickCounted = active; stats.addClick() }
            }
            return   // 操作の前後は基準を更新しない
        }
        clickFrames = 0
        for (k in 0 until K) {
            refL[k] = 0.9f * refL[k] + 0.1f * (reL[k] * reL[k] + imL[k] * imL[k])
            refR[k] = 0.9f * refR[k] + 0.1f * (reR[k] * reR[k] + imR[k] * imR[k])
        }
    }

    // ------------------------------------------------------------ 塞ぎ

    private fun occlusion(soundPresent: Boolean) {
        val k1 = (1000f / (fs.toFloat() / N)).toInt(); val k4 = (4000f / (fs.toFloat() / N)).toInt()
        var el = 0f; var er = 0f
        for (k in k1..k4) { el += reL[k] * reL[k] + imL[k] * imL[k]; er += reR[k] * reR[k] + imR[k] * imR[k] }
        occL = alphaSec * occL + (1 - alphaSec) * el
        occR = alphaSec * occR + (1 - alphaSec) * er
        val diff = 10f * log10((occL + EPS) / (occR + EPS))   // 正 = 右が低い
        if (soundPresent && abs(diff) > 12f) occCount++ else occCount = max(0, occCount - 2)
        if (occSide == 0 && occCount > framesPerSec) occSide = if (diff > 0) 2 else 1
        if (occSide != 0) { if (abs(diff) < 8f) occRelease++ else occRelease = 0; if (occRelease > framesPerSec / 2) { occSide = 0; occRelease = 0; occCount = 0 } }
        val target = if (occSide != 0) 1f else 0f
        occBlend += (target - occBlend) * (1f / (0.2f * framesPerSec))
        if (occBlend < 0.01f) return
        val side = if (occSide != 0) occSide else if (diff > 0) 2 else 1
        val k500 = (500f / (fs.toFloat() / N)).toInt()
        val b = occBlend.coerceIn(0f, 1f)
        for (k in k500 until K) {
            if (side == 1) { reL[k] += (reR[k] - reL[k]) * b; imL[k] += (imR[k] - imL[k]) * b }
            else { reR[k] += (reL[k] - reR[k]) * b; imR[k] += (imL[k] - imR[k]) * b }
        }
    }

    // ------------------------------------------------------------ 校正の学習

    /** 左右を入れ替えたとき：2 本の差（L÷R）を反対向きにする */
    fun mirrorCalibration() {
        for (b in calibration.indices) calibration[b] = -calibration[b]
        if (calibApplied) for (b in 0 until BANDS) { val t = bandGl[b]; bandGl[b] = bandGr[b]; bandGr[b] = t }
    }

    private fun learnCalibration() {
        bandL.fill(0.0); bandR.fill(0.0)
        for (k in 2 until K) {
            // 生（校正前）の大きさに戻して比べる
            val gl = if (calibApplied) bandGl[band[k]] else 1f; val gr = if (calibApplied) bandGr[band[k]] else 1f
            bandL[band[k]] += (reL[k] * reL[k] + imL[k] * imL[k]) / (gl * gl).toDouble()
            bandR[band[k]] += (reR[k] * reR[k] + imR[k] * imR[k]) / (gr * gr).toDouble()
        }
        calibFrames++
        val a = 1f / min(calibFrames.toFloat(), 10f * framesPerSec)
        for (b in 0 until BANDS) {
            if (bandL[b] <= 0.0 || bandR[b] <= 0.0) continue
            val r = (10 * log10(bandL[b] / bandR[b])).toFloat().coerceIn(-12f, 12f)
            calibration[b] += a * (r - calibration[b])
        }
        stats.calibSeconds = calibFrames / framesPerSec
    }

    // ------------------------------------------------------------ 音量とリミッター（1 サンプルずつ）

    /**
     * 自動の音量（256 サンプルごと）。3 つを同時に守る：
     *  1. 約 10 秒の大きさを −20 dBFS に向ける（音があるとき＝雑音の床 +10 dB より大きいときだけ）
     *  2. 山：最近の山（2 秒保持、その後 6 dB/s で下がる）が −3 dBFS を超えない所まで。急な大きな音ではその場で下げる
     *  3. 雑音：雑音除去の後の雑音の床が −60 dBFS を超えない所まで（静かな部屋でサーッという音を持ち上げない）
     * 録り始め（エンジンを動かして 3 秒）は 0.3 秒の大きさで、毎秒 30 dB まで速く合わせる。その後は約 10 秒の大きさで、上げ 3・下げ 10 dB/s。
     * 小さい音は足りない分の半分だけ上げる（2:1）。遠い音を近い音と同じ大きさにしない
     */
    private fun autoGain(step: Float) {
        if (blockPeak >= peakHold) { peakHold = blockPeak; peakAge = 0 }
        else if (++peakAge > 2 * fs / 256) peakHold *= peakDecay
        blockPeak = 0f
        val fast = framesSeen < 3 * framesPerSec
        val lvl = levelDb(if (fast) agcMs else optMs)
        val maxPeak = AudioParams.AUTO_PEAK_MAX - 20f * log10(peakHold + 1e-9f)
        // 雑音の上限は、マイクのサーッという音（床が −64 dBFS より下）のときだけ。床がそれより大きいのは周りの音
        // （車・街・風）なので、それを理由に下げない（v0.53.1：車が近づくと −25 dB 下げて、近づく感じを消していた）
        val hiss = 1f - smoothstep(-64f, -56f, stats.noiseDb)
        val maxNoiseRaw = AudioParams.AUTO_NOISE_MAX - (stats.noiseDb - stats.nsDepthDb)
        val maxNoise = maxNoiseRaw + max(0f, AudioParams.GAIN_MAX - maxNoiseRaw) * (1f - hiss)
        val gMin = AudioParams.GAIN_MIN.toFloat(); val gMax = AudioParams.GAIN_MAX.toFloat()
        val maxG = minOf(maxPeak, maxNoise, gMax)
        if (lvl > stats.noiseDb + 10f && framesSeen > framesPerSec / 2) {
            // 上げるのは足りない分の半分（距離の手がかりを残す）、下げるのは全部
            val full = AudioParams.AUTO_TARGET - lvl
            val want = (if (full > 0f) AudioParams.AUTO_BOOST_RATIO * full else full).coerceIn(gMin, max(gMin, maxG))
            val up = if (fast) 30f else 3f; val down = if (fast) 30f else 10f
            gainDbNow = if (want > gainDbNow) min(want, gainDbNow + up * step) else max(want, gainDbNow - down * step)
        }
        if (gainDbNow > maxG) gainDbNow = max(maxG, gMin)
    }

    /** 1 サンプルの音量とリミッター。結果は oL・oR */
    private fun post(xl: Float, xr: Float) {
        val p = params
        // 音量
        val e2 = 0.5 * (xl * xl + xr * xr)
        agcMs = agcA * agcMs + (1 - agcA) * e2
        optMs = optA * optMs + (1 - optA) * e2
        if ((sampleIdx and 255L) == 0L) {
            if (p.gainMode == GainMode.AUTO) autoGain(256f / fs)
            else {
                blockPeak = 0f
                val want = p.gainDb.toFloat()
                gainDbNow += (want - gainDbNow) * 0.2f
                if (abs(want - gainDbNow) < 0.01f) gainDbNow = want
            }
            stats.gainDb = gainDbNow
            gainTarget = 10f.pow(gainDbNow / 20f)
        }
        // 256 サンプルの間はなめらかに近づける
        gainLin += (gainTarget - gainLin) * 0.01f
        val yl = xl * gainLin; val yr = xr * gainLin
        val ax = max(abs(xl), abs(xr)); if (ax > blockPeak) blockPeak = ax

        // リミッター：先読み 240 サンプル、上限 −1 dBFS。サンプルの間の山（1 つ前と 2 つ前の間）も見る
        val midL = abs((-l3 + 9 * l2 + 9 * l1 - yl) / 16f)
        val midR = abs((-r3 + 9 * r2 + 9 * r1 - yr) / 16f)
        l3 = l2; l2 = l1; l1 = yl; r3 = r2; r2 = r1; r1 = yr
        val peak = max(max(abs(yl), abs(yr)), max(midL, midR))
        // リミッターは常に掛ける（先読みで音量をなめらかに下げるだけで、波形は潰さない）
        val req = if (peak > CEIL) CEIL / peak else 1f
        // 窓（LOOKAHEAD+1 サンプル）の中の最小を単調な待ち行列で
        while (dqN > 0 && dqVal[(dqHead + dqN - 1) % cap] >= req) dqN--
        val w = (dqHead + dqN) % cap
        dqIdx[w] = sampleIdx; dqVal[w] = req; dqN++
        while (dqIdx[dqHead] < sampleIdx - LOOKAHEAD) { dqHead = (dqHead + 1) % cap; dqN-- }
        val gmin = dqVal[dqHead]
        // 窓の長さの箱でならす：どの値も、遅らせて出す山の時刻を含む窓の最小なので、山は必ず上限に収まる
        boxSum += gmin - box[boxPos]; box[boxPos] = gmin; boxPos = (boxPos + 1) % box.size
        val gs = min(1f, (boxSum / box.size).toFloat())
        env = if (gs < env) gs else env + (gs - env) * relCoef
        if ((sampleIdx and 63L) == 0L) {
            val gr = if (env < 0.999f) -20f * log10(env) else 0f
            stats.grNow = gr
            if (gr > 0f) stats.addGr(gr)
        }
        // LOOKAHEAD サンプル遅らせた音に掛ける
        val dl = laL[laPos]; val dr = laR[laPos]
        laL[laPos] = yl; laR[laPos] = yr
        laPos = (laPos + 1) % LOOKAHEAD
        sampleIdx++
        oL = (dl * env).coerceIn(-0.999f, 0.999f); oR = (dr * env).coerceIn(-0.999f, 0.999f)
    }
}
