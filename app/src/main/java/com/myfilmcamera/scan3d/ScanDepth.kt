package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.125.0：面を作る画素の照合（写真 1 枚の画素ごとの奥行き）。これまでの基準では、物の上の画素の 4〜9 割を拾い漏らしていた。
 *  1) 距離：物の上の 1 画素の大きさがどの写真でも同じになるように、箱の写る所だけを元の写真から面積平均で縮める（[crop]）。近い写真は細かすぎ、遠い写真は粗すぎて模様が合わなかった
 *  2) 奥行きの範囲：その写真で見えている特徴点の範囲だけを、1 段 1 画素以下で探す。箱だけで決めると、カメラが箱に入ったとき 64 段のほとんどが手前に使われた
 *  3) 色：明るさと色 2 つ（赤−緑、黄−青）をまとめた正規化相関。明るさの差・倍率の違いは影響しない
 *  4) 明暗差：模様の下限を標準偏差 4 → 1（暗い所・淡い模様も使う。誤りは一致検査で落ちる）
 *  5) 窓は 5×5（7×7 は曲がった面・傾いた面で合わない）
 * 正しく測れた画素（面との差 3 mm・1 % 以内）：岩 9 → 84 %、水飲み場 38 → 64 %、リンゴ 73 → 87 %、スピーカー（暗い無地）12 → 16 %
 */
object ScanDepth {
    const val PX = 224            // 箱の一辺の画素
    const val R = 2; const val SIGMA = 1f; const val NCC = 0.5f; const val NEIGHBORS = 4
    const val MIN_PLANES = 48; const val MAX_PLANES = 192
    private const val PAD = 1.08f; private const val MIN_POINTS = 20

    /** 物の写らない写真の代わり */
    fun empty(p: Pose) = ScanImg(1, 1, FloatArray(1), IntArray(1), Intrinsics(1f, 1f, 0f, 0f, 1, 1), p)

    /** 箱（中心 c、辺 size）の写る所を、箱の一辺が px 画素になる大きさに縮めた写真（拡大はしない）。写っていなければ null */
    fun crop(im: ScanImg, c: FloatArray, size: Float, px: Int = PX): ScanImg? {
        val p = FloatArray(3); im.pose.toCam(c[0], c[1], c[2], p); if (p[2] < 0.05f) return null
        val s = min(1f, px / (size * im.k.fx / p[2])); val h = size / 2; val ox = im.k.cx - im.k.centerOffset + 0.5f; val oy = im.k.cy - im.k.centerOffset + 0.5f
        var u0 = 1e9f; var v0 = 1e9f; var u1 = -1e9f; var v1 = -1e9f
        for (m in 0..7) { im.pose.toCam(c[0] + (if (m and 1 == 0) -h else h), c[1] + (if (m and 2 == 0) -h else h), c[2] + (if (m and 4 == 0) -h else h), p)
            if (p[2] < 0.05f) { u0 = 0f; v0 = 0f; u1 = im.w.toFloat(); v1 = im.h.toFloat(); break }
            val u = im.k.fx * p[0] / p[2] + ox; val v = im.k.fy * p[1] / p[2] + oy; u0 = min(u0, u); u1 = max(u1, u); v0 = min(v0, v); v1 = max(v1, v) }
        val m = (R + 2) / s; u0 = max(0f, u0 - m); v0 = max(0f, v0 - m); u1 = min(im.w.toFloat(), u1 + m); v1 = min(im.h.toFloat(), v1 + m); val w = ((u1 - u0) * s).toInt(); val hh = ((v1 - v0) * s).toInt(); if (w < 24 || hh < 24) return null
        val rgb = IntArray(w * hh); val gray = FloatArray(w * hh); val f = 1 / s
        for (y in 0 until hh) { val ay = v0 + y * f; val by = min(ay + f, im.h.toFloat()); for (x in 0 until w) { val ax = u0 + x * f; val bx = min(ax + f, im.w.toFloat()); var r = 0f; var g = 0f; var b = 0f; var t = 0f
            var j = ay.toInt(); while (j < by) { val wy = min(by, j + 1f) - max(ay, j.toFloat()); var i = ax.toInt(); while (i < bx) { val a = wy * (min(bx, i + 1f) - max(ax, i.toFloat())); val v = im.rgb[j * im.w + i]; r += a * ((v shr 16) and 255); g += a * ((v shr 8) and 255); b += a * (v and 255); t += a; i++ }; j++ }
            if (t <= 0f) continue; r /= t; g /= t; b /= t; rgb[y * w + x] = ((r + 0.5f).toInt() shl 16) or ((g + 0.5f).toInt() shl 8) or (b + 0.5f).toInt(); gray[y * w + x] = 0.299f * r + 0.587f * g + 0.114f * b } }
        return ScanImg(w, hh, gray, rgb, Intrinsics(im.k.fx * s, im.k.fy * s, (ox - u0) * s, (oy - v0) * s, w, hh), im.pose)
    }

