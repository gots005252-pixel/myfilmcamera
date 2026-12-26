package com.myfilmcamera.scan3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.114.0：外形（直方体）を、調整の点と写真の輪郭だけから最初に決める（Android に依存しない）。
 *
 * これまでは 深度 → 積み上げ → 輪郭の交わり → 輪郭の合わせ直し → ステレオの削り → 面 → 減らし → 平面 と 8 段の補正をしてから
 * 「直方体とみなせる」と判定し、その面を全部捨てて式の直方体に置き換えていた（222515：実機で約 550 s 分）。
 * 親（外形）を先に決めれば、子（面の上の部品）はその面の上だけを探せばよく、途中の補正は要らない。
 *  1) 仮説：床より上の点を真上から見て、向き θ ごとに 2 mm の度数分布を作る。面がそろう向きで Σh² が最大になる。面の位置は外側の山
 *  2) 確認：仮説ごとに ScanRound（12 本の稜の支持関数）で、写真の輪郭と合うかを見る。合わなければ直方体としない（従来の手順へ）
 *  3) 仕上げ：稜を 4 つに分けて測ったずれから、向き 3・面の位置 6 を 1 つの最小二乗（9×9）で決める
 */
internal object ScanOuter {
    private const val BIN = 0.002; private const val ABOVE = 0.008; private const val MIN_POINTS = 60
    private const val TRY = 6                // 写真で確かめる仮説の数
    private const val OUT_M = 0.015; const val MAX_OUT = 0.25   // 直方体の外に、物の点がこれより多ければ直方体だけでは表せない
    private const val MIN_SIDE = 0.03

    class Box(val ax: Array<DoubleArray>, val pos: Array<DoubleArray>, val rad: Array<DoubleArray>, val score: Double) { fun size(k: Int) = pos[k][1] - pos[k][0] }

