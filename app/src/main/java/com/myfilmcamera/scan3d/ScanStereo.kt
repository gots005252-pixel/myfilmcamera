package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 写真どうしの照合で奥行きを測る：近い写真選び・平面掃引・一致検査・掃除・補完（v0.130.0 に ScanRefine から分けた。担当：6 面づくり） */
object ScanStereo {
    /** 視線の角度 4〜30° の写真を、12° に近い順に n 枚 */
    fun neighbors(imgs: List<ScanImg>, n: Int): List<IntArray> = imgs.indices.map { k ->
        val fk = imgs[k].pose.forward()
        imgs.indices.filter { it != k }.map { i -> i to ScanGuide.angleDeg(fk, imgs[i].pose.forward()) }
            .filter { it.second > 4f && it.second < 30f && dist(imgs[it.first].pose.t, imgs[k].pose.t) > 1e-3f }
            .sortedBy { abs(it.second - 12f) }.take(n).map { it.first }.toIntArray()
    }

    private fun dist(a: FloatArray, b: FloatArray): Float {
        val x = a[0] - b[0]; val y = a[1] - b[1]; val z = a[2] - b[2]; return sqrt(x * x + y * y + z * z)
    }

    /** 箱の 8 隅の奥行きから、掃く範囲（少し広げる） */
    fun depthRange(img: ScanImg, center: FloatArray, size: Float): Pair<Float, Float> {
        var lo = Float.MAX_VALUE; var hi = 0f
        val c = FloatArray(3); val h = size / 2
        for (a in -1..1 step 2) for (b in -1..1 step 2) for (e in -1..1 step 2) {
            img.pose.toCam(center[0] + a * h, center[1] + b * h, center[2] + e * h, c)
            lo = min(lo, c[2]); hi = max(hi, c[2])
        }
        return max(lo * 0.97f, 0.05f) to max(hi * 1.03f, 0.1f)
    }

    /** 箱より奥が見えている画素の印（深度の配列に入れる負の値。積み上げ・一致検査では無効、削り出しでは視線が箱を素通りする） */
    const val FAR = -1f

    /** 1 枚の深度 [m] と確からしさ（ZNCC）。0 は無効、FAR は箱より奥 */
    /**
     * v0.70.0：箱が写る範囲（＋ZNCC の窓の分）だけで深度を測る。箱の外の画素の視線は箱を通らず、形にも空きの判定にも使われない。
     * 範囲の中の画素の値は、全体で測ったときと同じ。範囲の外は深度 0・確からしさ −1
     */
    fun depthMap(ref: ScanImg, nbs: List<ScanImg>, zmin: Float, zmax: Float, o: ScanRefine.Options, center: FloatArray, size: Float): Pair<FloatArray, FloatArray> {
        val k = ref.k; val c = FloatArray(3); val hs = size / 2
        var u0 = Float.MAX_VALUE; var v0 = Float.MAX_VALUE; var u1 = -Float.MAX_VALUE; var v1 = -Float.MAX_VALUE
        for (a in -1..1 step 2) for (b in -1..1 step 2) for (e in -1..1 step 2) {
            ref.pose.toCam(center[0] + a * hs, center[1] + b * hs, center[2] + e * hs, c)
            if (c[2] <= 0.05f) return depthMapAll(ref, nbs, zmin, zmax, o)
            val u = k.fx * c[0] / c[2] + k.cx - k.centerOffset; val v = k.fy * c[1] / c[2] + k.cy - k.centerOffset
            u0 = min(u0, u); u1 = max(u1, u); v0 = min(v0, v); v1 = max(v1, v)
        }
        val m = o.radius + 3
        val x0 = max(0, floor(u0).toInt() - m); val y0 = max(0, floor(v0).toInt() - m)
        val x1 = min(ref.w - 1, floor(u1).toInt() + 1 + m); val y1 = min(ref.h - 1, floor(v1).toInt() + 1 + m)
        val cw = x1 - x0 + 1; val ch = y1 - y0 + 1
        if (cw <= 2 * o.radius + 2 || ch <= 2 * o.radius + 2) return FloatArray(ref.w * ref.h) to FloatArray(ref.w * ref.h) { -1f }
        if (cw * ch > 0.85f * ref.w * ref.h) return depthMapAll(ref, nbs, zmin, zmax, o)
        val g = FloatArray(cw * ch); val rgb = IntArray(cw * ch)
        for (y in 0 until ch) for (x in 0 until cw) { val i = (y + y0) * ref.w + x + x0; g[y * cw + x] = ref.gray[i]; rgb[y * cw + x] = ref.rgb[i] }
        val sub = ScanImg(cw, ch, g, rgb, Intrinsics(k.fx, k.fy, k.cx - x0, k.cy - y0, cw, ch, k.centerOffset), ref.pose)
        val (d, cf) = depthMapAll(sub, nbs, zmin, zmax, o)
        val depth = FloatArray(ref.w * ref.h); val conf = FloatArray(ref.w * ref.h) { -1f }
        for (y in 0 until ch) for (x in 0 until cw) { val i = (y + y0) * ref.w + x + x0; depth[i] = d[y * cw + x]; conf[i] = cf[y * cw + x] }
        return depth to conf
    }

