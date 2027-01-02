package com.myfilmcamera.scan3d

import java.util.BitSet
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * v0.139.0：写真の画素ごとに、床（敷物も）が見えているかを色で決める（Android に依存しない）。
 *
 * ScanGround は床の模様との一致（7×7 画素の窓）で決めるので、枝先のすき間（数画素）と、つやで模様の消えた床では何も言えず、枝や葉の間が床の色の膜で埋まっていた。
 *  1) 写真を床へ写し、升ごとの中央値で床の色の見本を作る。物の真下は物の色になるので外し、まわりの床の色で補う
 *  2) 写真と見本の差のうち、ゆっくり変わる成分（つや・映り込み・撮る人の影）を、床と分かる画素だけからならして引く
 *  3) 残りの差が小さく、物の色としてより床の色として出やすい画素を「床が見えている」とする。強い映り込みの所は、見分けられない＝何も言わない
 * 物の特徴点の所でどれだけ床と間違えるか（wrong）を測り、升を空けるのに要る割合をその分だけ上げる。MAX_WRONG を超えたら使わない（岩と砂利のように似た色）
 */
internal object ScanHue {
    private const val A = 24; private const val B = 24; private const val C = 8; private const val N = A * B * C
    private const val CELL = 0.006f; private const val G = 500; private const val VIEWS = 24; private const val MIN_VIEWS = 4; private const val MIN_SLOPE = 0.3f
    private val SIG = floatArrayOf(0.05f, 0.07f, 0.08f); private val NORM = (15.75 * SIG[0] * SIG[1] * SIG[2]).toFloat(); private const val BIN_VOL = (1.8f / A) * (2.6f / B) * (1.7f / C)
    private const val PRIOR = 300f; private const val MIN_PX = 1000; private const val LOG_MIN = 0.5f; private const val FAR = 20
    const val MAX_WRONG = 0.3; const val VOTES = 4; const val SHARE = 0.08; const val STRAY = 0.04   // STRAY：物の縁・位置の誤った点で、本当に床が写っている分

    private val LN = FloatArray(260) { ln(it + 4f) }
    /** 色合い 2 つ（赤／緑・青／緑の対数）と明るさ。3×3 でならしてから */
    private fun feat(im: ScanImg): Array<FloatArray> { val w = im.w; val h = im.h; val o = Array(3) { FloatArray(w * h) }
        for (y in 0 until h) for (x in 0 until w) { var r = 0; var g = 0; var b = 0; var n = 0; for (v in max(0, y - 1)..min(h - 1, y + 1)) for (u in max(0, x - 1)..min(w - 1, x + 1)) { val c = im.rgb[v * w + u]; r += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255; n++ }
            val lg = LN[g / n]; val i = y * w + x; o[0][i] = LN[r / n] - lg; o[1][i] = LN[b / n] - lg; o[2][i] = lg / 2.5f }; return o }
    private fun bin(a: Float, b: Float, c: Float) = (((a + 0.9f) * (A / 1.8f)).toInt().coerceIn(0, A - 1) * B + ((b + 1.3f) * (B / 2.6f)).toInt().coerceIn(0, B - 1)) * C + ((c - 0.5f) * (C / 1.7f)).toInt().coerceIn(0, C - 1)
    private fun smooth(h: FloatArray): FloatArray { var a = h; for ((st, len) in listOf(1 to C, C to B, B * C to A)) { val o = FloatArray(N); for (i in 0 until N) { val p = i / st % len; o[i] = 0.5f * a[i] + 0.25f * ((if (p > 0) a[i - st] else 0f) + (if (p < len - 1) a[i + st] else 0f)) }; a = o }; return a }
    /** 幅 2r+1 の平均を縦横 2 回ずつ（端は写っている分だけの合計のまま。重みも同じにならして割る） */
    private fun blur(s: FloatArray, w: Int, h: Int, r: Int): FloatArray { var a = s; repeat(2) { for (d in 0..1) { val n = if (d == 0) w else h; val st = if (d == 0) 1 else w; val o = FloatArray(a.size)
        for (l in 0 until (if (d == 0) h else w)) { val z = if (d == 0) l * w else l; var q = 0.0; for (i in 0 until min(r, n)) q += a[z + i * st]
            for (i in 0 until n) { if (i + r < n) q += a[z + (i + r) * st]; if (i - r - 1 >= 0) q -= a[z + (i - r - 1) * st]; o[z + i * st] = (q / (2 * r + 1)).toFloat() } }; a = o } }; return a }
    private fun lin(a: FloatArray, w: Int, x: Float, y: Float): Float { val i = x.toInt(); val j = y.toInt(); val u = x - i; val v = y - j; val q = j * w + i; return (a[q] * (1 - u) + a[q + 1] * u) * (1 - v) + (a[q + w] * (1 - u) + a[q + w + 1] * u) * v }

