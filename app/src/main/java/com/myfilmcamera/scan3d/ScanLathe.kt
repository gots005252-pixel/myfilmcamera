package com.myfilmcamera.scan3d

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.107.0：回転体を基準にした仕上げ（Android に依存しない）。模様のない・光る・透明な物は、特徴点も深度も当てにならないが、
 * 外形の輪郭はどの向きからも写る。軸を仮定し、高さ h・半径 r ごとに「そこに側面があるなら写るはずの所に、輪郭があるか」を
 * 全部の写真で平均すると（limb）、本当の側面だけが筋になって残る。
 *
 * 階層と整合（下の段が上の段を確かめ、上の段が下の段を直す）：
 *  1) 写真の輪郭（明るさ・色の勾配） 2) 短い区間の写真だけで軸と側面を仮に見いだす
 *  3) その側面に合うように写真を 1 枚ずつ時間順に置き直す（ARCore の位置は、模様のない机では撮影中に 10 cm 動くことがある：091942）
 *  4) 置き直した全部の写真で軸・側面を求め直す（3 回） 5) 残りの輪郭から、別の回転体・それをつなぐ棒・取っ手を見いだす
 *  6) どの段でも、写真との一致がしきい値に届かないものは使わない（null を返せば今までの仕上げになる）
 */
object ScanLathe {
    class Solid(val o: DoubleArray, val d: DoubleArray, val h: DoubleArray, val r: DoubleArray, val score: Double) {
        val ex = perp(d); val ey = ScanSurf.crossD(d, ex)
        fun at(i: Int, a: Double) = DoubleArray(3) { o[it] + h[i] * d[it] + r[i] * (cos(a) * ex[it] + sin(a) * ey[it]) }
        fun radius(x: Double): Double { if (x <= h[0]) return r[0]; for (i in 1 until h.size) if (x <= h[i]) return r[i - 1] + (r[i] - r[i - 1]) * (x - h[i - 1]) / (h[i] - h[i - 1] + 1e-12); return r.last() }
        override fun toString() = "回転体 (%.0f, %.0f) 高さ %.0f..%.0f mm 半径 %s 一致 %.2f".format(java.util.Locale.US, o[0] * 1000, o[2] * 1000, h[0] * 1000, h.last() * 1000,
            (0..6).joinToString("/") { "%.1f".format(java.util.Locale.US, radius(h[0] + (h.last() - h[0]) * it / 6) * 1000) }, score)
    }
    class Result(val poses: List<Pose>, val solids: List<Solid>, val bars: List<ScanForms.Bar>, val cup: Double, val mesh: Mesh, val log: String, val clear: Mesh? = null) { var patches: List<ScanBake.Patch> = emptyList() }

    /** 写真の輪郭：勾配（×4、±127）。w は横の画素数 */
    class View(val w: Int, val h: Int, val gx: ByteArray, val gy: ByteArray) { var mask: BooleanArray? = null }

