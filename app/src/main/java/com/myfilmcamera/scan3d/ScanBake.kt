package com.myfilmcamera.scan3d

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.109.0：式で決まる部品（回転体・棒）の面へ、写真を画素ごとに重ねて貼る（Android に依存しない）。
 * 三角形ごとに 1 枚の写真を選ぶ ScanTexture では、光沢のある無地の面（マグカップ）で写真の替わり目が三角形の形に見えていた。
 * 部品は展開図（格子）を持つので、展開図の画素ごとに、見えている全部の写真を「正面・近いほど重く、明るさが多数派から外れるほど軽く」
 * なめらかな重みで平均する。写真の替わり目が無くなり、映り込みも薄まる
 */
object ScanBake {
    /** 格子の面：rows 行 × cols 列。wrap なら列は一周つながる（最後の列の次が最初の列） */
    class Patch(val rows: Int, val cols: Int, val p: DoubleArray, val wrap: Boolean) {
        val nc get() = if (wrap) cols + 1 else cols
        fun at(i: Int, j: Int, k: Int) = p[(i * cols + j % cols) * 3 + k]
        private fun d(a: Int, b: Int) = sqrt((0..2).sumOf { (p[a * 3 + it] - p[b * 3 + it]).let { q -> q * q } })
        /** 行・列の、端からの道のり（いちばん長い所） */
        val v = DoubleArray(rows).also { o -> for (i in 1 until rows) o[i] = o[i - 1] + max(1e-5, (0 until cols).maxOf { d((i - 1) * cols + it, i * cols + it) }) }
        val u = DoubleArray(nc).also { o -> for (j in 1 until nc) o[j] = o[j - 1] + max(1e-5, (0 until rows).maxOf { d(it * cols + j - 1, it * cols + j % cols) }) }
    }
    private val DX = intArrayOf(1, 1, 0, -1, -1, -1, 0, 1); private val DY = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)
    const val MIN_COS = 0.22f; const val SIGMA = 13f; private const val PAD = 3

    fun run(ps: List<Patch>, imgs: List<ScanRefine.Img>, hiScale: Float, hi: ((Int) -> ScanRefine.Img?)?, threads: Int): ScanTexture.Result {
        // 展開図の並べ方：1 m あたりの画素数を写真に合わせ、入らなければ下げる
        val c0 = FloatArray(3) { k -> (ps.sumOf { q -> (0 until q.rows * q.cols).sumOf { q.p[it * 3 + k] } } / ps.sumOf { it.rows * it.cols }).toFloat() }
        val z = imgs.map { im -> sqrt((0..2).sumOf { ((im.pose.t[it] - c0[it]) * (im.pose.t[it] - c0[it])).toDouble() }) }.sorted()[imgs.size / 3]
        var dens = imgs[0].k.fx * hiScale / z; var size = 1024; var place = pack(ps, dens, size)
        while (place == null) { if (size < 2048) size *= 2 else dens *= 0.93; place = pack(ps, dens, size) }
        val sp = place; val used = ps.indices.maxOf { sp[it][1] + sp[it][3] } + PAD
        // 格子の頂点（継ぎ目の列は重ねる）
        val nv = ps.sumOf { it.rows * it.nc }; val pos = FloatArray(nv * 3); val nor = FloatArray(nv * 3); val uv = FloatArray(nv * 2); val idx = IntArray(ps.sumOf { (it.rows - 1) * (it.nc - 1) } * 6); var b = 0; var q = 0; val base = IntArray(ps.size)
        for ((n, g) in ps.withIndex()) { base[n] = b; val (x0, y0, w, h) = sp[n].toList()
            for (i in 0 until g.rows) for (j in 0 until g.nc) { val o = b + i * g.nc + j; for (k in 0..2) pos[o * 3 + k] = g.at(i, j, k).toFloat(); uv[o * 2] = (x0 + g.u[j] / g.u.last() * (w - 1) + 0.5).toFloat() / size; uv[o * 2 + 1] = (y0 + g.v[i] / g.v.last() * (h - 1) + 0.5).toFloat() / size
                val a = normal(g, i, j); for (k in 0..2) nor[o * 3 + k] = a[k].toFloat() }
            for (i in 0 until g.rows - 1) for (j in 0 until g.nc - 1) { val a = b + i * g.nc + j; for (t in intArrayOf(a, a + g.nc, a + 1, a + 1, a + g.nc, a + g.nc + 1)) idx[q++] = t }; b += g.rows * g.nc }
        val pool = Executors.newFixedThreadPool(max(1, threads)); fun par(n: Int, f: (Int) -> Unit) = pool.invokeAll((0 until n).map { i -> Callable { f(i) } }).forEach { try { it.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }
        try {
            // 奥行きは 0.1 mm 刻みの 16 ビット（6.5 m まで）で持つ：90 枚で 67 → 34 MB
            val depth = arrayOfNulls<ShortArray>(imgs.size); par(imgs.size) { val z = zbuf(pos, idx, imgs[it]); depth[it] = ShortArray(z.size) { i -> min(65535f, z[i] * 1e4f).toInt().toShort() } }
            fun seen(k: Int, x: Float, y: Float, zz: Float, X: Float, Y: Float): Boolean { val im = imgs[k]; val i = (y + 0.5f).toInt() * im.w + (x + 0.5f).toInt(); return zz < d(depth[k]!!, i) + 0.004f + 0.004f * zz }
            // 1) 頂点ごとの、色の多数派（明るさの中央値とその近くの平均）
            val med = FloatArray(nv * 4); par(nv) { o -> val l = ArrayList<FloatArray>(); val c = FloatArray(3)
                for ((k, im) in imgs.withIndex()) { im.pose.toCam(pos[o * 3], pos[o * 3 + 1], pos[o * 3 + 2], c); if (c[2] < 0.05f) continue; val x = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; val y = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset; if (x < 1 || y < 1 || x >= im.w - 2 || y >= im.h - 2) continue
                    val cs = cosine(im.pose, pos, nor, o); if (cs < MIN_COS || !seen(k, x, y, c[2], 0f, 0f)) continue; val s = sample(im, x, y); l += floatArrayOf(s[0], s[1], s[2], lum(s), cs) }
                if (l.isNotEmpty()) { l.sortBy { it[3] }; val m = l[l.size * 2 / 5][3]; var w = 0f; for (s in l) { val e = exp(-((s[3] - m) / SIGMA).let { it * it }) * s[4] * s[4] + 1e-6f; w += e; for (k in 0..2) med[o * 4 + k] += e * s[k] }; for (k in 0..2) med[o * 4 + k] /= w; med[o * 4 + 3] = 1f } }
            for ((n, g) in ps.withIndex()) spread(med, base[n], g.rows, g.nc)
            // 2) 展開図の画素ごとに重ねる
            val acc = FloatArray(size * used * 4)
            var coarse = 0
            for (k in imgs.indices) { val im = (try { hi?.invoke(k) } catch (e: OutOfMemoryError) { System.gc(); coarse++; null }) ?: imgs[k]; val s = im.w.toFloat() / imgs[k].w; val dk = depth[k]!!; val lo = imgs[k]
                for ((n, g) in ps.withIndex()) { val (x0, y0, w, h) = sp[n].toList(); par(h) { r -> val vv = r / (h - 1.0) * g.v.last(); var i = 0; while (i < g.rows - 2 && g.v[i + 1] < vv) i++; val fv = ((vv - g.v[i]) / (g.v[i + 1] - g.v[i])).toFloat().coerceIn(0f, 1f); var j = 0; val X = FloatArray(3); val N = FloatArray(3); val c = FloatArray(3); val M = FloatArray(3)
                    for (cx in 0 until w) { val uu = cx / (w - 1.0) * g.u.last(); while (j < g.nc - 2 && g.u[j + 1] < uu) j++; val fu = ((uu - g.u[j]) / (g.u[j + 1] - g.u[j])).toFloat().coerceIn(0f, 1f)
                        val a = base[n] + i * g.nc + j; val a1 = a + g.nc; val w0 = (1 - fu) * (1 - fv); val w1 = fu * (1 - fv); val w2 = (1 - fu) * fv; val w3 = fu * fv
                        for (e in 0..2) { X[e] = w0 * pos[a * 3 + e] + w1 * pos[a * 3 + 3 + e] + w2 * pos[a1 * 3 + e] + w3 * pos[a1 * 3 + 3 + e]; N[e] = w0 * nor[a * 3 + e] + w1 * nor[a * 3 + 3 + e] + w2 * nor[a1 * 3 + e] + w3 * nor[a1 * 3 + 3 + e]; M[e] = w0 * med[a * 4 + e] + w1 * med[a * 4 + 4 + e] + w2 * med[a1 * 4 + e] + w3 * med[a1 * 4 + 4 + e] }
                        lo.pose.toCam(X[0], X[1], X[2], c); if (c[2] < 0.05f) continue; val x = lo.k.fx * c[0] / c[2] + lo.k.cx - lo.k.centerOffset; val y = lo.k.fy * c[1] / c[2] + lo.k.cy - lo.k.centerOffset; if (x < 1 || y < 1 || x >= lo.w - 2 || y >= lo.h - 2) continue
                        val dx = lo.pose.t[0] - X[0]; val dy = lo.pose.t[1] - X[1]; val dz = lo.pose.t[2] - X[2]; val dl = sqrt(dx * dx + dy * dy + dz * dz); val cs = (dx * N[0] + dy * N[1] + dz * N[2]) / dl / (sqrt(N[0] * N[0] + N[1] * N[1] + N[2] * N[2]) + 1e-9f); if (cs < MIN_COS) continue
                        // 見えるか：まわりの点でも確かめ、隠れる境目へ向けて重みを 0 へ下げる（内側に弧の段が出ないように）
                        val lim = c[2] - 0.004f - 0.004f * c[2]; val ix = (x + 0.5f).toInt(); val iy = (y + 0.5f).toInt(); if (d(dk, iy * lo.w + ix) < lim) continue; var vis = 0; for (e in 0 until 16) { val rr = if (e < 8) 4 else 8; val xx = (ix + DX[e % 8] * rr).coerceIn(0, lo.w - 1); val yy = (iy + DY[e % 8] * rr).coerceIn(0, lo.h - 1); if (d(dk, yy * lo.w + xx) >= lim) vis++ }; val vf = vis / 16f
                        val o = im.k.centerOffset; val sm = sample(im, (x + o) * s - o, (y + o) * s - o)
                        // 重み：正面・近いほど大きい。画面の端では 0 へなめらかに下げる（写真の端が筋にならないように）
                        var q2 = (cs - MIN_COS) * z.toFloat() / dl * (0.2f + 0.8f * vf); q2 *= q2; q2 *= q2; val ed = min(1f, min(min(x, lo.w - 1 - x), min(y, lo.h - 1 - y)) / (0.06f * lo.w)); val dd = (abs(sm[0] - M[0]) + abs(sm[1] - M[1]) + abs(sm[2] - M[2])) / 3
                        val wt = (q2 * q2 * q2 * ed * (0.02f + exp(-(dd / (2.2f * SIGMA)).let { it * it }))) + 1e-12f; val t = ((y0 + r) * size + x0 + cx) * 4; acc[t] += wt * sm[0]; acc[t + 1] += wt * sm[1]; acc[t + 2] += wt * sm[2]; acc[t + 3] += wt } } } }
            // 3) まとめ。どの写真にも写らない所は頂点の色
            val atlas = IntArray(size * size) { 0x808080 }; var empty = 0; var tot = 0
            for ((n, g) in ps.withIndex()) { val (x0, y0, w, h) = sp[n].toList(); for (r in -PAD until h + PAD) for (cx in -PAD until w + PAD) { val rr = r.coerceIn(0, h - 1); val cc = cx.coerceIn(0, w - 1); val y = y0 + r; val x = x0 + cx; if (y < 0 || x < 0 || y >= size || x >= size) continue; val t = ((y0 + rr) * size + x0 + cc) * 4
                val col = if (acc[t + 3] > 1e-20f) floatArrayOf(acc[t] / acc[t + 3], acc[t + 1] / acc[t + 3], acc[t + 2] / acc[t + 3]) else { if (r == rr && cx == cc) empty++; val i = nearest(g.v, rr / (h - 1.0) * g.v.last()); val j = nearest(g.u, cc / (w - 1.0) * g.u.last()); val o = (base[n] + i * g.nc + j) * 4; floatArrayOf(med[o], med[o + 1], med[o + 2]) }
                if (r == rr && cx == cc) tot++; atlas[y * size + x] = (0..2).fold(0) { a, e -> (a shl 8) or (col[e] + 0.5f).toInt().coerceIn(0, 255) } } }
            val col = IntArray(nv) { o -> (0..2).fold(0) { a, e -> (a shl 8) or (med[o * 4 + e] + 0.5f).toInt().coerceIn(0, 255) } }
            return ScanTexture.Result(pos, nor, uv, col, idx, atlas, size, "bake patches ${ps.size} tris ${idx.size / 3} atlas $size px/mm %.1f empty %.3f memory-coarse $coarse\n".format(java.util.Locale.US, dens / 1000, empty / tot.toFloat()))
        } finally { pool.shutdownNow() }
    }

    /** 棚に並べる。入らなければ null。戻り値は x, y, 幅, 高さ */
    private fun pack(ps: List<Patch>, dens: Double, size: Int): Array<IntArray>? { val o = Array(ps.size) { IntArray(4) }; var x = PAD; var y = PAD; var row = 0
        for (i in ps.indices.sortedByDescending { ps[it].v.last() }) { val w = max(4, ceil(ps[i].u.last() * dens).toInt()); val h = max(4, ceil(ps[i].v.last() * dens).toInt()); if (w + 2 * PAD > size) return null
            if (x + w + PAD > size) { x = PAD; y += row + 2 * PAD; row = 0 }; if (y + h + PAD > size) return null; o[i] = intArrayOf(x, y, w, h); x += w + 2 * PAD; row = max(row, h) }; return o }
    private fun nearest(a: DoubleArray, x: Double): Int { var i = 0; while (i < a.size - 1 && a[i + 1] < x) i++; return if (i < a.size - 1 && x - a[i] > a[i + 1] - x) i + 1 else i }
    private fun normal(g: Patch, i: Int, j: Int): DoubleArray { val n = DoubleArray(3)
        fun jj(x: Int) = if (g.wrap) (x + g.cols) % g.cols else x.coerceIn(0, g.cols - 1)
        // 端の行は 1 つ内側の差分で（つぶれた中心の行では隣の行の輪で決まる）
        for (r in listOf(i, i - 1, i + 1)) { if (r !in 0 until g.rows) continue; val a = max(0, r - 1); val b = min(g.rows - 1, r + 1); val du = DoubleArray(3) { g.at(r, jj(j + 1), it) - g.at(r, jj(j - 1), it) }; val dv = DoubleArray(3) { g.at(b, jj(j), it) - g.at(a, jj(j), it) }; val c = ScanSurf.crossD(dv, du); val l = sqrt(c[0] * c[0] + c[1] * c[1] + c[2] * c[2]); if (l > 1e-10) { for (k in 0..2) n[k] = c[k] / l; return n } }
        // 中心の点：いちばん近い、つぶれていない行の法線の平均
        val r = if (i == 0) 1 else g.rows - 2; for (q in 0 until g.cols) { val a = max(0, r - 1); val b = min(g.rows - 1, r + 1); val du = DoubleArray(3) { g.at(r, jj(q + 1), it) - g.at(r, jj(q - 1), it) }; val dv = DoubleArray(3) { g.at(b, q, it) - g.at(a, q, it) }; val c = ScanSurf.crossD(dv, du); for (k in 0..2) n[k] += c[k] }
        val l = sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]) + 1e-15; return DoubleArray(3) { n[it] / l } }
    /** 色の決まらない頂点を、格子の隣から埋める */
    private fun spread(m: FloatArray, b: Int, rows: Int, cols: Int) { repeat(rows + cols) { var left = 0; val add = ArrayList<Pair<Int, FloatArray>>(); for (i in 0 until rows) for (j in 0 until cols) { val o = (b + i * cols + j) * 4; if (m[o + 3] > 0f) continue; val s = FloatArray(3); var n = 0
        for ((a, c) in listOf(i - 1 to j, i + 1 to j, i to j - 1, i to j + 1)) { if (a !in 0 until rows || c !in 0 until cols) continue; val q = (b + a * cols + c) * 4; if (m[q + 3] > 0f) { n++; for (k in 0..2) s[k] += m[q + k] } }; if (n > 0) add += o to FloatArray(3) { s[it] / n } else left++ }
        for ((o, s) in add) { s.copyInto(m, o); m[o + 3] = 1f }; if (left == 0 || add.isEmpty()) return } }
    private fun cosine(p: Pose, x: FloatArray, n: FloatArray, o: Int): Float { val a = p.t[0] - x[o * 3]; val b = p.t[1] - x[o * 3 + 1]; val c = p.t[2] - x[o * 3 + 2]; return (a * n[o * 3] + b * n[o * 3 + 1] + c * n[o * 3 + 2]) / sqrt(a * a + b * b + c * c) }
    private fun d(a: ShortArray, i: Int) = (a[i].toInt() and 0xFFFF) * 1e-4f
    private fun lum(s: FloatArray) = 0.299f * s[0] + 0.587f * s[1] + 0.114f * s[2]
    private fun sample(im: ScanRefine.Img, x0: Float, y0: Float): FloatArray { val x = x0.coerceIn(0f, im.w - 1.001f); val y = y0.coerceIn(0f, im.h - 1.001f); val i = x.toInt(); val j = y.toInt(); val u = x - i; val v = y - j; val o = j * im.w + i; val r = FloatArray(3); val a = im.rgb[o]; val b = im.rgb[o + 1]; val c = im.rgb[o + im.w]; val d = im.rgb[o + im.w + 1]
        for (k in 0..2) { val s = 16 - 8 * k; r[k] = ((a shr s) and 255) * (1 - u) * (1 - v) + ((b shr s) and 255) * u * (1 - v) + ((c shr s) and 255) * (1 - u) * v + ((d shr s) and 255) * u * v }; return r }
    /** 部品の面の奥行きの絵（いちばん手前） */
    private fun zbuf(p: FloatArray, f: IntArray, im: ScanRefine.Img): FloatArray { val w = im.w; val h = im.h; val o = FloatArray(w * h) { 1e9f }; val n = p.size / 3; val x = FloatArray(n); val y = FloatArray(n); val z = FloatArray(n); val c = FloatArray(3)
        for (i in 0 until n) { im.pose.toCam(p[i * 3], p[i * 3 + 1], p[i * 3 + 2], c); z[i] = c[2]; if (c[2] > 0.05f) { x[i] = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; y[i] = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset } }
        for (t in 0 until f.size / 3) { val a = f[t * 3]; val b = f[t * 3 + 1]; val d = f[t * 3 + 2]; if (z[a] < 0.05f || z[b] < 0.05f || z[d] < 0.05f) continue; val den = (x[b] - x[a]) * (y[d] - y[a]) - (x[d] - x[a]) * (y[b] - y[a]); if (abs(den) < 1e-6f) continue
            val x0 = max(0, min(x[a], min(x[b], x[d])).toInt()); val x1 = min(w - 1, max(x[a], max(x[b], x[d])).toInt() + 1); val y0 = max(0, min(y[a], min(y[b], y[d])).toInt()); val y1 = min(h - 1, max(y[a], max(y[b], y[d])).toInt() + 1)
            for (yy in y0..y1) for (xx in x0..x1) { val u = ((xx - x[a]) * (y[d] - y[a]) - (x[d] - x[a]) * (yy - y[a])) / den; val v = ((x[b] - x[a]) * (yy - y[a]) - (xx - x[a]) * (y[b] - y[a])) / den; if (u < -0.01f || v < -0.01f || u + v > 1.01f) continue; val zz = z[a] + u * (z[b] - z[a]) + v * (z[d] - z[a]); val i = yy * w + xx; if (zz < o[i]) o[i] = zz } }
        return o }
}
