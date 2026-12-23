package com.myfilmcamera.scan3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.105.0：輪郭の点の列から楕円の弧を、LSD の線分から直線を選ぶ（Android・OpenCV に依存しない。ScanLive が呼ぶ）。
 *  - 輪郭を角で切り、合わない長い部分はさらに半分にし、同じ楕円に載る部分どうしをつなぐ（注ぎ口のあるカップの縁のように、途中に円でない所があってもよい）
 *  - 当てはまりは大きさに見合う細かさで見る（角丸の四角いキー・文字が楕円に化けない）
 *  - 途切れた同じ直線はつなぎ、楕円に載る短い線（曲線を直線の連なりに割ったもの）は外す
 * 座標はすべて縮めた画像の画素。tools/scan3d/live/detect2d.py と同じ手順。変えるときは両方を直す
 */
internal object ScanArcs {
    const val SEG = ScanLiveMap.SEG
    const val MIN_PTS = 12          // つなぐ部分の最短 [点]
    const val SEED_PTS = 18         // 楕円を決める出発点の最短 [点]
    const val MIN_AXIS_PX = 5.0
    const val MAX_AXIS_PX = 960.0
    const val MIN_COVER = 0.2       // 見えた範囲の割合（弧は約 70° 以上）
    const val MIN_ARC_PX = 60.0     // 見えた弧の長さの目安（小さい円ほど、一周に近く見えていること）
    const val MAX_ARCS = 40

    /** 楕円（中心、長半径 a・短半径 b、向き th [rad]）と見えた範囲 */
    class Arc(val cx: Double, val cy: Double, val a: Double, val b: Double, val th: Double) {
        var mask = 0; private val ct = cos(th); private val st = sin(th); var bin = 0; private set
        /** 点と楕円の距離（1 次近似）。bin に媒介変数の角の番号を入れる */
        fun off(x: Double, y: Double, wantBin: Boolean = true): Double {
            val dx = x - cx; val dy = y - cy; val u = dx * ct + dy * st; val v = -dx * st + dy * ct
            if (wantBin) bin = Math.floorMod(floor(atan2(v / b, u / a) / (2 * PI) * SEG).toInt(), SEG)
            val p = u / (a * a); val q = v / (b * b)
            return abs(u * p + v * q - 1) / (2 * sqrt(p * p + q * q) + 1e-9)
        }
        val cover get() = Integer.bitCount(mask) / SEG.toDouble()
    }

    /** 点（x, y の並び）に最小二乗で楕円を当てる。楕円にならない・細すぎるときは null */
    fun fit(p: DoubleArray): Arc? {
        val n = p.size / 2; var mx = 0.0; var my = 0.0; for (i in 0 until n) { mx += p[i * 2]; my += p[i * 2 + 1] }; mx /= n; my /= n
        var s = 0.0; for (i in 0 until n) s += hypot(p[i * 2] - mx, p[i * 2 + 1] - my); s /= n; if (s < 1) return null
        val m = DoubleArray(25); val r = DoubleArray(5); val f = DoubleArray(5)
        for (i in 0 until n) {
            val x = (p[i * 2] - mx) / s; val y = (p[i * 2 + 1] - my) / s; f[0] = x * x; f[1] = x * y; f[2] = y * y; f[3] = x; f[4] = y
            for (a in 0..4) { r[a] += f[a]; for (b in 0..4) m[a * 5 + b] += f[a] * f[b] }
        }
        val c = ScanBA.solve(m, r, 5) ?: return null
        val det = 4 * c[0] * c[2] - c[1] * c[1]; if (det <= 1e-12) return null
        val x = (c[1] * c[4] - 2 * c[2] * c[3]) / det; val y = (c[1] * c[3] - 2 * c[0] * c[4]) / det
        val k = 1 + c[0] * x * x + c[1] * x * y + c[2] * y * y; val tr = (c[0] + c[2]) / 2; val d = hypot((c[0] - c[2]) / 2, c[1] / 2)
        val l1 = (tr - d) / k; val l2 = (tr + d) / k; if (l1 <= 0 || l2 <= 0 || l1.isNaN()) return null
        val e1 = s / sqrt(l1); val e2 = s / sqrt(l2); val t = atan2(c[1] / 2, (c[0] - c[2]) / 2) / 2   // t：固有値 tr + d の向き
        val o = if (e1 >= e2) Arc(mx + x * s, my + y * s, e1, e2, t + PI / 2) else Arc(mx + x * s, my + y * s, e2, e1, t)
        return if (o.b >= MIN_AXIS_PX && o.b / o.a > 0.15 && o.a < MAX_AXIS_PX) o else null
    }