    /** RGB の画素から、w まで縮めた勾配（明るさ・赤と青の差のうち強い方）を作る */
    fun view(px: IntArray, sw: Int, sh: Int, w: Int): View {
        val h = (sh.toLong() * w / sw).toInt(); val s = sw.toFloat() / w
        val a = FloatArray(w * h); val b = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val x0 = (x * s).toInt(); val x1 = max(x0 + 1, min(sw, ((x + 1) * s).toInt())); val y0 = (y * s).toInt(); val y1 = max(y0 + 1, min(sh, ((y + 1) * s).toInt())); var r = 0; var g = 0; var c = 0; var n = 0
            for (yy in y0 until min(y1, sh)) for (xx in x0 until x1) { val p = px[yy * sw + xx]; r += (p shr 16) and 255; g += (p shr 8) and 255; c += p and 255; n++ }
            if (n > 0) { a[y * w + x] = (0.299f * r + 0.587f * g + 0.114f * c) / n; b[y * w + x] = 0.7f * (r - c) / n }
        }
        return gradient(a, b, w, h)
    }
    /** 輝度（1 画素 1 バイト）から */
    fun view(y8: ByteArray, sw: Int, sh: Int, w: Int): View { val h = (sh.toLong() * w / sw).toInt(); val s = sw.toFloat() / w; val a = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) { val x0 = (x * s).toInt(); val y0 = (y * s).toInt(); val m = max(1, s.toInt()); var t = 0; var n = 0; for (yy in y0 until min(sh, y0 + m)) for (xx in x0 until min(sw, x0 + m)) { t += y8[yy * sw + xx].toInt() and 255; n++ }; a[y * w + x] = t.toFloat() / max(1, n) }
        return gradient(a, FloatArray(w * h), w, h) }
    private fun gradient(a: FloatArray, b: FloatArray, w: Int, h: Int): View {
        val u = blur(a, w, h); val v = blur(b, w, h); val gx = ByteArray(w * h); val gy = ByteArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) { val i = y * w + x
            fun dx(f: FloatArray) = (f[i + 1 - w] - f[i - 1 - w] + 2 * (f[i + 1] - f[i - 1]) + f[i + 1 + w] - f[i - 1 + w]) / 8
            fun dy(f: FloatArray) = (f[i + w - 1] - f[i - w - 1] + 2 * (f[i + w] - f[i - w]) + f[i + w + 1] - f[i - w + 1]) / 8
            var p = dx(u); var q = dy(u); val p2 = dx(v); val q2 = dy(v); if (p2 * p2 + q2 * q2 > p * p + q * q) { p = p2; q = q2 }
            gx[i] = (p * 4).roundToInt().coerceIn(-127, 127).toByte(); gy[i] = (q * 4).roundToInt().coerceIn(-127, 127).toByte() }
        return View(w, h, gx, gy)
    }
    private fun blur(f: FloatArray, w: Int, h: Int): FloatArray { val t = FloatArray(f.size); val o = FloatArray(f.size)
        for (y in 0 until h) for (x in 0 until w) t[y * w + x] = (f[y * w + max(0, x - 1)] + 2 * f[y * w + x] + f[y * w + min(w - 1, x + 1)]) / 4
        for (y in 0 until h) for (x in 0 until w) o[y * w + x] = (t[max(0, y - 1) * w + x] + 2 * t[y * w + x] + t[min(h - 1, y + 1) * w + x]) / 4; return o }

    /** カメラ：p は回転（行優先 9）＋位置 3、f・c は View の画素 */
    internal class Cam(val p: DoubleArray, val fx: Double, val fy: Double, val cx: Double, val cy: Double) {
        fun with(q: DoubleArray) = Cam(q, fx, fy, cx, cy)
        /** 世界の点 → 画素（out[0..1]）と奥行き（out[2]） */
        fun proj(x: Double, y: Double, z: Double, out: DoubleArray) { val a = x - p[9]; val b = y - p[10]; val c = z - p[11]; val w = p[2] * a + p[5] * b + p[8] * c
            out[2] = w; out[0] = (p[0] * a + p[3] * b + p[6] * c) / w * fx + cx; out[1] = (p[1] * a + p[4] * b + p[7] * c) / w * fy + cy }
    }

    /** (u, v) から法線の向きに ±rad 画素の中で、いちばん確かな輪郭（0〜1）。画面の外・見ない所は −1。soft>0 なら離れるほど弱める */
    internal fun sample(v: View, u: Double, vv: Double, nx: Double, ny: Double, rad: Int, g0: Double, soft: Double, off: DoubleArray? = null): Double {
        val cx = (u + 0.5).toInt(); val cy = (vv + 0.5).toInt(); if (!(u > 1.0) || !(vv > 1.0) || cx >= v.w - 1 || cy >= v.h - 1) return -1.0; v.mask?.let { if (it[cy * v.w + cx]) return -1.0 }
        var b = 0.0; var bd = 0.0
        for (d in -rad..rad) { val x = (u + d * nx + 0.5).toInt(); val y = (vv + d * ny + 0.5).toInt(); if (x < 1 || y < 1 || x >= v.w - 1 || y >= v.h - 1) continue
            val i = y * v.w + x; val gx = v.gx[i].toDouble(); val gy = v.gy[i].toDouble(); val m = gx * gx + gy * gy; if (m < 4) continue; val g = abs(gx * nx + gy * ny)
            val q = g / (g + 4 * g0) * (g * g / m) * (1 - soft * abs(d) / (rad + 1)); if (q > b) { b = q; bd = d.toDouble() } }
        off?.set(0, bd); return b
    }

    private class Ctx(val views: List<View>, val cams: Array<Cam>, val pool: java.util.concurrent.ExecutorService) {
        fun <T> par(n: Int, f: (Int) -> T): List<T> = pool.invokeAll((0 until n).map { i -> Callable { f(i) } }).map { try { it.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }
    }

    /** 高さ×半径ごとの、側面の輪郭の一致。ks：使う写真、sl：高さごとの傾き dr/dh、maxTan：見下ろしの限度（tan） */
    private fun limb(vs: List<View>, cs: List<Cam>, o: DoubleArray, d: DoubleArray, hs: DoubleArray, rs: DoubleArray, sl: DoubleArray, rad: Int, g0: Double, maxTan: Double, minN: Double): Array<DoubleArray> {
        val ex = perp(d); val ey = ScanSurf.crossD(d, ex); val S = Array(hs.size) { DoubleArray(rs.size) }; val N = Array(hs.size) { IntArray(rs.size) }; val a = DoubleArray(3); val b = DoubleArray(3)
        for (k in vs.indices) { val c = cs[k]; val g = doubleArrayOf(c.p[9] - o[0], c.p[10] - o[1], c.p[11] - o[2]); val cd = dot(g, d); val x = dot(g, ex); val y = dot(g, ey); val cr = hypot(x, y); val a0 = atan2(y, x)
            for (i in hs.indices) { if (abs(cd - hs[i]) / cr > maxTan) continue
                for (j in rs.indices) { val m = (rs[j] + sl[i] * (cd - hs[i])) / cr; if (abs(m) >= 0.98) continue; val ac = acos(m)
                    for (s in -1..1 step 2) { val an = a0 + s * ac; val ca = cos(an); val sa = sin(an)
                        val ux = ca * ex[0] + sa * ey[0]; val uy = ca * ex[1] + sa * ey[1]; val uz = ca * ex[2] + sa * ey[2]; val px = o[0] + hs[i] * d[0] + rs[j] * ux; val py = o[1] + hs[i] * d[1] + rs[j] * uy; val pz = o[2] + hs[i] * d[2] + rs[j] * uz
                        c.proj(px, py, pz, a); if (a[2] < 0.05) continue; c.proj(px + 0.004 * (d[0] + sl[i] * ux), py + 0.004 * (d[1] + sl[i] * uy), pz + 0.004 * (d[2] + sl[i] * uz), b)
                        val tx = b[0] - a[0]; val ty = b[1] - a[1]; val l = hypot(tx, ty); if (l < 0.4) continue
                        val q = sample(vs[k], a[0], a[1], -ty / l, tx / l, rad, g0, 0.0); if (q >= 0) { S[i][j] += q; N[i][j]++ } } } } }
        for (i in hs.indices) for (j in rs.indices) S[i][j] /= max(N[i][j].toDouble(), minN)
        return S
    }

    /** 高さ・半径の輪が、全周の輪郭として見えるか */
    private fun ring(vs: List<View>, cs: List<Cam>, o: DoubleArray, d: DoubleArray, h: Double, r: Double, g0: Double, rad: Int = 1, see: ((DoubleArray, DoubleArray) -> Boolean)? = null): Double {
        val ex = perp(d); val ey = ScanSurf.crossD(d, ex); var s = 0.0; var n = 0; val a = DoubleArray(3); val b = DoubleArray(3)
        for (k in vs.indices) for (q in 0 until 24) { val an = q * PI / 12; val ca = cos(an); val sa = sin(an)
            val p = DoubleArray(3) { o[it] + h * d[it] + r * (ca * ex[it] + sa * ey[it]) }; if (see != null && !see(cs[k].p, p)) continue; cs[k].proj(p[0], p[1], p[2], a); if (a[2] < 0.05) continue
            cs[k].proj(p[0] + 0.004 * (ca * ey[0] - sa * ex[0]), p[1] + 0.004 * (ca * ey[1] - sa * ex[1]), p[2] + 0.004 * (ca * ey[2] - sa * ex[2]), b); val tx = b[0] - a[0]; val ty = b[1] - a[1]; val l = hypot(tx, ty); if (l < 0.3) continue
            val e = sample(vs[k], a[0], a[1], -ty / l, tx / l, rad, g0, 0.0); if (e >= 0) { s += e; n++ } }
        return s / max(n, 24)
    }

    /** 高さごとの一致の、良い方 2/3 の平均（軸の良し悪し） */
    private fun quality(S: Array<DoubleArray>, share: Double = 0.66): Double { val m = S.map { it.max() }.sortedDescending(); val n = max(1, (m.size * share).toInt()); return m.take(n).average() }

    private class Axis(val o: DoubleArray, val d: DoubleArray, val q: Double)

    /** 軸の位置と傾きを、一致が最大になるように詰める */
    private fun polish(c: Ctx, ix: List<Int>, a: Axis, hs: DoubleArray, rs: DoubleArray, sl: DoubleArray, step: Double): Axis {
        val vs = ix.map { c.views[it] }; val cs = ix.map { c.cams[it] }; val p = doubleArrayOf(a.o[0], a.o[2], a.d[0] / a.d[1], a.d[2] / a.d[1])
        fun ax(q: DoubleArray) = doubleArrayOf(q[0], 0.0, q[1]) to ScanSurf.unit(doubleArrayOf(q[2], 1.0, q[3]))
        fun sc(q: DoubleArray): Double { val (o, d) = ax(q); return quality(limb(vs, cs, o, d, hs, rs, sl, 1, G0, 1.5, vs.size * 0.5)) - 0.3 * hypot(q[2], q[3]) * hypot(q[2], q[3]) }
        var b = sc(p); val st = doubleArrayOf(step, step, 0.02, 0.02)
        repeat(12) { val t = c.par(8) { i -> val q = p.copyOf(); q[i / 2] += (if (i % 2 == 0) 1 else -1) * st[i / 2]; sc(q) }; val k = t.indices.maxByOrNull { t[it] }!!
            if (t[k] > b + 1e-5) { b = t[k]; p[k / 2] += (if (k % 2 == 0) 1 else -1) * st[k / 2] } else for (i in 0..3) st[i] *= 0.5 }
        val (o, d) = ax(p); return Axis(o, d, b)
    }

    /** なめらかにつながる側面（動的計画法）。戻り値は高さごとの半径の番号 */
    private fun path(S: Array<DoubleArray>): IntArray {
        val n = S.size; val m = S[0].size; val D = Array(n) { DoubleArray(m) }; val B = Array(n) { IntArray(m) }; S[0].copyInto(D[0])
        for (i in 1 until n) for (j in 0 until m) { var b = -1e9; var bk = 0; for (k in -3..3) { val q = j - k; if (q !in 0 until m) continue; val v = D[i - 1][q] - 0.024 * abs(k); if (v > b) { b = v; bk = k } }; D[i][j] = b + S[i][j]; B[i][j] = bk }
        val o = IntArray(n); var j = D[n - 1].indices.maxByOrNull { D[n - 1][it] }!!; for (i in n - 1 downTo 0) { o[i] = j; j -= B[i][j] }; return o
    }
    private fun smooth(p: DoubleArray, k: Int) = DoubleArray(p.size) { i -> var s = 0.0; var w = 0.0; for (d in -k..k) { val j = (i + d).coerceIn(0, p.size - 1); val g = (k + 1 - abs(d)).toDouble(); s += g * p[j]; w += g }; s / w }
    private fun slope(p: DoubleArray, h: DoubleArray) = DoubleArray(p.size) { i -> val a = max(0, i - 2); val b = min(p.size - 1, i + 2); ((p[b] - p[a]) / (h[b] - h[a])).coerceIn(-1.5, 1.5) }

    private class Profile(val hs: DoubleArray, val r: DoubleArray, val q: DoubleArray)
    private fun profile(c: Ctx, ix: List<Int>, a: Axis, hs: DoubleArray, rs: DoubleArray): Profile {
        val vs = ix.map { c.views[it] }; val cs = ix.map { c.cams[it] }; var sl = DoubleArray(hs.size); var r = DoubleArray(hs.size); var q = DoubleArray(hs.size)
        repeat(4) { val S = spread(c, vs, cs, a.o, a.d, hs, rs, sl); val j = path(S); r = smooth(DoubleArray(hs.size) { rs[j[it]] }, 2); q = DoubleArray(hs.size) { S[it][j[it]] }; sl = slope(r, hs) }
        return Profile(hs, r, q)
    }
    /** limb を高さの帯に分けて並列に */
    private fun spread(c: Ctx, vs: List<View>, cs: List<Cam>, o: DoubleArray, d: DoubleArray, hs: DoubleArray, rs: DoubleArray, sl: DoubleArray, g0: Double = G0, maxTan: Double = 1.5): Array<DoubleArray> {
        val n = 16; return c.par(n) { t -> val i0 = hs.size * t / n; val i1 = hs.size * (t + 1) / n; limb(vs, cs, o, d, hs.copyOfRange(i0, i1), rs, sl.copyOfRange(i0, i1), 1, g0, maxTan, vs.size * 0.4) }.flatMap { it.toList() }.toTypedArray()
    }

    // ---------------------------------------------------------------- 写真を側面に合わせて置き直す

    private class Pts(val x: Array<DoubleArray>, val t: Array<DoubleArray>)
    /** カメラ c から見た、部品の輪郭になる点と接線 */
    private fun outline(c: Cam, a: Axis, p: Profile, on: BooleanArray, extra: List<Solid>, bars: List<ScanForms.Bar>): Pts {
        val x = ArrayList<DoubleArray>(); val t = ArrayList<DoubleArray>()
        fun lathe(o: DoubleArray, d: DoubleArray, hs: DoubleArray, rs: DoubleArray, use: BooleanArray?) { val ex = perp(d); val ey = ScanSurf.crossD(d, ex); val sl = slope(rs, hs); val g = doubleArrayOf(c.p[9] - o[0], c.p[10] - o[1], c.p[11] - o[2]); val cd = dot(g, d); val u = dot(g, ex); val v = dot(g, ey); val cr = hypot(u, v); val a0 = atan2(v, u)
            for (i in hs.indices) { if (use != null && !use[i]) continue; val m = (rs[i] + sl[i] * (cd - hs[i])) / cr; if (abs(m) >= 0.98) continue
                for (s in -1..1 step 2) { val an = a0 + s * acos(m); val w = DoubleArray(3) { cos(an) * ex[it] + sin(an) * ey[it] }; x += DoubleArray(3) { o[it] + hs[i] * d[it] + rs[i] * w[it] }; t += DoubleArray(3) { d[it] + sl[i] * w[it] } } } }
        lathe(a.o, a.d, p.hs, p.r, on); for (e in extra) lathe(e.o, e.d, e.h, e.r, null)
        for (b in bars) for ((e, f) in rims(b, c)) for (i in 1 until e.size) { x += e[i]; t += sub(e[i], e[i - 1]).let { q -> val l = len(q) + 1e-12; DoubleArray(3) { q[it] / l } }; x += f[i]; t += sub(f[i], f[i - 1]).let { q -> val l = len(q) + 1e-12; DoubleArray(3) { q[it] / l } } }
        return Pts(x.toTypedArray(), t.toTypedArray())
    }
    private class Lines(val u: DoubleArray, val v: DoubleArray, val nx: DoubleArray, val ny: DoubleArray, val c: Array<DoubleArray>)
    private fun lines(c: Cam, p: Pts): Lines { val u = ArrayList<DoubleArray>(); val a = DoubleArray(3); val b = DoubleArray(3)
        for (i in p.x.indices) { val x = p.x[i]; val t = p.t[i]; c.proj(x[0], x[1], x[2], a); if (a[2] < 0.05) continue; c.proj(x[0] + 0.004 * t[0], x[1] + 0.004 * t[1], x[2] + 0.004 * t[2], b); val tx = b[0] - a[0]; val ty = b[1] - a[1]; val l = hypot(tx, ty); if (l < 0.4) continue
            u += doubleArrayOf(a[0], a[1], -ty / l, tx / l, (a[0] - c.cx) / c.fx * a[2], (a[1] - c.cy) / c.fy * a[2], a[2]) }
        return Lines(DoubleArray(u.size) { u[it][0] }, DoubleArray(u.size) { u[it][1] }, DoubleArray(u.size) { u[it][2] }, DoubleArray(u.size) { u[it][3] }, Array(u.size) { u[it].copyOfRange(4, 7) }) }
    private fun score(v: View, l: Lines, dx: Double, dy: Double, rad: Int): Double { var s = 0.0; var n = 0; for (i in l.u.indices) { val q = sample(v, l.u[i] + dx, l.v[i] + dy, l.nx[i], l.ny[i], rad, G0, 0.0); if (q >= 0) { s += q; n++ } }; return s / max(n, max(8, l.u.size / 3)) }

    /**
     * 写真 1 枚の位置・向きを、部品の輪郭が写真の輪郭に重なるように直す。wide なら先に平行移動で大きなずれを探す。
     * 軸のまわりの回転など輪郭で決まらない向きは、元の姿勢（srot [°]・st [m] の幅）に従う
     */
    private fun fit(v: View, c0: Cam, shape: (Cam) -> Pts, wide: Boolean, srot: Double, st: Double): Pair<Cam, Double> {
        var c = c0; val p0 = c0.p
        if (wide) { val l = lines(c, shape(c)); if (l.u.isEmpty()) return c0 to 0.0; val px = v.w / 1280.0; var b = -1.0; var bx = 0.0; var by = 0.0
            for ((step, m, rad) in listOf(Triple(6 * px, 12, 2), Triple(2 * px, 3, 1))) { val x0 = bx; val y0 = by; b = -1.0; for (i in -m..m) for (j in -m..m) { val dx = x0 + i * step; val dy = y0 + j * step; val s = score(v, l, dx, dy, rad) - 0.0006 * hypot(dx, dy) / px; if (s > b) { b = s; bx = dx; by = dy } } }
            val z = l.c.map { it[2] }.sorted()[l.c.size / 2]; val e = doubleArrayOf(bx * z / c.fx, by * z / c.fy); val p = c.p.copyOf(); for (i in 0..2) p[9 + i] -= p[i * 3] * e[0] + p[i * 3 + 1] * e[1]; c = c.with(p) }
        val off = DoubleArray(1); val lr = 4 / Math.toRadians(srot).let { it * it }; val lt = 4 / (st * st)
        for (win in intArrayOf(9, 9, 6, 6, 4, 4, 2, 2, 2)) {
            val l = lines(c, shape(c)); val A = DoubleArray(36); val g = DoubleArray(6); val J = DoubleArray(6)
            for (i in l.u.indices) { val q = sample(v, l.u[i], l.v[i], l.nx[i], l.ny[i], win, G0, 0.5, off); if (q <= 0) continue; val w = q * kotlin.math.exp(-(off[0] / win) * (off[0] / win)); val x = l.c[i]; val z = x[2]
                val ax = l.nx[i] * c.fx / z; val ay = l.ny[i] * c.fy / z; val az = -(ax * x[0] + ay * x[1]) / z
                // カメラの座標での微小な回転 w と移動 t：x' = x − w×x − t
                J[0] = -(-ay * z + az * x[1]); J[1] = -(ax * z - az * x[0]); J[2] = -(-ax * x[1] + ay * x[0]); J[3] = -ax; J[4] = -ay; J[5] = -az
                for (a in 0..5) { g[a] += J[a] * w * off[0]; for (b in 0..5) A[a * 6 + b] += w * J[a] * J[b] } }
            val r = DoubleArray(9) { i -> var s = 0.0; for (k in 0..2) s += p0[k * 3 + i / 3] * c.p[k * 3 + i % 3]; s }   // R0ᵀR
            val wr = doubleArrayOf((r[7] - r[5]) / 2, (r[2] - r[6]) / 2, (r[3] - r[1]) / 2); val dt = DoubleArray(3) { c.p[9 + it] - p0[9 + it] }
            for (a in 0..2) { A[a * 7] += lr; g[a] -= lr * wr[a]; A[(a + 3) * 7] += lt; g[a + 3] -= lt * (c.p[a] * dt[0] + c.p[3 + a] * dt[1] + c.p[6 + a] * dt[2]) }
            val x = solve(A, g, 6) ?: break; val m = rodrigues(x[0], x[1], x[2]); val p = DoubleArray(12)
            for (i in 0..2) { for (j in 0..2) for (k in 0..2) p[i * 3 + j] += c.p[i * 3 + k] * m[k * 3 + j]; p[9 + i] = c.p[9 + i] + c.p[i * 3] * x[3] + c.p[i * 3 + 1] * x[4] + c.p[i * 3 + 2] * x[5] }
            c = c.with(p) }
        val l = lines(c, shape(c)); return c to score(v, l, 0.0, 0.0, 1)
    }

    // ---------------------------------------------------------------- 全体

    /**
     * bases：姿勢の候補（特徴点で調整した姿勢、ARCore の姿勢）。intr：View の画素での fx, fy, cx, cy。xyz：特徴点の 3D 点（くぼみの判定に使う）
     */
    fun run(views: List<View>, bases: List<Pair<String, List<Pose>>>, intr: DoubleArray, box: FloatArray, size: Float, floorY: Float, threads: Int, log: StringBuilder = StringBuilder(), progress: (Int, Int) -> Unit = { _, _ -> }): Result? {
        if (views.size < 16) return null
        val pool = Executors.newFixedThreadPool(max(1, threads))
        try { return find(views, bases, intr, box, size.toDouble(), floorY.toDouble(), pool, log, progress) } finally { pool.shutdownNow() }
    }

    private fun find(views: List<View>, bases: List<Pair<String, List<Pose>>>, intr: DoubleArray, box: FloatArray, size: Double, floorY: Double, pool: java.util.concurrent.ExecutorService, log: StringBuilder, progress: (Int, Int) -> Unit): Result? {
        val u = size / 140; val n = views.size; val t0 = System.nanoTime(); fun sec() = "%.1f s".format(java.util.Locale.US, (System.nanoTime() - t0) / 1e9)
        fun cams(ps: List<Pose>) = Array(n) { i -> Cam(DoubleArray(12) { k -> (if (k < 9) ps[i].r[k] else ps[i].t[k - 9]).toDouble() }, intr[0], intr[1], intr[2], intr[3]) }
        // 1/3 に縮めた輪郭で粗く探す
        val small = views.map { v -> val w = v.w / 3; val h = v.h / 3; val gx = ByteArray(w * h); val gy = ByteArray(w * h)
            for (y in 0 until h) for (x in 0 until w) { var b = -1; for (j in 0..2) for (i in 0..2) { val q = (y * 3 + j) * v.w + x * 3 + i; val m = v.gx[q] * v.gx[q] + v.gy[q] * v.gy[q]; if (m > b) { b = m; gx[y * w + x] = v.gx[q]; gy[y * w + x] = v.gy[q] } } }; View(w, h, gx, gy) }
        val top = box[1] + size / 2; val hc = DoubleArray(((top - floorY) / (4 * u)).toInt()) { floorY + (it + 0.5) * 4 * u }; val rc = DoubleArray(48) { (5 + it) * u }
        val hw = min(WIN, n); class Win(val q: Double, val x: Double, val z: Double, val s: Int, val b: Int)
        val g = 4 * u; val m = (size * 0.5 / g).toInt(); val wins = ArrayList<Win>()
        fun agree(w: Win): Double { val l = wins.filter { it.b == w.b }; return l.count { it.q > 0.35 && hypot(it.x - w.x, it.z - w.z) < 4.5 * u } / l.size.toDouble() }
        for ((bi, b) in bases.withIndex()) { if (wins.any { it.q > MIN_WINDOW && agree(it) > 0.7 }) break; val cs = cams(b.second).map { Cam(it.p, it.fx / 3, it.fy / 3, (it.cx + 0.5) / 3 - 0.5, (it.cy + 0.5) / 3 - 0.5) }; val starts = (0..n - hw step max(1, hw * 3 / 4)).toList()
            for ((si, s) in starts.withIndex()) { progress(bi * starts.size + si, bases.size * starts.size * 2)
                val r = pool.invokeAll((-m..m).map { i -> Callable { var w = Win(0.0, 0.0, 0.0, s, bi); for (j in -m..m) { val x = box[0] + i * g; val z = box[2] + j * g; val q = quality(limb(small.subList(s, s + hw), cs.subList(s, s + hw), doubleArrayOf(x, 0.0, z), UP, hc, rc, DoubleArray(hc.size), 1, G0, 1.2, hw * 0.6), 0.5); if (q > w.q) w = Win(q, x, z, s, bi) }; w } }).map { it.get() }.maxByOrNull { it.q }!!; wins += r } }
        log.append("軸の候補 " + wins.groupBy { it.b }.map { (b, l) -> bases[b].first + " " + l.joinToString(" ") { "%.2f(%.0f,%.0f)".format(java.util.Locale.US, it.q, it.x * 1000, it.z * 1000) } }.joinToString("\n  ") + " ${sec()}\n")
        val rs = DoubleArray((size * 0.32 / (0.35 * u)).toInt()) { 0.004 + it * 0.35 * u }; val hs = DoubleArray(((top - floorY + 24 * u) / (1.4 * u)).toInt()) { floorY - 24 * u + it * 1.4 * u }
        val h3 = DoubleArray(hs.size / 3) { hs[it * 3] }; val r2 = DoubleArray(rs.size / 2) { rs[it * 2] }
        // いちばん確かな区間から始める（別々の区間が同じ位置を指す姿勢を優先する＝置き直しが少ない）
        val best = wins.maxByOrNull { w -> w.q + 0.2 * agree(w) }!!
        // 7 割以上の区間が同じ軸を指すなら、その姿勢は全体で正しい：順に置き直さず、わずかな直しだけにする
        val trust = agree(best) > 0.7; val srot = if (trust) 0.1 else 0.6; val st = if (trust) 0.0015 else 0.02
        if (best.q < MIN_WINDOW) { log.append("回転体なし（区間の一致 %.2f）\n".format(java.util.Locale.US, best.q)); return null }
        val base = cams(bases[best.b].second); val c = Ctx(views, base.copyOf(), pool); val seed = (best.s until best.s + hw).toList(); var ax = Axis(doubleArrayOf(best.x, 0.0, best.z), UP, best.q)
        var pr = Profile(hs, DoubleArray(hs.size), DoubleArray(hs.size)); var on = BooleanArray(hs.size)
        fun shape(cam: Cam) = outline(cam, ax, pr, on, emptyList(), emptyList())
        for (it in 0..2) { ax = polish(c, seed, ax, h3, r2, if (it == 0) DoubleArray(h3.size) else DoubleArray(h3.size) { i -> slope(pr.r, hs)[i * 3] }, if (it == 0) 3 * u else u); pr = profile(c, seed, ax, hs, rs); on = BooleanArray(hs.size) { i -> pr.q[i] > 0.35 }
            if (on.count { it } < 10 * 1) return null.also { log.append("側面なし\n") }
            if (it < 2) c.par(seed.size) { i -> fit(views[seed[i]], c.cams[seed[i]], ::shape, false, min(0.4, srot), min(0.01, st)) }.forEachIndexed { i, r -> c.cams[seed[i]] = r.first } }
        log.append("始まり ${bases[best.b].first} ${best.s}〜${if (trust) "（全体で一致）" else ""} 軸 (%.0f, %.0f) 傾き %.1f° 一致 %.2f ${sec()}\n".format(java.util.Locale.US, ax.o[0] * 1000, ax.o[2] * 1000, Math.toDegrees(acos(ax.d[1])), ax.q))
        // 前後の写真へ順に広げる。前の写真で直した分だけ動かした所から始める（ARCore の短い間の動きは正しい）
        val sc = DoubleArray(n) { if (it in seed) 1.0 else 0.0 }
        fun carry(k: Int, l: Int): Cam { val a = base[l].p; val b = c.cams[l].p; val q = base[k].p; val o = DoubleArray(12); val r = DoubleArray(9) { i -> var s = 0.0; for (j in 0..2) s += b[i / 3 * 3 + j] * a[i % 3 * 3 + j]; s }
            for (i in 0..2) { for (j in 0..2) for (e in 0..2) o[i * 3 + j] += r[i * 3 + e] * q[e * 3 + j]; o[9 + i] = b[9 + i]; for (e in 0..2) o[9 + i] += r[i * 3 + e] * (q[9 + e] - a[9 + e]) }; return c.cams[k].with(o) }
        fun walk(ks: IntProgression, dir: Int) { for (k in ks) { val from = linkedSetOf(k - dir); var l = k - dir; while (l in 0 until n && sc[l] < 0.35) l -= dir; if (l in 0 until n) from += l
            val r = from.map { fit(views[k], carry(k, it), ::shape, true, 0.6, 0.03) }.maxByOrNull { it.second }!!; c.cams[k] = r.first; sc[k] = r.second } }
        if (trust) c.par(n) { k -> fit(views[k], c.cams[k], ::shape, false, srot, st) }.forEachIndexed { k, r -> c.cams[k] = r.first; sc[k] = r.second }
        else pool.invokeAll(listOf(Callable { walk(seed.last() + 1 until n, 1) }, Callable { walk(seed.first() - 1 downTo 0, -1) })).forEach { it.get() }
        var good = (0 until n).filter { sc[it] > MIN_VIEW }
        for (sweep in 0..1) { progress(3 + sweep, 6); if (good.size < n * 0.6) break
            ax = polish(c, good, ax, h3, r2, DoubleArray(h3.size) { i -> slope(pr.r, hs)[i * 3] }, u * 0.7); pr = profile(c, good, ax, hs, rs); on = BooleanArray(hs.size) { i -> pr.q[i] > 0.3 }
            c.par(n) { k -> fit(views[k], c.cams[k], ::shape, !trust && sc[k] < MIN_VIEW, srot, st) }.forEachIndexed { k, r -> c.cams[k] = r.first; sc[k] = r.second }; good = (0 until n).filter { sc[it] > MIN_VIEW } }
        val move = DoubleArray(n) { k -> sqrt((9..11).sumOf { (c.cams[k].p[it] - base[k].p[it]).let { d -> d * d } }) * 1000 }
        log.append("写真の置き直し 合った ${good.size}/$n 動いた距離 中央 %.1f 最大 %.1f mm 一致 中央 %.2f 最小 %.2f ${sec()}\n".format(java.util.Locale.US, move.sorted()[n / 2], move.max(), sc.sorted()[n / 2], sc.min()))
        if (good.size < n * 0.7 || sc.sorted()[n / 2] < MIN_MEDIAN) { log.append("合う写真が足りない\n"); return null }

        // 側面の筋：外側の壁（透明な容器）を優先して、確かな筋をつなぐ
        val vs = good.map { views[it] }; val cs = good.map { c.cams[it] }; inner = null; val solid = outer(c, vs, cs, ax, u, floorY, top, log) ?: return null
        // 箱の縦の角も、写真を動かせば「側面」に見えてしまう。回転体なら、底・縁・段の輪が一周の楕円として見えるはず
        val round = solid.h.indices.filter { it % 2 == 0 || it == solid.h.size - 1 }.let { l -> c.par(l.size) { k -> ring(vs, cs, solid.o, solid.d, solid.h[l[k]], solid.r[l[k]], 2.0) } }.max()
        log.append("輪の一致 %.2f\n".format(java.util.Locale.US, round)); if (round < MIN_RING) { log.append("輪が見えない（回転体ではない）\n"); return null }
        if (System.getProperty("s3d.latheonly") == "1") return Result((0 until n).map { pose(c.cams[it].p) }, listOf(solid), emptyList(), 0.0, mesh(listOf(solid), emptyList(), 0.0, 0.0, null), log.toString())
        val cup = cup(vs, cs, solid, u, log); val bed = if (cup > 0) bed(vs, cs, solid, cup, u, log) else 0.0; val see = inner
        see?.let { log.append("透ける壁の内側 $it\n") }
        // 残りの輪郭：本体の像を隠して、別の回転体と、それにつながる棒・取っ手を探す
        val parts = ArrayList<Solid>(); val bars = ArrayList<ScanForms.Bar>()
        hide(c, vs, cs, listOf(solid)); try {
            extra(c, vs, cs, solid, box, size, u, floorY, top, log)?.let { e -> hide(c, vs, cs, listOf(solid, e)); val b = link(c, vs, cs, solid, e, u, log); if (b != null) { parts += e; bars += b } }
            if (bars.isEmpty()) { hide(c, vs, cs, listOf(solid)); handle(c, vs, cs, solid, u, log)?.let { bars += it } }
        } finally { views.forEach { it.mask = null } }
        // 見いだした部品すべての輪郭で、写真をもう一度合わせる（取っ手・腕があると、軸のまわりの向きも決まる）
        if (bars.isNotEmpty()) { val p2 = Profile(solid.h, solid.r, solid.h); val a2 = Axis(solid.o, solid.d, 0.0); val on2 = BooleanArray(solid.h.size) { true }; val r2 = c.par(n) { k -> fit(views[k], c.cams[k], { cam -> outline(cam, a2, p2, on2, parts, bars) }, false, if (trust) 0.1 else 1.5, st) }
            log.append("部品すべてでの一致 中央 %.2f 向きの直し 最大 %.1f°\n".format(java.util.Locale.US, r2.map { it.second }.sorted()[n / 2], r2.indices.maxOf { k -> Math.toDegrees(acos(((0..8).sumOf { r2[k].first.p[it] * c.cams[k].p[it] } - 1).div(2).coerceIn(-1.0, 1.0))) })); r2.forEachIndexed { k, r -> if (r.second > 0.8 * sc[k]) c.cams[k] = r.first } }
        val all = listOf(solid) + parts; log.append(all.joinToString("\n") + "\n" + bars.joinToString("") { "$it\n" } + "回転体の仕上げ ${sec()}\n")
        return Result((0 until n).map { pose(c.cams[it].p) }, all, bars, cup, mesh(all, bars, cup, bed, see), log.toString(), see?.let { wall(solid, it) }).also { it.patches = patches }
    }

    /** 全部の写真での一致の図から、確かな筋（短い区間も）を拾い、いちばん外側をつないで側面にする */
    private fun outer(c: Ctx, vs: List<View>, cs: List<Cam>, a: Axis, u: Double, floorY: Double, top: Double, log: StringBuilder): Solid? {
        val hs = DoubleArray(((top - floorY + 16 * u) / (0.7 * u)).toInt()) { floorY - 16 * u + it * 0.7 * u }; val rs = DoubleArray(130) { 0.003 + it * 0.35 * u }
        val S = Array(hs.size) { DoubleArray(rs.size) }
        for (s in doubleArrayOf(-0.4, -0.15, 0.0, 0.15, 0.4)) { val q = spread(c, vs, cs, a.o, a.d, hs, rs, DoubleArray(hs.size) { s }, 2.0, 1.2); for (i in hs.indices) for (j in rs.indices) S[i][j] = max(S[i][j], q[i][j]) }
        System.getProperty("s3d.dumplathe")?.let { f -> java.io.File(f).printWriter().use { w -> for (r in S) w.println(r.joinToString(" ") { "%.3f".format(java.util.Locale.US, it) }) } }
        // 筋：半径の向きの山で、両わきより 15% 以上高い所を、高さの向きにつなぐ
        class Chain(val i: ArrayList<Int>, val j: ArrayList<Int>)
        val open = ArrayList<Chain>(); val done = ArrayList<Chain>()
        for (i in hs.indices) { val pk = (1 until rs.size - 1).filter { j -> val s = S[i][j]; s > MIN_RIDGE && s >= S[i][j - 1] && s > S[i][j + 1] && s > 1.15 * min(S[i][max(0, j - 7)], S[i][min(rs.size - 1, j + 7)]).let { e -> if (j < 7) S[i][min(rs.size - 1, j + 7)] else e } && s > 1.12 * S[i][min(rs.size - 1, j + 9)] }.toMutableList()
            for (o in open.toList()) { val p = pk.minByOrNull { abs(it - o.j.last()) }; if (p != null && abs(p - o.j.last()) <= 3) { o.i += i; o.j += p; pk.remove(p) } else if (i - o.i.last() > 3) { open.remove(o); done += o } }
            for (p in pk) open += Chain(arrayListOf(i), arrayListOf(p)) }
        done += open; fun q(k: Chain) = k.i.indices.sumOf { S[k.i[it]][k.j[it]] }
        val main = done.maxByOrNull { q(it) } ?: return null; val need = 0.42 * q(main) / main.i.size
        // 木目などで一様に高い所は筋とみなさない：高さごとの中央の値より 0.12 以上高いこと
        val long = done.filter { k -> k.i.last() - k.i[0] >= 7 && q(k) / k.i.size > need && k.i.indices.sumOf { S[k.i[it]][k.j[it]] - S[k.i[it]].sorted()[rs.size / 2] } / k.i.size > 0.12 }
        if (long.isEmpty()) return null
        val r = DoubleArray(hs.size) { -1.0 }; for (k in long) for (t in k.i.indices) r[k.i[t]] = max(r[k.i[t]], rs[k.j[t]])
        // 本体の筋から上下へ、すき間 14u まで続く範囲
        var i0 = main.i[0]; var i1 = main.i.last(); val gap = (14 / 0.7).toInt(); while (true) { val k = (max(0, i0 - gap) until i0).firstOrNull { r[it] > 0 } ?: break; i0 = k }; while (true) { val k = (min(hs.size - 1, i1 + gap) downTo i1 + 1).firstOrNull { r[it] > 0 } ?: break; i1 = k }
        // 筋は角の先まで少し伸びる。底と、いちばん太い筋の上の端は、輪がいちばんはっきり見える高さで切る
        fun edge(l: IntProgression) = l.filter { r[it] > 0 }.maxByOrNull { ring(vs, cs, a.o, a.d, hs[it], r[it], 2.0) }
        val w = (22 / 0.7).toInt(); val b = edge(i0..min(i1, i0 + w)) ?: i0; val wide = long.filter { it.i.last() in b..i1 && it.i.size > 12 }.maxByOrNull { k -> k.i.indices.maxOf { rs[k.j[it]] } } ?: main; val e = wide.i.last(); val t = edge(max(b + 5, e - w)..e) ?: e
        for (i in t + 1..e) r[i] = long.filter { it !== wide }.mapNotNull { k -> k.i.indexOf(i).let { if (it < 0) null else rs[k.j[it]] } }.maxOrNull()?.takeIf { it < 0.8 * r[t] } ?: -1.0
        // 上に載る細い部分（つまみ）は、縁の輪の外へ伸びた筋の切れ端でないこと：太さが縁の 6 割未満で、上の端にも輪が見える
        if (r[t] > 0) for (k in long) { if (k === wide || k.i[0] <= t || k.i.last() !in t + 1..i1) continue; val m = rs[k.j.max()]; val rg = k.i.indices.filter { it >= k.i.size / 2 }.maxOf { ring(vs, cs, a.o, a.d, hs[k.i[it]], rs[k.j[it]], 2.0) }
            System.getProperty("s3d.log")?.let { println("上の部分 r %.1f 輪 %.2f 縁の輪 %.2f".format(m * 1000, rg, ring(vs, cs, a.o, a.d, hs[t], r[t], 2.0))) }
            if (m > 0.6 * r[t] || rg < 0.25) for (i in k.i) if (i > t) r[i] = -1.0 }
        i1 = (b..i1).last { r[it] > 0 }
        // 外側の壁より 3u 以上内側に、長く続くはっきりした側面があれば、外側は透けている（二重の容器）
        inner = long.filter { k -> k.i.size > 25 / 0.7 && q(k) / k.i.size > 0.45 && k.i.indices.count { val o = r[k.i[it]]; o > 0 && rs[k.j[it]] < o - 3 * u } > 0.75 * k.i.size }.maxByOrNull { q(it) }?.let { k ->
            // 上の端は外側の壁に合流する所まで、下の端は輪が見える高さで切る
            val n = k.i.indices.filter { val o = r[k.i[it]]; k.i[it] >= b && o > 0 && rs[k.j[it]] < o - 1.5 * u }; if (n.size < 20) null else { val e0 = n.take((14 / 0.7).toInt()).maxByOrNull { ring(vs, cs, a.o, a.d, hs[k.i[it]], rs[k.j[it]], 2.0) }!!; val z = n.filter { it >= e0 }
                Solid(a.o, a.d, z.map { hs[k.i[it]] }.toDoubleArray(), smooth(z.map { rs[k.j[it]] }.toDoubleArray(), 3), q(k) / k.i.size) } }
        System.getProperty("s3d.log")?.let { for (k in long) println("筋 %.0f..%.0f mm r %.1f→%.1f 一致 %.2f".format(hs[k.i[0]] * 1000, hs[k.i.last()] * 1000, rs[k.j[0]] * 1000, rs[k.j.last()] * 1000, q(k) / k.i.size)) }
        val hh = ArrayList<Double>(); val rr = ArrayList<Double>(); var s = 0.0; var m = 0
        for (i in b..i1) if (r[i] > 0) { if (rr.isNotEmpty() && abs(rr.last() - r[i]) > 3.5 * u) { hh += hs[i] - 0.05 * u; rr += rr.last() }; hh += hs[i]; rr += r[i]; s += S[i][((r[i] - 0.003) / (0.35 * u)).roundToInt()]; m++ }
        if (m < 10) return null
        // 段（3.5u 以上の飛び）の間だけならす
        val out = DoubleArray(rr.size) { k -> var t = 0.0; var w = 0.0; for (d in -4..4) { val q = k + d; if (q !in rr.indices) continue; val lo = min(q, k); val hi = max(q, k); if ((lo until hi).any { abs(rr[it + 1] - rr[it]) > 2.5 * u }) continue; val e = 5.0 - abs(d); t += e * rr[q]; w += e }; t / w }
        val sol = Solid(a.o, a.d, hh.toDoubleArray(), out, s / m); log.append("筋 ${long.size} 底 %.0f 上 %.0f mm\n".format(java.util.Locale.US, hs[b] * 1000, hs[i1] * 1000)); return sol
    }

    /** 上が開いた器か：縁の内側（肉厚 1.5〜6 mm）にもう 1 つの輪があり、ふたの高さの所に模様・輪がない。戻り値は肉厚 [m]、器でなければ 0 */
    private fun cup(vs: List<View>, cs: List<Cam>, s: Solid, u: Double, log: StringBuilder): Double {
        val hi = cs.indices.filter { k -> val g = sub(cs[k].p.copyOfRange(9, 12), s.o); val h = dot(g, s.d) - s.h.last(); h / (len(g) + 1e-9) > 0.25 }; if (hi.size < 6) return 0.0
        val v = hi.map { vs[it] }; val c = hi.map { cs[it] }; val h = s.h.last(); val r = s.r.last(); val rim = (0..6).maxOf { ring(v, c, s.o, s.d, h, r + (it - 3) * 0.3 * u, 2.0) }
        // ふたの面にある輪（つまみ・段）：半径の 25〜80%
        val lid = (0..11).maxOf { ring(v, c, s.o, s.d, h, r * (0.25 + 0.05 * it), 2.0) }; val flat = (0..11).map { ring(v, c, s.o, s.d, h, r * (0.25 + 0.05 * it), 2.0) }.average()
        val cup = rim > 0.4 && lid < 0.45 * rim && r > 0.012; log.append("縁の輪 %.2f ふたの輪 %.2f（平均 %.2f） %s\n".format(java.util.Locale.US, rim, lid, flat, if (cup) "器" else "ふた")); return if (cup) min(0.0035, 0.1 * r) else 0.0
    }

    /** 器の内側の底の高さ：見下ろした写真で、内壁の輪がいちばんはっきり見える高さ。見えなければ肉厚の 1.5 倍とみなす */
    private fun bed(vs: List<View>, cs: List<Cam>, s: Solid, cup: Double, u: Double, log: StringBuilder): Double {
        val hi = cs.indices.filter { k -> val g = sub(cs[k].p.copyOfRange(9, 12), s.o); (dot(g, s.d) - s.h[0]) / (len(g) + 1e-9) > 0.7 }; val low = s.h[0] + 1.5 * cup; if (hi.size < 5) { log.append("内側の底：見下ろした写真が足りない\n"); return low }
        // 口を通して見える点だけ：カメラと点を結ぶ線が、縁の高さで口の内側を通る
        val top = s.h.last(); val mouth = s.r.last() - cup - 0.002; val open = { e: DoubleArray, p: DoubleArray -> val a = doubleArrayOf(e[9] - s.o[0], e[10] - s.o[1], e[11] - s.o[2]); val b = sub(p, s.o); val ha = dot(a, s.d); val hb = dot(b, s.d); val t = (top - hb) / (ha - hb); val x = DoubleArray(3) { b[it] + t * (a[it] - b[it]) - top * s.d[it] }; t in 0.0..1.0 && len(x) < mouth }
        val v = hi.map { vs[it] }; val c = hi.map { cs[it] }; val hh = s.h.last() - s.h[0]; val hs = DoubleArray(60) { s.h[0] + 0.001 + it * 0.6 * hh / 60 }; var b = 0.0; var bh = low; var br = 0.0; val all = ArrayList<Double>()
        for (h in hs) { var m = 0.0; for (j in 0..14) { val r = s.radius(h) - cup + (j - 11) * 0.0005; val q = ring(v, c, s.o, s.d, h, r, 0.7, 1, open); if (q > m) { m = q; if (q > b) { b = q; bh = h; br = r } } }; all += m }
        val med = all.sorted()[all.size / 2]; System.getProperty("s3d.log")?.let { println("底 " + all.joinToString(" ") { "%.2f".format(it) }) }; val ok = b > 0.2 && b > 1.35 * med; log.append("内側の底の輪 高さ %.0f mm（外の底から %.1f mm） 半径 %.1f 一致 %.2f 中央 %.2f %s\n".format(java.util.Locale.US, bh * 1000, (bh - s.h[0]) * 1000, br * 1000, b, med, if (ok) "実測" else "→ 肉厚から仮定")); return if (ok) bh else low }

    /** 透ける外壁の内側に見つかった側面（outer が決める） */
    private var inner: Solid? = null
    /** 透ける外壁：底から、内側の側面の上の端まで。両端は開いている */
    private fun wall(s: Solid, i: Solid): Mesh { val p = FloatList(); val f = IntList(); val hs = (listOf(s.h[0]) + s.h.filter { it > s.h[0] && it < i.h.last() }.filterIndexed { k, _ -> k % 4 == 0 } + listOf(i.h.last())); val m = SEG
        for (h in hs) for (a in 0 until m) { val g = 2 * PI * a / m; val r = s.radius(h); val x = DoubleArray(3) { s.o[it] + h * s.d[it] + r * (cos(g) * s.ex[it] + sin(g) * s.ey[it]) }; p.add(x[0].toFloat(), x[1].toFloat(), x[2].toFloat()) }
        for (k in 0 until hs.size - 1) for (j in 0 until m) { val a = k * m + j; val c = k * m + (j + 1) % m; f.add(a, a + m, c); f.add(c, a + m, c + m) }
        val pos = p.toArray(); val r = Mesh(pos, FloatArray(pos.size), IntArray(pos.size / 3) { 0xD9E6ED }, FloatArray(pos.size / 3) { 1f }, f.toArray()); ScanSimplify.vertexNormals(r); return r }

    /** 部品の像の内側（＋3 画素）を見ない所にする */
    private fun hide(c: Ctx, vs: List<View>, cs: List<Cam>, ss: List<Solid>) { c.par(vs.size) { k -> val v = vs[k]; val m = BooleanArray(v.w * v.h); val o = DoubleArray(3)
        for (s in ss) for (i in 0 until s.h.size - 1) { val p = ArrayList<DoubleArray>(); for (j in i..i + 1) for (a in 0 until 20) { val x = s.at(j, a * PI / 10); cs[k].proj(x[0], x[1], x[2], o); if (o[2] > 0.05) p += doubleArrayOf(o[0], o[1]) }; if (p.size == 40) fill(m, v.w, v.h, p, 3.0) }
        v.mask = m } }
    /** 点の凸包を、e 画素広げて塗る */
    private fun fill(m: BooleanArray, w: Int, h: Int, p: List<DoubleArray>, e: Double) { val y0 = p.minOf { it[1] } - e; val y1 = p.maxOf { it[1] } + e; val q = ScanFloorHull.of(p)
        for (y in max(0, y0.toInt())..min(h - 1, y1.toInt())) { var a = 1e9; var b = -1e9
            for (i in q.indices) { val s = q[i]; val t = q[(i + 1) % q.size]; for (d in doubleArrayOf(-e, 0.0, e)) { val yy = y + d; val lo = min(s[1], t[1]); val hi = max(s[1], t[1]); if (yy < lo || yy > hi) continue; val x = if (hi - lo < 1e-9) s[0] else s[0] + (t[0] - s[0]) * (yy - s[1]) / (t[1] - s[1]); a = min(a, x); b = max(b, x) } }
            for (x in max(0, (a - e).toInt())..min(w - 1, (b + e).toInt())) m[y * w + x] = true } }

    /** 本体から離れた、もう 1 つの回転体（つまみなど）。軸は本体と平行とみなす */
    private fun extra(c: Ctx, vs: List<View>, cs: List<Cam>, s: Solid, box: FloatArray, size: Double, u: Double, floorY: Double, top: Double, log: StringBuilder): Solid? {
        val rm = s.r.max(); val hs = DoubleArray(((top - floorY + 20 * u) / (1.4 * u)).toInt()) { floorY + it * 1.4 * u }; val rs = DoubleArray(34) { 0.004 + it * 0.5 * u }; val sl = DoubleArray(hs.size); val win = 14
        class Hit(val q: Double, val x: Double, val z: Double)
        val few = thin(vs.size, 30); val vf = few.map { vs[it] }; val cf = few.map { cs[it] }
        fun q(x: Double, z: Double, rad: Int): Double { val S = limb(if (rad > 1) vf else vs, if (rad > 1) cf else cs, doubleArrayOf(s.o[0] + x, 0.0, s.o[2] + z), s.d, hs, rs, sl, rad, G0, 0.9, (if (rad > 1) vf.size else vs.size) * 0.5); val m = DoubleArray(hs.size) { S[it].max() }; var b = 0.0; for (i in 0..hs.size - win) b = max(b, (i until i + win).sumOf { m[it] } / win); return b }
        val g = 2.5 * u; val m = (size * 0.75 / g).toInt(); val h = c.par(2 * m + 1) { i -> var b = Hit(0.0, 0.0, 0.0); for (j in -m..m) { val x = (i - m) * g; val z = (j) * g; if (hypot(x, z) < rm + 6 * u || hypot(x, z) > size * 0.75) continue; val e = q(x, z, 2); if (e > b.q) b = Hit(e, x, z) }; b }.maxByOrNull { it.q }!!
        var b = Hit(q(h.x, h.z, 1), h.x, h.z); var st = 1.5 * u; repeat(9) { val t = c.par(8) { k -> val a = k * PI / 4; Hit(q(b.x + st * cos(a), b.z + st * sin(a), 1), b.x + st * cos(a), b.z + st * sin(a)) }.maxByOrNull { it.q }!!; if (t.q > b.q + 1e-4) b = t else st /= 2 }
        log.append("別の回転体の候補 (%.0f, %.0f) 一致 %.2f\n".format(java.util.Locale.US, b.x * 1000, b.z * 1000, b.q)); if (b.q < MIN_EXTRA) return null
        val o = doubleArrayOf(s.o[0] + b.x, 0.0, s.o[2] + b.z); val h2 = DoubleArray(hs.size * 2) { floorY + it * 0.7 * u }; var sm = DoubleArray(h2.size); var r = DoubleArray(0); var e = DoubleArray(0)
        repeat(3) { val S = spread(c, vs, cs, o, s.d, h2, rs, sm, G0, 1.2); val j = path(S); r = smooth(DoubleArray(h2.size) { rs[j[it]] }, 2); e = DoubleArray(h2.size) { S[it][j[it]] }; sm = slope(r, h2) }
        // いちばん確かな、とぎれない区間
        var bi = 0; var bl = 0; var i = 0; while (i < e.size) { if (e[i] < 0.3) { i++; continue }; var k = i; while (k + 1 < e.size && (e[k + 1] >= 0.3 || k + 2 < e.size && e[k + 2] >= 0.3)) k++; if (k - i > bl) { bl = k - i; bi = i }; i = k + 1 }
        if (bl * 0.7 * u < 8 * u) return null
        return Solid(o, s.d, h2.copyOfRange(bi, bi + bl + 1), r.copyOfRange(bi, bi + bl + 1), (bi..bi + bl).map { e[it] }.average())
    }

    // ---------------------------------------------------------------- 棒

    /** 管（断面は a×b のだ円）の、カメラから見た両側の輪郭 */
    private fun rims(m: ScanForms.Bar, c: Cam): List<Pair<Array<DoubleArray>, Array<DoubleArray>>> { val n = m.path.size - 1; val e = Array(n + 1) { DoubleArray(3) }; val f = Array(n + 1) { DoubleArray(3) }
        for (i in 0..n) { val p = m.path[i]; val t = ScanSurf.unit(sub(m.path[min(i + 1, n)], m.path[max(i - 1, 0)])); val nb = ScanSurf.unit(m.n.let { q -> val k = dot(q, t); DoubleArray(3) { q[it] - k * t[it] } }); val na = ScanSurf.crossD(nb, t)
            val g = doubleArrayOf(p[0] - c.p[9], p[1] - c.p[10], p[2] - c.p[11]); val va = dot(g, na); val vb = dot(g, nb); val l = hypot(va, vb) + 1e-9; val wa = -vb / l; val wb = va / l; val d = sqrt(m.a * m.a * wa * wa + m.b * m.b * wb * wb) + 1e-9
            for (x in 0..2) { val q = (m.a * m.a * wa * na[x] + m.b * m.b * wb * nb[x]) / d; e[i][x] = p[x] + q; f[i][x] = p[x] - q } }
        return listOf(e to f) }
    private fun fitBar(vs: List<View>, cs: List<Cam>, m: ScanForms.Bar, rad: Int): Double { var a = 0.0; var b = 0.0; var n = 0; val p = DoubleArray(3); val q = DoubleArray(3); var fr = 0
        fun edge(v: View, c: Cam, x: DoubleArray, y: DoubleArray): Double { c.proj(x[0], x[1], x[2], p); c.proj(y[0], y[1], y[2], q); if (p[2] < 0.05 || q[2] < 0.05) return -1.0; val tx = q[0] - p[0]; val ty = q[1] - p[1]; val l = hypot(tx, ty); if (l < 0.5) return -1.0; return sample(v, (p[0] + q[0]) / 2, (p[1] + q[1]) / 2, -ty / l, tx / l, rad, G0, 0.6) }
        for (k in vs.indices) { val (e, f) = rims(m, cs[k])[0]; var got = 0; for (i in 1 until e.size) { val s = edge(vs[k], cs[k], e[i - 1], e[i]); val t = edge(vs[k], cs[k], f[i - 1], f[i]); if (s < 0 || t < 0) continue; a += s; b += t; n++; got++ }; if (got > e.size / 3) fr++ }
        if (fr < max(5, vs.size / 6)) return 0.0; a /= n; b /= n; return 0.5 * min(a, b) + 0.25 * (a + b) }
    private fun bez(p: Array<DoubleArray>, n: Int) = (0..n).map { i -> val t = i / n.toDouble(); val s = 1 - t; DoubleArray(3) { s * s * s * p[0][it] + 3 * s * s * t * p[1][it] + 3 * s * t * t * p[2][it] + t * t * t * p[3][it] } }
    /** 変数 v を、幅 rad を狭めながら 1 つずつ動かして合わせる */
    private fun climb(v0: DoubleArray, st0: DoubleArray, lo: DoubleArray, hi: DoubleArray, vs: List<View>, cs: List<Cam>, make: (DoubleArray, Int) -> ScanForms.Bar): Pair<DoubleArray, Double> { val v = v0.copyOf()
        for (rad in intArrayOf(9, 5, 3, 1)) { val st = DoubleArray(v.size) { st0[it] * (rad + 1) / 10.0 }; var s = fitBar(vs, cs, make(v, 12), rad)
            repeat(14) { var up = false; for (i in v.indices) for (g in doubleArrayOf(1.0, -1.0)) { val w = v[i]; v[i] = (w + g * st[i]).coerceIn(lo[i], hi[i]); val t = fitBar(vs, cs, make(v, 12), rad); if (t > s + 1e-6) { s = t; up = true } else v[i] = w }; if (!up) for (i in st.indices) st[i] *= 0.5 } }
        return v to fitBar(vs, cs, make(v, 20), 1) }
    /** 探すときに使う写真（向きが散らばるよう間引く） */
    private fun thin(n: Int, m: Int) = if (n <= m) (0 until n).toList() else (0 until m).map { it * (n - 1) / (m - 1) }

    /** 本体の上と、別の回転体をつなぐ棒（クランクの腕）：3 次の曲線、断面は横 b・縦 a */
    private fun link(c: Ctx, vs: List<View>, cs: List<Cam>, s: Solid, e: Solid, u: Double, log: StringBuilder): ScanForms.Bar? {
        val y = s.d; val dx = sub(e.o, s.o).let { q -> val k = dot(q, y); DoubleArray(3) { q[it] - k * y[it] } }; val l = len(dx); val x = DoubleArray(3) { dx[it] / l }; val z = ScanSurf.crossD(x, y); fun at(a: Double, h: Double, w: Double) = DoubleArray(3) { s.o[it] + a * x[it] + h * y[it] + w * z[it] }
        // v：始まりの高さ、終わりの高さ、制御点 2 つの（進み・高さ・横）、縦の半幅、横の半幅
        fun make(v: DoubleArray, n: Int) = ScanForms.Bar(bez(arrayOf(at(0.0, v[0], 0.0), at(v[2] * l, v[3], v[4]), at(v[5] * l, v[6], v[7]), at(l, v[1], 0.0)), n), z, v[8], v[9], 0.0)
        val h1 = s.h.last(); val e0 = e.h[0]; val e1 = e.h.last(); val it = thin(vs.size, 30); val v2 = it.map { vs[it] }; val c2 = it.map { cs[it] }; val ini = ArrayList<DoubleArray>()
        for (a in doubleArrayOf(h1 - 16 * u, h1 - 8 * u, h1)) for (b in doubleArrayOf(e0, (e0 + e1) / 2)) for (w in doubleArrayOf(-0.3, 0.0, 0.3)) for (w2 in doubleArrayOf(-0.3, 0.0, 0.3)) ini += doubleArrayOf(a, b, 0.35, a, w * l, 0.7, b, w2 * l, 0.0012, 0.006)
        val lo = doubleArrayOf(h1 - 40 * u, e0 - 10 * u, 0.05, h1 - 50 * u, -0.8 * l, 0.4, e0 - 30 * u, -0.8 * l, 0.0006, 0.002); val hi = doubleArrayOf(h1 + 10 * u, e1 + 4 * u, 0.6, max(h1, e1) + 30 * u, 0.8 * l, 0.98, max(h1, e1) + 30 * u, 0.8 * l, 0.008, 0.014); val st = doubleArrayOf(3 * u, 3 * u, 0.06, 4 * u, 4 * u, 0.06, 4 * u, 4 * u, 0.0006, 0.0015)
        val first = c.par(ini.size) { fitBar(v2, c2, make(ini[it], 12), 9) }; val top = ini.indices.sortedByDescending { first[it] }.take(6); val r = c.par(top.size) { climb(ini[top[it]], st, lo, hi, v2, c2, ::make) }.maxByOrNull { it.second }!!
        log.append("つなぐ棒 一致 %.2f 太さ %.1f×%.1f mm\n".format(java.util.Locale.US, r.second, r.first[8] * 2000, r.first[9] * 2000)); return if (r.second < MIN_BAR) null else make(r.first, 28).let { ScanForms.Bar(it.path, it.n, it.a, it.b, r.second) }
    }

    /** 本体から出て戻る取っ手：軸を含む面の中の 3 次の曲線 */
    private fun handle(c: Ctx, vs: List<View>, cs: List<Cam>, s: Solid, u: Double, log: StringBuilder): ScanForms.Bar? {
        val h0 = s.h[0]; val hh = s.h.last() - h0; val rm = s.r.max(); if (hh < 0.03) return null
        // v：面の向き、下と上の付け根の高さ（0〜1）、制御点 2 つ（張り出し・高さ 0〜1）、面の中の半幅、横の半幅
        fun make(v: DoubleArray, n: Int): ScanForms.Bar { val e = DoubleArray(3) { cos(v[0]) * s.ex[it] + sin(v[0]) * s.ey[it] }; fun p(h: Double, d: Double) = DoubleArray(3) { s.o[it] + (h0 + h * hh) * s.d[it] + (s.radius(h0 + h * hh) + d) * e[it] }
            return ScanForms.Bar(bez(arrayOf(p(v[1], -0.001), p(v[4], v[3]), p(v[6], v[5]), p(v[2], -0.001)), n), ScanSurf.crossD(s.d, e), v[7], v[8], 0.0) }
        val it = thin(vs.size, 30); val v2 = it.map { vs[it] }; val c2 = it.map { cs[it] }; val ini = ArrayList<DoubleArray>()
        for (f in 0 until 36) for (e in doubleArrayOf(0.6, 0.9, 1.3)) for (h in arrayOf(doubleArrayOf(0.15, 0.85), doubleArrayOf(0.35, 0.9), doubleArrayOf(0.1, 0.65), doubleArrayOf(0.25, 0.75))) ini += doubleArrayOf(f * PI / 18, h[0], h[1], e * rm, h[0], e * rm, h[1], 0.004, 0.005)
        val lo = doubleArrayOf(-99.0, -0.05, 0.4, 0.012, -0.4, 0.012, 0.3, 0.0015, 0.002); val hi = doubleArrayOf(99.0, 0.6, 1.0, 2.2 * rm, 0.8, 2.2 * rm, 1.5, 0.014, 0.014); val st = doubleArrayOf(0.08, 0.08, 0.08, 0.008, 0.12, 0.008, 0.12, 0.0015, 0.0015)
        val first = c.par(ini.size) { fitBar(v2, c2, make(ini[it], 12), 9) }; val top = ini.indices.sortedByDescending { first[it] }.take(8); val r = c.par(top.size) { climb(ini[top[it]], st, lo, hi, v2, c2, ::make) }.maxByOrNull { it.second }!!
        log.append("取っ手 一致 %.2f 向き %.0f° 太さ %.1f×%.1f mm\n".format(java.util.Locale.US, r.second, Math.toDegrees(r.first[0]), r.first[7] * 2000, r.first[8] * 2000)); return if (r.second < MIN_BAR || r.first[2] - r.first[1] < 0.25) null else make(r.first, 24).let { ScanForms.Bar(it.path, it.n, it.a, it.b, r.second) }
    }

    // ---------------------------------------------------------------- 面

    private fun mesh(ss0: List<Solid>, bars: List<ScanForms.Bar>, cup: Double, bed: Double, see: Solid?): Mesh {
        // 二重の容器では、本体は外壁が透ける所より上だけにし、内側の側面を別の部品として足す（外壁は wall）
        val ss = if (see == null) ss0 else { val s = ss0[0]; val t = see.h.last(); val k = s.h.indices.filter { s.h[it] > t }; listOf(Solid(s.o, s.d, doubleArrayOf(t) + k.map { s.h[it] }, doubleArrayOf(s.radius(t)) + k.map { s.r[it] }, s.score)) + ss0.drop(1) + see }
        val out = ArrayList<ScanBake.Patch>(); val sup = ArrayList<List<List<DoubleArray>>>(); fun tube(rows: List<List<DoubleArray>>) { sup += rows }
        for ((k, s) in ss.withIndex()) { val seg = if (k == 0 || s === see) SEG else SEG / 2; val step = s.r.max() * 0.12
            val pr = ease(s.h, s.r).let { l -> l.flatMapIndexed { i, a -> if (i == l.size - 1) listOf(a) else { val b = l[i + 1]; val m = max(1, (hypot(b[0] - a[0], b[1] - a[1]) / step).roundToInt()); (0 until m).map { t -> doubleArrayOf(a[0] + (b[0] - a[0]) * t / m, a[1] + (b[1] - a[1]) * t / m) } } } }
            val rows = ArrayList(pr); val t = s.h.last(); val rt = rows.last()[1]
            // 平らなふた・底も、中心までの輪で（三角形の扇にしない）
            fun disc(h: Double, r: Double) = listOf(0.8, 0.6, 0.4, 0.2, 0.002).map { doubleArrayOf(h, r * it) }
            if (k == 0 && cup > 0) { // 縁は半円に丸め、内側の底の隅も丸める
                val c = cup / 2; while (rows.size > 2 && rows.last()[0] > t - c) rows.removeAt(rows.size - 1); for (i in 0..6) { val g = PI * i / 6; rows += doubleArrayOf(t - c + c * sin(g), rt - c + c * cos(g)) }
                fun wall(h: Double): Double { val i = pr.indexOfLast { it[0] <= h }.coerceIn(0, pr.size - 2); val f = (h - pr[i][0]) / (pr[i + 1][0] - pr[i][0] + 1e-12); return pr[i][1] + (pr[i + 1][1] - pr[i][1]) * f - cup }
                val fr = 0.12 * rt; val m = max(3, ((t - c - bed - fr) / step).roundToInt()); for (i in 1..m) { val h = t - c + (bed + fr - t + c) * i / m; rows += doubleArrayOf(h, wall(h)) }
                val rb = wall(bed + fr); for (i in 1..5) { val g = PI / 2 * i / 5; rows += doubleArrayOf(bed + fr - fr * sin(g), rb - fr + fr * cos(g)) }; rows += disc(bed, rb - fr) } else rows += disc(t, rt)
            rows.addAll(0, disc(rows[0][0], rows[0][1]).asReversed())
            tube(rows.map { q -> (0 until seg).map { a -> val g = 2 * PI * a / seg; DoubleArray(3) { s.o[it] + q[0] * s.d[it] + q[1] * (cos(g) * s.ex[it] + sin(g) * s.ey[it]) } } }) }
        for (b in bars) { val m = 20; val rows = b.path.indices.map { i -> val t = ScanSurf.unit(sub(b.path[min(i + 1, b.path.size - 1)], b.path[max(i - 1, 0)])); val nb = ScanSurf.unit(b.n.let { q -> val k = dot(q, t); DoubleArray(3) { q[it] - k * t[it] } }); val na = ScanSurf.crossD(nb, t)
            (0 until m).map { a -> val g = 2 * PI * a / m; DoubleArray(3) { b.path[i][it] + b.a * cos(g) * na[it] + b.b * sin(g) * nb[it] } } }
            fun cap(r: List<DoubleArray>, c: DoubleArray) = r.map { x -> DoubleArray(3) { c[it] + (x[it] - c[it]) * 0.01 } }
            tube(listOf(cap(rows[0], b.path[0])) + rows + listOf(cap(rows.last(), b.path.last()))) }
        // 外向きにそろえる（格子の列の向きを逆にする）
        for (r0 in sup) { var v = 0.0; val c = DoubleArray(3) { k -> r0.sumOf { r -> r.sumOf { it[k] } } / (r0.size * r0[0].size) }; for (i in 0 until r0.size - 1) for (j in r0[0].indices) { val a = sub(r0[i][j], c); val b = sub(r0[i + 1][j], c); val d = sub(r0[i][(j + 1) % r0[0].size], c); val e = sub(r0[i + 1][(j + 1) % r0[0].size], c); v += dot(a, ScanSurf.crossD(b, d)) + dot(d, ScanSurf.crossD(b, e)) }
            val r = if (v < 0) r0.map { it.asReversed() } else r0; out += ScanBake.Patch(r.size, r[0].size, DoubleArray(r.size * r[0].size * 3) { r[it / 3 / r[0].size][it / 3 % r[0].size][it % 3] }, true) }
        patches = out; val nv = out.sumOf { it.rows * it.cols }; val pos = FloatArray(nv * 3); val f = IntList(); var n = 0
        for (g in out) { for (i in g.p.indices) pos[n * 3 + i] = g.p[i].toFloat(); for (i in 0 until g.rows - 1) for (j in 0 until g.cols) { val a = n + i * g.cols + j; val c = n + i * g.cols + (j + 1) % g.cols; f.add(a, a + g.cols, c); f.add(c, a + g.cols, c + g.cols) }; n += g.rows * g.cols }
        val m = Mesh(pos, FloatArray(pos.size), IntArray(nv) { 0x808080 }, FloatArray(nv) { 1f }, f.toArray()); ScanSimplify.vertexNormals(m); return m
    }
    private var patches: List<ScanBake.Patch> = emptyList()
    /** 側面のでこぼこ（半画素ほどの読み取りの揺れ）を除く：直線・2 次・3 次の曲線のうち、0.7 mm 以内で合ういちばん単純なもの。どれも合わなければ折れ線 */
    private fun ease(h: DoubleArray, r: DoubleArray): List<DoubleArray> { val n = h.size; val c = (h[0] + h[n - 1]) / 2; val w = (h[n - 1] - h[0]) / 2
        for (deg in 1..3) { val m = deg + 1; val A = DoubleArray(m * m); val b = DoubleArray(m); fun x(i: Int): Double { return (h[i] - c) / w }; for (i in 0 until n) { val v = DoubleArray(m); v[0] = 1.0; for (k in 1 until m) v[k] = v[k - 1] * x(i); for (a in 0 until m) { b[a] += v[a] * r[i]; for (e in 0 until m) A[a * m + e] += v[a] * v[e] } }
            val s = solve(A, b, m) ?: continue; fun f(t: Double): Double { var o = 0.0; for (k in deg downTo 0) o = o * t + s[k]; return o }; val e = (0 until n).map { abs(f(x(it)) - r[it]) }.sorted(); if (e[(n * 0.95).toInt().coerceAtMost(n - 1)] < 0.0007) { val q = if (deg == 1) 1 else 12; return (0..q).map { doubleArrayOf(h[0] + (h[n - 1] - h[0]) * it / q, f(-1 + 2.0 * it / q)) } } }
        return simplify(h.indices.map { doubleArrayOf(h[it], r[it]) }, 0.0003) }
    private fun simplify(p: List<DoubleArray>, tol: Double): List<DoubleArray> { if (p.size < 3) return p; val a = p[0]; val b = p.last(); val l = hypot(b[0] - a[0], b[1] - a[1]) + 1e-12; var m = 0.0; var k = 0
        for (i in 1 until p.size - 1) { val e = abs((b[0] - a[0]) * (p[i][1] - a[1]) - (b[1] - a[1]) * (p[i][0] - a[0])) / l; if (e > m) { m = e; k = i } }
        return if (m < tol) listOf(a, b) else simplify(p.subList(0, k + 1), tol).dropLast(1) + simplify(p.subList(k, p.size), tol) }

    // ---------------------------------------------------------------- 撮影中の追従（ScanFollow）

    private fun cam(p: Pose, k: DoubleArray, m: DoubleArray? = null) = Cam(DoubleArray(12) { if (it < 9) p.r[it].toDouble() else p.t[it - 9] - (m?.get(it - 9) ?: 0.0) }, k[0], k[1], k[2], k[3])

    /** 続いた数枚の写真だけから、回転体を見いだす（姿勢は動かさない）。輪が見えなければ null */
    internal fun first(vs: List<View>, ps: List<Pose>, k: DoubleArray, box: FloatArray, size: Double, floorY: Double): Solid? {
        val u = size / 140; val cs = ps.map { cam(it, k) }; val top = box[1] + size / 2; val hc = DoubleArray(((top - floorY) / (4 * u)).toInt()) { floorY + (it + 0.5) * 4 * u }; val rc = DoubleArray(24) { (5 + 2 * it) * u }; val z0 = DoubleArray(hc.size)
        var b = 0.0; var bx = 0.0; var bz = 0.0; val v3 = vs.filterIndexed { i, _ -> i % 2 == 0 }; val c3 = cs.filterIndexed { i, _ -> i % 2 == 0 }; val g = 5 * u; val m = (size * 0.45 / g).toInt()
        for (i in -m..m) for (j in -m..m) { val x = box[0] + i * g; val z = box[2] + j * g; val q = quality(limb(v3, c3, doubleArrayOf(x, 0.0, z), UP, hc, rc, z0, 2, G0, 1.2, 3.0), 0.5); if (q > b) { b = q; bx = x; bz = z } }
        val r2 = DoubleArray(60) { (4 + 0.8 * it) * u }; for (st in doubleArrayOf(2 * u, u, 0.5 * u)) repeat(2) { val x0 = bx; val y0 = bz; b = 0.0; for (i in -1..1) for (j in -1..1) { val q = quality(limb(vs, cs, doubleArrayOf(x0 + i * st, 0.0, y0 + j * st), UP, hc, r2, z0, 1, G0, 1.2, 5.0), 0.5); if (q > b) { b = q; bx = x0 + i * st; bz = y0 + j * st } } }
        if (b < MIN_WINDOW) return null
        val o = doubleArrayOf(bx, 0.0, bz); val hs = DoubleArray(((top - floorY + 10 * u) / (2 * u)).toInt()) { floorY - 10 * u + it * 2 * u }; var sl = DoubleArray(hs.size); var r = DoubleArray(0); var q = DoubleArray(0)
        repeat(3) { val S = limb(vs, cs, o, UP, hs, r2, sl, 1, G0, 1.5, 5.0); val j = path(S); r = smooth(DoubleArray(hs.size) { r2[j[it]] }, 1); q = DoubleArray(hs.size) { S[it][j[it]] }; sl = slope(r, hs) }
        // いちばん長く続く確かな区間
        var bi = 0; var bl = -1; var i = 0; while (i < q.size) { if (q[i] < 0.4) { i++; continue }; var e = i; while (e + 1 < q.size && q[e + 1] >= 0.4) e++; if (e - i > bl) { bl = e - i; bi = i }; i = e + 1 }
        if (bl < 8) return null
        val s = Solid(o, UP, hs.copyOfRange(bi, bi + bl + 1), r.copyOfRange(bi, bi + bl + 1), (bi..bi + bl).map { q[it] }.average())
        val rg = (max(0, bi - 3)..min(hs.size - 1, bi + bl + 3)).maxOf { h -> doubleArrayOf(-u, 0.0, u).maxOf { ring(vs, cs, o, UP, hs[h], r[h] + it, 2.0) } }
        System.getProperty("s3d.log")?.let { println("追従の候補 $s 輪 %.2f".format(rg)) }; // 物は箱の真ん中あたりにあり、箱より十分細いはず（水道の記録で、箱の隅の背景を選んだ）
        return if (rg < 0.5 || s.score < 0.64 || s.r.max() > 0.42 * size || hypot(bx - box[0], bz - box[2]) > 0.3 * size) null else s
    }

    /** 基準の側面 s を m だけ動かした所に、いまの写真の輪郭があるか（0〜1） */
    internal fun match(vs: List<View>, ps: List<Pose>, k: DoubleArray, s: Solid, m: DoubleArray, rad: Int = 1): Double { val a = Axis(s.o, s.d, 0.0); val p = Profile(s.h, s.r, s.h); val on = BooleanArray(s.h.size) { true }; var t = 0.0
        for (i in vs.indices) { val c = cam(ps[i], k, m); t += score(vs[i], lines(c, outline(c, a, p, on, emptyList(), emptyList())), 0.0, 0.0, rad) }; return t / vs.size }

    // ---------------------------------------------------------------- 小道具

    private fun pose(p: DoubleArray) = Pose(FloatArray(9) { p[it].toFloat() }, FloatArray(3) { p[9 + it].toFloat() })
    internal fun perp(d: DoubleArray) = ScanSurf.unit(ScanSurf.crossD(if (abs(d[0]) < 0.7) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 0.0, 1.0), d))
    private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun len(a: DoubleArray) = sqrt(dot(a, a))
    private fun rodrigues(x: Double, y: Double, z: Double): DoubleArray { val t = sqrt(x * x + y * y + z * z); if (t < 1e-12) return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0); val a = x / t; val b = y / t; val c = z / t; val s = sin(t); val k = cos(t); val v = 1 - k
        return doubleArrayOf(k + a * a * v, a * b * v - c * s, a * c * v + b * s, a * b * v + c * s, k + b * b * v, b * c * v - a * s, a * c * v - b * s, b * c * v + a * s, k + c * c * v) }
    /** 正定値の連立方程式（ガウスの消去） */
    private fun solve(a0: DoubleArray, b0: DoubleArray, n: Int): DoubleArray? { val a = a0.copyOf(); val b = b0.copyOf()
        for (i in 0 until n) { var p = i; for (r in i + 1 until n) if (abs(a[r * n + i]) > abs(a[p * n + i])) p = r; if (abs(a[p * n + i]) < 1e-12) return null; if (p != i) { for (k in 0 until n) { val t = a[i * n + k]; a[i * n + k] = a[p * n + k]; a[p * n + k] = t }; val t = b[i]; b[i] = b[p]; b[p] = t }
            for (r in i + 1 until n) { val f = a[r * n + i] / a[i * n + i]; for (k in i until n) a[r * n + k] -= f * a[i * n + k]; b[r] -= f * b[i] } }
        for (i in n - 1 downTo 0) { for (k in i + 1 until n) b[i] -= a[i * n + k] * b[k]; b[i] /= a[i * n + i] }; return b }

    private val UP = doubleArrayOf(0.0, 1.0, 0.0)
    const val WIDTH = 960           // 輪郭を見る画像の横幅
    private const val G0 = 4.0      // 輪郭とみなす勾配の強さ [階調/画素]
    private const val WIN = 10      // 始めの区間の写真の枚数
    const val MIN_WINDOW = 0.42; const val MIN_MEDIAN = 0.55; const val MIN_RING = 0.36; const val MIN_VIEW = 0.3; const val MIN_RIDGE = 0.26; const val MIN_EXTRA = 0.33; const val MIN_BAR = 0.33
    private const val SEG = 96
}

