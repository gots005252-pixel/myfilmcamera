package com.myfilmcamera.scan3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * SIFT（Lowe 2004、特許は 2020 年に失効）を Kotlin で（v0.61.0）。OpenCV（APK で 21 MB）の代わり。
 * 1 オクターブ 3 層、σ0 = 1.6、入力のぼけ 0.5 とみなす、コントラスト 0.04、エッジ比 10、方向 36 区分（0.8 以上の山も使う）、
 * 記述子 4×4×8、0.2 で切って正規化、さらに RootSIFT（L1 で正規化して平方根）。
 * 座標は入力画像の画素（OpenCV と同じ：画素の中心＝整数）。応答の大きい順に最大 maxFeatures 点。
 */
object ScanSift {
    private const val S = 3
    private const val SIGMA0 = 1.6
    private const val EDGE = 10.0

    class Features(val kp: FloatArray, val des: FloatArray, val count: Int)

    private class Kp(val x: Float, val y: Float, val oct: Int, val layer: Int, val sigma: Float, val resp: Float, val ox: Float, val oy: Float)

    /**
     * ガウスぼかし（縁は端の画素の繰り返し）。v0.113.0：左右対称の重みは 2 画素ずつ足してから掛ける（掛け算が半分）、
     * 縁の判定は縁の画素だけ、縦の向きは行ごとにまとめて足す（メモリを順に読む）。値は同じ。
     * 横の向きも行ごとにまとめ、縦は重み 2 つずつ（足す順は同じなので丸めも同じ）
     */
    internal fun blur(src: FloatArray, w: Int, h: Int, sigma: Double, r: Int = max(1, ceil(3 * sigma).toInt())): FloatArray {
        val k = FloatArray(r + 1) { exp(-(it * it) / (2 * sigma * sigma)).toFloat() }
        val s = k[0] + 2 * (1..r).sumOf { k[it].toDouble() }.toFloat(); for (i in k.indices) k[i] /= s
        val tmp = FloatArray(w * h); val out = FloatArray(w * h); val k0 = k[0]
        for (y in 0 until h) {
            val row = y * w; val a0 = min(r, w); val a1 = max(a0, w - r)
            for (x in 0 until w) { if (x in a0 until a1) continue
                var a = k0 * src[row + x]; for (i in 1..r) a += k[i] * (src[row + max(0, x - i)] + src[row + min(w - 1, x + i)]); tmp[row + x] = a }
            for (p in row + a0 until row + a1) tmp[p] = k0 * src[p]
            var i = 1
            while (i < r) { val c = k[i]; val c2 = k[i + 1]; for (p in row + a0 until row + a1) tmp[p] = tmp[p] + c * (src[p - i] + src[p + i]) + c2 * (src[p - i - 1] + src[p + i + 1]); i += 2 }
            if (i == r) { val c = k[i]; for (p in row + a0 until row + a1) tmp[p] += c * (src[p - i] + src[p + i]) }
        }
        for (y in 0 until h) { val o = y * w; for (x in 0 until w) out[o + x] = k0 * tmp[o + x]
            var i = 1
            while (i < r) { val a = max(0, y - i) * w; val b = min(h - 1, y + i) * w; val c = k[i]; val a2 = max(0, y - i - 1) * w; val b2 = min(h - 1, y + i + 1) * w; val c2 = k[i + 1]
                for (x in 0 until w) out[o + x] = out[o + x] + c * (tmp[a + x] + tmp[b + x]) + c2 * (tmp[a2 + x] + tmp[b2 + x]); i += 2 }
            if (i == r) { val a = max(0, y - i) * w; val b = min(h - 1, y + i) * w; val c = k[i]; for (x in 0 until w) out[o + x] += c * (tmp[a + x] + tmp[b + x]) } }
        return out
    }