    private fun err(e: Arc, p: DoubleArray): Double { var s = 0.0; e.mask = 0; for (i in 0 until p.size / 2) { s += e.off(p[i * 2], p[i * 2 + 1]); e.mask = e.mask or (1 shl e.bin) }; return s / (p.size / 2) }
    /** 短い弧・小さい楕円ほど、当てはまりを厳しくする */
    private fun good(e: Arc, p: DoubleArray): Boolean {
        val r = err(e, p); val c = e.cover
        return c >= MIN_COVER && c * 2 * PI * e.b >= MIN_ARC_PX && r <= min(1.2, max(0.4, 0.035 * e.b)) * min(1.0, 0.4 + c)
    }

    /** 輪郭を、曲がりの急な所（前後 7 点の向きの差 50° 超。開いた輪郭の端の折り返しも含む）で切る */
    private fun split(c: DoubleArray): List<DoubleArray> {
        val n = c.size / 2; val k = 7
        val cut = BooleanArray(n) { i ->
            val a = (i - k + n) % n * 2; val d = (i + k) % n * 2; val x1 = c[i * 2] - c[a]; val y1 = c[i * 2 + 1] - c[a + 1]; val x2 = c[d] - c[i * 2]; val y2 = c[d + 1] - c[i * 2 + 1]
            x1 * x2 + y1 * y2 < 0.64 * hypot(x1, y1) * hypot(x2, y2) || (x1 == 0.0 && y1 == 0.0)
        }
        val i0 = cut.indexOf(true); if (i0 < 0) return listOf(c)
        val out = ArrayList<DoubleArray>(); val run = DoubleArray(n * 2); var m = 0
        for (j in 1..n) { val i = (i0 + j) % n; if (cut[i]) { if (m >= MIN_PTS) out += run.copyOf(m * 2); m = 0 } else { run[m * 2] = c[i * 2]; run[m * 2 + 1] = c[i * 2 + 1]; m++ } }
        return out
    }

    private class Part(val p: DoubleArray, val e: Arc?) {
        var used = false
        val sub: IntArray = (0 until p.size / 2 step max(1, p.size / 2 / 12)).toList().toIntArray()   // つなぐかどうかを見る間引いた点
        fun on(e: Arc) = sub.count { e.off(p[it * 2], p[it * 2 + 1], false) < 2.5 } > 0.8 * sub.size
    }

