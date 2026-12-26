package com.myfilmcamera.scan3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * v0.115.0：網（規則正しい繰り返し）を 1 つの部品として当てはめる（Android に依存しない）。
 *
 * 画素ごとに「線か穴か」を明るさで決めると、奥が明るい所（キャップ）で逆になり、奥の明暗が網に焼き付く。網は 2 方向の周期の繰り返しなので、
 *  1) 小さな枠（TILE）ごとの電力スペクトルを足し、いちばん強い 2 方向の周波数 ω1・ω2 を取る（足すのは電力なので、位相のずれに強い）
 *  2) 明暗に e^{-iω·x} を掛けてぼかすと（複素数の復調）、位相のゆっくりした変化 ψ(x)（網のゆがみ）だけが残る。広いぼかしから狭いぼかしへ順に直す
 *  3) 位相 (Φ1, Φ2) ごとに全部の網目を重ねて 1 目の型を作り、それを並べ直す。数百の網目の平均なので、奥の明暗や雑音は消える
 */
internal object ScanLattice {
    private const val TILE = 96; private const val BINS = 24; private const val MIN_T = 5.0; private const val MAX_T = 40.0
    /** 規則的とみなす、型で説明できる割合の下限 */
    const val MIN_FIT = 0.12
    private const val WIRE = 0.28; private const val MIN_SEP = 0.8
    /** v：画素ごとの型の値（0＝いちばん暗い、1＝いちばん明るい）。up：線は明るい側か、cut：線の側とみなす値（v か 1−v がこれより大きい）、area：線の面積の割合。fit：明暗のばらつきのうち型で説明できる割合。period：2 方向の周期 [画素] */
    class Fit(val v: FloatArray, val fit: Double, val period: DoubleArray, val up: Boolean, val cut: Float, val area: Double)

