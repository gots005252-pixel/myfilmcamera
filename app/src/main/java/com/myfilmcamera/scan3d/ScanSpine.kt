package com.myfilmcamera.scan3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.104.0：曲がった軸を見いだす（Android に依存しない）。管・取っ手・輪・棒のように、断面が 1 本の曲線に沿って動いた立体の「芯」。
 * 表面の点ごとに、その点で内側から接し、ほかの表面にも触れる球を考えると、細長い物では球の中心が 1 本の線に並ぶ（板なら面、塊なら広がる）。
 *  1) 点ごとに球の中心と半径  2) まわりの中心が線状に並び、面の向きが芯を取り巻く所だけ残す  3) 線に沿ってたどる  4) 直線 → 円弧 → 自由曲線の順に、合ういちばん簡単な形にする
 */
object ScanSpine {
    enum class Kind(val ja: String) { LINE("直線の軸"), ARC("円弧の軸"), RING("輪の軸"), CURVE("曲線の軸") }
    /** path：芯の点（順）、r：断面の半径、bend：円弧の半径（LINE・CURVE は 0）、c・n：円弧の中心と面の向き、n0：使った表面の点の数 */
    class Spine(val kind: Kind, val path: List<DoubleArray>, val r: Double, val length: Double, val bend: Double, val c: DoubleArray?, val n: DoubleArray?, val support: Int, val dev: Double) {
        override fun toString() = "${kind.ja} 長さ %.0f mm 断面の半径 %.1f 曲げ半径 %.1f ずれ %.1f 証拠 $support 点 %s".format(java.util.Locale.US, length * 1000, r * 1000, bend * 1000, dev * 1000,
            path.filterIndexed { i, _ -> i % max(1, path.size / 6) == 0 || i == path.size - 1 }.joinToString(" / ") { p -> p.joinToString(",") { "%.0f".format(it * 1000) } })
    }

    const val R_MAX = 0.035          // 断面の半径の上限 [m]
    const val MAX_PTS = 1500
    const val TOUCH = 0.1
    const val SLENDER = 4.0          // 長さは半径のこの倍以上
    const val MIN_LEN = 0.025
    const val MIN_WRAP = 140.0       // 芯のまわりに面が見えている角度 [°]
    private const val SEP = 0.34     // sin(20°)：球に触れる 2 点が中心から見て 40° 以上離れていること（近くの雑音で球がつぶれない）

    private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun len(a: DoubleArray) = sqrt(dot(a, a))