    /** 輪郭（x, y の並び）から楕円の弧を探す。見えた範囲の広い順 */
    fun find(contours: List<DoubleArray>, scale: Double): List<Arc> {
        val fr = ArrayList<Part>()
        fun push(p: DoubleArray, depth: Int) {
            val n = p.size / 2; val dx = p[n * 2 - 2] - p[0]; val dy = p[n * 2 - 1] - p[1]; val l = hypot(dx, dy)
            // 曲がりのない部分（弦からのずれ 1.2 px 未満）は使わない
            if (l > 0.7 * n && (0 until n).all { abs((p[it * 2] - p[0]) * dy - (p[it * 2 + 1] - p[1]) * dx) < 1.2 * l }) return
            val e = if (n >= SEED_PTS) fit(p) else null
            if (depth == 0 || n < 60 || e != null && err(e, p) <= 0.6) { fr += Part(p, e); return }
            val m = n / 2; push(p.copyOf(m * 2), depth - 1); push(p.copyOfRange(m * 2, n * 2), depth - 1)
        }
        for (c in contours) if (c.size / 2 >= MIN_PTS) for (p in split(c)) push(p, 3)
        fr.sortByDescending { it.p.size }
        val out = ArrayList<Arc>()
        for (f in fr) {
            if (f.used || f.e == null) continue
            var best = listOf(f); var e: Arc = f.e; var pts = f.p
            if (f.e.b >= 20) for (r in 0 until 5) {   // 同じ楕円に載る部分を足しては当て直す
                val near = fr.filter { !it.used && it.on(e) }; if (f !in near || near == best) break
                val all = DoubleArray(near.sumOf { it.p.size }); var k = 0; for (g in near) { g.p.copyInto(all, k); k += g.p.size }
                val g = fit(all) ?: break; if (err(g, all) > 1.2) break
                best = near; e = g; pts = all
            }
            if (!good(e, pts)) { best = listOf(f); e = f.e; if (!good(e, f.p)) continue }
            for (g in best) g.used = true
            out += e
        }
        // 縁の内外・同じ円の別の弧は 1 つに
        val keep = ArrayList<Arc>()
        for (e in out.sortedByDescending { Integer.bitCount(it.mask) * 1000 + it.a }) if (keep.none { hypot(it.cx - e.cx, it.cy - e.cy) < max(6 * scale, 0.05 * it.a) && abs(it.a - e.a) < 0.08 * it.a }) keep += e
        return keep.take(MAX_ARCS)
    }

    /** 線分（x0 y0 x1 y1）の途切れをつなぎ（すき間 8 px・横のずれ 1.2 px 以下）、楕円に載る線を外す。長い順に返す */
    fun lines(raw: List<DoubleArray>, arcs: List<Arc>, minLen: Double): List<DoubleArray> {
        fun len(l: DoubleArray) = hypot(l[2] - l[0], l[3] - l[1])
        val ls = raw.filter { len(it) >= 8 }.sortedByDescending { len(it) }.map { it.copyOf() }; val dead = BooleanArray(ls.size)
        for (i in ls.indices) { if (dead[i]) continue; val a = ls[i]
            search@ while (true) {
                val l = len(a); val ux = (a[2] - a[0]) / l; val uy = (a[3] - a[1]) / l
                for (j in ls.indices) { if (dead[j] || j == i) continue; val b = ls[j]
                    val h0 = (b[1] - a[1]) * ux - (b[0] - a[0]) * uy; if (abs(h0) >= 1.2) continue
                    val h1 = (b[3] - a[1]) * ux - (b[2] - a[0]) * uy; if (abs(h1) >= 1.2) continue
                    val t0 = (b[0] - a[0]) * ux + (b[1] - a[1]) * uy; val t1 = (b[2] - a[0]) * ux + (b[3] - a[1]) * uy; val lo = min(t0, t1); val hi = max(t0, t1)
                    if (lo >= l + 8 || hi <= -8 || (hi <= l + 1 && lo >= -1)) continue
                    dead[j] = true; val p = if (t0 < t1) 0 else 2
                    if (lo < 0) { a[0] = b[p]; a[1] = b[p + 1] }
                    if (hi > l) { a[2] = b[2 - p]; a[3] = b[3 - p] }
                    continue@search
                }
                break
            }
        }
        return ls.filterIndexed { i, l -> !dead[i] && len(l) >= minLen && arcs.none { e -> (0..4).all { k ->
            e.off(l[0] + (l[2] - l[0]) * k / 4, l[1] + (l[3] - l[1]) * k / 4) < 2.5 && (-1..1).any { d -> e.mask ushr Math.floorMod(e.bin + d, SEG) and 1 == 1 } } } }.sortedByDescending { len(it) }
    }
}