    /** gray：0〜1 の明るさ（w×h） */
    fun detect(gray: FloatArray, w: Int, h: Int, maxFeatures: Int = 5000, contrast: Double = 0.04, roi: FloatArray? = null, contrastIn: Double = contrast): Features {
        val nOct = max(1, (Math.log(min(w, h).toDouble() / 16) / Math.log(2.0)).toInt())
        val sig = DoubleArray(S + 3) { SIGMA0 * 2.0.pow(it.toDouble() / S) }
        val gauss = ArrayList<Array<FloatArray>>(); val sizes = ArrayList<IntArray>()
        var base = blur(gray, w, h, sqrt(SIGMA0 * SIGMA0 - 0.25)); var bw = w; var bh = h
        val kps = ArrayList<Kp>()
        for (o in 0 until nOct) {
            val g = Array(S + 3) { FloatArray(0) }; g[0] = base
            for (i in 1 until S + 3) g[i] = blur(g[i - 1], bw, bh, sqrt(sig[i] * sig[i] - sig[i - 1] * sig[i - 1]))
            gauss += Array(S + 1) { if (it == 0) FloatArray(0) else g[it] }; sizes += intArrayOf(bw, bh)
            val d = Array(S + 2) { i -> FloatArray(bw * bh) { g[i + 1][it] - g[i][it] } }
            // roi の中（物の範囲）は弱い点も拾う。外は contrast 以上だけ
            val at = kps.size; findExtrema(d, bw, bh, o, kps, if (roi == null) contrast else min(contrast, contrastIn))
            if (roi != null) { val keep = kps.subList(at, kps.size).filter { it.resp * S >= contrast || inside(roi, it) }; while (kps.size > at) kps.removeAt(kps.size - 1); kps += keep }
            // 次のオクターブ：σ0 の 2 倍の層（g[S]）を 1 画素おきに
            val nw = bw / 2; val nh = bh / 2
            if (nw < 16 || nh < 16) break
            val nb = FloatArray(nw * nh); val src = g[S]
            for (y in 0 until nh) for (x in 0 until nw) nb[y * nw + x] = src[(2 * y) * bw + 2 * x]
            base = nb; bw = nw; bh = nh
        }
        // 方向と記述子
        val outKp = ArrayList<Float>(); val outDes = ArrayList<FloatArray>(); val outResp = ArrayList<Float>()
        // 記述子は選んだ点だけ作る（旧：全部作ってから強い順に捨てていた）。1 点に向きが複数あるので、最後にもう一度数をそろえる
        val sel = kps.sortedByDescending { it.resp }.take(maxFeatures)
        // 層ごとにまとめて計算し、近くの点どうしで画素の向き（atan2）を使い回す。並べるのは元の順（強い順）
        val made = arrayOfNulls<List<FloatArray>>(sel.size)
        for ((ol, idx) in sel.indices.groupBy { sel[it].oct * 8 + sel[it].layer }) {
            val g = gauss[ol / 8][ol % 8]; val ww = sizes[ol / 8][0]; val hh = sizes[ol / 8][1]; val at = Angles(g, ww)
            for (j in idx) made[j] = orientations(g, ww, hh, sel[j], at).mapNotNull { descriptor(g, ww, hh, sel[j], it, at) }
        }
        for ((j, k) in sel.withIndex()) for (des in made[j]!!) { outKp += k.ox; outKp += k.oy; outDes += des; outResp += k.resp }
        val order = outResp.indices.sortedByDescending { outResp[it] }.take(maxFeatures)
        val kp = FloatArray(order.size * 2); val des = FloatArray(order.size * 128)
        for ((j, i) in order.withIndex()) { kp[j * 2] = outKp[i * 2]; kp[j * 2 + 1] = outKp[i * 2 + 1]; System.arraycopy(outDes[i], 0, des, j * 128, 128) }
        return Features(kp, des, order.count { outResp[it] * S >= contrast })
    }