    /** p・q：表面の点と外向きの面の向き（3 つずつ）、use：使う点か */
    fun find(p: FloatArray, q: FloatArray, voxel: Double, use: (Int) -> Boolean = { true }): List<Spine> {
        val all = (0 until p.size / 3).filter(use); val n = min(all.size, MAX_PTS); if (n < 40) return emptyList()
        val P = DoubleArray(n * 3); val N = DoubleArray(n * 3)
        for (i in 0 until n) { val j = all[(i.toLong() * all.size / n).toInt()]; for (k in 0..2) { P[i * 3 + k] = p[j * 3 + k].toDouble(); N[i * 3 + k] = q[j * 3 + k].toDouble() } }
        // 1) 球：触れる相手ごとの半径 |pq|²/(2 n·(p−q)) の小さい方から TOUCH の割合（最小だと、雑音で近づいた点に引かれて細く出る）
        val C = DoubleArray(n * 3); val R = DoubleArray(n)
        val rs = DoubleArray(n)
        for (i in 0 until n) {
            var m = 0
            for (j in 0 until n) {
                val x = P[i * 3] - P[j * 3]; val y = P[i * 3 + 1] - P[j * 3 + 1]; val z = P[i * 3 + 2] - P[j * 3 + 2]
                val h = x * N[i * 3] + y * N[i * 3 + 1] + z * N[i * 3 + 2]; if (h <= 0) continue
                val d2 = x * x + y * y + z * z; if (d2 > 4 * R_MAX * R_MAX) continue
                val r = d2 / (2 * h); if (r > R_MAX || d2 < 4 * r * r * SEP * SEP) continue
                rs[m++] = r
            }
            java.util.Arrays.sort(rs, 0, m); val c = if (m < 5) 9.0 else rs[max(2, (m * TOUCH).toInt())]
            R[i] = if (c < R_MAX && c > 0.8 * voxel) c else 0.0
            for (k in 0..2) C[i * 3 + k] = P[i * 3 + k] - R[i] * N[i * 3 + k]
        }
        // 2) まわりの中心の並び方
        // 角のある断面では、角の近くの点の球が小さく、中心が対角線に散る。まわりでいちばん大きい球に近いものだけ使う
        val id = (0 until n).filter { i -> R[i] > 0 && run {
            val h = max(3 * R[i], 4 * voxel); var m = 0
            for (j in 0 until n) if (R[j] > 0 && d2(P, i, j) < h * h) rs[m++] = R[j]
            java.util.Arrays.sort(rs, 0, m); R[i] > 0.75 * rs[m * 85 / 100] } }.toIntArray()
        val T = DoubleArray(n * 3); val M = C.copyOf(); val good = BooleanArray(n); val rad = R.copyOf()
        fun reach(i: Int) = max(1.7 * rad[i], 3 * voxel)
        for (pass in 0..1) {
            val src = M.copyOf(); val from = if (pass == 0) id else id.filter { good[it] }.toIntArray()
            for (i in from) {
                good[i] = false; val h = reach(i); val nb = ArrayList<Int>()
                for (j in from) { val x = src[j * 3] - src[i * 3]; val y = src[j * 3 + 1] - src[i * 3 + 1]; val z = src[j * 3 + 2] - src[i * 3 + 2]
                    if (x * x + y * y + z * z < h * h && rad[j] in 0.6 * rad[i]..1.7 * rad[i]) nb += j }
                if (nb.size < 6) continue
                val m = DoubleArray(3) { k -> nb.sumOf { src[it * 3 + k] } / nb.size }; val (t, l1, l2) = major(src, nb, m)
                if (l2 > 0.16 * l1 || l1 < 0.06 * h * h) continue // 幅が長さの 0.4 倍まで
                // 芯に沿った向きの面（端のふた）は除き、芯のまわりの見えている角度
                val e = ScanSurf.unit(ScanSurf.crossD(t, if (abs(t[1]) < 0.9) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0))); val f = ScanSurf.crossD(t, e); var mask = 0; var side = 0
                for (j in nb) { val u = DoubleArray(3) { N[j * 3 + it] }; if (abs(dot(u, t)) > 0.45) continue; side++; mask = mask or (1 shl ((atan2(dot(u, f), dot(u, e)) / (2 * PI) + 0.5) * 18).toInt().coerceIn(0, 17)) }
                if (side < 0.6 * nb.size || Integer.bitCount(mask) * 20 < MIN_WRAP) continue
                good[i] = true; val s = nb.map { R[it] }.sorted(); rad[i] = s[s.size / 2]
                // 線の方へ寄せる（線に沿っては動かさない）
                val g = DoubleArray(3) { m[it] - src[i * 3 + it] }; val a = dot(g, t); for (k in 0..2) { M[i * 3 + k] = src[i * 3 + k] + g[k] - a * t[k]; T[i * 3 + k] = t[k] }
            }
        }
        // 3) たどる
        val left = BooleanArray(n) { good[it] }; val out = ArrayList<Spine>()
        while (out.size < 8) {
            val s = id.filter { left[it] }.maxByOrNull { i -> id.count { left[it] && d2(M, i, it) < reach(i) * reach(i) } } ?: break
            val r0 = rad[s]; val step = max(0.5 * r0, 1.5 * voxel); val near = max(0.8 * r0, 2.5 * voxel); val got = HashSet<Int>()
            fun at(x: DoubleArray, t: DoubleArray): Pair<DoubleArray, DoubleArray>? {
                val nb = id.filter { left[it] && rad[it] in 0.5 * r0..2.0 * r0 && (0..2).sumOf { k -> (M[it * 3 + k] - x[k]).let { v -> v * v } } < near * near }; if (nb.size < 4) return null
                val m = DoubleArray(3) { k -> nb.sumOf { M[it * 3 + k] } / nb.size }; val u = DoubleArray(3)
                for (j in nb) { val g = if ((0..2).sumOf { T[j * 3 + it] * t[it] } < 0) -1 else 1; for (k in 0..2) u[k] += g * T[j * 3 + k] }
                got += nb; val w = ScanSurf.unit(u); val g = sub(m, x); val a = dot(g, w); return DoubleArray(3) { x[it] + g[it] - a * w[it] } to w
            }
            val t0 = DoubleArray(3) { T[s * 3 + it] }; val o = at(DoubleArray(3) { M[s * 3 + it] }, t0); val path = ArrayDeque<DoubleArray>(); var closed = false
            if (o != null) { path += o.first
                for (dir in intArrayOf(1, -1)) { var x = o.first; var t = DoubleArray(3) { dir * o.second[it] }
                    for (k in 0 until 400) {
                        val c = at(DoubleArray(3) { x[it] + step * t[it] }, t) ?: break; if (dot(c.second, t) < 0.6 || dot(sub(c.first, x), t) < 0.3 * step) break
                        x = c.first; t = c.second; if (dir == 1) path.addLast(x) else path.addFirst(x)
                        if (path.size > 8 && len(sub(path.first(), path.last())) < 1.2 * step) { closed = true; break }
                    }
                    if (closed) break } }
            left[s] = false; for (i in got) left[i] = false
            // 端の丸みで残った点も使い切る
            for (i in id) if (left[i] && path.any { x -> (0..2).sumOf { k -> (M[i * 3 + k] - x[k]).let { v -> v * v } } < near * near }) left[i] = false
            val L = path.zipWithNext { a, b -> len(sub(a, b)) }.sum(); if (L < max(SLENDER * r0, MIN_LEN)) continue
            val rs = got.map { R[it] }.sorted(); fit(path.toList(), rs[rs.size / 2], L, closed, got.size, voxel)?.let { out += it }
        }
        return out.sortedByDescending { it.length }
    }

    private fun d2(a: DoubleArray, i: Int, j: Int): Double { val x = a[i * 3] - a[j * 3]; val y = a[i * 3 + 1] - a[j * 3 + 1]; val z = a[i * 3 + 2] - a[j * 3 + 2]; return x * x + y * y + z * z }

    /** 主な向きと、分散の大きい方から 2 つ */
    private fun major(a: DoubleArray, id: List<Int>, m: DoubleArray): Triple<DoubleArray, Double, Double> {
        val s = DoubleArray(6); for (i in id) { val x = a[i * 3] - m[0]; val y = a[i * 3 + 1] - m[1]; val z = a[i * 3 + 2] - m[2]; s[0] += x * x; s[1] += x * y; s[2] += x * z; s[3] += y * y; s[4] += y * z; s[5] += z * z }
        fun top(ex: DoubleArray?): Pair<DoubleArray, Double> {
            var v = doubleArrayOf(0.61, 0.53, 0.59); var l = 0.0
            repeat(30) { if (ex != null) { val g = dot(v, ex); for (k in 0..2) v[k] -= g * ex[k] }
                val w = doubleArrayOf(s[0] * v[0] + s[1] * v[1] + s[2] * v[2], s[1] * v[0] + s[3] * v[1] + s[4] * v[2], s[2] * v[0] + s[4] * v[1] + s[5] * v[2]); l = len(w); if (l < 1e-15) return v to 0.0; v = ScanSurf.unit(w) }
            return v to l / id.size }
        val (t, l1) = top(null); return Triple(t, l1, top(t).second)
    }

    // ---------------------------------------------------------------- 4) 形

    /** 点の列にいちばん合う円：中心・面の向き・半径・最大に近い（90%）ずれ */
    internal fun circle(x: List<DoubleArray>): Triple<DoubleArray, DoubleArray, DoubleArray>? {
        val m = DoubleArray(3) { k -> x.sumOf { it[k] } / x.size }; val flat = DoubleArray(x.size * 3) { x[it / 3][it % 3] }
        val (e1, _, l2) = major(flat, x.indices.toList(), m); if (l2 < 1e-10) return null
        // 2 番目の向き：e1 に垂直な残りの主な向き
        val rest = DoubleArray(x.size * 3); for (i in x.indices) { val g = sub(x[i], m); val a = dot(g, e1); for (k in 0..2) rest[i * 3 + k] = g[k] - a * e1[k] }
        val e2 = major(rest, x.indices.toList(), DoubleArray(3)).first; val nn = ScanSurf.unit(ScanSurf.crossD(e1, e2))
        var su = 0.0; var sv = 0.0; var suu = 0.0; var suv = 0.0; var svv = 0.0; var a1 = 0.0; var a2 = 0.0; var s0 = 0.0
        for (g in x) { val d = sub(g, m); val u = dot(d, e1); val v = dot(d, e2); val w = u * u + v * v; su += u; sv += v; suu += u * u; suv += u * v; svv += v * v; a1 += u * w; a2 += v * w; s0 += w }
        val det = suu * svv - suv * suv; if (abs(det) < 1e-20) return null // u・v の平均は 0
        val cu = (a1 * svv - a2 * suv) / det / 2; val cv = (a2 * suu - a1 * suv) / det / 2; val r = sqrt(cu * cu + cv * cv + s0 / x.size)
        val c = DoubleArray(3) { m[it] + cu * e1[it] + cv * e2[it] }
        val e = x.map { g -> val d = sub(g, c); val h = dot(d, nn); val w = sqrt(max(0.0, dot(d, d) - h * h)) - r; sqrt(h * h + w * w) }.sorted()
        return Triple(c, nn, doubleArrayOf(r, e[e.size * 9 / 10]))
    }

    private fun fit(path: List<DoubleArray>, r: Double, L: Double, closed: Boolean, support: Int, voxel: Double): Spine? {
        val tol = max(0.7 * voxel, 0.15 * r); val a = path.first(); val b = path.last()
        if (!closed) {
            val m = DoubleArray(3) { k -> path.sumOf { it[k] } / path.size }; val t = major(DoubleArray(path.size * 3) { path[it / 3][it % 3] }, path.indices.toList(), m).first
            val e = path.map { val g = sub(it, m); val k = dot(g, t); sqrt(max(0.0, dot(g, g) - k * k)) }.sorted(); val dev = e[e.size * 9 / 10]
            if (dev < tol) { fun on(x: DoubleArray): DoubleArray { val k = dot(sub(x, m), t); return DoubleArray(3) { m[it] + k * t[it] } }; val p = on(a); val q = on(b); return Spine(Kind.LINE, listOf(p, q), r, len(sub(p, q)), 0.0, null, null, support, dev) }
        }
        circle(path)?.let { (c, n, f) ->
            if (f[1] < 1.3 * tol && f[0] > 1.05 * r) return arc(c, n, f[0], path, closed, r, support, f[1])
        }
        // 自由曲線：前後の平均でならす（端は動かさない）
        var x = path; repeat(2) { x = x.indices.map { i -> if (i == 0 || i == x.size - 1) x[i] else DoubleArray(3) { k -> (x[i - 1][k] + 2 * x[i][k] + x[i + 1][k]) / 4 } } }
        return Spine(Kind.CURVE, if (closed) x + x[0] else x, r, L, 0.0, null, null, support, 0.0)
    }

    /** 点の列が通る向きに、円の上を 5° ずつ */
    internal fun arc(c: DoubleArray, n: DoubleArray, R: Double, path: List<DoubleArray>, closed: Boolean, r: Double, support: Int, dev: Double): Spine {
        val ex = ScanSurf.unit(sub(path[0], c).let { g -> val h = dot(g, n); DoubleArray(3) { g[it] - h * n[it] } }); val ey = ScanSurf.crossD(n, ex); var sum = 0.0; var last = 0.0
        for (g in path) { val d = sub(g, c); var w = atan2(dot(d, ey), dot(d, ex)) - last; w -= 2 * PI * Math.round(w / (2 * PI)); sum += w; last += w }
        if (closed) sum = if (sum < 0) -2 * PI else 2 * PI
        val m = max(2, (abs(sum) / Math.toRadians(5.0)).toInt() + 1)
        val pts = (0..m).map { i -> val g = sum * i / m; DoubleArray(3) { c[it] + R * (kotlin.math.cos(g) * ex[it] + kotlin.math.sin(g) * ey[it]) } }
        return Spine(if (closed) Kind.RING else Kind.ARC, pts, r, abs(sum) * R, R, c, n, support, dev)
    }

    /**
     * 写真の円弧から：中心と面をそろえて並ぶ 2 本の弧（曲がった棒・板の内側と外側の縁、または表と裏の縁）の真ん中を軸とする。深度は使わない。
     * 全周近く見えている円は、まっすぐな軸の回転体（ScanAxis）に任せる
     */
    class ArcEdge(val c: DoubleArray, val n: DoubleArray, val r: Double, val seen: List<DoubleArray>, val cover: Double, val w: Double)
    fun fromArcs(arcs: List<ArcEdge>): List<Spine> {
        val out = ArrayList<Spine>(); val a = arcs.filter { it.cover in 0.15..0.6 && it.seen.size >= 5 }.sortedByDescending { it.w }; val used = HashSet<ArcEdge>()
        for (i in a.indices) for (j in i + 1 until a.size) {
            val x = a[i]; val y = a[j]; if (x in used || y in used || abs(dot(x.n, y.n)) < 0.97) continue
            val g = sub(y.c, x.c); val h = dot(g, x.n); val off = sqrt(max(0.0, dot(g, g) - h * h)); val big = max(x.r, y.r); val gap = sqrt((x.r - y.r) * (x.r - y.r) + h * h)
            if (off > 0.08 * big || gap < 0.003 || gap > 0.5 * big) continue
            // 同じ角度の範囲に見えていること
            fun inside(p: DoubleArray, o: ArcEdge): Boolean { val u = ScanSurf.unit(sub(p, o.c)); return o.seen.any { dot(ScanSurf.unit(sub(it, o.c)), u) > 0.96 } }
            if (x.seen.count { inside(it, y) } < 0.7 * x.seen.size || y.seen.count { inside(it, x) } < 0.7 * y.seen.size) continue
            used += x; used += y; val c = DoubleArray(3) { (x.c[it] + y.c[it]) / 2 }; val s = order(x.seen, x.c, x.n); if (s.size < 5) continue
            out += arc(c, x.n, (x.r + y.r) / 2, s, false, gap / 2, 2, off)
        }
        return out.take(4)
    }

    /** 円の上の点を、いちばん広い切れ目から順に並べる */
    private fun order(p: List<DoubleArray>, c: DoubleArray, n: DoubleArray): List<DoubleArray> {
        val ex = ScanSurf.unit(sub(p[0], c)); val ey = ScanSurf.crossD(n, ex); val g = p.map { val d = sub(it, c); atan2(dot(d, ey), dot(d, ex)) to it }.sortedBy { it.first }
        val k = g.indices.maxByOrNull { i -> if (i == 0) g[0].first + 2 * PI - g.last().first else g[i].first - g[i - 1].first } ?: 0
        return g.drop(k).plus(g.take(k)).map { it.second }
    }
}
