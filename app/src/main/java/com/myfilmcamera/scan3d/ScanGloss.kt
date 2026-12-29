package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * v0.126.0：面の色と、反射した光を分ける（Android に依存しない）。
 * 写真 v・点 p の明るさ（線形）は I = D(p) + F(θ) E(r)。r は視線を面で跳ね返した向き、E はまわりの光の地図（球面 K 方向、なめらか、全部の点で共有）、F は Fresnel。金属は I = T E(r)。
 * 面の色 D は点ごとに式から消去できるので、未知は E だけの小さな一次方程式になる。どの式が正しいかは「使っていない写真の明るさを当てられるか」で決める。
 * 使う所：円柱の候補が本当は角柱でないか（[section]）。平らな面のつや取りは効かなかったので v0.127.0 で外した（面の色と反射の分離は notes/reflect2 の core.py が全部の形・3 つの仮説を扱う）
 */
internal object ScanGloss {
    private const val K = 400; private const val FOLD = 4; private const val W0 = 180; private const val H0 = 90
    private val DIR = Array(K) { val y = 1 - 2 * (it + 0.5) / K; val a = Math.PI * (1 + sqrt(5.0)) * (it + 0.5); val s = sqrt(1 - y * y); doubleArrayOf(s * Math.cos(a), y, s * Math.sin(a)) }
    private fun nearest(d: DoubleArray, n: Int): IntArray { val c = DoubleArray(K) { d[0] * DIR[it][0] + d[1] * DIR[it][1] + d[2] * DIR[it][2] }; return IntArray(n) { var b = 0; for (i in 1 until K) if (c[i] > c[b]) b = i; c[b] = -2.0; b } }
    /** なめらかさ：まわり 6 方向の平均との差の 2 乗 */
    private val SMOOTH by lazy { val l = DoubleArray(K * K); for (i in 0 until K) { val e = nearest(DIR[i], 7).filter { it != i }.take(6); val r = HashMap<Int, Double>(); r[i] = 1.0; for (j in e) r[j] = -1.0 / 6; for ((a, x) in r) for ((b, y) in r) l[a * K + b] += x * y }; l }
    /** 向き → 近い 4 方向とその重み（緯度・経度の表で引く） */
    private val TAB by lazy { val id = ShortArray(W0 * H0 * 4); val w = FloatArray(W0 * H0 * 4)
        for (v in 0 until H0) for (u in 0 until W0) { val t = (v + 0.5) / H0 * Math.PI; val p = (u + 0.5) / W0 * 2 * Math.PI - Math.PI; val d = doubleArrayOf(Math.sin(t) * Math.cos(p), Math.cos(t), Math.sin(t) * Math.sin(p)); val n = nearest(d, 4); val o = (v * W0 + u) * 4; var s = 0.0
            val g = DoubleArray(4) { val c = DIR[n[it]]; exp(-(2 - 2 * (c[0] * d[0] + c[1] * d[1] + c[2] * d[2])) / 0.0081) + 1e-9 }; for (x in g) s += x; for (k in 0..3) { id[o + k] = n[k].toShort(); w[o + k] = (g[k] / s).toFloat() } }; id to w }
    private fun cell(x: Double, y: Double, z: Double): Int { val v = (Math.acos(y.coerceIn(-1.0, 1.0)) / Math.PI * H0).toInt().coerceIn(0, H0 - 1); val u = ((ScanSift.atan2f(z, x) + Math.PI) / (2 * Math.PI) * W0).toInt().coerceIn(0, W0 - 1); return (v * W0 + u) * 4 }
    private val LIN = FloatArray(256) { (it / 255.0).pow(2.2).toFloat() }
    private fun gam(x: Double) = 255 * max(0.0, x).pow(1 / 2.2)