    /** 1 つの層の画素の向き（atan2f、−π〜π）。初めて使う画素だけ計算して控える */
    private class Angles(private val g: FloatArray, private val w: Int) {
        private val a = DoubleArray(g.size) { NONE }
        fun at(p: Int): Double { var v = a[p]; if (v == NONE) { v = atan2f((g[p + w] - g[p - w]).toDouble(), (g[p + 1] - g[p - 1]).toDouble()); a[p] = v }; return v }
        private companion object { const val NONE = 9.0 }
    }

    private fun inside(r: FloatArray, k: Kp) = k.ox >= r[0] && k.oy >= r[1] && k.ox <= r[2] && k.oy <= r[3]

    private fun findExtrema(d: Array<FloatArray>, w: Int, h: Int, oct: Int, out: ArrayList<Kp>, contrast: Double) {
        val thr = (0.5 * contrast / S).toFloat()
        for (i in 1..S) { val m = d[i]; val lo = d[i - 1]; val hi = d[i + 1]; for (y in 5 until h - 5) for (x in 5 until w - 5) {
            val p = y * w + x; val v = m[p]
            if (v <= thr && v >= -thr) continue
            // 左の画素で山か谷かを決め、あとは 1 つでも外れたらやめる（大半は右か上下で終わる）
            val l = m[p - 1]
            if (v > l) { if (!(v > m[p + 1] && v > m[p - w] && v > m[p + w] && v > lo[p] && v > hi[p] && v > m[p - w - 1] && v > m[p - w + 1] && v > m[p + w - 1] && v > m[p + w + 1] && above(lo, p, w, v) && above(hi, p, w, v))) continue }
            else if (v < l) { if (!(v < m[p + 1] && v < m[p - w] && v < m[p + w] && v < lo[p] && v < hi[p] && v < m[p - w - 1] && v < m[p - w + 1] && v < m[p + w - 1] && v < m[p + w + 1] && below(lo, p, w, v) && below(hi, p, w, v))) continue }
            else continue
            refine(d, w, h, oct, i, x, y, contrast)?.let { out += it }
        } }
    }

    private fun above(a: FloatArray, p: Int, w: Int, v: Float) = v > a[p - 1] && v > a[p + 1] && v > a[p - w - 1] && v > a[p - w] && v > a[p - w + 1] && v > a[p + w - 1] && v > a[p + w] && v > a[p + w + 1]
    private fun below(a: FloatArray, p: Int, w: Int, v: Float) = v < a[p - 1] && v < a[p + 1] && v < a[p - w - 1] && v < a[p - w] && v < a[p - w + 1] && v < a[p + w - 1] && v < a[p + w] && v < a[p + w + 1]