    /** g：細かい明暗（局所の平均を引き、ばらつきでそろえたもの）、on：範囲 */
    fun fit(g: FloatArray, on: BooleanArray, w: Int, h: Int): Fit? {
        val n = TILE; val half = n / 2; val pw = DoubleArray(n * (half + 1)); var tiles = 0
        val c = Array(n) { k -> DoubleArray(n) { cos(2 * PI * k * it / n) } }; val s = Array(n) { k -> DoubleArray(n) { sin(2 * PI * k * it / n) } }; val win = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * (it + 0.5) / n) }
        for (y0 in 0..h - n step half) for (x0 in 0..w - n step half) { var k = 0; for (y in 0 until n step 4) for (x in 0 until n step 4) if (on[(y0 + y) * w + x0 + x]) k++; if (k < 0.9 * (n / 4) * (n / 4)) continue; tiles++
            // 分けて 2 回の変換（横は 0〜n/2 だけ）
            val re = Array(n) { DoubleArray(half + 1) }; val im = Array(n) { DoubleArray(half + 1) }
            for (y in 0 until n) for (f in 0..half) { var a = 0.0; var b = 0.0; val o = (y0 + y) * w + x0; for (x in 0 until n) { val q = g[o + x] * win[x]; a += q * c[f][x]; b -= q * s[f][x] }; re[y][f] = a * win[y]; im[y][f] = b * win[y] }
            for (f in 0..half) for (e in 0 until n) { var a = 0.0; var b = 0.0; for (y in 0 until n) { a += re[y][f] * c[e][y] + im[y][f] * s[e][y]; b += im[y][f] * c[e][y] - re[y][f] * s[e][y] }; pw[e * (half + 1) + f] += a * a + b * b } }
        if (tiles < 4) return null
        fun p(e: Int, f: Int): Double { var a = e; var b = f; if (b < 0) { a = -a; b = -b }; return if (b > half) 0.0 else pw[Math.floorMod(a, n) * (half + 1) + b] }
        /** 山：周波数（1 画素あたりの回転 [rad]）。もう 1 つの方向は 35° 以上離す */
        fun top(o: DoubleArray?): DoubleArray? { var bv = 0.0; var be = 0; var bf = 0
            for (f in 0..half) for (e in -half + 1 until half) { val r = hypot(e.toDouble(), f.toDouble()); if (r < n / MAX_T || r > n / MIN_T || p(e, f) <= bv) continue
                if (o != null) { val a = abs(e * o[1] + f * o[0]) / (r * hypot(o[0], o[1])); if (a > cos(35 * PI / 180)) continue }; bv = p(e, f); be = e; bf = f }
            if (bv == 0.0) return null; var se = 0.0; var sf = 0.0; var t = 0.0; for (a in -1..1) for (b in -1..1) { val q = p(be + a, bf + b); se += q * (be + a); sf += q * (bf + b); t += q }
            return doubleArrayOf(2 * PI * sf / t / n, 2 * PI * se / t / n) }
        val w1 = top(null) ?: return null; val w2 = top(w1) ?: return null
        val size = kotlin.math.sqrt(on.count { it }.toDouble()); val T = max(2 * PI / hypot(w1[0], w1[1]), 2 * PI / hypot(w2[0], w2[1]))
        val phi = arrayOf(w1, w2).map { om -> val ph = DoubleArray(w * h) { om[0] * (it % w) + om[1] * (it / w) }
            for (rad in doubleArrayOf(size / 4, size / 8, size / 12)) { val r = max((1.5 * T).toInt(), rad.toInt()); val a = blur(FloatArray(w * h) { if (on[it]) (g[it] * cos(ph[it])).toFloat() else 0f }, w, h, r); val b = blur(FloatArray(w * h) { if (on[it]) (-g[it] * sin(ph[it])).toFloat() else 0f }, w, h, r)
                for (i in ph.indices) ph[i] += atan2(b[i].toDouble(), a[i].toDouble()) }
            ph }
        // 1 目の型
        val sum = DoubleArray(BINS * BINS); val cnt = DoubleArray(BINS * BINS)
        fun at(i: Int, k: Int): Double { val t = phi[k][i] / (2 * PI); return (t - Math.floor(t)) * BINS }
        for (i in g.indices) if (on[i]) { val j = at(i, 1).toInt().coerceAtMost(BINS - 1) * BINS + at(i, 0).toInt().coerceAtMost(BINS - 1); sum[j] += g[i].toDouble(); cnt[j]++ }
        if (cnt.any { it < 3 }) return null
        val t0 = DoubleArray(BINS * BINS) { sum[it] / cnt[it] }; val tp = DoubleArray(BINS * BINS) { j -> var a = 0.0; for (y in -1..1) for (x in -1..1) a += t0[Math.floorMod(j / BINS + y, BINS) * BINS + Math.floorMod(j % BINS + x, BINS)] * (2 - abs(x)) * (2 - abs(y)); a / 16 }
        fun look(i: Int): Double { val x = at(i, 0) - 0.5; val y = at(i, 1) - 0.5; val a = Math.floor(x).toInt(); val b = Math.floor(y).toInt(); val fx = x - a; val fy = y - b; fun q(u: Int, v: Int) = tp[Math.floorMod(v, BINS) * BINS + Math.floorMod(u, BINS)]
            return (q(a, b) * (1 - fx) + q(a + 1, b) * fx) * (1 - fy) + (q(a, b + 1) * (1 - fx) + q(a + 1, b + 1) * fx) * fy }
        val v = FloatArray(w * h) { look(it).toFloat() }; val lo = tp.min(); val hi = tp.max(); var sg = 0.0; var st = 0.0; for (i in g.indices) if (on[i]) { sg += g[i] * g[i]; st += v[i] * v[i] }
        for (i in v.indices) v[i] = ((v[i] - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f)
        // 線の側：網の線は縦横につながり、穴は孤立する。明るい側・暗い側それぞれで、縦横につながるのに要る面積を求め、少なくて済む方を線とする
        val nm = DoubleArray(tp.size) { (tp[it] - lo) / (hi - lo) }; val a = joined(nm); val b = joined(DoubleArray(nm.size) { 1 - nm[it] }); val up = a.first <= b.first
        if (System.getProperty("s3d.latdbg") != null) { println("つながる面積 明 %.2f 暗 %.2f".format(a.first, b.first)); for (y in 0 until BINS) println((0 until BINS).joinToString("") { " .:-=+*#%@"[(nm[y * BINS + it] * 9.99).toInt()].toString() }.repeat(2)) }
        // 線は 2 方向の周期に沿う（編んだ網・打ち抜きの網）：型が「縦の筋＋横の筋」で説明できるなら、2 組の平行線とみなす。写真のぼけで線は太く写るので、太さは周期の WIRE まで
        val n1 = if (up) nm else DoubleArray(nm.size) { 1 - nm[it] }; val mean = n1.average(); val px = DoubleArray(BINS) { x -> (0 until BINS).sumOf { n1[it * BINS + x] } / BINS - mean }; val py = DoubleArray(BINS) { y -> (0 until BINS).sumOf { n1[y * BINS + it] } / BINS - mean }
        val sep = 1 - n1.indices.sumOf { val e = n1[it] - mean - px[it % BINS] - py[it / BINS]; e * e } / n1.sumOf { (it - mean) * (it - mean) }
        fun line(q: DoubleArray): DoubleArray { val k = q.indices.maxByOrNull { q[it] }!!; val a0 = q[Math.floorMod(k - 1, BINS)]; val b0 = q[(k + 1) % BINS]; val d = a0 - 2 * q[k] + b0; val o = if (d < 0) 0.5 * (a0 - b0) / d else 0.0; val m = (q.max() + q.min()) / 2; return doubleArrayOf(k + 0.5 + o, q.count { it > m }.toDouble() / BINS) }
        val l0 = line(px); val l1 = line(py); val wire = min(WIRE, (l0[1] + l1[1]) / 2)
        if (sep > MIN_SEP) { fun gap(p: Double, c: Double): Double { val d = abs(p - c) / BINS; return min(d, 1 - d) }
            for (i in v.indices) v[i] = (1 - min(gap(at(i, 0), l0[0]), gap(at(i, 1), l1[0])) / wire).toFloat()
            return Fit(v, st / max(1e-9, sg), doubleArrayOf(2 * PI / hypot(w1[0], w1[1]), 2 * PI / hypot(w2[0], w2[1])), true, 0.5f, 1 - (1 - wire) * (1 - wire)) }
        return Fit(v, st / max(1e-9, sg), doubleArrayOf(2 * PI / hypot(w1[0], w1[1]), 2 * PI / hypot(w2[0], w2[1])), up, (if (up) a else b).second, (if (up) a else b).first)
    }

    /** 値の大きい升から順に取り、端がつながった 1 目（輪）の上で縦にも横にも一周つながったときの面積の割合と値（少し余裕を足す） */
    private fun joined(t: DoubleArray): Pair<Double, Float> { val o = t.indices.sortedByDescending { t[it] }; var lo = 1; var hi = t.size
        fun ok(k: Int): Boolean { val on = BooleanArray(t.size); for (i in 0 until k) on[o[i]] = true
            // 2×2 目に広げず、一周した分（巻き数）を数えながらたどる：同じ升に違う巻き数で戻れば、その向きに一周している
            val wx = IntArray(t.size); val wy = IntArray(t.size); val id = BooleanArray(t.size); val q = IntArray(t.size)
            for (s in t.indices) { if (!on[s] || id[s]) continue; var a = 0; var b = 1; q[0] = s; id[s] = true; val loops = ArrayList<IntArray>()
                while (a < b) { val i = q[a++]; for (d in 0..3) { var x = i % BINS + intArrayOf(1, -1, 0, 0)[d]; var y = i / BINS + intArrayOf(0, 0, 1, -1)[d]; var vx = wx[i]; var vy = wy[i]; if (x < 0) { x += BINS; vx-- }; if (x >= BINS) { x -= BINS; vx++ }; if (y < 0) { y += BINS; vy-- }; if (y >= BINS) { y -= BINS; vy++ }
                    val j = y * BINS + x; if (!on[j]) continue; if (!id[j]) { id[j] = true; wx[j] = vx; wy[j] = vy; q[b++] = j } else if (wx[j] != vx || wy[j] != vy) loops += intArrayOf(vx - wx[j], vy - wy[j]) } }
                val f = loops.firstOrNull() ?: continue; if (loops.any { it[0] * f[1] - it[1] * f[0] != 0 }) return true }
            return false }
        while (lo < hi) { val m = (lo + hi) / 2; if (ok(m)) hi = m else lo = m + 1 }
        val k = min(t.size - 1, lo + t.size / 16); return k.toDouble() / t.size to t[o[k]].toFloat() }

    private fun blur(g: FloatArray, w: Int, h: Int, r: Int): FloatArray { var a = g
        repeat(2) { val t = FloatArray(g.size); for (y in 0 until h) { var s = 0.0; for (x in -r until w) { if (x + r < w) s += a[y * w + x + r]; if (x - r - 1 >= 0) s -= a[y * w + x - r - 1]; if (x >= 0) t[y * w + x] = s.toFloat() } }
            val o = FloatArray(g.size); val c = DoubleArray(w); for (y in -r until h) { if (y + r < h) for (x in 0 until w) c[x] += t[(y + r) * w + x].toDouble(); if (y - r - 1 >= 0) for (x in 0 until w) c[x] -= t[(y - r - 1) * w + x].toDouble(); if (y >= 0) for (x in 0 until w) o[y * w + x] = c[x].toFloat() }; a = o }
        return a }
}
