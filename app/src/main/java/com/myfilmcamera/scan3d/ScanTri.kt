package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.123.0：点の三角網（Delaunay、逐次添加）と、位置から三角形を引く表。
 * 照合で「点の入る三角形と隣の三角形」から相手の写る位置・奥行きの範囲を決め、その近くだけを探すのに使う（[ScanMatch.matchFree]、[ScanJointBA.depths]）
 */
class ScanTri(val xy: FloatArray, w: Int, h: Int) {
    /** 三角形の頂点（3 つずつ、反時計回り）と、向かいの隣の三角形（なければ −1） */
    val tri: IntArray; val nbr: IntArray
    private val gw = w / CELL + 1; private val gh = h / CELL + 1; private val at = IntArray(gw * gh) { -1 }

    init {
        val n = xy.size / 2; val x = DoubleArray(n + 3); val y = DoubleArray(n + 3); for (i in 0 until n) { x[i] = xy[i * 2].toDouble(); y[i] = xy[i * 2 + 1].toDouble() }
        x[n] = -1e5; y[n] = -1e5; x[n + 1] = 1e5; y[n + 1] = -1e5; x[n + 2] = 0.0; y[n + 2] = 1e5
        var T = IntArray(64); var N = IntArray(64); var m = 0; var dead = BooleanArray(32)
        fun add(a: Int, b: Int, c: Int): Int { if (m * 3 + 3 > T.size) { T = T.copyOf(T.size * 2); N = N.copyOf(N.size * 2) }; if (m >= dead.size) dead = dead.copyOf(dead.size * 2); T[m * 3] = a; T[m * 3 + 1] = b; T[m * 3 + 2] = c; for (k in 0..2) N[m * 3 + k] = -1; return m++ }
        fun orient(a: Int, b: Int, px: Double, py: Double) = (x[b] - x[a]) * (py - y[a]) - (y[b] - y[a]) * (px - x[a])
        fun inCircle(t: Int, px: Double, py: Double): Boolean { val a = T[t * 3]; val b = T[t * 3 + 1]; val c = T[t * 3 + 2]; val ax = x[a] - px; val ay = y[a] - py; val bx = x[b] - px; val by = y[b] - py; val cx = x[c] - px; val cy = y[c] - py
            val p = ax * ax + ay * ay; val q = bx * bx + by * by; val r = cx * cx + cy * cy
            return ax * (by * r - q * cy) - ay * (bx * r - q * cx) + p * (bx * cy - by * cx) > 1e-9 }
        add(n, n + 1, n + 2); var last = 0; val bad = ArrayList<Int>(); val seen = HashSet<Int>()
        // 近い点を続けて足すと、三角形をたどる歩数が短い
        val ord = (0 until n).sortedWith(compareBy({ (xy[it * 2 + 1] / 64).toInt() }, { val r = (xy[it * 2 + 1] / 64).toInt(); if (r % 2 == 0) xy[it * 2] else -xy[it * 2] }))
        for (p in ord) { val px = x[p]; val py = y[p]; var t = last; var guard = 0
            while (guard++ < 4 * m + 10) { var go = -1; for (k in 0..2) if (orient(T[t * 3 + (k + 1) % 3], T[t * 3 + (k + 2) % 3], px, py) < 0 && N[t * 3 + k] >= 0) { go = N[t * 3 + k]; break }; if (go < 0) break; t = go }
            if ((0..2).any { val q = T[t * 3 + it]; abs(x[q] - px) < 1e-3 && abs(y[q] - py) < 1e-3 }) continue   // 同じ位置の点
            bad.clear(); seen.clear(); bad += t; seen += t; var h0 = 0; while (h0 < bad.size) { val q = bad[h0++]; for (k in 0..2) { val o = N[q * 3 + k]; if (o >= 0 && o !in seen && inCircle(o, px, py)) { seen += o; bad += o } } }
            val first = HashMap<Int, Int>(); val second = HashMap<Int, Int>()
            for (q in bad) { dead[q] = true; for (k in 0..2) { val o = N[q * 3 + k]; if (o in seen) continue; val a = T[q * 3 + (k + 1) % 3]; val b = T[q * 3 + (k + 2) % 3]; val s = add(p, a, b); N[s * 3] = o; if (o >= 0) for (j in 0..2) if (T[o * 3 + (j + 1) % 3] == b && T[o * 3 + (j + 2) % 3] == a) N[o * 3 + j] = s; first[a] = s; second[b] = s; last = s } }
            for ((a, s) in first) second[a]?.let { o -> N[s * 3 + 2] = o; N[o * 3 + 1] = s } }
        val map = IntArray(m) { -1 }; var c = 0; for (t in 0 until m) if (!dead[t] && (0..2).all { T[t * 3 + it] < n }) map[t] = c++
        tri = IntArray(c * 3); nbr = IntArray(c * 3); for (t in 0 until m) if (map[t] >= 0) for (k in 0..2) { tri[map[t] * 3 + k] = T[t * 3 + k]; val o = N[t * 3 + k]; nbr[map[t] * 3 + k] = if (o < 0) -1 else map[o] }
        for (t in 0 until c) { var x0 = 1e9f; var x1 = 0f; var y0 = 1e9f; var y1 = 0f; for (k in 0..2) { val q = tri[t * 3 + k]; x0 = min(x0, xy[q * 2]); x1 = max(x1, xy[q * 2]); y0 = min(y0, xy[q * 2 + 1]); y1 = max(y1, xy[q * 2 + 1]) }
            for (gy in max(0, (y0 / CELL).toInt())..min(gh - 1, (y1 / CELL).toInt())) for (gx in max(0, (x0 / CELL).toInt())..min(gw - 1, (x1 / CELL).toInt())) if (at[gy * gw + gx] < 0 || inside(t, (gx + 0.5f) * CELL, (gy + 0.5f) * CELL)) at[gy * gw + gx] = t }
    }
    private fun side(a: Int, b: Int, px: Float, py: Float) = (xy[b * 2] - xy[a * 2]) * (py - xy[a * 2 + 1]) - (xy[b * 2 + 1] - xy[a * 2 + 1]) * (px - xy[a * 2])
    private fun inside(t: Int, px: Float, py: Float) = (0..2).all { side(tri[t * 3 + it], tri[t * 3 + (it + 1) % 3], px, py) >= 0f }
    /** 点の入る三角形（外なら −1） */
    fun find(px: Float, py: Float): Int { val g = (py / CELL).toInt() * gw + (px / CELL).toInt(); if (px < 0 || py < 0 || g >= at.size) return -1; var t = at[g]; if (t < 0) return -1; var n = 0
        while (n++ < 200) { var go = -2; for (k in 0..2) if (side(tri[t * 3 + (k + 1) % 3], tri[t * 3 + (k + 2) % 3], px, py) < 0f) { go = nbr[t * 3 + k]; break }; if (go == -2) return t; if (go < 0) return -1; t = go }; return -1 }
    /** 重心座標 */
    fun bary(t: Int, px: Float, py: Float, o: FloatArray) { val a = side(tri[t * 3 + 1], tri[t * 3 + 2], px, py); val b = side(tri[t * 3 + 2], tri[t * 3], px, py); val c = side(tri[t * 3], tri[t * 3 + 1], px, py); val s = a + b + c; if (abs(s) < 1e-6f) o.fill(1f / 3) else { o[0] = a / s; o[1] = b / s; o[2] = c / s } }
    companion object { const val CELL = 8 }
}