    /** 2 次の当てはめで位置・層を細かく。コントラストとエッジで捨てる */
    private fun refine(d: Array<FloatArray>, w: Int, h: Int, oct: Int, i0: Int, x0: Int, y0: Int, contrast: Double): Kp? {
        var i = i0; var x = x0; var y = y0
        var ox = 0.0; var oy = 0.0; var os = 0.0
        var dD = DoubleArray(3)
        for (it in 0 until 5) {
            fun v(ii: Int, yy: Int, xx: Int) = d[ii][yy * w + xx].toDouble()
            val dx = (v(i, y, x + 1) - v(i, y, x - 1)) / 2; val dy = (v(i, y + 1, x) - v(i, y - 1, x)) / 2; val ds = (v(i + 1, y, x) - v(i - 1, y, x)) / 2
            val c = v(i, y, x)
            val dxx = v(i, y, x + 1) + v(i, y, x - 1) - 2 * c; val dyy = v(i, y + 1, x) + v(i, y - 1, x) - 2 * c; val dss = v(i + 1, y, x) + v(i - 1, y, x) - 2 * c
            val dxy = (v(i, y + 1, x + 1) - v(i, y + 1, x - 1) - v(i, y - 1, x + 1) + v(i, y - 1, x - 1)) / 4
            val dxs = (v(i + 1, y, x + 1) - v(i + 1, y, x - 1) - v(i - 1, y, x + 1) + v(i - 1, y, x - 1)) / 4
            val dys = (v(i + 1, y + 1, x) - v(i + 1, y - 1, x) - v(i - 1, y + 1, x) + v(i - 1, y - 1, x)) / 4
            val H = doubleArrayOf(dxx, dxy, dxs, dxy, dyy, dys, dxs, dys, dss)
            val sol = ScanBA.solve(H, doubleArrayOf(-dx, -dy, -ds), 3) ?: return null
            ox = sol[0]; oy = sol[1]; os = sol[2]; dD = doubleArrayOf(dx, dy, ds)
            if (abs(ox) < 0.5 && abs(oy) < 0.5 && abs(os) < 0.5) {
                val con = c + 0.5 * (dx * ox + dy * oy + ds * os)
                if (abs(con) * S < contrast) return null
                val tr = dxx + dyy; val det = dxx * dyy - dxy * dxy
                if (det <= 0 || tr * tr * EDGE >= (EDGE + 1) * (EDGE + 1) * det) return null
                val sigma = (SIGMA0 * 2.0.pow((i + os) / S)).toFloat()
                val scale = (1 shl oct).toFloat()
                return Kp(x.toFloat() + ox.toFloat(), y.toFloat() + oy.toFloat(), oct, i, sigma, abs(con).toFloat(),
                    ((x + ox) * scale).toFloat(), ((y + oy) * scale).toFloat())
            }
            x += ox.roundToInt(); y += oy.roundToInt(); i += os.roundToInt()
            if (i < 1 || i > S || x < 5 || y < 5 || x >= w - 5 || y >= h - 5) return null
        }
        return null
    }

    private fun orientations(g: FloatArray, w: Int, h: Int, k: Kp, at: Angles): List<Float> {
        val n = 36; val hist = DoubleArray(n)
        val sw = 1.5 * k.sigma; val rad = (3 * sw).roundToInt()
        val cx = k.x.roundToInt(); val cy = k.y.roundToInt()
        val we = DoubleArray(rad + 1) { exp(-(it * it) / (2 * sw * sw)) }   // 重みは縦横の積（v0.126.0）
        for (dy in -rad..rad) for (dx in -rad..rad) {
            val x = cx + dx; val y = cy + dy
            if (x <= 0 || y <= 0 || x >= w - 1 || y >= h - 1) continue
            val gx = g[y * w + x + 1] - g[y * w + x - 1]; val gy = g[(y + 1) * w + x] - g[(y - 1) * w + x]
            val wgt = we[abs(dx)] * we[abs(dy)]
            var a = at.at(y * w + x); if (a < 0) a += 2 * PI
            val b = ((a * n / (2 * PI)).toInt()) % n
            hist[b] += wgt * sqrt((gx * gx + gy * gy).toDouble())
        }
        val sm = DoubleArray(n) { (hist[(it + n - 2) % n] + hist[(it + 2) % n]) / 16 + (hist[(it + n - 1) % n] + hist[(it + 1) % n]) * 4 / 16 + hist[it] * 6 / 16 }
        val mx = sm.maxOrNull() ?: return emptyList()
        if (mx <= 0) return emptyList()
        val out = ArrayList<Float>()
        for (b in 0 until n) {
            val l = sm[(b + n - 1) % n]; val r = sm[(b + 1) % n]; val c = sm[b]
            if (c > l && c > r && c >= 0.8 * mx) {
                val off = 0.5 * (l - r) / (l - 2 * c + r)
                var bin = b + off; if (bin < 0) bin += n; if (bin >= n) bin -= n
                out += (bin * 2 * PI / n).toFloat()
            }
        }
        return out
    }