/**
 * v0.107.0：撮影中に、物が ARCore の世界の中でどれだけ動いたかを測る（模様のない机では 1 回の撮影で何 cm もずれる）。
 * 最近の写真の輪郭から回転体を見いだしたら、その側面を基準として覚え、以後は「基準の側面がどこにあれば、いまの輪郭に重なるか」を求める。
 * 回転体と確かめられない物では何もしない（moved は 0 のまま）。1 つのスレッドから呼ぶ
 */
class ScanFollow(private val box: FloatArray, private val size: Float, private val floorY: Float) {
    /** 物が動いた量 [m]。カメラの位置からこれを引くと、物に固定した座標になる */
    @Volatile var moved = FloatArray(3); private set
    var log = "回転体なし"; private set
    private val views = ArrayDeque<ScanLathe.View>(); private val poses = ArrayDeque<Pose>(); private var ref: ScanLathe.Solid? = null; private var base = 0.0; private var seenAt: DoubleArray? = null; private var tries = 0
    /** 直近の一致（基準を決めたときを 1 とする） */
    var last = 0.0; private set
    val locked get() = ref != null

    /** 輪郭 v と、ARCore の姿勢 p（moved を引く前） */
    fun add(v: ScanLathe.View, p: Pose, intr: DoubleArray): Boolean {
        views.addLast(v); poses.addLast(p); if (views.size > KEEP) { views.removeFirst(); poses.removeFirst() }; if (views.size < KEEP) return false
        val r = ref
        if (r == null) { if (++tries % 3 != 1) return false
            val s = ScanLathe.first(views.toList(), poses.toList(), intr, box, size.toDouble(), floorY.toDouble()) ?: run { seenAt = null; return false }
            // 続けて 2 回、同じ所に見つかったときだけ基準にする
            val l = seenAt; seenAt = s.o; if (l == null || kotlin.math.hypot(l[0] - s.o[0], l[2] - s.o[2]) > 0.05 * size) return false
            ref = s; base = ScanLathe.match(views.toList(), poses.toList(), intr, s, DoubleArray(3)); log = "基準 $s"; return false }
        val vs = views.toList().takeLast(USE); val ps = poses.toList().takeLast(USE); var c = DoubleArray(3) { moved[it].toDouble() }; var b = ScanLathe.match(vs, ps, intr, r, c)
        // 大きなずれは、幅を広げた照合で粗く探してから
        var wb = -1.0; var wc = c; for (i in -4..4) for (j in -3..3) for (k in -4..4) { val q = doubleArrayOf(moved[0] + i * 0.012, moved[1] + j * 0.012, moved[2] + k * 0.012); val s = ScanLathe.match(vs, ps, intr, r, q, 3) - 0.6 * kotlin.math.sqrt((0..2).sumOf { (q[it] - moved[it]) * (q[it] - moved[it]) }); if (s > wb) { wb = s; wc = q } }
        val wm = ScanLathe.match(vs, ps, intr, r, wc); if (wm > b) { b = wm; c = wc }
        for (st in doubleArrayOf(0.006, 0.003, 0.0015, 0.0008)) repeat(if (st > 0.005) 3 else 2) { val o = c; for (i in -2..2) for (j in -2..2) for (k in -2..2) { val q = doubleArrayOf(o[0] + i * st, o[1] + j * st, o[2] + k * st); val s = ScanLathe.match(vs, ps, intr, r, q); if (s > b + 1e-4) { b = s; c = q } } }
        val d = kotlin.math.sqrt((0..2).sumOf { (c[it] - moved[it]) * (c[it] - moved[it]) }); last = b / base; if (b < 0.7 * base || d < 0.0015 || kotlin.math.sqrt(c.sumOf { it * it }) > 0.8 * size) return false
        moved = FloatArray(3) { c[it].toFloat() }; return true
    }
    companion object { const val WIDTH = 480; const val KEEP = 10; const val USE = 3 }
}

/** 画素の点の凸包 */
internal object ScanFloorHull { fun of(p: List<DoubleArray>): List<DoubleArray> { val q = p.sortedWith(compareBy({ it[0] }, { it[1] })); val o = ArrayList<DoubleArray>()
    for (pass in 0..1) { val b = o.size; for (x in (if (pass == 0) q else q.asReversed())) { while (o.size >= b + 2 && (o[o.size - 1][0] - o[o.size - 2][0]) * (x[1] - o[o.size - 2][1]) - (o[o.size - 1][1] - o[o.size - 2][1]) * (x[0] - o[o.size - 2][0]) <= 0) o.removeAt(o.size - 1); o += x }; o.removeAt(o.size - 1) }; return o } }