    fun depthMapAll(ref: ScanImg, nbs: List<ScanImg>, zmin: Float, zmax: Float, o: ScanRefine.Options): Pair<FloatArray, FloatArray> {
        val w = ref.w; val h = ref.h; val n = w * h; val W1 = w + 1; val sz = (w + 1) * (h + 1)
        val r = o.radius; val A = ((2 * r + 1) * (2 * r + 1)).toDouble()
        val Ir = DoubleArray(sz); val Ir2 = DoubleArray(sz)
        ScanImg.integral(ref.gray, w, h, Ir); ScanImg.integral(FloatArray(n) { ref.gray[it] * ref.gray[it] }, w, h, Ir2)
        // v0.113.0：基準の写真の側の窓の和・分散は深さによらないので、1 度だけ求める
        val refA = DoubleArray(n); val refV = DoubleArray(n) { -1.0 }
        for (y in r until h - r) for (x in r until w - r) { val i = y * w + x; val sa = ScanImg.box(Ir, W1, x, y, r); val va = ScanImg.box(Ir2, W1, x, y, r) - sa * sa / A; if (va > A * 16) { refA[i] = sa; refV[i] = va } }
        val warp = FloatArray(n); val sq = FloatArray(n); val prod = FloatArray(n)
        val I1 = DoubleArray(sz); val I2 = DoubleArray(sz); val I3 = DoubleArray(sz)
        val ncc = Array(nbs.size) { FloatArray(n) }
        val cur = FloatArray(n); val prev = FloatArray(n) { -2f }
        val bestC = FloatArray(n) { -3f }; val bestP = IntArray(n) { -1 }; val bestPrev = FloatArray(n); val bestNext = FloatArray(n) { -2f }
        val k = ref.k
        val rx = FloatArray(w) { (it + k.centerOffset - k.cx) / k.fx }; val ry = FloatArray(h) { (it + k.centerOffset - k.cy) / k.fy }
        // 近い写真ごとの M・b（参照カメラの座標 → 近い写真のカメラの座標）
        val Ms = nbs.map { nb ->
            val Rr = ref.pose.r; val Rn = nb.pose.r
            val M = FloatArray(9); for (i in 0 until 3) for (j in 0 until 3) { var s = 0f; for (l in 0 until 3) s += Rn[l * 3 + i] * Rr[l * 3 + j]; M[i * 3 + j] = s }
            val d = floatArrayOf(ref.pose.t[0] - nb.pose.t[0], ref.pose.t[1] - nb.pose.t[1], ref.pose.t[2] - nb.pose.t[2])
            val b = FloatArray(3) { i -> Rn[i] * d[0] + Rn[3 + i] * d[1] + Rn[6 + i] * d[2] }
            M to b
        }
        for (p in 0 until o.planes) {
            val inv = 1f / zmax + (1f / zmin - 1f / zmax) * p / (o.planes - 1)
            val d = 1f / inv
            for (q in nbs.indices) {
                val nb = nbs[q]; val (M, b) = Ms[q]; val nk = nb.k; val g = nb.gray; val nw = nb.w; val nh = nb.h
                for (y in 0 until h) {
                    val yy = ry[y]
                    for (x in 0 until w) {
                        val xx = rx[x]
                        val X = d * (M[0] * xx + M[1] * yy + M[2]) + b[0]
                        val Y = d * (M[3] * xx + M[4] * yy + M[5]) + b[1]
                        val Z = d * (M[6] * xx + M[7] * yy + M[8]) + b[2]
                        var v = 0f
                        if (Z > 1e-4f) {
                            val u = nk.fx * X / Z + nk.cx - nk.centerOffset; val vv = nk.fy * Y / Z + nk.cy - nk.centerOffset
                            val ui = floor(u).toInt(); val vi = floor(vv).toInt()
                            if (ui >= 0 && vi >= 0 && ui < nw - 1 && vi < nh - 1) {
                                val fu = u - ui; val fv = vv - vi; val s = vi * nw + ui
                                v = (g[s] * (1 - fu) + g[s + 1] * fu) * (1 - fv) + (g[s + nw] * (1 - fu) + g[s + nw + 1] * fu) * fv
                            }
                        }
                        val i = y * w + x
                        warp[i] = v; sq[i] = v * v; prod[i] = v * ref.gray[i]
                    }
                }
                ScanImg.integral(warp, w, h, I1); ScanImg.integral(sq, w, h, I2); ScanImg.integral(prod, w, h, I3)
                val z = ncc[q]
                for (y in 0 until h) for (x in 0 until w) {
                    var value = -1f
                    val va = refV[y * w + x]
                    if (va > 0) {
                        val sa = refA[y * w + x]
                        val sb = ScanImg.box(I1, W1, x, y, r); val sb2 = ScanImg.box(I2, W1, x, y, r); val sab = ScanImg.box(I3, W1, x, y, r)
                        val vb = sb2 - sb * sb / A
                        if (vb > A * 4) value = ((sab - sa * sb / A) / sqrt(va * vb)).toFloat()
                    }
                    z[y * w + x] = value
                }
            }
            for (i in 0 until n) {
                var m1 = -2f; var m2 = -2f
                for (q in nbs.indices) { val v = ncc[q][i]; if (v > m1) { m2 = m1; m1 = v } else if (v > m2) m2 = v }
                val c = if (nbs.size >= 2) (m1 + m2) / 2 else m1
                cur[i] = c
                if (bestP[i] == p - 1) bestNext[i] = c
                if (c > bestC[i]) { bestC[i] = c; bestP[i] = p; bestPrev[i] = prev[i]; bestNext[i] = -2f }
                prev[i] = c
            }
        }
        val depth = FloatArray(n); val conf = FloatArray(n)
        for (i in 0 until n) {
            val bp = bestP[i]; val bc = bestC[i]
            conf[i] = bc
            if (bc >= o.nccMin && bp == o.planes - 1) { depth[i] = FAR; continue }
            if (bc < o.nccMin || bp <= 0 || bp >= o.planes - 1) continue
            val c0 = bestPrev[i]; val c2 = bestNext[i]; val den = c0 - 2 * bc + c2
            val off = if (den < 0f) (0.5f * (c0 - c2) / den).coerceIn(-0.5f, 0.5f) else 0f
            val inv = 1f / zmax + (1f / zmin - 1f / zmax) * (bp + off) / (o.planes - 1)
            depth[i] = 1f / inv
        }
        return depth to conf
    }