    /** 床の見えている画素 see と、見本があって判定できた画素 can */
    class Mask(val see: BitSet, val can: BitSet)
    class Model(private val obs: List<FloatArray>, private val center: FloatArray, private val size: Float, private val pl: DoubleArray, private val rise: Float) {
        private val x0 = center[0] - G * CELL / 2; private val z0 = center[2] - G * CELL / 2
        private val ref = Array(3) { FloatArray(G * G) }; private val has = BooleanArray(G * G); private var all = FloatArray(N)
        private val hist = arrayOfNulls<FloatArray>(obs.size); private var bad = 0; private var tried = 0
        val wrong get() = if (tried == 0) 1.0 else bad.toDouble() / tried
        private fun ground(x: Double, z: Double) = pl[0] * x + pl[1] * z + pl[2]
        /** 1＝物の点、2＝床の点、0＝どちらでもない */
        private fun kind(o: FloatArray, j: Int): Int { val h = o[j * 4 + 2] - ground(o[j * 4 + 1].toDouble(), o[j * 4 + 3].toDouble()); return if (h > rise + 0.014 && abs(o[j * 4 + 1] - center[0]) < size / 2 && abs(o[j * 4 + 3] - center[2]) < size / 2) 1 else if (abs(h) < 0.006) 2 else 0 }
        private fun at(im: ScanImg, o: FloatArray, j: Int, r: Int, c: FloatArray): Int { im.pose.toCam(o[j * 4 + 1], o[j * 4 + 2], o[j * 4 + 3], c); if (c[2] < 0.05f) return -1; val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val v = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset); return if (u < r || v < r || u >= im.w - r || v >= im.h - r) -1 else v * im.w + u }

