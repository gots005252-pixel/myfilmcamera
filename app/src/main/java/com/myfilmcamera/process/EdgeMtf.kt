package com.myfilmcamera.process

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 斜めの白黒の境目（スラントエッジ、ISO 12233 の考え方）から MTF を測り、シャープネスの適正な強さを決める。
 *
 *  1. 境目の位置を行ごとに求め（明るさの変化の重心）、直線に当てはめて傾きを出す
 *  2. 各画素を「境目からの距離」で 1/4 画素ごとに並べ直し、明るさの立ち上がり（ESF）を作る
 *  3. 微分して線の広がり（LSF）、窓をかけてフーリエ変換したものが MTF（0 で 1）
 *
 * 適正な強さ（fitGain）：Sharpen の帯域を強めたときの周波数応答 H(f) を掛けた MTF が、
 * 中くらいの細かさ（0.25 サイクル/画素）でちょうど 1 に戻る強さ。ただし
 *  ・どの細かさでも 1.15 を超えない（強めすぎてざらつかない）
 *  ・境目の縁取り（オーバーシュート）が段差の 10% を超えない
 * の範囲で。模様・質感（強い輪郭でない所）に効く強さなので、輪郭を控える処理は入れずに計算する（控えめな側の見積もり）。
 */
object EdgeMtf {
    const val OVERSAMPLE = 4
    const val HALF_WIDTH = 16          // 境目の両側に何画素使うか
    const val F_REF = 0.25f            // 戻す細かさ [サイクル/画素]
    const val MAX_PEAK = 1.15f
    const val MAX_OVERSHOOT = 0.10f
    const val MAX_GAIN = 3f

    sealed interface Outcome

    class Result(
        /** 0〜0.5 サイクル/画素を 0.01 刻み */
        val mtf: FloatArray,
        val mtf50: Float,
        val angleDeg: Float,
        val contrast: Float,
        val esf: FloatArray,
    ) : Outcome {
        fun at(f: Float): Float {
            val x = (f / 0.01f).coerceIn(0f, (mtf.size - 1).toFloat())
            val i = x.toInt().coerceAtMost(mtf.size - 2)
            return mtf[i] + (mtf[i + 1] - mtf[i]) * (x - i)
        }
    }

    /** 測れなかった理由（画面に出す） */
    class Failure(val reason: String) : Outcome

    /**
     * @param img 明るさ（値の大きさは問わない）、行ごとに w 個
     * @return 測れたら Result、測れなければ Failure
     */
    fun analyze(img: FloatArray, w: Int, h: Int): Outcome {
        if (w < 24 || h < 24) return Failure("範囲が小さすぎます")
        // 縦の境目（左右で明暗）か横の境目かを、勾配の向きで決める。横なら縦横を入れ替えて同じ処理に
        var gx = 0.0; var gy = 0.0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            gx += abs(img[y * w + x + 1] - img[y * w + x - 1])
            gy += abs(img[(y + 1) * w + x] - img[(y - 1) * w + x])
        }
        val vertical = gx >= gy
        val W = if (vertical) w else h
        val H = if (vertical) h else w
        fun px(x: Int, y: Int) = if (vertical) img[y * w + x] else img[x * w + y]

        // 明暗の水準（下位・上位 10%）
        val sorted = img.copyOf().also { it.sort() }
        val lo = sorted[sorted.size / 10]
        val hi = sorted[sorted.size * 9 / 10]
        val contrast = hi - lo
        if (contrast <= 0f) return Failure("白黒の境目が見つかりません")

        // 行ごとの境目の位置（変化の重心）
        val ys = ArrayList<Int>(); val xs = ArrayList<Double>()
        var sign = 0.0
        for (y in 0 until H) {
            var sw = 0.0; var sx = 0.0; var s = 0.0
            for (x in 0 until W - 1) {
                val d = (px(x + 1, y) - px(x, y)).toDouble()
                s += d
                val a = abs(d)
                sw += a; sx += a * (x + 0.5)
            }
            if (sw > contrast * 0.5) { ys += y; xs += sx / sw; sign += s }
        }
        if (ys.size < H / 2) return Failure("白黒の境目が見つかりません（枠いっぱいに1本の境目を）")
        // 直線 x = a + b·y
        val n = ys.size
        val my = ys.average(); val mx = xs.average()
        var sxy = 0.0; var syy = 0.0
        for (i in 0 until n) { sxy += (ys[i] - my) * (xs[i] - mx); syy += (ys[i] - my) * (ys[i] - my) }
        val b = if (syy > 0) sxy / syy else 0.0
        val a = mx - b * my
        val angle = Math.toDegrees(atan(b)).toFloat()
        if (abs(angle) < 1.5f) return Failure("境目を少し（3〜10°）傾けてください")
        if (abs(angle) > 20f) return Failure("傾きが大きすぎます（3〜10°に）")
        val dark2bright = sign > 0
        // 境目の位置が範囲の端に寄りすぎていないか
        val cosA = cos(atan(b))

