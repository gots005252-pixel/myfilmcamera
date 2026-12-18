package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * v0.80.0：高い解像度の写真で輪郭を合わせ直した交わり（Edge-snapped visual hull）。
 *
 * これまでの交わり（ScanSil.field）は 576〜720 幅の切り抜き（1 画素 ≒ 1 mm）で、写真ごとの符号つき距離の
 * 「一番小さい 1 枚を除いた 5 枚の平均」を値にしていた。面を真横から見る写真は少ないので、平均に内側の値が混ざり、
 * 面の中ほどが外へふくらむ（実機 233852：側面 +1〜2 mm、裏 +2 mm、天面は屋根形 +15 mm）。
 * ここでは
 *  1) 写真（1920 幅、静止画は 3840 幅）に今の形を描いて輪郭を取り、輪郭の法線に沿って ±R_PX の範囲で
 *     「内側は物の色・外側は背景の色」が一番よく分かれる位置（色の 3 次元ヒストグラムの対数尤度比の累積）を探し、
 *     明るさの勾配の山で 1 画素以下に合わせる。確かでない所（色が分かれない・写真の端・まわりと食い違う）は削らない。
 *  2) ボクセルごとに写真の符号つき距離（mm）の小さい 3 つ v1 ≤ v2 ≤ v3 を持ち、値 = max(v2, v3 − DELTA_MM)（v0.81.0、SKIP）。
 *     一番深く削る 1 枚は外し、残りの 1 枚だけが深く削る所は DELTA_MM までに抑える。
 * 手元（Python の試作、233852）：側面 符号つき中央値 +0.1〜+0.2 mm、|誤差| の p90 2.3〜3.0 mm。
 */
object ScanEdgeHull {
    const val R_PX = 18.0         // 1920 幅での探索の範囲
    const val DELTA_MM = 1.5f
    const val BAND_MM = 15f       // 今の場の 0 から ±BAND_MM のボクセルだけ作り直す
    const val SD_MAX_W = 1920     // 符号つき距離を作る画像の幅の上限
    @Volatile var lastLog = ""
    /**
     * v0.81.0：一番小さい 1 枚を外し、2・3 番目で max(v2, v3 − DELTA_MM)（-Ds3d.ehskip=0 で v0.80.0 の max(v1, v2 − DELTA_MM)）。
     * 側面は真横に近い写真が多く、その中の最小を取ると輪郭の誤差の内側の端を拾って細る（実機 201239：幅 132.9→135.1／実寸 136、
     * 側面の符号つき中央値 −1.1/−1.6→−0.2/−0.7 mm、p90 3.6/5.2→3.3/3.6、天面 p90 2.2→1.8）。201239 の 1 スキャンでの判断
     */
    val SKIP = System.getProperty("s3d.ehskip")?.toIntOrNull() ?: 1

    class Snap(val sd: FloatArray, val w: Int, val h: Int, val scale: Float, val conf: Float, val offMed: Float)

    // ------------------------------------------------------------ 描画・輪郭
    /** メッシュを写真に塗る（物＝1）。カメラの後ろに頂点があれば null */
    fun meshMask(m: Mesh, im: ScanRefine.Img): ByteArray? {
        val w = im.w; val h = im.h; val p = m.positions; val nv = m.vertexCount
        val uv = FloatArray(nv * 2); val c = FloatArray(3)
        for (v in 0 until nv) {
            im.pose.toCam(p[v * 3], p[v * 3 + 1], p[v * 3 + 2], c)
            if (c[2] < 0.05f) return null
            uv[v * 2] = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; uv[v * 2 + 1] = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset
        }
        val out = ByteArray(w * h); val idx = m.indices
        for (t in 0 until idx.size / 3) fillTri(out, w, h, uv, idx[t * 3], idx[t * 3 + 1], idx[t * 3 + 2])
        return out
    }