    /** 一致検査：近い写真の深度と 1% 以内で一致するのが consistMin 枚以上の点だけ残す。残った割合を返す */
    fun consistency(imgs: List<ScanImg>, depths: List<FloatArray>, nbrs: List<IntArray>, o: ScanRefine.Options): Pair<List<FloatArray>, Float> {
        var tot = 0L; var kept = 0L
        val c = FloatArray(3); val wp = FloatArray(3)
        val out = imgs.indices.map { k ->
            val im = imgs[k]; val d = depths[k]; val res = FloatArray(d.size)
            for (y in 0 until im.h) for (x in 0 until im.w) {
                val z = d[y * im.w + x]; if (z <= 0f) continue
                tot++
                im.pose.toWorld((x + im.k.centerOffset - im.k.cx) / im.k.fx * z, (y + im.k.centerOffset - im.k.cy) / im.k.fy * z, z, wp)
                var agree = 0
                for (q in nbrs[k]) {
                    val nq = imgs[q]; nq.pose.toCam(wp[0], wp[1], wp[2], c)
                    if (c[2] <= 1e-4f) continue
                    val u = Math.round(nq.k.fx * c[0] / c[2] + nq.k.cx - nq.k.centerOffset); val v = Math.round(nq.k.fy * c[1] / c[2] + nq.k.cy - nq.k.centerOffset)
                    if (u < 0 || v < 0 || u >= nq.w || v >= nq.h) continue
                    val dq = depths[q][v * nq.w + u]
                    if (dq > 0f && abs(dq - c[2]) < o.consistRel * c[2]) agree++
                }
                if (agree >= o.consistMin) { res[y * im.w + x] = z; kept++ }
            }
            res
        }
        return out to (if (tot == 0L) 0f else kept.toFloat() / tot)
    }