        private class Part(val obj: FloatArray, val floor: FloatArray, val lay: ByteArray?)
        private fun part(i: Int, im: ScanImg, lay: Boolean): Part { val f = feat(im); val a = FloatArray(N); val b = FloatArray(N); val c = FloatArray(3); val o = obs[i]
            for (j in 0 until o.size / 4) { val k = kind(o, j); if (k == 0) continue; val r = if (k == 1) 1 else 3; val p = at(im, o, j, r, c); if (p < 0) continue; val t = if (k == 1) a else b; for (v in -r..r) for (u in -r..r) { val q = p + v * im.w + u; t[bin(f[0][q], f[1][q], f[2][q])] += 1f } }
            if (!lay) return Part(a, b, null)
            val l = ByteArray(G * G * 3); val t = im.pose.t
            for (q in 0 until G * G) { val x = x0 + (q % G + 0.5f) * CELL; val z = z0 + (q / G + 0.5f) * CELL; val y = ground(x.toDouble(), z.toDouble()).toFloat(); val dx = t[0] - x; val dy = t[1] - y; val dz = t[2] - z; if (dy < MIN_SLOPE * kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)) continue
                im.pose.toCam(x, y, z, c); if (c[2] < 0.1f) continue; val u = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; val v = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset; if (u < 1 || v < 1 || u > im.w - 2 || v > im.h - 2) continue
                for (m in 0..2) l[q * 3 + m] = ((lin(f[m], im.w, u, v) - LOW[m]) * STEP).toInt().coerceIn(1, 255).toByte() }
            return Part(a, b, l) }

        /** 見本を作る。点が足りなければ false */
        fun build(par: (List<Int>, (Int) -> Any?) -> List<Any?>, load: (Int) -> ScanImg?): Boolean { val n = obs.size; val pick = (0 until min(n, VIEWS)).map { it * n / min(n, VIEWS) }.toSet()
            val ps = par((0 until n).toList()) { i -> load(i)?.let { part(i, it, i in pick) } }.map { it as Part? }; val lay = ps.mapNotNull { it?.lay }
            val floor = FloatArray(N); for ((i, p) in ps.withIndex()) if (p != null) { hist[i] = p.obj; for (k in 0 until N) { all[k] += p.obj[k]; floor[k] += p.floor[k] } }
            val no = all.sum(); val nf = floor.sum(); if (no < MIN_PX || nf < MIN_PX) return false; all = smooth(all).let { s -> FloatArray(N) { s[it] / no } }; val fl = smooth(floor).let { s -> FloatArray(N) { s[it] / nf } }
            val v = IntArray(lay.size); for (q in 0 until G * G) for (m in 0..2) { var k = 0; for (l in lay) { val e = l[q * 3 + m].toInt() and 255; if (e > 0) v[k++] = e }; if (k >= MIN_VIEWS) { java.util.Arrays.sort(v, 0, k); ref[m][q] = v[k / 2] / STEP + LOW[m]; has[q] = true } }
            // 物の下の升（床より物の色に近い）を外し、まわりの床の色で補う
            val px = ArrayList<FloatArray>(); for (o in obs) for (j in 0 until o.size / 4) if (kind(o, j) == 1) px += floatArrayOf(o[j * 4 + 1], o[j * 4 + 3]); if (px.size < 100) return false
            val cx = px.map { it[0] }.sorted()[px.size / 2]; val cz = px.map { it[1] }.sorted()[px.size / 2]; val rad = 1.2f * px.map { hypot(it[0] - cx, it[1] - cz) }.sorted()[px.size * 97 / 100]
            val drop = BooleanArray(G * G) { q -> has[q] && hypot(x0 + (q % G) * CELL - cx, z0 + (q / G) * CELL - cz) < rad && bin(ref[0][q], ref[1][q], ref[2][q]).let { ln((fl[it] + 2e-6f) / (all[it] + 2e-6f)) } < -LOG_MIN }
            val know = FloatArray(G * G) { q -> var ok = has[q]; if (ok) for (b in -1..1) for (a in -1..1) { val u = q % G + a; val w = q / G + b; if (u in 0 until G && w in 0 until G && drop[w * G + u]) ok = false }; if (ok) 1f else 0f }; val src = ref.map { r -> FloatArray(G * G) { r[it] * know[it] } }; val need = BooleanArray(G * G) { has[it] && know[it] == 0f }
            for (r in intArrayOf(3, 8, 20)) { if (need.none { it }) break; val w = blur(know, G, G, r); val s = src.map { blur(it, G, G, r) }; for (q in need.indices) if (need[q] && w[q] > 0.08f) { for (m in 0..2) ref[m][q] = s[m][q] / w[q]; need[q] = false } }
            for (q in need.indices) if (need[q]) has[q] = false
            return true }

        fun mask(i: Int, im: ScanImg): Mask { val w = im.w; val h = im.h; val n = w * h; val f = feat(im); val e = Array(3) { FloatArray(n) }; val can = BitSet(n); val r = im.pose.r; val t = im.pose.t; val hh = t[1] - ground(t[0].toDouble(), t[2].toDouble())
            for (y in 0 until h) for (x in 0 until w) { val a = (x + im.k.centerOffset - im.k.cx) / im.k.fx; val b = (y + im.k.centerOffset - im.k.cy) / im.k.fy; val dx = r[0] * a + r[1] * b + r[2]; val dy = r[3] * a + r[4] * b + r[5]; val dz = r[6] * a + r[7] * b + r[8]; val den = dy - pl[0] * dx - pl[1] * dz; if (den > -1e-3) continue; val k = (-hh / den).toFloat(); if (k < 0) continue
                val u = (t[0] + k * dx - x0) / CELL - 0.5f; val v = (t[2] + k * dz - z0) / CELL - 0.5f; if (!(u >= 0 && v >= 0 && u < G - 1 && v < G - 1)) continue; val q = v.toInt() * G + u.toInt(); if (!has[q] || !has[q + 1] || !has[q + G] || !has[q + G + 1]) continue
                val p = y * w + x; can.set(p); for (m in 0..2) e[m][p] = f[m][p] - lin(ref[m], G, u, v) }
            val see = BitSet(n); if (can.cardinality() < 500) return Mask(see, BitSet(n))
            // ゆっくり変わる差（つや・影）をならして引く
            val m0 = FloatArray(3) { m -> val s = FloatArray(can.cardinality() / 7 + 1); var c = 0; var j = 0; var p = can.nextSetBit(0); while (p >= 0) { if (j++ % 7 == 0) s[c++] = e[m][p]; p = can.nextSetBit(p + 1) }; java.util.Arrays.sort(s, 0, c); s[c / 2] }
            var lp = Array(3) { m -> FloatArray(n) { m0[m] } }
            for (lim in floatArrayOf(4f, 3f)) { val g = FloatArray(n) { p -> if (can[p] && (0..2).all { abs(e[it][p] - lp[it][p]) < lim * SIG[it] }) 1f else 0f }; val gw = blur(g, w, h, FAR); lp = Array(3) { m -> val s = blur(FloatArray(n) { e[m][it] * g[it] }, w, h, FAR); for (p in 0 until n) s[p] = (s[p] + 0.02f * m0[m]) / (gw[p] + 0.02f); s } }
            val own = hist[i] ?: FloatArray(N); val no = own.sum(); val sm = smooth(own); val po = FloatArray(N) { ((sm[it] + PRIOR * all[it]) / (no + PRIOR)) / BIN_VOL + 0.01f }; val l = FloatArray(n)
            var p = can.nextSetBit(0); while (p >= 0) { var d = 0f; for (m in 0..2) { val z = (e[m][p] - lp[m][p]) / SIG[m]; d += z * z }; l[p] = ln((exp(-0.5f * d) / NORM + 0.001f) / po[bin(f[0][p], f[1][p], f[2][p])]).coerceIn(-4f, 4f); p = can.nextSetBit(p + 1) }
            for (y in 1 until h - 1) for (x in 1 until w - 1) { val q = y * w + x; if (can[q] && l[q - w - 1] + l[q - w] + l[q - w + 1] + l[q - 1] + l[q] + l[q + 1] + l[q + w - 1] + l[q + w] + l[q + w + 1] > 9 * LOG_MIN) see.set(q) }
            val c = FloatArray(3); var a = 0; var b = 0; for (j in 0 until obs[i].size / 4) if (kind(obs[i], j) == 1) { val q = at(im, obs[i], j, 1, c); if (q >= 0 && can[q]) { a++; if (see[q]) b++ } }; synchronized(this) { tried += a; bad += b }
            return Mask(see, can) }
    }
    private val LOW = floatArrayOf(-0.9f, -1.3f, 0.5f); private const val STEP = 100f
}