    fun find(xyz: FloatArray, center: FloatArray, size: Float, floorY: Float, seen: List<ScanRound.Seen>, log: StringBuilder): Box? {
        val reach = size * 0.75
        val pts = (0 until xyz.size / 3).map { doubleArrayOf(xyz[it * 3].toDouble(), xyz[it * 3 + 1].toDouble(), xyz[it * 3 + 2].toDouble()) }
            .filter { abs(it[0] - center[0]) < reach && abs(it[2] - center[2]) < reach && it[1] > floorY + ABOVE && it[1] < floorY + size * 1.6 }
        log.append("外形の仮説：物のまわりの点 ${pts.size}\n"); if (pts.size < MIN_POINTS || seen.size < 8) return null
        fun hist(v: List<Double>): Pair<Int, DoubleArray> { val a = Math.floor(v.min() / BIN).toInt() - 2; val h = DoubleArray(Math.floor(v.max() / BIN).toInt() - a + 3)
            for (x in v) { val p = x / BIN - a - 0.5; val i = p.toInt(); val f = p - i; h[i] += 1 - f; h[i + 1] += f }; return a to h }
        fun axis(t: Double) = pts.map { it[0] * cos(t) + it[2] * sin(t) }
        fun power(t: Double) = listOf(t, t + PI / 2).sumOf { a -> hist(axis(a)).second.sumOf { it * it } }
        val deg = PI / 180; val pw = DoubleArray(90) { power(it * deg) }
        val yaws = (0 until 90).filter { pw[it] >= pw[(it + 89) % 90] && pw[it] > pw[(it + 1) % 90] }.sortedByDescending { pw[it] }.take(3).map { y -> (-4..4).map { y * deg + it * 0.25 * deg }.maxByOrNull { power(it) }!! }
        /** 山（外側から）：いちばん高い山の 2 割以上 */
        fun peaks(v: List<Double>): List<Double> { val (a, h) = hist(v); val s = DoubleArray(h.size) { i -> (max(0, i - 1)..min(h.size - 1, i + 1)).sumOf { h[it] } }; val mx = s.max()
            return s.indices.filter { i -> s[i] >= max(5.0, 0.2 * mx) && s[i] >= (s.getOrNull(i - 1) ?: 0.0) && s[i] > (s.getOrNull(i + 1) ?: 0.0) }.map { (it + a + 0.5) * BIN } }
        class Hyp(val ax: Array<DoubleArray>, val pos: Array<DoubleArray>, val s: Double)
        val hyps = ArrayList<Hyp>(); val tops = peaks(pts.map { it[1] }).takeLast(2)
        for (t in yaws) { val a0 = doubleArrayOf(cos(t), 0.0, sin(t)); val a1 = doubleArrayOf(0.0, 1.0, 0.0); val a2 = ScanSurf.crossD(a0, a1); val ax = arrayOf(a0, a1, a2)
            val q = pts.map { p -> DoubleArray(3) { k -> (0..2).sumOf { p[it] * ax[k][it] } } }; val pu = peaks(q.map { it[0] }); val pv = peaks(q.map { it[2] })
            for (u0 in pu.take(3)) for (u1 in pu.takeLast(3)) for (v0 in pv.take(3)) for (v1 in pv.takeLast(3)) for (y1 in tops) { if (u1 - u0 < MIN_SIDE || v1 - v0 < MIN_SIDE || y1 - floorY < MIN_SIDE) continue
                val pos = arrayOf(doubleArrayOf(u0, u1), doubleArrayOf(floorY.toDouble(), y1), doubleArrayOf(v0, v1)); var on = 0; var out = 0
                for (p in q) { val d = (0..2).maxOf { max(pos[it][0] - p[it], p[it] - pos[it][1]) }; if (abs(d) < 0.003) on++ else if (d > 0.008) out++ }
                hyps += Hyp(ax, pos, on - 1.0 * out) } }
        var best: Box? = null
        for (h in hyps.sortedByDescending { it.s }.take(TRY)) { val pos = Array(3) { h.pos[it].copyOf() }; val l = StringBuilder(); val rad = ScanRound.fit(h.ax, pos, seen, l, false); val sc = ScanRound.lastMed
            log.append("  仮説 %s 点 %.0f → 一致 %.2f%s\n".format((0..2).joinToString("×") { "%.0f".format((h.pos[it][1] - h.pos[it][0]) * 1000) }, h.s, sc, if (rad == null) "（ちがう）" else ""))
            if (rad != null && sc > (best?.score ?: 0.0)) { best = Box(h.ax, pos, rad, sc) }; if (sc > 0.85) break }
        val b = polish(best ?: return null, seen, log)
        val q = pts.map { p -> DoubleArray(3) { k -> (0..2).sumOf { p[it] * b.ax[k][it] } } }; val out = q.count { p -> (0..2).maxOf { max(b.pos[it][0] - p[it], p[it] - b.pos[it][1]) } > OUT_M }.toDouble() / q.size
        log.append("外形 直方体 %s mm 一致 %.2f 外の点 %.2f\n".format((0..2).joinToString("×") { "%.1f".format(b.size(it) * 1000) }, b.score, out))
        return if (out < MAX_OUT) b else null
    }

    /** 稜の測定 1 つ：写真、稜の点 x（箱の中心から）、輪郭の向き n、面の係数、ずれ [m]、重み */
    private class Ob(val view: Int, val x: DoubleArray, val n: DoubleArray, val ka: Int, val kb: Int, val cp: Double, val sp: Double, val o: Double, val w: Double, val pxmm: Double)