    private fun descriptor(g: FloatArray, w: Int, h: Int, k: Kp, ang: Float, at: Angles): FloatArray? {
        val d = 4; val nb = 8
        val hw = 3.0 * k.sigma
        val rad = min((hw * sqrt(2.0) * (d + 1) * 0.5).roundToInt(), sqrt((w * w + h * h).toDouble()).toInt())
        val c = cos(ang.toDouble()) / hw; val s = sin(ang.toDouble()) / hw
        val pad = DoubleArray((d + 2) * (d + 2) * nb)   // まわりに 1 升ずつ余白（升の外への分は後で捨てる＝画素ごとの範囲の判定が要らない）
        val cx = k.x.roundToInt(); val cy = k.y.roundToInt()
        val expScale = -1.0 / (d * d * 0.5)
        val we = DoubleArray(rad + 1) { exp(it * it / (hw * hw) * expScale) }   // cRot² ＋ rRot² ＝ (dx² ＋ dy²) / hw²
        val half = d / 2 + 0.5
        for (dy in max(-rad, 1 - cy)..min(rad, h - 2 - cy)) {
            // 回した四角に入る dx の範囲（外接の四角の半分は外）。両端は 1 画素広く取り、正確な判定は下の行
            var xa = max(-rad, 1 - cx).toDouble(); var xb = min(rad, w - 2 - cx).toDouble()
            if (abs(c) > 1e-9) { val m = -dy * s / c; val e = half / abs(c) + 1; xa = max(xa, m - e); xb = min(xb, m + e) }
            if (abs(s) > 1e-9) { val m = dy * c / s; val e = half / abs(s) + 1; xa = max(xa, m - e); xb = min(xb, m + e) }
            val row = (cy + dy) * w + cx; val wy = we[abs(dy)]; val dys = dy * s; val dyc = dy * c
            for (dx in ceil(xa).toInt()..floor(xb).toInt()) {
                val cRot = dx * c + dys; val rRot = -dx * s + dyc
                val rbin = rRot + d / 2 - 0.5; val cbin = cRot + d / 2 - 0.5
                if (rbin <= -1 || rbin >= d || cbin <= -1 || cbin >= d) continue
                val p = row + dx
                val gx = (g[p + 1] - g[p - 1]).toDouble(); val gy = (g[p + w] - g[p - w]).toDouble()
                var o = at.at(p) - ang; while (o < 0) o += 2 * PI; while (o >= 2 * PI) o -= 2 * PI
                val obin = o * nb / (2 * PI)
                val mag = sqrt(gx * gx + gy * gy) * we[abs(dx)] * wy
                var r0 = rbin.toInt(); if (rbin < r0) r0--
                var c0 = cbin.toInt(); if (cbin < c0) c0--
                val o0 = obin.toInt()
                val fr = rbin - r0; val fc = cbin - c0; val fo = obin - o0; val go = 1 - fo
                val q = ((r0 + 1) * (d + 2) + c0 + 1) * nb; val q2 = q + (d + 2) * nb; val oa = o0 and 7; val ob = (o0 + 1) and 7
                val m0 = mag * (1 - fr); val m1 = mag * fr
                val m00 = m0 * (1 - fc); val m01 = m0 * fc; val m10 = m1 * (1 - fc); val m11 = m1 * fc
                pad[q + oa] += m00 * go; pad[q + ob] += m00 * fo; pad[q + nb + oa] += m01 * go; pad[q + nb + ob] += m01 * fo
                pad[q2 + oa] += m10 * go; pad[q2 + ob] += m10 * fo; pad[q2 + nb + oa] += m11 * go; pad[q2 + nb + ob] += m11 * fo
            }
        }
        val hist = DoubleArray(d * d * nb)
        for (r in 0 until d) System.arraycopy(pad, ((r + 1) * (d + 2) + 1) * nb, hist, r * d * nb, d * nb)
        var norm = sqrt(hist.sumOf { it * it }); if (norm <= 1e-12) return null
        for (i in hist.indices) hist[i] = min(hist[i] / norm, 0.2)
        norm = sqrt(hist.sumOf { it * it })
        val out = FloatArray(128)
        var l1 = 0.0; for (i in hist.indices) { hist[i] /= norm; l1 += hist[i] }
        for (i in hist.indices) hist[i] = sqrt(hist[i] / (l1 + 1e-12))   // RootSIFT
        compact(hist, out); return out
    }