    /** 正定値の H x = g（右辺 3 列）。H は壊す */
    private fun chol(H: DoubleArray, g: Array<DoubleArray>): Array<DoubleArray>? {
        for (j in 0 until K) { val rj = j * K; var d = H[rj + j]; for (k in 0 until j) d -= H[rj + k] * H[rj + k]; if (d <= 0) return null; d = sqrt(d); H[rj + j] = d
            for (i in j + 1 until K) { val ri = i * K; var s = H[ri + j]; for (k in 0 until j) s -= H[ri + k] * H[rj + k]; H[ri + j] = s / d } }
        return Array(3) { c -> val x = g[c].copyOf(); for (i in 0 until K) { var s = x[i]; for (k in 0 until i) s -= H[i * K + k] * x[k]; x[i] = s / H[i * K + i] }; for (i in K - 1 downTo 0) { var s = x[i]; for (k in i + 1 until K) s -= H[k * K + i] * x[k]; x[i] = s / H[i * K + i] }; x } }
    private fun solve(H: DoubleArray, g: Array<DoubleArray>): Array<DoubleArray>? { var tr = 0.0; for (i in 0 until K) tr += H[i * K + i]; tr = tr / K + 1e-12; val L = SMOOTH; val A = DoubleArray(K * K) { H[it] + 0.02 * tr * L[it] }; for (i in 0 until K) A[i * K + i] += 1e-4 * tr; return chol(A, g) }

    /** 標本：視点 o・視線 d（長さ 1）・明るさ I（線形 3 色）・写真の組 f（0〜FOLD−1） */
    class Rays(val o: DoubleArray, val d: DoubleArray, val I: FloatArray, val f: IntArray) { val n get() = f.size }