        // 1/4 画素ごとに並べ直す
        val bins = 2 * HALF_WIDTH * OVERSAMPLE
        val sum = DoubleArray(bins); val cnt = IntArray(bins)
        for (y in 0 until H) for (x in 0 until W) {
            val d = ((x + 0.5) - (a + b * (y + 0.5))) * cosA * (if (dark2bright) 1 else -1)
            val k = ((d + HALF_WIDTH) * OVERSAMPLE).toInt()
            if (k in 0 until bins) { sum[k] += px(x, y); cnt[k]++ }
        }
        val empty = cnt.count { it == 0 }
        if (empty > bins / 8) return Failure("境目の両側に十分な広さがありません（中央に寄せて）")
        val esf = FloatArray(bins) { if (cnt[it] > 0) (sum[it] / cnt[it]).toFloat() else Float.NaN }
        // 空いた所は両隣から
        for (i in esf.indices) if (esf[i].isNaN()) {
            var l = i - 1; while (l >= 0 && esf[l].isNaN()) l--
            var r = i + 1; while (r < bins && esf[r].isNaN()) r++
            esf[i] = when { l < 0 -> esf[r]; r >= bins -> esf[l]; else -> esf[l] + (esf[r] - esf[l]) * (i - l).toFloat() / (r - l) }
        }
        // 0〜1 にそろえる（両端 6 画素ずつの平均）
        val e = OVERSAMPLE * 6
        val v0 = esf.take(e).average().toFloat()
        val v1 = esf.takeLast(e).average().toFloat()
        val span = v1 - v0
        if (span < contrast * 0.5f) return Failure("白黒の差が足りません")
        for (i in esf.indices) esf[i] = (esf[i] - v0) / span

        val mtf = mtfOf(esf)
        val mtf50 = (0 until mtf.size - 1).firstOrNull { mtf[it] >= 0.5f && mtf[it + 1] < 0.5f }
            ?.let { (it + (mtf[it] - 0.5f) / (mtf[it] - mtf[it + 1])) * 0.01f } ?: 0.5f
        return Result(mtf, mtf50, angle, contrast, esf)
    }

    /** ESF（1/OVERSAMPLE 画素ごと）→ MTF（0〜0.5 サイクル/画素、0.01 刻み） */
    fun mtfOf(esf: FloatArray): FloatArray {
        val n = esf.size
        val lsf = DoubleArray(n)
        for (i in 1 until n - 1) lsf[i] = (esf[i + 1] - esf[i - 1]) / 2.0
        // 山の位置を中心にハミング窓
        var peak = 0; for (i in lsf.indices) if (lsf[i] > lsf[peak]) peak = i
        val half = min(peak, n - 1 - peak).coerceAtLeast(4)
        for (i in lsf.indices) {
            val t = (i - peak).toDouble() / half
            lsf[i] *= if (abs(t) <= 1) 0.54 + 0.46 * cos(PI * t) else 0.0
        }
        val dx = 1.0 / OVERSAMPLE
        val out = FloatArray(51)
        var dc = 0.0
        for (i in lsf.indices) dc += lsf[i]
        if (dc <= 0) return out
        for (k in out.indices) {
            val f = k * 0.01
            var re = 0.0; var im = 0.0
            for (i in lsf.indices) { val ph = 2 * PI * f * (i - peak) * dx; re += lsf[i] * cos(ph); im -= lsf[i] * sin(ph) }
            // 中心差分（2 区間）で微分した分の補正
            val x = PI * f * 2 * dx
            val corr = if (x < 1e-9) 1.0 else sin(x) / x
            out[k] = (sqrt(re * re + im * im) / dc / corr).toFloat()
        }
        return out
    }

    /** Sharpen の帯域の強め方の周波数応答（模様の場合：ノイズで止めず、輪郭も控えないときの値） */
    fun response(f: Float, gain: Float, step: Int = 1): Float {
        var l = 1.0
        var h = 1.0
        for (k in 0 until Sharpen.BANDS) {
            val s = step shl k
            val c = cos(PI * f * s).let { it * it }
            val next = l * c
            h += gain * Sharpen.BAND_W[k] * (l - next)
            l = next
        }
        return h.toFloat()
    }

    /** 1次元の信号（1/OVERSAMPLE 画素ごと）に Sharpen の帯域の強めをかける（縁取りの量を見積もる） */
    fun sharpen1d(x: FloatArray, gain: Float, step: Int = 1): FloatArray {
        var l = x.copyOf()
        val out = x.copyOf()
        for (k in 0 until Sharpen.BANDS) {
            val s = (step shl k) * OVERSAMPLE
            val next = FloatArray(l.size) { i ->
                val a = l[(i - s).coerceAtLeast(0)]; val c = l[(i + s).coerceAtMost(l.size - 1)]
                (a + 2 * l[i] + c) / 4f
            }
            for (i in out.indices) out[i] += gain * Sharpen.BAND_W[k] * (l[i] - next[i])
            l = next
        }
        return out
    }

    /**
     * 適正な強さ（Sharpen の「中」にあたる倍率）。
     * @param step 帯域の間隔（デジタルズームで引き伸ばした絵は倍率。測った画素がすでに間引いてあれば 1）
     */
    fun fitGain(r: Result, step: Int = 1): Float {
        val fRef = F_REF / step
        fun ok(g: Float): Boolean {
            for (k in 1 until r.mtf.size) {
                val f = k * 0.01f
                if (r.mtf[k] * response(f, g, step) > MAX_PEAK) return false
            }
            val s = sharpen1d(r.esf, g, step)
            val over = max(s.max() - 1f, -s.min())
            return over <= MAX_OVERSHOOT + max(r.esf.max() - 1f, -r.esf.min())
        }
        // 戻しすぎない範囲で、基準の細かさが 1 に届く最小の強さ
        var g = 0f
        val step0 = 0.02f
        while (g < MAX_GAIN) {
            if (r.at(fRef) * response(fRef, g, step) >= 1f) break
            if (!ok(g + step0)) break
            g += step0
        }
        return g
    }
}