    fun polish(b0: Box, seen: List<ScanRound.Seen>, log: StringBuilder): Box {
        var b = b0; var last: List<Ob> = emptyList()
        for (it0 in 0 until 4) { last = seen.indices.toList().parallelStream().map { observe(b, it, seen[it]) }.collect(java.util.stream.Collectors.toList()).flatten(); if (it0 == 3) break
            // 未知数：向き ω 3（箱の中心まわり）、面の位置 6（外向き）
            val H = DoubleArray(81); val g = DoubleArray(9)
            for (z in last) { val J = DoubleArray(9); val c = ScanSurf.crossD(z.x, z.n); for (k in 0..2) J[k] = c[k]; J[3 + z.ka] += z.cp; J[3 + z.kb] += z.sp
                val r = z.o / 0.0015; val w = z.w / ((1 + r * r) * (1 + r * r)); for (i in 0 until 9) { g[i] += w * J[i] * z.o; for (j in 0 until 9) H[i * 9 + j] += w * J[i] * J[j] } }
            for (i in 0 until 9) H[i * 9 + i] += 1e-6 * H[80] + 1e-9
            val d = ScanBA.solve(H, g, 9) ?: break; if ((0..2).any { abs(d[it]) > 0.05 }) break
            val mid = DoubleArray(3) { i -> (0..2).sumOf { k -> (b.pos[k][0] + b.pos[k][1]) / 2 * b.ax[k][i] } }; val R = ScanBA.rodrigues(d[0], d[1], d[2])
            val ax = Array(3) { k -> DoubleArray(3) { r -> (0..2).sumOf { R[r * 3 + it] * b.ax[k][it] } } }
            val pos = Array(3) { k -> val m = (0..2).sumOf { mid[it] * ax[k][it] }; val h = (b.pos[k][1] - b.pos[k][0]) / 2; doubleArrayOf(m - h - d[3 + k * 2], m + h + d[4 + k * 2]) }
            b = Box(ax, pos, b.rad, b.score) }
        val e = last.map { abs(it.o) * 1000 }.sorted(); val px = last.map { abs(it.o) * 1000 * it.pxmm }.sorted(); val byView = last.groupBy { it.view }.values.filter { it.size >= 4 }.map { l -> l.map { it.o * 1000 }.sorted()[l.size / 2] }.map { abs(it) }.sorted()
        if (e.isNotEmpty() && byView.isNotEmpty()) log.append("外形の仕上げ 測定 ${e.size} ずれ 中央 %.2f mm（%.2f 画素/960）9 割 %.2f mm 写真ごとの偏り 中央 %.2f 9 割 %.2f mm\n".format(e[e.size / 2], px[px.size / 2], e[e.size * 9 / 10], byView[byView.size / 2], byView[byView.size * 9 / 10]))
        return b
    }