    // v0.126.0：記述子を直交変換する（4×4 の升は DCT、8 向きは周期なので実フーリエ）。直交なので 2 点の距離は変わらないが、
    //  差が先頭の成分に集まるので、照合の距離の計算（ScanMatch.dist2）は平均 50 → 16 個目で打ち切れる。ORDER は実写 4 記録での成分のばらつきの順
    private val DCT = Array(4) { k -> DoubleArray(4) { n -> cos(PI * (n + 0.5) * k / 4) * sqrt(if (k == 0) 0.25 else 0.5) } }
    private val FOU = Array(8) { k -> DoubleArray(8) { n -> when { k == 0 -> sqrt(0.125); k == 7 -> (if (n % 2 == 0) 1 else -1) * sqrt(0.125); k % 2 == 1 -> cos(2 * PI * ((k + 1) / 2) * n / 8) / 2; else -> sin(2 * PI * (k / 2) * n / 8) / 2 } } }
    private val ORDER = intArrayOf(3, 9, 25, 1, 17, 34, 4, 0, 2, 66, 11, 50, 98, 42, 19, 114, 89, 74, 49, 41, 35, 10, 36, 8, 7, 12, 13, 106, 73, 82, 33, 57, 44, 43, 16, 18, 5, 20, 32, 81, 67, 51, 68, 52, 21, 75, 40, 64, 76, 65, 6, 38, 29, 100, 14, 27, 15, 37, 28, 58, 60, 99, 84, 26, 83, 23, 46, 108, 70, 45, 54, 72, 80, 77, 22, 105, 24, 48, 90, 69, 107, 102, 78, 59, 53, 116, 113, 39, 56, 92, 97, 96, 115, 122, 30, 121, 124, 91, 86, 85, 47, 118, 120, 112, 104, 93, 110, 71, 88, 62, 101, 61, 79, 55, 109, 31, 87, 123, 125, 117, 94, 103, 63, 111, 126, 119, 95, 127)
    internal fun compact(h: DoubleArray, out: FloatArray) {
        val a = DoubleArray(128); val b = DoubleArray(128); val c = DoubleArray(128)
        for (i in 0 until 16) for (k in 0 until 8) { var s = 0.0; for (n in 0 until 8) s += FOU[k][n] * h[i * 8 + n]; a[i * 8 + k] = s }
        for (r in 0 until 4) for (k in 0 until 4) for (o in 0 until 8) { var s = 0.0; for (n in 0 until 4) s += DCT[k][n] * a[(r * 4 + n) * 8 + o]; b[(r * 4 + k) * 8 + o] = s }
        for (k in 0 until 4) for (q in 0 until 32) { var s = 0.0; for (n in 0 until 4) s += DCT[k][n] * b[n * 32 + q]; c[k * 32 + q] = s }
        for (i in 0 until 128) out[i] = c[ORDER[i]].toFloat() }

    /** atan2 の多項式（Abramowitz–Stegun 4.4.49、誤差 2e-8 rad）。標準の atan2 は 1 回が重く、特徴点の計算の 3 割を占めていた */
    internal fun atan2f(y: Double, x: Double): Double { val ax = abs(x); val ay = abs(y); if (ax == 0.0 && ay == 0.0) return 0.0; val sw = ay > ax; val z = if (sw) ax / ay else ay / ax; val t = z * z
        var a = z * (1 + t * (-.3333314528 + t * (.1999355085 + t * (-.1420889944 + t * (.1065626393 + t * (-.0752896400 + t * (.0429096138 + t * (-.0161657367 + t * .0028662257))))))))
        if (sw) a = PI / 2 - a; if (x < 0) a = PI - a; return if (y < 0) -a else a }
}
