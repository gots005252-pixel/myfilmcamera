package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.101.0：確定した直線で囲まれた所を平面とみなす（Android に依存しない）。
 * 直線の位置は多視点の交会で決まるので、深度が当てにならない黒い面・映り込みのある面でも、輪郭が 3〜4 辺見えた時点で面が決まる。
 * 角（2 本の端どうしが近く、同じ平面にある）でつながった輪を探す。4 辺目が見えなくても、向かい合う 2 辺が平行で長さが近ければ閉じる。
 */
object ScanFace {
    class Seg(val p: DoubleArray, val q: DoubleArray)
    /** o：重心、n：面の向き（裏表は不定）、pts：角（一周の順）、segs：辺に使った線の番号 */
    class Face(val o: DoubleArray, val n: DoubleArray, val pts: List<DoubleArray>, val area: Double, val segs: List<Int>) {
        private val ex = ScanSurf.unit(sub(pts[1], pts[0])); private val ey = ScanSurf.crossD(n, ex)
        private val poly = pts.map { val d = sub(it, o); doubleArrayOf(dot(d, ex), dot(d, ey)) }
        fun dist(x: Double, y: Double, z: Double) = (x - o[0]) * n[0] + (y - o[1]) * n[1] + (z - o[2]) * n[2]
        /** 面に下ろした点が輪郭の中か */
        fun covers(x: Double, y: Double, z: Double): Boolean {
            val dx = x - o[0]; val dy = y - o[1]; val dz = z - o[2]
            val u = dx * ex[0] + dy * ex[1] + dz * ex[2]; val v = dx * ey[0] + dy * ey[1] + dz * ey[2]; var c = false; var j = poly.size - 1
            for (i in poly.indices) { val a = poly[i]; val b = poly[j]; if ((a[1] > v) != (b[1] > v) && u < (b[0] - a[0]) * (v - a[1]) / (b[1] - a[1]) + a[0]) c = !c; j = i }
            return c
        }
    }

    private const val GAP = 0.006        // 角の 2 本の食い違い・面からのはみ出し [m]
    private const val MIN_AREA = 0.0004  // 2 cm 角
    private const val MIN_AREA3 = 0.0015 // 1 辺を補うとき
    private const val COVER = 0.5        // 辺のこの割合以上に線がある

    private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun len(a: DoubleArray) = sqrt(dot(a, a))

    private class Corner(val to: Int, val x: DoubleArray, val n: DoubleArray)

