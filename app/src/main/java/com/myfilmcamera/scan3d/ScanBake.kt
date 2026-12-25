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
    /** soft：形が仮の値の面（ホーンの喉の奥など）。細かい模様は写真ごとに別の場所を指すので、平均の色だけを貼る */
    class Patch(val rows: Int, val cols: Int, val p: DoubleArray, val wrap: Boolean, val soft: Boolean = false) {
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
            val tex = FloatArray(nv); val mad = FloatArray(nv); val softs = arrayOfNulls<Soft>(imgs.size); val sw = max(2, imgs[0].w / 160); par(imgs.size) { softs[it] = Soft(imgs[it], sw) }; val gw = imgs[0].w / sw
            val med = FloatArray(nv * 4); par(nv) { o -> val sh = ArrayList<Float>(); val dv = ArrayList<Float>(); val lo = FloatArray(3); val l = ArrayList<FloatArray>(); val c = FloatArray(3)
                for ((k, im) in imgs.withIndex()) { im.pose.toCam(pos[o * 3], pos[o * 3 + 1], pos[o * 3 + 2], c); if (c[2] < 0.05f) continue; val x = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; val y = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset; if (x < 1 || y < 1 || x >= im.w - 2 || y >= im.h - 2) continue
                    val cs = cosine(im.pose, pos, nor, o); if (cs < MIN_COS || !seen(k, x, y, c[2], 0f, 0f)) continue; val s = sample(im, x, y); l += floatArrayOf(s[0], s[1], s[2], lum(s), cs); if (cs > 0.45f && inner(depth[k]!!, im.w, im.h, x.toInt(), y.toInt(), 2 * sw, c[2])) { val f = softs[k]!!; sh += f.sharp[min(im.h / sw - 1, y.toInt() / sw) * gw + min(gw - 1, x.toInt() / sw)]; f.at(x, y, lo); dv += lum(s) - lum(lo) } }
                // 細かい模様の強さの中央値：絵柄は多くの写真で強く、反射の筋は一部の写真だけで強い
                if (sh.size > 2) { sh.sort(); tex[o] = sh[sh.size / 2]; dv.sort(); val m = dv[dv.size / 2]; val e = dv.map { abs(it - m) }.sorted(); mad[o] = e[e.size / 2] }
                if (l.isNotEmpty()) { l.sortBy { it[3] }; val m = l[l.size * 3 / 5][3]; var w = 0f; for (s in l) { val e = exp(-((s[3] - m) / SIGMA).let { it * it }) * s[4] * s[4] + 1e-6f; w += e; for (k in 0..2) med[o * 4 + k] += e * s[k] }; for (k in 0..2) med[o * 4 + k] /= w; med[o * 4 + 3] = 1f } }
            for ((n, g) in ps.withIndex()) { spread(med, base[n], g.rows, g.nc); smooth(med, base[n], g); 
                // 印刷の模様はどの写真でも同じ所に同じ濃さで出る。金属の映り込みは写真ごとに変わる → ばらつき ÷ 強さ が大きい所は模様とみなさない
                val e = tex.copyOf(); repeat(4) { box(e, base[n], g); box(mad, base[n], g) }; widen(tex, base[n], g); for (o in base[n] until base[n] + g.rows * g.nc) { val q = mad[o] / (e[o] + 0.5f); tex[o] *= ((0.6f - q) / 0.2f).coerceIn(0f, 1f) } }
            // 2) 展開図の画素ごとに重ねる
            //    ぼかした色は多くの写真の重み付き平均（継ぎ目が出ない）、細かい模様は、正面・近い・鮮明な 1 枚から
            //    （重ねるとずれでぼやける）。多くの写真で模様のある所（TEX0 以上）にだけ足す
            val acc = FloatArray(size * used * 4); val best = FloatArray(size * used); val det = ByteArray(size * used * 3)
            var coarse = 0
            for (k in imgs.indices) { val im = (try { hi?.invoke(k) } catch (e: OutOfMemoryError) { System.gc(); coarse++; null }) ?: imgs[k]; val s = im.w.toFloat() / imgs[k].w; val soft = Soft(im, max(2, im.w / 160)); val dk = depth[k]!!; val lo = imgs[k]
                for ((n, g) in ps.withIndex()) { val (x0, y0, w, h) = sp[n].toList(); par(h) { r -> val vv = r / (h - 1.0) * g.v.last(); var i = 0; while (i < g.rows - 2 && g.v[i + 1] < vv) i++; val fv = ((vv - g.v[i]) / (g.v[i + 1] - g.v[i])).toFloat().coerceIn(0f, 1f); var j = 0; val X = FloatArray(3); val N = FloatArray(3); val c = FloatArray(3); val M = FloatArray(3); val L = FloatArray(3)
                    for (cx in 0 until w) { val uu = cx / (w - 1.0) * g.u.last(); while (j < g.nc - 2 && g.u[j + 1] < uu) j++; val fu = ((uu - g.u[j]) / (g.u[j + 1] - g.u[j])).toFloat().coerceIn(0f, 1f)
                        val a = base[n] + i * g.nc + j; val a1 = a + g.nc; val w0 = (1 - fu) * (1 - fv); val w1 = fu * (1 - fv); val w2 = (1 - fu) * fv; val w3 = fu * fv
                        for (e in 0..2) { X[e] = w0 * pos[a * 3 + e] + w1 * pos[a * 3 + 3 + e] + w2 * pos[a1 * 3 + e] + w3 * pos[a1 * 3 + 3 + e]; N[e] = w0 * nor[a * 3 + e] + w1 * nor[a * 3 + 3 + e] + w2 * nor[a1 * 3 + e] + w3 * nor[a1 * 3 + 3 + e]; M[e] = w0 * med[a * 4 + e] + w1 * med[a * 4 + 4 + e] + w2 * med[a1 * 4 + e] + w3 * med[a1 * 4 + 4 + e] }
                        val te = ((w0 * tex[a] + w1 * tex[a + 1] + w2 * tex[a1] + w3 * tex[a1 + 1] - TEX0) / TEX0).coerceIn(0f, 1f)
                        lo.pose.toCam(X[0], X[1], X[2], c); if (c[2] < 0.05f) continue; val x = lo.k.fx * c[0] / c[2] + lo.k.cx - lo.k.centerOffset; val y = lo.k.fy * c[1] / c[2] + lo.k.cy - lo.k.centerOffset; if (x < 1 || y < 1 || x >= lo.w - 2 || y >= lo.h - 2) continue
                        val dx = lo.pose.t[0] - X[0]; val dy = lo.pose.t[1] - X[1]; val dz = lo.pose.t[2] - X[2]; val dl = sqrt(dx * dx + dy * dy + dz * dz); val cs = (dx * N[0] + dy * N[1] + dz * N[2]) / dl / (sqrt(N[0] * N[0] + N[1] * N[1] + N[2] * N[2]) + 1e-9f); if (cs < MIN_COS) continue
                        // 見えるか：まわりの点でも確かめ、隠れる境目へ向けて重みを 0 へ下げる（内側に弧の段が出ないように）
                        val lim = c[2] - 0.004f - 0.004f * c[2]; val ix = (x + 0.5f).toInt(); val iy = (y + 0.5f).toInt(); if (d(dk, iy * lo.w + ix) < lim) continue; var vis = 0; for (e in 0 until 16) { val rr = if (e < 8) 4 else 8; val xx = (ix + DX[e % 8] * rr).coerceIn(0, lo.w - 1); val yy = (iy + DY[e % 8] * rr).coerceIn(0, lo.h - 1); if (d(dk, yy * lo.w + xx) >= lim) vis++ }; val vf = vis / 16f
                        val o = im.k.centerOffset; val sx = (x + o) * s - o; val sy = (y + o) * s - o; val sm = sample(im, sx, sy); if (te > 0f) { soft.at(sx, sy, L); for (e in 0..2) L[e] = sm[e] + te * (L[e] - sm[e]) } else sm.copyInto(L)   // 無地の所・輪郭のそばはぼかさない（背景の色が混ざるため）
                        // 重み：正面・近いほど大きい。画面の端では 0 へなめらかに下げる（写真の端が筋にならないように）
                        var q2 = (cs - MIN_COS) * z.toFloat() / dl * (0.2f + 0.8f * vf); val g0 = q2; q2 *= q2; q2 *= q2; val ed = min(1f, min(min(x, lo.w - 1 - x), min(y, lo.h - 1 - y)) / (0.06f * lo.w)); val dd = (abs(L[0] - M[0]) + abs(L[1] - M[1]) + abs(L[2] - M[2])) / 3
                        val wt = (q2 * q2 * q2 * ed * (0.02f + exp(-(dd / (2.2f * SIGMA)).let { it * it }))) + 1e-12f; val e0 = (y0 + r) * size + x0 + cx; val t = e0 * 4; acc[t] += wt * L[0]; acc[t + 1] += wt * L[1]; acc[t + 2] += wt * L[2]; acc[t + 3] += wt; val g1 = g0 * ed * exp(-(dd / (2.2f * SIGMA)).let { it * it }) * sqrt(1f + soft.sharpAt(sx, sy)); if (g1 > best[e0]) { best[e0] = g1; for (e in 0..2) det[e0 * 3 + e] = (sm[e] - L[e]).coerceIn(-127f, 60f).toInt().toByte() } } } } }
            // 3) まとめ。どの写真にも写らない所は頂点の色
            val atlas = IntArray(size * size) { 0x808080 }; var empty = 0; var tot = 0
            for ((n, g) in ps.withIndex()) { val (x0, y0, w, h) = sp[n].toList(); for (r in -PAD until h + PAD) for (cx in -PAD until w + PAD) { val rr = r.coerceIn(0, h - 1); val cc = cx.coerceIn(0, w - 1); val y = y0 + r; val x = x0 + cx; if (y < 0 || x < 0 || y >= size || x >= size) continue; val t = ((y0 + rr) * size + x0 + cc) * 4
                val col = if (acc[t + 3] > 1e-20f) FloatArray(3) { acc[t + it] / acc[t + 3] + (if (g.soft) 0 else det[t / 4 * 3 + it].toInt()) } else { if (r == rr && cx == cc) empty++; val i = nearest(g.v, rr / (h - 1.0) * g.v.last()); val j = nearest(g.u, cc / (w - 1.0) * g.u.last()); val o = (base[n] + i * g.nc + j) * 4; floatArrayOf(med[o], med[o + 1], med[o + 2]) }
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
    /** 色の基準を格子の上でならす（影の縁で、頂点ごとに明・暗どちらかに転んでぎざぎざになるのを防ぐ）。輪は左右をつなぐ */
    private fun smooth(m: FloatArray, b: Int, g: Patch) { val c = g.nc; repeat(10) { val o = m.copyOfRange(b * 4, (b + g.rows * c) * 4); for (i in 0 until g.rows) for (j in 0 until c) for (k in 0..2) { fun at(y: Int, x: Int): Float { val yy = y.coerceIn(0, g.rows - 1); val xx = if (g.wrap) (x + c - 1) % (c - 1) else x.coerceIn(0, c - 1); return o[(yy * c + xx) * 4 + k] }; m[(b + i * c + j) * 4 + k] = (4 * at(i, j) + at(i - 1, j) + at(i + 1, j) + at(i, j - 1) + at(i, j + 1)) / 8 } } }
    private fun box(m: FloatArray, b: Int, g: Patch) { val c = g.nc; val o = m.copyOfRange(b, b + g.rows * c); for (i in 0 until g.rows) for (j in 0 until c) { var sm = 0f; for (dy in -1..1) for (dx in -1..1) sm += o[(i + dy).coerceIn(0, g.rows - 1) * c + (if (g.wrap) (j + dx + c - 1) % (c - 1) else (j + dx).coerceIn(0, c - 1))]; m[b + i * c + j] = sm / 9 } }
    /** 絵柄の縁まで含むように、模様の強さをまわりの最大へ 2 回広げてから 1 回ならす */
    private fun widen(m: FloatArray, b: Int, g: Patch) { val c = g.nc; repeat(3) { t -> val o = m.copyOfRange(b, b + g.rows * c); for (i in 0 until g.rows) for (j in 0 until c) { var mx = 0f; var sm = 0f; for (dy in -1..1) for (dx in -1..1) { val x = if (g.wrap) (j + dx + c - 1) % (c - 1) else (j + dx).coerceIn(0, c - 1); val v = o[(i + dy).coerceIn(0, g.rows - 1) * c + x]; mx = max(mx, v); sm += v }; m[b + i * c + j] = if (t < 2) mx else sm / 9 } } }
    /** ぼかした写真：B×B 画素の平均（なめらかに読むので、実質 2B の幅） */
    private class Soft(private val im: ScanRefine.Img, val B: Int) { val w = im.w / B; val h = im.h / B; val a = FloatArray(w * h * 3).also { a -> for (y in 0 until h * B) for (x in 0 until w * B) { val c = im.rgb[y * im.w + x]; val o = (y / B * w + x / B) * 3; a[o] += ((c shr 16) and 255).toFloat(); a[o + 1] += ((c shr 8) and 255).toFloat(); a[o + 2] += (c and 255).toFloat() }; for (i in a.indices) a[i] /= (B * B).toFloat() }
        /** 細かい模様の強さ（ぼかした色との差の平均）。ぶれた・ピントの外れた写真では小さい */
        val sharp = FloatArray(w * h).also { e -> val r = FloatArray(3); for (y in 0 until h * B step 2) for (x in 0 until w * B step 2) { at(x.toFloat(), y.toFloat(), r); e[y / B * w + x / B] += abs(((im.rgb[y * im.w + x] shr 8) and 255) - r[1]) }; for (i in e.indices) e[i] /= (B * B / 4f) }
        fun sharpAt(x0: Float, y0: Float): Float { val x = ((x0 + 0.5f) / B - 0.5f).coerceIn(0f, w - 1.001f); val y = ((y0 + 0.5f) / B - 0.5f).coerceIn(0f, h - 1.001f); val i = x.toInt(); val j = y.toInt(); val u = x - i; val v = y - j; val o = j * w + i; return (sharp[o] * (1 - u) + sharp[o + 1] * u) * (1 - v) + (sharp[o + w] * (1 - u) + sharp[o + w + 1] * u) * v }
        fun at(x0: Float, y0: Float, r: FloatArray) { val x = ((x0 + 0.5f) / B - 0.5f).coerceIn(0f, w - 1.001f); val y = ((y0 + 0.5f) / B - 0.5f).coerceIn(0f, h - 1.001f); val i = x.toInt(); val j = y.toInt(); val u = x - i; val v = y - j; val o = (j * w + i) * 3; for (k in 0..2) r[k] = (a[o + k] * (1 - u) + a[o + 3 + k] * u) * (1 - v) + (a[o + w * 3 + k] * (1 - u) + a[o + w * 3 + 3 + k] * u) * v } }
    /** まわり r 画素も同じ物の上か（輪郭のそばは、背景との差を模様と取り違えるので使わない） */
    private fun inner(z: ShortArray, w: Int, h: Int, x: Int, y: Int, r: Int, zz: Float): Boolean { for (e in 0 until 8) { val a = x + DX[e] * r; val b = y + DY[e] * r; if (a < 0 || b < 0 || a >= w || b >= h || abs(d(z, b * w + a) - zz) > 0.03f) return false }; return true }
    private const val TEX0 = 3.5f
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
