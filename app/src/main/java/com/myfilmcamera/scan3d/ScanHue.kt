package com.myfilmcamera.scan3d

import java.util.BitSet
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max

/**
 * v0.139.0：物と、床・背景を色で見分ける（Android に依存しない）。
 *
 * ScanGround は床の模様との一致（7×7 画素の窓）で「床が見えている」を決めるので、枝先のすき間（数画素）と、つやで模様の消えた床では何も言えず、枝の間が床の色の膜で埋まっていた。
 * 位置の分かっている特徴点から、物の色と床・背景の色を写真ごとに集め、色の出やすさの比が しきい値を超える画素だけを背景とする。つやの映り込みも、その上に残る点から床の色として覚える。
 * 物と背景の色が似ていれば比が上がらず何も起きない。物の点の MAX_WRONG を超えて背景と間違えるときは使わない
 */
internal object ScanHue {
    private const val A = 24; private const val B = 24; private const val C = 8; private const val N = A * B * C
    /** 比の下限。物の点の誤りが多ければ、順に厳しくする */
    private val LOG_MIN = floatArrayOf(1.5f, 2.5f, 3.5f, 4.5f); const val MAX_WRONG = 0.03; const val MIN_PX = 2000; private const val PRIOR = 300f; private const val EPS = 2e-6f
    /** これ以上の枚数と、写った写真に対する割合で背景なら、空いている（指の写り込みなど、少数の誤りで物を削らない） */
    const val VOTES = 3; const val SHARE = 0.1

    class Sample(val obj: FloatArray, val back: FloatArray)
    class Model(private val s: List<Sample?>?, private val obj: FloatArray, private val back: FloatArray, private val min: Float, val log: String) {
        private fun mix(h: FloatArray, p: FloatArray): FloatArray { val n = h.sum(); val g = smooth(h); return FloatArray(N) { (g[it] + PRIOR * p[it]) / (n + PRIOR) } }
        internal fun ratio(i: Int): FloatArray { val o = s!![i]?.let { mix(it.obj, obj) } ?: obj; val b = s!![i]?.let { mix(it.back, back) } ?: back; return FloatArray(N) { ln((b[it] + EPS) / (o[it] + EPS)) } }
        /** 背景の画素（まわり 8 画素も背景の所だけ） */
        fun back(i: Int, im: ScanImg): BitSet? { if (s == null) return null; val w = im.w; val r = ratio(i); val m = BooleanArray(w * im.h) { r[bin(im.rgb[it])] > min }; val out = BitSet(m.size)
            for (y in 1 until im.h - 1) for (x in 1 until w - 1) { val k = y * w + x; if (m[k] && m[k - 1] && m[k + 1] && m[k - w] && m[k + w] && m[k - w - 1] && m[k - w + 1] && m[k + w - 1] && m[k + w + 1]) out.set(k) }; return out }
    }

    private val LN = FloatArray(260) { ln(it + 4f) }
    /** 色合い 2 つ（赤／緑・青／緑の対数）と明るさの升 */
    private fun bin(c: Int): Int { val r = LN[(c shr 16) and 255]; val g = LN[(c shr 8) and 255]; val b = LN[c and 255]
        return (((r - g + 0.9f) * (A / 1.8f)).toInt().coerceIn(0, A - 1) * B + ((b - g + 1.3f) * (B / 2.6f)).toInt().coerceIn(0, B - 1)) * C + ((g / 2.5f - 0.5f) * (C / 1.7f)).toInt().coerceIn(0, C - 1) }
    private fun smooth(h: FloatArray): FloatArray { var a = h; for ((st, len) in listOf(1 to C, C to B, B * C to A)) { val o = FloatArray(N); for (i in 0 until N) { val p = i / st % len; o[i] = 0.5f * a[i] + 0.25f * ((if (p > 0) a[i - st] else 0f) + (if (p < len - 1) a[i + st] else 0f)) }; a = o }; return a }

    /** 写真 1 枚の色を集める。obs：その写真に写った点（番号, x, y, z）、pl：床、rise：床のでこぼこ・敷物の高さ */
    fun sample(im: ScanImg, obs: FloatArray, center: FloatArray, size: Float, pl: DoubleArray, rise: Float): Sample { val o = FloatArray(N); val b = FloatArray(N); val c = FloatArray(3)
        for (j in 0 until obs.size / 4) { val x = obs[j * 4 + 1]; val y = obs[j * 4 + 2]; val z = obs[j * 4 + 3]; val h = y - (pl[0] * x + pl[1] * z + pl[2]); val dx = abs(x - center[0]); val dz = abs(z - center[2]); val inside = dx < size / 2 && dz < size / 2
            val t = if (inside && h > rise + 0.014 && h < size * 1.5) o else if (abs(h) < max(0.006f, rise) || dx > size || dz > size) b else continue; val r = if (t === o) 1 else 3
            im.pose.toCam(x, y, z, c); if (c[2] < 0.05f) continue; val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val v = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset); if (u < r || v < r || u >= im.w - r || v >= im.h - r) continue
            for (q in v - r..v + r) for (p in u - r..u + r) t[bin(im.rgb[q * im.w + p])] += 1f }
        return Sample(o, b) }

    /** 点が足りなければ null。見分けられなければ、記録だけ残して使わない（back が null） */
    fun of(s: List<Sample?>): Model? { val o = FloatArray(N); val b = FloatArray(N); for (q in s) if (q != null) for (i in 0 until N) { o[i] += q.obj[i]; b[i] += q.back[i] }; val no = o.sum(); val nb = b.sum(); if (no < MIN_PX || nb < MIN_PX) return null
        val po = smooth(o).let { h -> FloatArray(N) { h[it] / no } }; val pb = smooth(b).let { h -> FloatArray(N) { h[it] / nb } }; val m = Model(s, po, pb, 0f, ""); val bad = FloatArray(LOG_MIN.size); val hit = FloatArray(LOG_MIN.size)
        for ((i, q) in s.withIndex()) if (q != null) { val r = m.ratio(i); for (k in 0 until N) for (j in LOG_MIN.indices) if (r[k] > LOG_MIN[j]) { bad[j] += q.obj[k]; hit[j] += q.back[k] } }
        val j = LOG_MIN.indices.firstOrNull { bad[it] <= MAX_WRONG * no } ?: -1; val l = if (j < 0) 0 else j; val log = "色の見分け：背景の点 %.0f%% 物の点の誤り %.1f%%（比 %.1f）%s\n".format(100 * hit[l] / nb, 100 * bad[l] / no, LOG_MIN[l], if (j < 0) " → 使わない" else "")
        return Model(if (j < 0) null else s, po, pb, LOG_MIN[l], log) }
}