    /**
     * 深度の掃除（誤った点のクリーニング）：
     *  - 縁：上下左右の隣と 3% 以上違う画素（前と奥の混ざった画素）を捨てる
     *  - 小島：隣と 1% 以内でつながる塊が minPix 画素未満なら捨てる（宙に浮いた点）
     * 捨てた画素数を返す
     */
    fun cleanDepth(d: FloatArray, w: Int, h: Int, minPix: Int = 60): Int {
        var removed = 0
        val edge = BooleanArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x; val z = d[i]; if (z <= 0f) continue
            for (j in intArrayOf(i - 1, i + 1, i - w, i + w)) { val q = d[j]; if (q > 0f && abs(q - z) > 0.03f * z) { edge[i] = true; break } }
        }
        for (i in edge.indices) if (edge[i]) { d[i] = 0f; removed++ }
        val lab = IntArray(w * h); val queue = IntArray(w * h); var next = 0
        for (s0 in 0 until w * h) {
            if (d[s0] <= 0f || lab[s0] != 0) continue
            next++; var head = 0; var tail = 0; queue[tail++] = s0; lab[s0] = next
            while (head < tail) {
                val i = queue[head++]; val x = i % w; val y = i / w; val z = d[i]
                fun visit(j: Int) { if (lab[j] == 0 && d[j] > 0f && abs(d[j] - z) < 0.01f * z) { lab[j] = next; queue[tail++] = j } }
                if (x > 0) visit(i - 1); if (x < w - 1) visit(i + 1); if (y > 0) visit(i - w); if (y < h - 1) visit(i + w)
            }
            if (tail < minPix) for (q in 0 until tail) { d[queue[q]] = 0f; removed++ }
        }
        return removed
    }

    /** 画素 (x, y) を奥行き z の正面向きの面として近い写真に写し、7×7 の ZNCC。調べられなければ −1 */
    fun nccAt(ref: ScanImg, nb: ScanImg, x: Int, y: Int, z: Float, r: Int = 3): Float {
        if (x < r || y < r || x >= ref.w - r || y >= ref.h - r) return -1f
        val k = ref.k; val nk = nb.k; val c = FloatArray(3); val wp = FloatArray(3)
        var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0; var n = 0
        for (dy in -r..r) for (dx in -r..r) {
            val xx = x + dx; val yy = y + dy; val ia = yy * ref.w + xx
            ref.pose.toWorld((xx + k.centerOffset - k.cx) / k.fx * z, (yy + k.centerOffset - k.cy) / k.fy * z, z, wp)
            nb.pose.toCam(wp[0], wp[1], wp[2], c); if (c[2] <= 1e-4f) return -1f
            val u = nk.fx * c[0] / c[2] + nk.cx - nk.centerOffset; val v = nk.fy * c[1] / c[2] + nk.cy - nk.centerOffset
            val ui = floor(u).toInt(); val vi = floor(v).toInt()
            if (ui < 0 || vi < 0 || ui >= nb.w - 1 || vi >= nb.h - 1) return -1f
            val fu = u - ui; val fv = v - vi; val s = vi * nb.w + ui; val g = nb.gray
            val b = (g[s] * (1 - fu) + g[s + 1] * fu) * (1 - fv) + (g[s + nb.w] * (1 - fu) + g[s + nb.w + 1] * fu) * fv
            val a = ref.gray[ia]
            sa += a; sb += b; saa += a * a; sbb += b * b; sab += a * b; n++
        }
        val va = saa - sa * sa / n; val vb = sbb - sb * sb / n
        if (va < n * 16.0 || vb < n * 4.0) return -1f
        return ((sab - sa * sb / n) / sqrt(va * vb)).toFloat()
    }

    const val FILL_NCC = 0.4f
    /**
     * 特徴の間の補完：深度のない画素を、まわりの確かな深度から色の近さで重み付けして埋める（2 回、半径 6・2 画素おき）。
     * 4 方向のうち 3 方向以上に支えがある所だけ（外へは伸ばさない）。
     * 模様のある所は近い写真との ZNCC（上位 2 枚の平均）が FILL_NCC 以上なら採る。
     * 模様のない所（黒い面）は照合できないので、支えの深度のばらつきが 2% 以内（平らな面）なら採る。
     * 戻り値：埋めた画素の印（確からしさを低くして積み上げるため）
     */
    fun fillDepth(ref: ScanImg, nbs: List<ScanImg>, d: FloatArray, far: FloatArray): BooleanArray {
        val w = ref.w; val h = ref.h; val filled = BooleanArray(w * h)
        val R = 6; val sigC = 12f; val sigS = 4f
        repeat(2) {
            val src = d.copyOf()
            for (y in R until h - R) for (x in R until w - R) {
                val i = y * w + x
                if (src[i] > 0f || far[i] == FAR) continue
                val gi = ref.gray[i]
                var sw = 0.0; var sz = 0.0; var quad = 0; var zmin = Float.MAX_VALUE; var zmax = 0f; var cnt = 0
                for (dy in -R..R step 2) for (dx in -R..R step 2) {
                    val z = src[(y + dy) * w + x + dx]; if (z <= 0f) continue
                    val dc = ref.gray[(y + dy) * w + x + dx] - gi
                    val wt = kotlin.math.exp(-(dc * dc) / (2 * sigC * sigC) - (dx * dx + dy * dy) / (2 * sigS * sigS))
                    sw += wt; sz += wt * z; cnt++
                    quad = quad or (if (dx >= 0) 1 else 2).let { q -> if (dy >= 0) q else q shl 2 }
                    zmin = min(zmin, z); zmax = max(zmax, z)
                }
                if (cnt < 6 || Integer.bitCount(quad) < 3 || sw < 1e-3) continue
                val z = (sz / sw).toFloat()
                // 模様があるか（7×7 の分散）
                var sa = 0f; var saa = 0f
                for (dy in -3..3) for (dx in -3..3) { val a = ref.gray[(y + dy) * w + x + dx]; sa += a; saa += a * a }
                val textured = saa - sa * sa / 49f >= 49f * 16f
                val ok = if (textured) {
                    var m1 = -2f; var m2 = -2f
                    for (nb in nbs) { val v = nccAt(ref, nb, x, y, z); if (v > m1) { m2 = m1; m1 = v } else if (v > m2) m2 = v }
                    (if (nbs.size >= 2) (m1 + m2) / 2 else m1) >= FILL_NCC
                } else zmax - zmin <= 0.02f * z
                if (ok) { d[i] = z; filled[i] = true }
            }
        }
        return filled
    }
}