    /** 物の中心から見た向きが 4〜30° 離れ（12° に近い順）、距離の近い写真 */
    fun neighbors(cs: List<ScanImg>, c: FloatArray, n: Int = NEIGHBORS): List<IntArray> {
        val d = cs.map { q -> if (q.w <= 1) null else { val v = FloatArray(3) { q.pose.t[it] - c[it] }; val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); floatArrayOf(v[0] / l, v[1] / l, v[2] / l, l) } }
        return cs.indices.map { k -> val a = d[k] ?: return@map IntArray(0)
            cs.indices.filter { it != k && d[it] != null }.map { i -> val b = d[i]!!; Triple(i, Math.toDegrees(Math.acos((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).toDouble().coerceIn(-1.0, 1.0))), abs(ln(a[3] / b[3]))) }
                .filter { it.second > 4 && it.second < 30 }.sortedBy { abs(it.second - 12) + 12 * it.third }.take(n).map { it.first }.toIntArray() } }

    /** 探す奥行きの範囲：その写真で見えている箱の中の点（x, y, z の並び）から。少なければ箱から */
    fun range(im: ScanImg, pts: FloatArray?, c: FloatArray, size: Float): Pair<Float, Float> {
        val (zn, zf) = ScanStereo.depthRange(im, c, size); if (pts == null) return zn to zf; val z = FloatArray(pts.size / 3); var n = 0; val p = FloatArray(3)
        for (i in z.indices) { if ((0..2).any { abs(pts[i * 3 + it] - c[it]) > 0.55f * size }) continue; im.pose.toCam(pts[i * 3], pts[i * 3 + 1], pts[i * 3 + 2], p); if (p[2] > 0.05f) z[n++] = p[2] }
        if (n < MIN_POINTS) return zn to zf; java.util.Arrays.sort(z, 0, n); val a = max(zn, z[n / 50] / PAD); val b = min(zf, z[n - 1 - n / 50] * PAD); return if (b > a * 1.02f) a to b else zn to zf }

    /** 明るさ・赤−緑・黄−青 */
    private fun channels(im: ScanImg) = Array(3) { FloatArray(im.rgb.size) }.also { o -> for (i in im.rgb.indices) { val v = im.rgb[i]; val r = (v shr 16) and 255; val g = (v shr 8) and 255; val b = v and 255; o[0][i] = im.gray[i]; o[1][i] = (r - g).toFloat(); o[2][i] = (r + g) * 0.5f - b } }

    /** 横 5 画素・縦 5 画素の和（out は行 y の分だけ、x は R〜w−R−1）。tmp は長さ w */
    private fun sumRow(a: FloatArray, w: Int, y: Int, tmp: FloatArray, out: FloatArray, xa: Int = R, xb: Int = w - R) {
        val r0 = (y - 2) * w; val r1 = r0 + w; val r2 = r1 + w; val r3 = r2 + w; val r4 = r3 + w
        for (x in xa - R until xb + R) tmp[x] = a[r0 + x] + a[r1 + x] + a[r2 + x] + a[r3 + x] + a[r4 + x]
        for (x in xa until xb) out[x] = tmp[x - 2] + tmp[x - 1] + tmp[x] + tmp[x + 1] + tmp[x + 2] }

    var ZONES = System.getProperty("s3d.zone") != "0"; const val TILE = 24; private const val ZONE_POINTS = 6; private const val ZONE_PAD = 0.18f
    /** タイルごとの探す段：まわり 3×3 タイルの点の最小〜最大に、範囲全体の ZONE_PAD ずつ余裕をつける。点が少なければ全部の段 */
    private fun zones(im: ScanImg, pts: FloatArray, zn: Float, zf: Float, P: Int, tw: Int, th: Int, pa: IntArray, pb: IntArray) {
        val lo = FloatArray(tw * th) { 1e9f }; val hi = FloatArray(tw * th) { -1e9f }; val cn = IntArray(tw * th); val p = FloatArray(3)
        for (i in 0 until pts.size / 3) { im.pose.toCam(pts[i * 3], pts[i * 3 + 1], pts[i * 3 + 2], p); if (p[2] < zn || p[2] > zf) continue; val u = im.k.fx * p[0] / p[2] + im.k.cx; val v = im.k.fy * p[1] / p[2] + im.k.cy; if (u < 0 || v < 0 || u >= im.w || v >= im.h) continue
            val t = v.toInt() / TILE * tw + u.toInt() / TILE; val q = (1 / p[2] - 1 / zf) / (1 / zn - 1 / zf) * (P - 1); lo[t] = min(lo[t], q); hi[t] = max(hi[t], q); cn[t]++ }
        for (y in 0 until th) for (x in 0 until tw) { var a = 1e9f; var b = -1e9f; var c = 0; for (dy in -1..1) for (dx in -1..1) { val i = x + dx; val j = y + dy; if (i < 0 || j < 0 || i >= tw || j >= th) continue; val t = j * tw + i; a = min(a, lo[t]); b = max(b, hi[t]); c += cn[t] }
            if (c < ZONE_POINTS) continue; val m = ZONE_PAD * P; pa[y * tw + x] = max(0, (a - m).toInt()); pb[y * tw + x] = min(P - 1, (b + m + 1).toInt()) } }

    const val DOUBT = 0.8f; const val BETTER = 0.15f
    val BEHIND = System.getProperty("s3d.behind") != "0"
    /** 縦横半分（2×2 の平均）。物より奥の背景を探す用 */
    fun half(im: ScanImg): ScanImg { val w = im.w / 2; val h = im.h / 2; if (w < 12 || h < 12) return empty(im.pose); val rgb = IntArray(w * h); val gray = FloatArray(w * h); val k = im.k
        for (y in 0 until h) for (x in 0 until w) { var r = 2; var g = 2; var b = 2; for (e in 0..3) { val v = im.rgb[(2 * y + (e shr 1)) * im.w + 2 * x + (e and 1)]; r += (v shr 16) and 255; g += (v shr 8) and 255; b += v and 255 }; r = r shr 2; g = g shr 2; b = b shr 2; rgb[y * w + x] = (r shl 16) or (g shl 8) or b; gray[y * w + x] = 0.299f * r + 0.587f * g + 0.114f * b }
        return ScanImg(w, h, gray, rgb, Intrinsics(k.fx / 2, k.fy / 2, k.cx / 2, k.cy / 2, w, h), im.pose) }

    /**
     * v0.137.0：手前（物の範囲）で合わなかった画素を、縦横半分の写真で無限遠まで探す。背景の奥行きが分かると、そこまでの視線が通った所は空きと決まる
     * （張り出しの下・すき間の膜）。背景は細かさが要らないので、半分の写真なら手前の探索の 1〜2 割の時間で済む
     */
    fun behind(near: Pair<FloatArray, FloatArray>, w: Int, ref: ScanImg, nbs: List<ScanImg>, zf: Float): Pair<FloatArray, FloatArray> { if (ref.w <= 1 || nbs.size < 2) return near
        val (d, c) = near; val todo = BooleanArray(ref.w * ref.h); for (i in d.indices) if (c[i] < DOUBT) { val x = i % w / 2; val y = i / w / 2; if (x < ref.w && y < ref.h) todo[y * ref.w + x] = true }
        val (fd, fc) = sweep(ref, nbs, zf * 0.98f, 1000f, null, todo)
        // 手前でも合った画素は、奥のほうがはっきりよく合うときだけ替える（細かい模様は、違う奥行きでもたまたま合う）
        for (i in d.indices) { if (c[i] >= DOUBT) continue; val x = i % w / 2; val y = i / w / 2; if (x >= ref.w || y >= ref.h) continue; val j = y * ref.w + x; if (fd[j] != 0f && (c[i] < NCC || fc[j] > c[i] + BETTER)) { d[i] = fd[j]; c[i] = fc[j] } }
        return near }

    /** 画素ごとの奥行き [m]（0：決まらない、ScanStereo.FAR：探した範囲より奥）と、相関 */
    fun sweep(ref: ScanImg, nbs: List<ScanImg>, zn: Float, zf: Float, pts: FloatArray? = null, /** 探す画素（null は全部） */ only: BooleanArray? = null): Pair<FloatArray, FloatArray> {
        val w = ref.w; val h = ref.h; val n = w * h; val depth = FloatArray(n); val conf = FloatArray(n) { -1f }; if (nbs.size < 2 || w < 8 || h < 8) return depth to conf
        val A = 25f; val a = channels(ref); val nc = nbs.map { channels(it) }; val sumA = Array(3) { FloatArray(n) }; val varA = FloatArray(n) { -1f }; val tmp = FloatArray(w); val row = FloatArray(w)
        run { val sq = FloatArray(n) { a[0][it] * a[0][it] + a[1][it] * a[1][it] + a[2][it] * a[2][it] }
            for (y in R until h - R) { for (c in 0..2) { sumRow(a[c], w, y, tmp, row); System.arraycopy(row, R, sumA[c], y * w + R, w - 2 * R) }; sumRow(sq, w, y, tmp, row)
                for (x in R until w - R) { val i = y * w + x; val v = row[x] - (sumA[0][i] * sumA[0][i] + sumA[1][i] * sumA[1][i] + sumA[2][i] * sumA[2][i]) / A; if (v > A * SIGMA * SIGMA && (only == null || only[i])) varA[i] = v } } }
        val M = nbs.map { nb -> val P = ref.pose.r; val N = nb.pose.r; FloatArray(9) { val i = it / 3; val j = it % 3; N[i] * P[j] + N[3 + i] * P[3 + j] + N[6 + i] * P[6 + j] } to FloatArray(3) { i -> (0..2).sumOf { (N[it * 3 + i] * (ref.pose.t[it] - nb.pose.t[it])).toDouble() }.toFloat() } }
        var mv = 0f; for ((q, nb) in nbs.withIndex()) { val b = M[q].second; mv = max(mv, nb.k.fx * sqrt(b[0] * b[0] + b[1] * b[1]) * (1 / zn - 1 / zf)) }
        val P = (mv * 0.9f).toInt().coerceIn(MIN_PLANES, MAX_PLANES)   // 段の数：いちばん動く写真で 1 段 1 画素ほど（多くても MAX_PLANES）
        // v0.126.0：探す範囲をタイルごとに（照合の三角網と同じ考え）。見えている特徴点が近くに十分あるタイルは、その奥行きの前後だけを探す
        val tw = (w + TILE - 1) / TILE; val th = (h + TILE - 1) / TILE; val pa = IntArray(tw * th); val pb = IntArray(tw * th) { P - 1 }; if (pts != null && ZONES) zones(ref, pts, zn, zf, P, tw, th, pa, pb)
        // 調べる画素の無いタイル（無地・探し終えた所）は探さない
        val live = BooleanArray(tw * th); for (i in 0 until n) if (varA[i] >= 0f) live[i / w / TILE * tw + i % w / TILE] = true; for (t in live.indices) if (!live[t]) { pa[t] = 1; pb[t] = 0 }
        val rb = IntArray(h * 2); val sb = IntArray(h * 2)   // 行ごとの、比べる画素の範囲 [始, 終) と、そのために写す範囲
        val best = FloatArray(n) { -3f }; val bp = IntArray(n) { -1 }; val prev = FloatArray(n) { -2f }; val b0 = FloatArray(n); val b2 = FloatArray(n) { -2f }; val m1 = FloatArray(n); val m2 = FloatArray(n)
        val wr = Array(3) { FloatArray(n) }; val sq = FloatArray(n); val pr = FloatArray(n); val s0 = FloatArray(w); val s1 = FloatArray(w); val s2 = FloatArray(w); val sq5 = FloatArray(w); val pr5 = FloatArray(w); val a0 = a[0]; val a1 = a[1]; val a2 = a[2]; val w0 = wr[0]; val w1 = wr[1]; val w2 = wr[2]
        for (p in 0 until P) { val z = 1 / (1 / zf + (1 / zn - 1 / zf) * p / (P - 1)); java.util.Arrays.fill(m1, -2f); java.util.Arrays.fill(m2, -2f)
            for (y in 0 until h) { rb[y * 2] = w; rb[y * 2 + 1] = 0; if (y < R || y >= h - R) continue; val t = y / TILE * tw; for (i in 0 until tw) if (p >= pa[t + i] && p <= pb[t + i]) { rb[y * 2] = min(rb[y * 2], max(R, i * TILE)); rb[y * 2 + 1] = max(rb[y * 2 + 1], min(w - R, (i + 1) * TILE)) } }
            for (y in 0 until h) { var a3 = w; var b3 = 0; for (q in max(0, y - R)..min(h - 1, y + R)) if (rb[q * 2] < rb[q * 2 + 1]) { a3 = min(a3, rb[q * 2]); b3 = max(b3, rb[q * 2 + 1]) }; sb[y * 2] = if (b3 > 0) a3 - R else 0; sb[y * 2 + 1] = if (b3 > 0) b3 + R else 0 }
            for ((q, nb) in nbs.withIndex()) { val (m, b) = M[q]; val nw = nb.w; val nh = nb.h; val g0 = nc[q][0]; val g1 = nc[q][1]; val g2 = nc[q][2]; val fx = nb.k.fx; val fy = nb.k.fy; val cx = nb.k.cx - 0.5f; val cy = nb.k.cy - 0.5f; val dx = 1 / ref.k.fx
                for (y in 0 until h) { val yy = (y + 0.5f - ref.k.cy) / ref.k.fy; val x0 = (0.5f - ref.k.cx) / ref.k.fx; val X0 = z * (m[1] * yy + m[2]) + b[0]; val Y0 = z * (m[4] * yy + m[5]) + b[1]; val Z0 = z * (m[7] * yy + m[8]) + b[2]
                    for (x in sb[y * 2] until sb[y * 2 + 1]) { val xx = (x0 + x * dx) * z; val i = y * w + x; val Z = m[6] * xx + Z0; if (Z > 1e-3f) { val u = fx * (m[0] * xx + X0) / Z + cx; val v = fy * (m[3] * xx + Y0) / Z + cy
                        if (u >= 0 && v >= 0 && u < nw - 1 && v < nh - 1) { val ui = u.toInt(); val vi = v.toInt(); val fu = u - ui; val fv = v - vi; val s = vi * nw + ui; val k3 = fu * fv; val k1 = fu - k3; val k2 = fv - k3; val k0 = 1 - fu - k2
                            val t0 = k0 * g0[s] + k1 * g0[s + 1] + k2 * g0[s + nw] + k3 * g0[s + nw + 1]; val t1 = k0 * g1[s] + k1 * g1[s + 1] + k2 * g1[s + nw] + k3 * g1[s + nw + 1]; val t2 = k0 * g2[s] + k1 * g2[s + 1] + k2 * g2[s + nw] + k3 * g2[s + nw + 1]
                            w0[i] = t0; w1[i] = t1; w2[i] = t2; sq[i] = t0 * t0 + t1 * t1 + t2 * t2; pr[i] = t0 * a0[i] + t1 * a1[i] + t2 * a2[i]; continue } }
                        w0[i] = 0f; w1[i] = 0f; w2[i] = 0f; sq[i] = Float.NaN; pr[i] = 0f } }   // 写真の外は NaN：窓に 1 画素でも入れば相関も使わない
                for (y in R until h - R) { val xa = rb[y * 2]; val xb = rb[y * 2 + 1]; if (xa >= xb) continue; sumRow(w0, w, y, tmp, s0, xa, xb); sumRow(w1, w, y, tmp, s1, xa, xb); sumRow(w2, w, y, tmp, s2, xa, xb); sumRow(sq, w, y, tmp, sq5, xa, xb); sumRow(pr, w, y, tmp, pr5, xa, xb); val o = y * w; val r0 = sumA[0]; val r1 = sumA[1]; val r2 = sumA[2]
                    for (x in xa until xb) { val i = o + x; val va = varA[i]; if (va < 0f) continue; val vb = sq5[x] - (s0[x] * s0[x] + s1[x] * s1[x] + s2[x] * s2[x]) / A; if (!(vb > A * SIGMA * SIGMA / 4)) continue
                        val c = (pr5[x] - (s0[x] * r0[i] + s1[x] * r1[i] + s2[x] * r2[i]) / A) / sqrt(va * vb); if (c > m1[i]) { m2[i] = m1[i]; m1[i] = c } else if (c > m2[i]) m2[i] = c } } }
            for (y in R until h - R) for (i0 in 0 until tw) { val t = y / TILE * tw + i0; if (p < pa[t] || p > pb[t]) continue; for (i in y * w + i0 * TILE until y * w + min(w, (i0 + 1) * TILE)) { val c = (m1[i] + m2[i]) / 2; if (bp[i] == p - 1) b2[i] = c; if (c > best[i]) { best[i] = c; bp[i] = p; b0[i] = prev[i]; b2[i] = -2f }; prev[i] = c } } }   // よく合う 2 枚の平均（隠れた写真を除く）
        for (i in 0 until n) { val q = bp[i]; conf[i] = best[i]; if (best[i] < NCC) continue; if (q == 0) { depth[i] = ScanStereo.FAR; continue }; val t = i / w / TILE * tw + i % w / TILE; if (q >= pb[t] || q <= pa[t]) continue   // 範囲の端がいちばん合う＝山が範囲の外
            val d = b0[i] - 2 * best[i] + b2[i]; val e = if (d < 0f) (0.5f * (b0[i] - b2[i]) / d).coerceIn(-0.5f, 0.5f) else 0f; depth[i] = 1 / (1 / zf + (1 / zn - 1 / zf) * (q + e) / (P - 1)) }
        return depth to conf
    }
}