    private fun fillTri(out: ByteArray, w: Int, h: Int, uv: FloatArray, a: Int, b: Int, c: Int) {
        val ax = uv[a * 2]; val ay = uv[a * 2 + 1]; val bx = uv[b * 2]; val by = uv[b * 2 + 1]; val cx = uv[c * 2]; val cy = uv[c * 2 + 1]
        val x0 = max(0, floor(min(ax, min(bx, cx))).toInt()); val x1 = min(w - 1, floor(max(ax, max(bx, cx))).toInt() + 1)
        val y0 = max(0, floor(min(ay, min(by, cy))).toInt()); val y1 = min(h - 1, floor(max(ay, max(by, cy))).toInt() + 1)
        if (x0 > x1 || y0 > y1) return
        val area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
        if (abs(area) < 1e-9f) return
        for (y in y0..y1) {
            val py = y.toFloat()
            for (x in x0..x1) {
                val px = x.toFloat()
                val w0 = (bx - px) * (cy - py) - (by - py) * (cx - px)
                val w1 = (cx - px) * (ay - py) - (cy - py) * (ax - px)
                val w2 = (ax - px) * (by - py) - (ay - py) * (bx - px)
                if ((w0 >= 0 && w1 >= 0 && w2 >= 0) || (w0 <= 0 && w1 <= 0 && w2 <= 0)) out[y * w + x] = 1
            }
        }
    }