    /**
     * v0.115.0：写真 1 枚を、決まった箱に合わせ直す（逆計算）。特徴点の姿勢は、物の点を他の写真と共有していないと遠い背景だけで決まり、
     * 残差が小さいまま 4〜9 mm 流れることがある（222515 の低い位置の 10 枚）。箱の輪郭は、その 1 枚だけで位置が決まる。
     * 1) 輪郭の一致を稜ごとに 1 度だけ表にし、カメラの面内の平行移動（2 変数）を ±MOVE_MAX で引く  2) 6 変数の最小二乗を 3 回
     * 戻り値：直した姿勢（回転 9＋位置 3）、箱の中心の動き [m]。測れなければ null
     */
    class Moved(val p: DoubleArray, val move: Double, val before: Double, val after: Double)
    private const val MOVE_MAX = 14      // [mm]
    fun align(b: Box, w0: ScanRound.Seen): Moved? {
        val mid = DoubleArray(3) { i -> (0..2).sumOf { k -> (b.pos[k][0] + b.pos[k][1]) / 2 * b.ax[k][i] } }; var c = w0.c
        val tabs = ArrayList<Pair<DoubleArray, DoubleArray>>(); val half = 4 * (MOVE_MAX + 6); observe(b, 0, w0, half, tabs); if (tabs.size < 6) return null
        val ex = doubleArrayOf(c.p[0], c.p[3], c.p[6]); val ey = doubleArrayOf(c.p[1], c.p[4], c.p[7])
        val nx = DoubleArray(tabs.size) { dot(tabs[it].first, ex) }; val ny = DoubleArray(tabs.size) { dot(tabs[it].first, ey) }
        fun score(x: Double, y: Double): Double { var s = 0.0; for (i in tabs.indices) { val o = (nx[i] * x + ny[i] * y) * 4 + half; val j = o.toInt(); if (o < 0 || j >= 2 * half) continue; val f = o - j; s += tabs[i].second[j] * (1 - f) + tabs[i].second[j + 1] * f }; return s / tabs.size }
        val s0 = score(0.0, 0.0); var bx = 0.0; var by = 0.0; var best = -1.0
        var x = -MOVE_MAX.toDouble(); while (x <= MOVE_MAX) { var y = -MOVE_MAX.toDouble(); while (y <= MOVE_MAX) { val s = score(x, y) - 0.0005 * sqrt(x * x + y * y) * 4; if (s > best) { best = s; bx = x; by = y }; y += 0.5 }; x += 0.5 }
        val s1 = score(bx, by); if (s1 < 0.5) return null
        fun shifted(q: DoubleArray, R: DoubleArray, t: DoubleArray): DoubleArray { val o = DoubleArray(12); val d = DoubleArray(3) { q[9 + it] - mid[it] - t[it] }   // 箱が動いて見えた分を、カメラの逆の動きに直す
            for (i in 0..2) { for (j in 0..2) o[i * 3 + j] = (0..2).sumOf { R[it * 3 + i] * q[it * 3 + j] }; o[9 + i] = mid[i] + (0..2).sumOf { R[it * 3 + i] * d[it] } }; return o }
        c = c.with(shifted(c.p, ScanBA.rodrigues(0.0, 0.0, 0.0), DoubleArray(3) { (bx * ex[it] + by * ey[it]) / 1000 }))
        repeat(3) { val l = observe(b, 0, ScanRound.Seen(w0.v, c)); if (l.size < 4) return@repeat; val H = DoubleArray(36); val g = DoubleArray(6)
            for (z in l) { val m = ScanSurf.crossD(z.x, z.n); val J = DoubleArray(6) { if (it < 3) m[it] else z.n[it - 3] }; val q = z.o / 0.0015; val u = z.w / ((1 + q * q) * (1 + q * q)); for (i in 0..5) { g[i] += u * J[i] * z.o; for (j in 0..5) H[i * 6 + j] += u * J[i] * J[j] } }
            for (i in 0..2) { H[i * 7] += 0.0005 * 0.0005 / (0.01 * 0.01) * l.size; H[(i + 3) * 7] += 0.0005 * 0.0005 / (0.01 * 0.01) * l.size }   // 測り切れない向き（視線方向など）は動かさない：測定 0.5 mm に対し 10 mrad・10 mm
            val d = ScanBA.solve(H, g, 6) ?: return@repeat; c = c.with(shifted(c.p, ScanBA.rodrigues(d[0], d[1], d[2]), DoubleArray(3) { d[3 + it] })) }
        // 箱の中心の見かけの動き（カメラの座標で）
        fun cam(q: DoubleArray) = DoubleArray(3) { j -> (0..2).sumOf { q[it * 3 + j] * (mid[it] - q[9 + it]) } }
        val a0 = cam(w0.c.p); val a1 = cam(c.p)
        return Moved(c.p, sqrt((0..2).sumOf { (a0[it] - a1[it]) * (a0[it] - a1[it]) }), s0, s1)
    }
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun observe(b: Box, view: Int, w: ScanRound.Seen, half: Int = 20, tabs: ArrayList<Pair<DoubleArray, DoubleArray>>? = null): List<Ob> { val nb0 = 2 * half + 1; val out = ArrayList<Ob>(); val p = DoubleArray(3); val q = DoubleArray(3); val e = DoubleArray(3)
        val mid = DoubleArray(3) { i -> (0..2).sumOf { k -> (b.pos[k][0] + b.pos[k][1]) / 2 * b.ax[k][i] } }; val c = w.c.p
        for (k in 0..2) for (ed in 0..3) { val ia = (k + 1) % 3; val ib = (k + 2) % 3; val sa = ed and 1; val sb = ed shr 1; val r = b.rad[k][ed]; val len = b.size(k)
            val na = DoubleArray(3) { (if (sa == 0) -1 else 1) * b.ax[ia][it] }; val nb = DoubleArray(3) { (if (sb == 0) -1 else 1) * b.ax[ib][it] }
            fun at(t: Double) = DoubleArray(3) { (b.pos[k][0] + t * len) * b.ax[k][it] + b.pos[ia][sa] * b.ax[ia][it] + b.pos[ib][sb] * b.ax[ib][it] }
            for (bl in 0..3) { val x0 = at(0.14 + 0.24 * bl); val va = (0..2).sumOf { (c[9 + it] - x0[it]) * na[it] }; val vb = (0..2).sumOf { (c[9 + it] - x0[it]) * nb[it] }; if (va * vb >= 0) continue
                val l = sqrt(va * va + vb * vb); val cp = abs(vb) / l; val sp = abs(va) / l; val n = DoubleArray(3) { cp * na[it] + sp * nb[it] }; val dr = -r * (cp + sp - 1)
                val sum = DoubleArray(nb0); val cnt = IntArray(nb0); var mmS = 0.0; var m = 0
                for (i in 0..7) { val x = at(0.14 + 0.24 * bl + (i - 3.5) * 0.028); for (z in 0..2) x[z] += dr * n[z]; w.c.proj(x[0], x[1], x[2], p); if (p[2] < 0.05) continue
                    w.c.proj(x[0] + 0.001 * n[0], x[1] + 0.001 * n[1], x[2] + 0.001 * n[2], q); w.c.proj(x[0] + 0.005 * b.ax[k][0], x[1] + 0.005 * b.ax[k][1], x[2] + 0.005 * b.ax[k][2], e)
                    val tx = e[0] - p[0]; val ty = e[1] - p[1]; val tl = sqrt(tx * tx + ty * ty); if (tl < 1.0) continue; val nx = -ty / tl; val ny = tx / tl; val mm = (q[0] - p[0]) * nx + (q[1] - p[1]) * ny; if (abs(mm) < 0.5) continue; mmS += abs(mm); m++
                    for (j in 0 until nb0) { val o = (j - half) * 0.25 * mm; val g = ScanLathe.sample(w.v, p[0] + o * nx, p[1] + o * ny, nx, ny, 0, 0.8, 0.0); if (g >= 0) { sum[j] += g; cnt[j]++ } } }
                if (tabs != null) { if (m >= 6 && cnt[half] >= 4) tabs += n to DoubleArray(nb0) { if (cnt[it] >= 4) sum[it] / cnt[it] else 0.0 }; continue }
                if (m < 6 || cnt.any { it < 6 }) continue
                val s = DoubleArray(41) { sum[it] / cnt[it] }; val j = (1..39).maxByOrNull { s[it] - 0.01 * abs(it - 20) }!!; if (s[j] < 0.5 || s[j] < s[j - 1] || s[j] < s[j + 1]) continue
                val d2 = s[j - 1] - 2 * s[j] + s[j + 1]; val f = if (d2 < -1e-9) (0.5 * (s[j - 1] - s[j + 1]) / d2).coerceIn(-0.5, 0.5) else 0.0
                out += Ob(view, DoubleArray(3) { x0[it] - mid[it] }, n, ia * 2 + sa, ib * 2 + sb, cp, sp, (j - 20 + f) * 0.25 / 1000, s[j], mmS / m) } }
        return out }
}