    /**
     * 円柱の候補 c の断面を、光り方で確かめる。視線を仮の断面（円・だ円・4・6・8 角。軸と太さは輪郭で決めたまま、角の向きだけ探す）に当て、跳ね返った向きの光だけで明るさを説明できるかを比べる。
     * 戻り値：（丸い形の最良の誤差, 角柱の最良の誤差, 角の数）。合成 5 本・実物 2 本、軸のずれ 0.5〜2 mm で 70/70 回正しく分かれた
     */
    fun section(c: ScanCylinder.Cyl, s: Rays): Triple<Double, Double, Int> {
        val ex = ScanSurf.unit(ScanSurf.crossD(c.d, if (abs(c.d[1]) < 0.9) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0))); val ey = ScanSurf.crossD(c.d, ex)
        fun dot(a: DoubleArray, i: Int, b: DoubleArray) = a[i * 3] * b[0] + a[i * 3 + 1] * b[1] + a[i * 3 + 2] * b[2]
        val oo = dot(c.o, 0, ex); val op = dot(c.o, 0, ey); val R = c.r
        val ax = DoubleArray(s.n) { dot(s.o, it, ex) - oo }; val ay = DoubleArray(s.n) { dot(s.o, it, ey) - op }; val bx = DoubleArray(s.n) { dot(s.d, it, ex) }; val by = DoubleArray(s.n) { dot(s.d, it, ey) }
        fun err(m: Int, a: Double): Double { val ca = Math.cos(a); val sa = Math.sin(a); val r = IntArray(s.n)
            val k = if (m == 1) 0.7 else 1.0; val rr = R * R / k; val ap = if (m < 2) 0.0 else R / sqrt(m * Math.sin(2 * Math.PI / m) / (2 * Math.PI)) * Math.cos(Math.PI / m)
            for (i in 0 until s.n) { val x = ca * ax[i] + sa * ay[i]; val y = -sa * ax[i] + ca * ay[i]; val u = ca * bx[i] + sa * by[i]; val v = -sa * bx[i] + ca * by[i]; var nx: Double; var ny: Double
                if (m < 2) { val y1 = y / k; val v1 = v / k; val A = u * u + v1 * v1; val B = x * u + y1 * v1; val t = (-B - sqrt(max(0.0, B * B - A * (x * x + y1 * y1 - rr)))) / A; nx = x + t * u; ny = (y + t * v) / (k * k); val l = sqrt(nx * nx + ny * ny); nx /= l; ny /= l }
                else { var en = -9e9; var ei = 0; var ex1 = 9e9; for (q in 0 until m) { val c1 = Math.cos(2 * Math.PI * q / m); val s1 = Math.sin(2 * Math.PI * q / m); val dn = u * c1 + v * s1; if (abs(dn) < 1e-9) continue; val t = (ap - x * c1 - y * s1) / dn; if (dn < 0) { if (t > en) { en = t; ei = q } } else ex1 = min(ex1, t) }
                    if (en > ex1) { val t = -(x * u + y * v) / (u * u + v * v); var b = -9e9; for (q in 0 until m) { val c1 = Math.cos(2 * Math.PI * q / m); val s1 = Math.sin(2 * Math.PI * q / m); if (u * c1 + v * s1 >= 0) continue; val p = (x + t * u) * c1 + (y + t * v) * s1; if (p > b) { b = p; ei = q } } }
                    nx = Math.cos(2 * Math.PI * ei / m); ny = Math.sin(2 * Math.PI * ei / m) }
                val wx = ca * nx - sa * ny; val wy = sa * nx + ca * ny; val e = 2 * (bx[i] * wx + by[i] * wy); r[i] = cell(s.d[i * 3] - e * (wx * ex[0] + wy * ey[0]), s.d[i * 3 + 1] - e * (wx * ex[1] + wy * ey[1]), s.d[i * 3 + 2] - e * (wx * ex[2] + wy * ey[2])) }
            return metal(s, r) }
        var round = 9e9; var flat = 9e9; var bm = 0
        for (m in intArrayOf(0, 1, 4, 6, 8)) { val per = if (m == 0) 0.0 else if (m == 1) Math.PI else 2 * Math.PI / m; var b = err(m, 0.0); var a = 0.0
            if (per > 0) { for (q in 1..7) { val e = err(m, per * q / 8); if (e < b) { b = e; a = per * q / 8 } }; for (h in doubleArrayOf(per / 16, per / 32)) { val a0 = a; for (g in intArrayOf(-1, 1)) { val e = err(m, a0 + g * h); if (e < b) { b = e; a = a0 + g * h } } } }
            if (m < 2) round = min(round, b) else if (b < flat) { flat = b; bm = m } }
        return Triple(round, flat, bm)
    }
    /** これより誤差が大きければ、金属だけの面ではない・別の物が写っているので判断しない [階調]（実物の手すり 9〜12、隠れた画素が混ざると 34） */
    private const val MAX_SECTION = 24.0
    /** 円柱の候補から、本当は角柱の物を除く。m：できた面（手前の物に隠れた画素を除くため） */
    fun check(cs: List<ScanCylinder.Cyl>, imgs: List<ScanRefine.Img>, m: Mesh, log: StringBuilder): List<ScanCylinder.Cyl> { if (cs.isEmpty()) return cs; val zb = arrayOfNulls<FloatArray>(imgs.size); java.util.stream.IntStream.range(0, imgs.size).parallel().forEach { zb[it] = ScanCap.zbuffer(m, imgs[it]) }
        val r = arrayOfNulls<Triple<Double, Double, Int>>(cs.size); java.util.stream.IntStream.range(0, cs.size).parallel().forEach { h -> r[h] = rays(cs[h], imgs.size, { imgs[it] }) { i, j, z -> zb[i]?.let { it[j] < z - 0.035f } ?: false }?.let { section(cs[h], it) } }
        return cs.filterIndexed { h, _ -> val s = r[h] ?: return@filterIndexed true; val bad = s.second < s.first - 1.5 && s.second < MAX_SECTION; log.append("円柱の光り方：丸い形 %.1f 角柱 %.1f（%d 角）%s\n".format(java.util.Locale.US, s.first, s.second, s.third, if (bad) " → 角柱なので除く" else "")); !bad } }

    /** I = E(r) を、写真を FOLD 組に分けて使っていない組で採点（階調 0〜255 の平均誤差） */
    private fun metal(s: Rays, r: IntArray): Double {
        val (id, tw) = TAB; val P = FloatArray(s.n * 3); val wt = DoubleArray(s.n) { val q = (s.I[it * 3] + s.I[it * 3 + 1] + s.I[it * 3 + 2]) / 3 + 0.08; 1 / (q * q) }; val w0 = wt.copyOf(); val z = DoubleArray(s.n)
        for (it in 0..1) { val H = Array(FOLD) { DoubleArray(K * K) }; val g = Array(FOLD) { Array(3) { DoubleArray(K) } }
            for (i in 0 until s.n) { val h = H[s.f[i]]; val gg = g[s.f[i]]; for (a in 0..3) { val ia = id[r[i] + a].toInt(); val wa = wt[i] * tw[r[i] + a]; for (b in 0..3) h[ia * K + id[r[i] + b]] += wa * tw[r[i] + b]; for (c in 0..2) gg[c][ia] += wa * s.I[i * 3 + c] } }
            for (f in 0 until FOLD) { val A = DoubleArray(K * K); val y = Array(3) { DoubleArray(K) }; for (q in 0 until FOLD) if (q != f) { for (i in A.indices) A[i] += H[q][i]; for (c in 0..2) for (i in 0 until K) y[c][i] += g[q][c][i] }
                val E = solve(A, y) ?: return 9e9; for (i in 0 until s.n) if (s.f[i] == f) for (c in 0..2) { var v = 0.0; for (a in 0..3) v += tw[r[i] + a] * E[c][id[r[i] + a].toInt()]; P[i * 3 + c] = v.toFloat() } }
            for (i in 0 until s.n) z[i] = (0..2).sumOf { abs(gam(P[i * 3 + it].toDouble()) - gam(s.I[i * 3 + it].toDouble())) } / 3
            if (it == 0) { val m = 3 * z.sorted()[s.n / 2] + 1; for (i in 0 until s.n) wt[i] = w0[i] / (1 + (z[i] / m) * (z[i] / m)) } }
        return z.sumOf { min(it, 60.0) } / s.n }

    /** 円柱 c の写る画素（長さ 14 × 幅 11 か所）を写真から拾う。load(i) は歪みを取った写真（明るさをそろえたもの） */
    fun rays(c: ScanCylinder.Cyl, n: Int, load: (Int) -> ScanRefine.Img?, /** 写真・画素の番号・奥行き → 手前の物に隠れているか */ hidden: (Int, Int, Float) -> Boolean = { _, _, _ -> false }): Rays? {
        val o = ArrayList<Double>(); val d = ArrayList<Double>(); val I = ArrayList<Float>(); val f = ArrayList<Int>(); val p = FloatArray(3); var used = 0
        for (i in 0 until n) { val im = load(i) ?: continue; val t = im.pose.t; val v = DoubleArray(3) { c.at((c.lo + c.hi) / 2)[it] - t[it] }; val x = ScanSurf.unit(ScanSurf.crossD(c.d, v)); val at = o.size; var k = 0
            for (a in 0 until 14) for (b in 0 until 11) { val q = c.at(c.lo + c.len * (0.1 + 0.8 * a / 13)); val h = c.r * 0.78 * (b / 5.0 - 1); val y = DoubleArray(3) { q[it] + h * x[it] }; im.pose.toCam(y[0].toFloat(), y[1].toFloat(), y[2].toFloat(), p); if (p[2] < 0.05f) continue
                val u = (im.k.fx * p[0] / p[2] + im.k.cx - im.k.centerOffset + 0.5f).toInt(); val w = (im.k.fy * p[1] / p[2] + im.k.cy - im.k.centerOffset + 0.5f).toInt(); if (u < 3 || w < 3 || u > im.w - 4 || w > im.h - 4 || hidden(i, w * im.w + u, p[2])) continue
                val e = ScanSurf.unit(DoubleArray(3) { y[it] - t[it] }); for (j in 0..2) { o += t[j].toDouble(); d += e[j] }; for (s in intArrayOf(16, 8, 0)) { var z = 0f; for (dy in -1..1) for (dx in -1..1) z += LIN[(im.rgb[(w + dy) * im.w + u + dx] shr s) and 255]; I += z / 9 }; f += used % FOLD; k++ }
            if (k >= 20) used++ else { while (o.size > at) { o.removeAt(o.size - 1); d.removeAt(d.size - 1); I.removeAt(I.size - 1) }; while (f.size * 3 > at) f.removeAt(f.size - 1) } }
        return if (used < 12) null else Rays(o.toDoubleArray(), d.toDoubleArray(), I.toFloatArray(), f.toIntArray()) }
}