    /** 一番大きな塊（4 近傍）の外側の輪郭（Moore 近傍の追跡）。画素の座標（x, y の並び） */
    fun outerContour(m: ByteArray, w: Int, h: Int): IntArray? {
        // 一番大きな塊だけ残す
        val lab = IntArray(w * h); var best = 0; var bestN = 0; var next = 1; val q = IntArray(w * h)
        for (s in 0 until w * h) {
            if (m[s].toInt() == 0 || lab[s] != 0) continue
            var head = 0; var tail = 0; q[tail++] = s; lab[s] = next; var cnt = 0
            while (head < tail) {
                val j = q[head++]; cnt++; val x = j % w; val y = j / w
                if (x > 0 && m[j - 1].toInt() != 0 && lab[j - 1] == 0) { lab[j - 1] = next; q[tail++] = j - 1 }
                if (x < w - 1 && m[j + 1].toInt() != 0 && lab[j + 1] == 0) { lab[j + 1] = next; q[tail++] = j + 1 }
                if (y > 0 && m[j - w].toInt() != 0 && lab[j - w] == 0) { lab[j - w] = next; q[tail++] = j - w }
                if (y < h - 1 && m[j + w].toInt() != 0 && lab[j + w] == 0) { lab[j + w] = next; q[tail++] = j + w }
            }
            if (cnt > bestN) { bestN = cnt; best = next }
            next++
        }
        if (bestN < 50) return null
        fun on(x: Int, y: Int) = x in 0 until w && y in 0 until h && lab[y * w + x] == best
        // 始点：上から走査して最初の画素
        var sx = -1; var sy = -1
        loop@ for (y in 0 until h) for (x in 0 until w) if (lab[y * w + x] == best) { sx = x; sy = y; break@loop }
        val dx = intArrayOf(1, 1, 0, -1, -1, -1, 0, 1); val dy = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)
        val out = ArrayList<Int>(); var cx = sx; var cy = sy; var dir = 7
        val limit = 4 * (w + h) * 8
        var steps = 0
        do {
            out += cx; out += cy
            var found = false
            val start = (dir + 6) % 8
            for (k in 0 until 8) {
                val d = (start + k) % 8; val nx = cx + dx[d]; val ny = cy + dy[d]
                if (on(nx, ny)) { cx = nx; cy = ny; dir = d; found = true; break }
            }
            if (!found) break
            steps++
        } while (!(cx == sx && cy == sy) && steps < limit)
        return if (out.size >= 40) out.toIntArray() else null
    }

    // ------------------------------------------------------------ 合わせ直し
    private fun bil(a: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val xx = x.coerceIn(0f, w - 1.001f); val yy = y.coerceIn(0f, h - 1.001f)
        val x0 = xx.toInt(); val y0 = yy.toInt(); val fx = xx - x0; val fy = yy - y0; val i = y0 * w + x0
        return (a[i] * (1 - fx) + a[i + 1] * fx) * (1 - fy) + (a[i + w] * (1 - fx) + a[i + w + 1] * fx) * fy
    }

    /** 写真 im（高い解像度）と前の形の塗り prior から、合わせ直した輪郭の符号つき距離（+ が物の中、画素）を作る */
    fun snap(im: ScanRefine.Img, prior: ByteArray): Snap? {
        val w = im.w; val h = im.h; val sc = w / 1920f; val R = (R_PX * sc).toFloat()
        val cont = outerContour(prior, w, h) ?: return null
        val n = cont.size / 2
        // 輪郭をならして法線を出す
        val k = max(2, (7 * sc).roundToInt()); val ker = FloatArray(6 * k + 1) { val t = (it - 3 * k).toFloat() / k; exp(-0.5f * t * t) }; val ks = ker.sum()
        val sx = FloatArray(n); val sy = FloatArray(n)
        for (i in 0 until n) { var ax = 0f; var ay = 0f; for (j in ker.indices) { val q = ((i + j - 3 * k) % n + n) % n; ax += ker[j] * cont[q * 2]; ay += ker[j] * cont[q * 2 + 1] }; sx[i] = ax / ks; sy[i] = ay / ks }
        val nx = FloatArray(n); val ny = FloatArray(n)
        for (i in 0 until n) { val a = (i + 1) % n; val b = (i - 1 + n) % n; val tx = sx[a] - sx[b]; val ty = sy[a] - sy[b]; val l = sqrt(tx * tx + ty * ty) + 1e-9f; nx[i] = ty / l; ny[i] = -tx / l }
        var outVotes = 0
        for (i in 0 until n step max(1, n / 200)) { val px = (cont[i * 2] + 2 * nx[i]).roundToInt(); val py = (cont[i * 2 + 1] + 2 * ny[i]).roundToInt(); if (px in 0 until w && py in 0 until h && prior[py * w + px].toInt() != 0) outVotes++ else outVotes-- }
        if (outVotes > 0) for (i in 0 until n) { nx[i] = -nx[i]; ny[i] = -ny[i] }
        // 色の尤度比（32^3 の色の箱、物＝前の形の内側 7.5 px 以上、背景＝外側 7.5〜30 px）
        val sdp = ScanSil.signedDist(prior, w, h)
        val hf = FloatArray(32768); val hb = FloatArray(32768)
        val a1 = 7.5f * sc; val a2 = 30f * sc
        for (i in 0 until w * h) { val c = im.rgb[i]; val code = (((c shr 19) and 31) shl 10) or (((c shr 11) and 31) shl 5) or ((c shr 3) and 31)
            val d = sdp[i]; if (d > a1) hf[code]++ else if (d < -a1 && d > -a2) hb[code]++ }
        blur3(hf); blur3(hb)
        val sf = hf.sum() + 1; val sb = hb.sum() + 1
        val llrTab = FloatArray(32768) { (ln((hf[it] + 0.5f) / sf) - ln((hb[it] + 0.5f) / sb)).coerceIn(-4f, 4f) }
        val L = FloatArray(w * h); for (i in 0 until w * h) { val c = im.rgb[i]; L[i] = llrTab[(((c shr 19) and 31) shl 10) or (((c shr 11) and 31) shl 5) or ((c shr 3) and 31)] }
        // 明るさの勾配（ぼかしてから Sobel）
        val g0 = gaussBlur(im.gray, w, h, sc)
        val G = FloatArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) { val i = y * w + x
            val gx = (g0[i - w + 1] + 2 * g0[i + 1] + g0[i + w + 1]) - (g0[i - w - 1] + 2 * g0[i - 1] + g0[i + w - 1])
            val gy = (g0[i + w - 1] + 2 * g0[i + w] + g0[i + w + 1]) - (g0[i - w - 1] + 2 * g0[i - w] + g0[i - w + 1])
            G[i] = sqrt(gx * gx + gy * gy) / 8f }
        val S = (2 * R / 0.5f).roundToInt() + 1
        val off = FloatArray(S) { -R + 0.5f * it }
        val o = FloatArray(n); val conf = BooleanArray(n); val border = BooleanArray(n)
        val Lp = FloatArray(S); val Gp = FloatArray(S)
        val win = max(1, (4 * sc).roundToInt()); val wn = max(2, (13 * sc).roundToInt())
        for (i in 0 until n) {
            var bd = false
            for (s in 0 until S) { val x = cont[i * 2] + nx[i] * off[s]; val y = cont[i * 2 + 1] + ny[i] * off[s]
                if (x < 2 || y < 2 || x > w - 3 || y > h - 3) bd = true
                Lp[s] = bil(L, w, h, x, y); Gp[s] = bil(G, w, h, x, y) }
            border[i] = bd
            // 境目の位置 j：内側の和 − 外側の和 が最大
            var tot = 0f; for (s in 0 until S) tot += Lp[s]
            var cum = 0f; var bj = 0; var bv = -Float.MAX_VALUE
            for (s in 0 until S) { cum += Lp[s]; val v = cum - (tot - cum); if (v > bv) { bv = v; bj = s } }
            // 勾配の山へ（±win）
            var gj = bj; var gv = -1f
            for (s in max(0, bj - win)..min(S - 1, bj + win)) if (Gp[s] > gv) { gv = Gp[s]; gj = s }
            val y0 = Gp[max(0, gj - 1)]; val y1 = Gp[gj]; val y2 = Gp[min(S - 1, gj + 1)]
            val den = y0 - 2 * y1 + y2
            val sub = if (abs(den) > 1e-6f) (0.5f * (y0 - y2) / den).coerceIn(-0.5f, 0.5f) else 0f
            o[i] = off[gj] + sub * 0.5f
            var mi = 0f; var ci = 0; var mo = 0f; var co = 0
            for (s in max(0, bj - wn + 1)..bj) { mi += Lp[s]; ci++ }
            for (s in bj + 1..min(S - 1, bj + wn)) { mo += Lp[s]; co++ }
            mi /= max(1, ci); mo /= max(1, co)
            conf[i] = mi > 0.7f && mo < -0.7f && y1 > 6f && !bd && abs(o[i]) < R - 2
        }
        // まわりとの食い違い（輪郭に沿った中央値）
        val half = max(3, (7 * sc).roundToInt()); val tmp = FloatArray(2 * half + 1); val med = FloatArray(n)
        for (i in 0 until n) { for (j in -half..half) tmp[j + half] = o[((i + j) % n + n) % n]; tmp.sort(); med[i] = tmp[half] }
        var nc = 0; val confOff = ArrayList<Float>()
        for (i in 0 until n) { if (conf[i] && abs(o[i] - med[i]) >= 2.5f * sc) conf[i] = false; if (conf[i]) { nc++; confOff += o[i] } }
        // 合わせ直した多角形（確かでない所は R + 12 px 外：削らない）
        val ss = min(1f, SD_MAX_W.toFloat() / w); val Ws = (w * ss).roundToInt(); val Hs = (h * ss).roundToInt()
        val poly = FloatArray(n * 2)
        for (i in 0 until n) {
            val dd = when { border[i] -> R + 12 * sc; conf[i] -> o[i]; else -> R + 12 * sc }
            poly[i * 2] = ((cont[i * 2] + nx[i] * dd) + 0.5f) * ss - 0.5f; poly[i * 2 + 1] = ((cont[i * 2 + 1] + ny[i] * dd) + 0.5f) * ss - 0.5f
        }
        val m2 = fillPoly(poly, Ws, Hs)
        val sd = ScanSil.signedDist(m2, Ws, Hs)
        confOff.sort()
        return Snap(sd, Ws, Hs, ss, nc.toFloat() / n, if (confOff.isEmpty()) 0f else confOff[confOff.size / 2] / sc)
    }

    private fun blur3(hh: FloatArray) {
        // 32^3 の箱を 3 方向に [1 2 1]/4 で 1 回ならす
        val t = FloatArray(hh.size)
        for (ax in 0..2) {
            val st = when (ax) { 0 -> 1; 1 -> 32; else -> 1024 }
            for (i in hh.indices) { val c = (i / st) % 32; var s = 2 * hh[i]; var wsum = 2f
                if (c > 0) { s += hh[i - st]; wsum += 1 }; if (c < 31) { s += hh[i + st]; wsum += 1 }; t[i] = s / wsum * (4f / 4f) }
            System.arraycopy(t, 0, hh, 0, hh.size)
        }
    }

    fun gaussBlur(src: FloatArray, w: Int, h: Int, sigma: Float): FloatArray {
        val r = max(1, (3 * sigma).roundToInt()); val k = FloatArray(2 * r + 1) { val t = (it - r) / sigma; exp(-0.5f * t * t) }; val s = k.sum(); for (i in k.indices) k[i] /= s
        val a = FloatArray(w * h); val b = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) { var v = 0f; for (j in -r..r) v += k[j + r] * src[y * w + (x + j).coerceIn(0, w - 1)]; a[y * w + x] = v }
        for (y in 0 until h) for (x in 0 until w) { var v = 0f; for (j in -r..r) v += k[j + r] * a[(y + j).coerceIn(0, h - 1) * w + x]; b[y * w + x] = v }
        return b
    }

    /** 偶奇規則の多角形の塗り（画素の中心で判定） */
    fun fillPoly(p: FloatArray, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h); val n = p.size / 2; val xs = FloatArray(n)
        for (y in 0 until h) {
            val py = y + 0.5f - 0.5f; var c = 0
            for (i in 0 until n) { val j = (i + 1) % n; val y0 = p[i * 2 + 1]; val y1 = p[j * 2 + 1]
                if ((y0 <= py && y1 > py) || (y1 <= py && y0 > py)) { xs[c++] = p[i * 2] + (py - y0) / (y1 - y0) * (p[j * 2] - p[i * 2]) } }
            if (c < 2) continue
            java.util.Arrays.sort(xs, 0, c)
            var q = 0
            while (q + 1 < c) { val x0 = max(0, kotlin.math.ceil(xs[q] - 0.0f).toInt()); val x1 = min(w - 1, floor(xs[q + 1]).toInt()); for (x in x0..x1) out[y * w + x] = 1; q += 2 }
        }
        return out
    }

    /** 縦横半分（2×2 の平均）。内部パラメータも合わせる */
    fun half(im: ScanRefine.Img): ScanRefine.Img {
        val w2 = im.w / 2; val h2 = im.h / 2; val rgb = IntArray(w2 * h2); val g = FloatArray(w2 * h2)
        for (y in 0 until h2) for (x in 0 until w2) {
            var r = 0; var gg = 0; var b = 0; var gs = 0f
            for (dy in 0..1) for (dx in 0..1) { val i = (2 * y + dy) * im.w + 2 * x + dx; val c = im.rgb[i]; r += (c shr 16) and 255; gg += (c shr 8) and 255; b += c and 255; gs += im.gray[i] }
            rgb[y * w2 + x] = (0xff shl 24) or ((r / 4) shl 16) or ((gg / 4) shl 8) or (b / 4); g[y * w2 + x] = gs / 4
        }
        val k = im.k; val co = k.centerOffset
        val kk = Intrinsics(k.fx / 2, k.fy / 2, (k.cx - co + 0.5f) / 2 - 0.5f + co, (k.cy - co + 0.5f) / 2 - 0.5f + co, w2, h2, co)
        return ScanRefine.Img(w2, h2, g, rgb, kk, im.pose)
    }

    // ------------------------------------------------------------ 場の作り直し
    /**
     * prior：今の形のメッシュ、fl：今の場（mm、+ が中）、lo・n：場の格子、hi：写真 k の高い解像度の画像（歪みなし・姿勢つき）。
     * 戻り値：作り直した場（作れなければ null）
     */
    fun refine(prior: Mesh, fl: FloatArray, lo: IntArray, nn: IntArray, voxel: Float, floorY: Float, views: Int,
               hi: (Int) -> ScanRefine.Img?, threads: Int, progress: (Int, Int) -> Unit = { _, _ -> }): FloatArray? {
        val nx = nn[0]; val ny = nn[1]; val nz = nn[2]
        // 帯のボクセル
        val band = ArrayList<Int>()
        for (i in fl.indices) if (abs(fl[i]) < BAND_MM) band += i
        val B = band.size
        val v1 = FloatArray(B) { Float.MAX_VALUE }; val v2 = FloatArray(B) { Float.MAX_VALUE }; val v3 = FloatArray(B) { Float.MAX_VALUE }
        var used = 0; var confSum = 0f; val offs = ArrayList<Float>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(max(1, threads))
        try {
            for (k in 0 until views) {
                progress(k, views)
                val im = hi(k)?.let { if (it.w > 2 * SD_MAX_W - 100) half(it) else it } ?: continue
                val pm = meshMask(prior, im) ?: continue
                val sn = snap(im, pm) ?: continue
                used++; confSum += sn.conf; offs += sn.offMed
                val ss = sn.scale
                val chunk = (B + threads - 1) / threads
                (0 until threads).map { th -> pool.submit {
                    val c = FloatArray(3)
                    for (bi in th * chunk until min(B, (th + 1) * chunk)) {
                        val id = band[bi]; val x = id % nx; val y = (id / nx) % ny; val z = id / (nx * ny)
                        im.pose.toCam((x + lo[0]) * voxel, (y + lo[1]) * voxel, (z + lo[2]) * voxel, c)
                        if (c[2] <= 0.05f) continue
                        val u = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; val v = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset
                        val us = (u + 0.5f) * ss - 0.5f; val vs = (v + 0.5f) * ss - 0.5f
                        if (us < 0f || vs < 0f || us > sn.w - 1.001f || vs > sn.h - 1.001f) continue
                        val mm = bil(sn.sd, sn.w, sn.h, us, vs) / ss * c[2] / im.k.fx * 1000f
                        if (mm < v1[bi]) { v3[bi] = v2[bi]; v2[bi] = v1[bi]; v1[bi] = mm } else if (mm < v2[bi]) { v3[bi] = v2[bi]; v2[bi] = mm } else if (mm < v3[bi]) v3[bi] = mm
                    }
                } }.forEach { it.get() }
            }
        } finally { pool.shutdown() }
        if (used < ScanSil.MIN_FULL) { lastLog = "edge hull: views $used < ${ScanSil.MIN_FULL}, not used"; return null }
        val out = fl.copyOf()
        var changed = 0
        for (bi in 0 until B) {
            if (v2[bi] == Float.MAX_VALUE) continue
            val id = band[bi]; val y = (id / nx) % ny
            var r = if (SKIP == 0 || v3[bi] == Float.MAX_VALUE) max(v1[bi], v2[bi] - DELTA_MM) else max(v2[bi], v3[bi] - DELTA_MM)
            r = min(r, ((y + lo[1]) * voxel - floorY) * 1000f)
            out[id] = r; changed++
        }
        offs.sort()
        lastLog = "edge hull: views $used conf %.2f off med %.2f px band %d changed %d".format(confSum / max(1, used), if (offs.isEmpty()) 0f else offs[offs.size / 2], B, changed)
        return out
    }
}