    fun find(segs: List<Seg>): List<Face> {
        val m = segs.size; val d = Array(m) { ScanSurf.unit(sub(segs[it].q, segs[it].p)) }; val l = DoubleArray(m) { len(sub(segs[it].q, segs[it].p)) }
        val cs = Array(m) { ArrayList<Corner>() }
        for (i in 0 until m) for (j in i + 1 until m) {
            val k = dot(d[i], d[j]); if (abs(k) > 0.9) continue
            val g = sub(segs[j].p, segs[i].p); val den = 1 - k * k
            val s = (dot(g, d[i]) - k * dot(g, d[j])) / den; val t = (k * dot(g, d[i]) - dot(g, d[j])) / den
            fun nearEnd(v: Double, len: Double) = min(abs(v), abs(v - len)) < max(0.008, min(0.03, 0.25 * len))
            if (!nearEnd(s, l[i]) || !nearEnd(t, l[j])) continue
            val a = DoubleArray(3) { segs[i].p[it] + s * d[i][it] }; val b = DoubleArray(3) { segs[j].p[it] + t * d[j][it] }
            if (len(sub(a, b)) > GAP) continue
            val x = DoubleArray(3) { (a[it] + b[it]) / 2 }; val n = ScanSurf.unit(ScanSurf.crossD(d[i], d[j]))
            cs[i] += Corner(j, x, n); cs[j] += Corner(i, x, n)
        }
        val out = ArrayList<Face>()
        fun covered(i: Int, a: DoubleArray, b: DoubleArray): Boolean {
            val u = dot(sub(a, segs[i].p), d[i]); val v = dot(sub(b, segs[i].p), d[i]); val w = abs(u - v)
            return w > 0.01 && min(l[i], max(u, v)) - max(0.0, min(u, v)) > COVER * w
        }
        fun emit(path: List<Int>, xs: List<DoubleArray>) {
            val o = DoubleArray(3) { k -> xs.sumOf { it[k] } / xs.size }; var n = DoubleArray(3)
            for (i in xs.indices) { val c = ScanSurf.crossD(sub(xs[i], o), sub(xs[(i + 1) % xs.size], o)); for (k in 0..2) n[k] += c[k] / 2 }
            val area = len(n); if (area < (if (path.size == 3 && xs.size == 4) MIN_AREA3 else MIN_AREA)) return
            n = ScanSurf.unit(n)
            if (xs.any { abs(dot(sub(it, o), n)) > GAP }) return
            // 出っ張った形だけ（ねじれた輪を捨てる）
            for (i in xs.indices) { val a = xs[i]; val b = xs[(i + 1) % xs.size]; val c = xs[(i + 2) % xs.size]; if (dot(ScanSurf.crossD(sub(b, a), sub(c, b)), n) <= 0) return }
            out += Face(o, n, xs, area, path)
        }
        val path = ArrayList<Int>(); val xs = ArrayList<DoubleArray>(); var budget = 20000
        fun walk(n: DoubleArray?) {
            if (--budget < 0) return
            val i = path.last()
            for (c in cs[i]) {
                if (n != null && (abs(dot(n, c.n)) < 0.97 || abs(dot(sub(c.x, xs[0]), n)) > GAP)) continue
                if (xs.isNotEmpty() && !covered(i, xs.last(), c.x)) continue
                if (c.to == path[0] && path.size >= 3) { if (path[1] < i && covered(path[0], c.x, xs[0])) emit(path.toList(), xs + c.x); continue }
                if (c.to <= path[0] && path.size < 3 || c.to in path || path.size >= 6) { if (!(path.size == 2 && c.to !in path)) continue }
                path += c.to; xs += c.x
                // 3 辺だけ：両端の辺が平行で長さが近ければ、残りの 1 辺を補う
                if (path.size == 3 && path[0] < c.to && abs(dot(d[path[0]], d[c.to])) > 0.97) {
                    fun far(s: Int, x: DoubleArray) = if (len(sub(segs[s].p, x)) > len(sub(segs[s].q, x))) segs[s].p else segs[s].q
                    val a = far(path[0], xs[0]); val b = far(c.to, xs[1]); val la = len(sub(a, xs[0])); val lb = len(sub(b, xs[1]))
                    if (min(la, lb) > 0.75 * max(la, lb) && min(la, lb) > 0.02 && covered(path[0], xs[0], a) && covered(c.to, xs[1], b)) emit(path.toList(), listOf(xs[0], xs[1], b, a))
                }
                if (c.to > path[0]) walk(n ?: c.n)
                path.removeAt(path.size - 1); xs.removeAt(xs.size - 1)
            }
        }
        for (i in 0 until m) { path.clear(); xs.clear(); path += i; walk(null) }
        // 同じ面で重なるものは、辺の多い・広い方だけ
        val keep = ArrayList<Face>()
        for (f in out.sortedByDescending { it.area * (if (it.segs.size >= 4) 1.5 else 1.0) })
            if (keep.none { k -> abs(dot(k.n, f.n)) > 0.95 && abs(k.dist(f.o[0], f.o[1], f.o[2])) < 2 * GAP && (k.covers(f.o[0], f.o[1], f.o[2]) || f.covers(k.o[0], k.o[1], k.o[2])) }) keep += f
        return keep.take(12)
    }
}
