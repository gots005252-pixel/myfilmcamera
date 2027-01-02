package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * v0.80.0：輪郭の交わりで決まらない面を、実測の点で削る。
 *
 * 輪郭の交わりは上限（物はその内側）。真横から見た写真がない面（天面・裏板など）は外へふくらむ
 * （実機 233852：天面が屋根形に最大 +15 mm、裏板 +5 mm）。そこで
 *  1) 面の法線に沿った多視点ステレオ（13×13 点・1 mm 間隔の小片の NCC、写真 8 枚まで）で確かな表面の点を取る
 *     （確かさ：NCC > 0.55、2 枚以上の写真が同じ深さで山、2 番目の山との差、模様の強さ）
 *  2) 上向きの面（屋根）：上から見た升目ごとに、近く 35 mm の実測の点に頑健に平面を当て、その高さより上を削る
 *  3) ほかの面：調整の 3D 点（2 枚以上・交会角 5° 以上）とステレオの点に 5 mm おきに局所の平面を当て、
 *     平面が交わりの面より内側にあれば（0.5〜12 mm）、その小さな円柱の中を削る
 * 手元（Python の試作、233852）：天面 |誤差| の p90 13 → 1.4 mm、裏板の調整の点とのずれ +5.4 → +0.1 mm。
 */
object ScanCap {
    // ステレオ
    const val GRID_M = 0.003f
    const val PS = 13
    const val PSP_M = 0.001f
    const val STEP_M = 0.00025f
    const val DOUT_M = 0.0015f
    const val DIN_UP_M = 0.040f
    const val DIN_M = 0.010f
    const val NV = 8
    const val SCORE_MIN = 0.55f
    const val MARGIN_MIN = 0.05f
    const val TEX_MIN = 1.0f
    const val AGREE_MIN = 2
    // 屋根
    const val UP = 0.5f
    const val ROOF_R_M = 0.035f
    const val CAP_MARGIN_MM = 0.3f
    // 局所の平面
    const val PC_R_M = 0.030f
    const val PC_SPACING_M = 0.005f
    const val PC_NANG_DEG = 20.0
    const val PC_MINP = 8
    const val PC_MAXMAD_M = 0.002f
    const val PC_MAXCUT_M = 0.012f
    const val PC_ANCHOR_MIN_M = 0.015f
    const val BA_MIN_ANGLE_DEG = 5.0
    const val PLAIN_SHARE = 0.10f
    @Volatile var lastLog = ""

    /** 調整の 3D 点（2 枚以上で見え、視線の交わる角度が minAng 以上）。x, y, z の並び */
    fun baPoints(obs3d: List<FloatArray>, pos: List<FloatArray>, minAng: Double = BA_MIN_ANGLE_DEG): FloatArray {
        val cams = HashMap<Triple<Int, Int, Int>, ArrayList<Int>>(); val xyz = HashMap<Triple<Int, Int, Int>, FloatArray>()
        for ((i, a) in obs3d.withIndex()) { var j = 0
            while (j + 3 < a.size) { val k = Triple(a[j + 1].toRawBits(), a[j + 2].toRawBits(), a[j + 3].toRawBits()); cams.getOrPut(k) { ArrayList() } += i; xyz[k] = floatArrayOf(a[j + 1], a[j + 2], a[j + 3]); j += 4 } }
        val out = ArrayList<Float>(); val cmin = cos(Math.toRadians(minAng))
        for ((k, cs) in cams) {
            if (cs.size < 2) continue
            val p = xyz[k]!!
            val d = cs.map { c -> val v = FloatArray(3) { pos[c][it] - p[it] }; val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); floatArrayOf(v[0] / l, v[1] / l, v[2] / l) }
            var mc = 1.0
            for (a in d.indices) for (b in a + 1 until d.size) mc = min(mc, (d[a][0] * d[b][0] + d[a][1] * d[b][1] + d[a][2] * d[b][2]).toDouble())
            if (mc <= cmin) { out += p[0]; out += p[1]; out += p[2] }
        }
        return out.toFloatArray()
    }

    class Samples(val v: FloatArray, val nrm: FloatArray, val d: FloatArray, val score: FloatArray, val second: FloatArray, val agree: IntArray, val tex: FloatArray) {
        val size get() = d.size
        fun good(i: Int) = score[i] > SCORE_MIN && agree[i] >= AGREE_MIN && score[i] - second[i] > MARGIN_MIN && tex[i] > TEX_MIN && !d[i].isNaN()
        /** v0.132.0：無地の物。確かに見える点がごく一部だけのとき、その点は偶然の一致が多い（合成の置物：3 %、誤差の中央は点 1.7 mm・輪郭の形 0.5 mm）ので、削る根拠にしない。実物はリンゴ 64 %・岩 28 % */
        val plain by lazy { (0 until size).count { good(it) } < PLAIN_SHARE * size }
        /** 確かな点の位置（面から d だけ内側） */
        fun point(i: Int, out: FloatArray) { for (c in 0..2) out[c] = v[i * 3 + c] - d[i] * nrm[i * 3 + c] }
    }

    /** 外向きの頂点の法線（面から計算、全体の重心で向きをそろえる） */
    fun vertexNormals(m: Mesh): FloatArray {
        val p = m.positions; val idx = m.indices; val nrm = FloatArray(p.size)
        for (t in 0 until idx.size / 3) {
            val a = idx[t * 3]; val b = idx[t * 3 + 1]; val c = idx[t * 3 + 2]
            val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
            val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            for (v in intArrayOf(a, b, c)) { nrm[v * 3] += nx; nrm[v * 3 + 1] += ny; nrm[v * 3 + 2] += nz }
        }
        val nv = m.vertexCount; val cen = FloatArray(3); for (v in 0 until nv) for (c in 0..2) cen[c] += p[v * 3 + c] / nv
        var dot = 0.0
        for (v in 0 until nv) { val l = sqrt(nrm[v * 3] * nrm[v * 3] + nrm[v * 3 + 1] * nrm[v * 3 + 1] + nrm[v * 3 + 2] * nrm[v * 3 + 2]) + 1e-12f
            for (c in 0..2) nrm[v * 3 + c] /= l; for (c in 0..2) dot += (p[v * 3 + c] - cen[c]) * nrm[v * 3 + c] }
        if (dot < 0) for (i in nrm.indices) nrm[i] = -nrm[i]
        return nrm
    }

    /** 写真ごとの奥行きの描画（三角形の z を補間、近い方）。part＝カメラの後ろにかかる三角形だけ飛ばす（まわりの物用） */
    internal fun zbuffer(m: Mesh, im: ScanImg, part: Boolean = false): FloatArray? {
        val w = im.w; val h = im.h; val p = m.positions; val nv = m.vertexCount; val c = FloatArray(3)
        val u = FloatArray(nv); val vv = FloatArray(nv); val z = FloatArray(nv)
        for (v in 0 until nv) { im.pose.toCam(p[v * 3], p[v * 3 + 1], p[v * 3 + 2], c); if (c[2] < 0.05f) { if (!part) return null; z[v] = -1f; continue }
            z[v] = c[2]; u[v] = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; vv[v] = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset }
        val zb = FloatArray(w * h) { Float.MAX_VALUE }; val idx = m.indices
        for (t in 0 until idx.size / 3) {
            val a = idx[t * 3]; val b = idx[t * 3 + 1]; val cc = idx[t * 3 + 2]
            if (part && min(z[a], min(z[b], z[cc])) < 0f) continue
            val x0 = max(0, floor(min(u[a], min(u[b], u[cc]))).toInt()); val x1 = min(w - 1, floor(max(u[a], max(u[b], u[cc]))).toInt() + 1)
            val y0 = max(0, floor(min(vv[a], min(vv[b], vv[cc]))).toInt()); val y1 = min(h - 1, floor(max(vv[a], max(vv[b], vv[cc]))).toInt() + 1)
            if (x0 > x1 || y0 > y1) continue
            val area = (u[b] - u[a]) * (vv[cc] - vv[a]) - (vv[b] - vv[a]) * (u[cc] - u[a]); if (abs(area) < 1e-9f) continue
            for (y in y0..y1) for (x in x0..x1) {
                val px = x.toFloat(); val py = y.toFloat()
                val w0 = ((u[b] - px) * (vv[cc] - py) - (vv[b] - py) * (u[cc] - px)) / area
                val w1 = ((u[cc] - px) * (vv[a] - py) - (vv[cc] - py) * (u[a] - px)) / area
                val w2 = 1 - w0 - w1
                if (w0 < -1e-4f || w1 < -1e-4f || w2 < -1e-4f) continue
                val zz = w0 * z[a] + w1 * z[b] + w2 * z[cc]; val i = y * w + x; if (zz < zb[i]) zb[i] = zz
            }
        }
        return zb
    }

    private fun bil(a: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val xx = x.coerceIn(0f, w - 1.001f); val yy = y.coerceIn(0f, h - 1.001f)
        val x0 = xx.toInt(); val y0 = yy.toInt(); val fx = xx - x0; val fy = yy - y0; val i = y0 * w + x0
        return (a[i] * (1 - fx) + a[i + 1] * fx) * (1 - fy) + (a[i + w] * (1 - fx) + a[i + w + 1] * fx) * fy
    }

    /** 面の法線に沿ったステレオ */
    fun stereo(m: Mesh, imgs: List<ScanImg>, floorY: Float, threads: Int, voxel: Float = 0f, progress: (Int, Int) -> Unit = { _, _ -> }): Samples {
        val grid = max(GRID_M, 1.5f * voxel); val p = m.positions; val nrmAll = vertexNormals(m)
        // 3 mm（大きい物は格子の 1.5 倍）の升目ごとに 1 頂点
        val seen = HashSet<Long>(); val sel = ArrayList<Int>()
        for (v in 0 until m.vertexCount) {
            if (p[v * 3 + 1] < floorY + 0.006f) continue
            val key = (floor(p[v * 3] / grid).toLong() and 0xFFFFF) or ((floor(p[v * 3 + 1] / grid).toLong() and 0xFFFFF) shl 20) or ((floor(p[v * 3 + 2] / grid).toLong() and 0xFFFFF) shl 40)
            if (seen.add(key)) sel += v
        }
        val ns = sel.size; val nvw = imgs.size
        val V = FloatArray(ns * 3) { p[sel[it / 3] * 3 + it % 3] }; val N = FloatArray(ns * 3) { nrmAll[sel[it / 3] * 3 + it % 3] }
        // 見えるか・向き
        val cosv = FloatArray(ns * nvw) { -1f }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(max(1, threads))
        try {
            imgs.indices.map { j -> pool.submit {
                val im = imgs[j]; val zb = zbuffer(m, im) ?: return@submit
                val c = FloatArray(3); val mg = 20f * im.w / 1920f
                for (s in 0 until ns) {
                    val x = V[s * 3]; val y = V[s * 3 + 1]; val z = V[s * 3 + 2]
                    val dx = im.pose.t[0] - x; val dy = im.pose.t[1] - y; val dz = im.pose.t[2] - z; val l = sqrt(dx * dx + dy * dy + dz * dz)
                    val cs = (dx * N[s * 3] + dy * N[s * 3 + 1] + dz * N[s * 3 + 2]) / l
                    if (cs < 0.35f) continue
                    im.pose.toCam(x, y, z, c); if (c[2] < 0.05f) continue
                    val u = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; val v = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset
                    if (u < mg || v < mg || u > im.w - 1 - mg || v > im.h - 1 - mg) continue
                    val zz = zb[v.roundToInt().coerceIn(0, im.h - 1) * im.w + u.roundToInt().coerceIn(0, im.w - 1)]
                    if (c[2] > zz + 0.003f) continue
                    cosv[s * nvw + j] = cs
                }
            } }.forEach { it.get() }
            val d = FloatArray(ns) { Float.NaN }; val score = FloatArray(ns); val second = FloatArray(ns); val agree = IntArray(ns); val tex = FloatArray(ns)
            val done = java.util.concurrent.atomic.AtomicInteger(0)
            val chunk = (ns + threads * 8 - 1) / (threads * 8)
            (0 until (ns + chunk - 1) / chunk).map { ch -> pool.submit {
                val c = FloatArray(3); val a = FloatArray(PS) { (it - (PS - 1) / 2f) * PSP_M }
                val pats = Array(NV) { FloatArray((((DIN_UP_M + DOUT_M) / STEP_M).toInt() + 1) * PS * PS) }   // 小片の入れ物は使い回す（1 点ごとに作ると 1 MB 近く、全部で数十 GB になる。v0.128.0）
                for (s in ch * chunk until min(ns, (ch + 1) * chunk)) {
                    val js = (0 until nvw).filter { cosv[s * nvw + it] > 0 }.sortedByDescending { cosv[s * nvw + it] }.take(NV)
                    if (js.size < 3) continue
                  // v0.80.0：上向きの面は、交わりの法線（屋根では傾いている）と真上の 2 通りを試し、よい方を使う
                  val hyps = if (N[s * 3 + 1] > UP) listOf(floatArrayOf(N[s * 3], N[s * 3 + 1], N[s * 3 + 2]), floatArrayOf(0f, 1f, 0f)) else listOf(floatArrayOf(N[s * 3], N[s * 3 + 1], N[s * 3 + 2]))
                  var bestScore = -2f
                  for (hn in hyps) {
                    val nx = hn[0]; val ny = hn[1]; val nz = hn[2]
                    var texH = 0f
                    // 接平面の基底
                    var t1x: Float; var t1y: Float; var t1z: Float
                    if (abs(ny) < 0.9f) { t1x = ny * 0f - nz * 1f; t1y = nz * 0f - nx * 0f; t1z = nx * 1f - ny * 0f } else { t1x = 0f; t1y = nz; t1z = -ny }
                    val l1 = sqrt(t1x * t1x + t1y * t1y + t1z * t1z); t1x /= l1; t1y /= l1; t1z /= l1
                    val t2x = ny * t1z - nz * t1y; val t2y = nz * t1x - nx * t1z; val t2z = nx * t1y - ny * t1x
                    val din = if (ny > UP) DIN_UP_M else DIN_M
                    val O = ((din + DOUT_M) / STEP_M).toInt() + 1
                    val PP = PS * PS
                    for ((vi, j) in js.withIndex()) {
                        val im = imgs[j]; val pt = pats[vi]; val ps = im.pose; val R = ps.r; val fx = im.k.fx; val fy = im.k.fy; val ox = im.k.cx - im.k.centerOffset; val oy = im.k.cy - im.k.centerOffset
                        // カメラの座標は、高さ off と小片の縦横について一次式（v0.126.0：1 点ごとの回転の計算を省く）
                        ps.toCam(V[s * 3], V[s * 3 + 1], V[s * 3 + 2], c); val n0 = R[0] * nx + R[3] * ny + R[6] * nz; val n1 = R[1] * nx + R[4] * ny + R[7] * nz; val n2 = R[2] * nx + R[5] * ny + R[8] * nz
                        val p0 = R[0] * t1x + R[3] * t1y + R[6] * t1z; val p1 = R[1] * t1x + R[4] * t1y + R[7] * t1z; val p2 = R[2] * t1x + R[5] * t1y + R[8] * t1z; val q0 = R[0] * t2x + R[3] * t2y + R[6] * t2z; val q1 = R[1] * t2x + R[4] * t2y + R[7] * t2z; val q2 = R[2] * t2x + R[5] * t2y + R[8] * t2z
                        for (oi in 0 until O) { val off = -DOUT_M + oi * STEP_M
                            val bx = c[0] - off * n0; val by = c[1] - off * n1; val bz = c[2] - off * n2
                            var q = 0
                            for (ia in 0 until PS) for (ib in 0 until PS) {
                                val iz = 1 / (bz + a[ia] * p2 + a[ib] * q2); val u = fx * (bx + a[ia] * p0 + a[ib] * q0) * iz + ox; val v = fy * (by + a[ia] * p1 + a[ib] * q1) * iz + oy
                                pt[oi * PP + q++] = bil(im.gray, im.w, im.h, u, v)
                            }
                            // 正規化
                            var mean = 0f; for (k in 0 until PP) mean += pt[oi * PP + k]; mean /= PP
                            var sd = 0f; for (k in 0 until PP) { val e = pt[oi * PP + k] - mean; sd += e * e }; sd = sqrt(sd / PP) + 1e-3f
                            if (vi == 0) texH += sd / O
                            for (k in 0 until PP) pt[oi * PP + k] = (pt[oi * PP + k] - mean) / sd
                        }
                    }
                    val nv1 = js.size - 1
                    val ncc = Array(nv1) { FloatArray(O) }
                    for (vi in 1 until js.size) for (oi in 0 until O) { var sum = 0f; val r = pats[0]; val q = pats[vi]; for (k in 0 until PP) sum += r[oi * PP + k] * q[oi * PP + k]; ncc[vi - 1][oi] = sum / PP }
                    val kk = max(2, nv1 / 2 + 1); val sc = FloatArray(O); val col = FloatArray(nv1)
                    for (oi in 0 until O) { for (vi in 0 until nv1) col[vi] = ncc[vi][oi]; col.sort(); var su = 0f; for (q in nv1 - min(kk, nv1) until nv1) su += col[q]; sc[oi] = su / min(kk, nv1) }
                    var bo = 0; for (oi in 1 until O) if (sc[oi] > sc[bo]) bo = oi
                    val scoreH = if (bo == 0 || bo == O - 1) 0f else sc[bo]
                    if (scoreH <= bestScore) continue
                    bestScore = scoreH; score[s] = scoreH; tex[s] = texH
                    N[s * 3] = nx; N[s * 3 + 1] = ny; N[s * 3 + 2] = nz
                    var ag = 0; for (vi in 0 until nv1) { var am = 0; for (oi in 1 until O) if (ncc[vi][oi] > ncc[vi][am]) am = oi; if (abs(am - bo) <= 2) ag++ }
                    agree[s] = ag
                    // 2 番目の山：主の山の裾（両側の谷まで）の外の一番高い値。なだらかな山の肩を 2 番目と見なさない
                    var lo2 = bo; while (lo2 > 0 && sc[lo2 - 1] <= sc[lo2]) lo2--
                    var hi2 = bo; while (hi2 < O - 1 && sc[hi2 + 1] <= sc[hi2]) hi2++
                    var sec = -1f; for (oi in 0 until O) if ((oi < lo2 || oi > hi2) && sc[oi] > sec) sec = sc[oi]; second[s] = sec
                    var off = -DOUT_M + bo * STEP_M
                    if (bo in 1 until O - 1) { val y0 = sc[bo - 1]; val y1 = sc[bo]; val y2 = sc[bo + 1]; val den = y0 - 2 * y1 + y2; if (abs(den) > 1e-9f) off += (0.5f * (y0 - y2) / den).coerceIn(-0.5f, 0.5f) * STEP_M }
                    d[s] = off
                  }
                }
                progress(done.addAndGet(1), (ns + chunk - 1) / chunk)
            } }.forEach { it.get() }
            return Samples(V, N, d, score, second, agree, tex)
        } finally { pool.shutdown() }
    }

    // ------------------------------------------------------------ 近い点を探す升目
    private class Hash3(val pts: FloatArray, val cell: Float) {
        val map = HashMap<Long, ArrayList<Int>>()
        init { for (i in 0 until pts.size / 3) map.getOrPut(key(pts[i * 3], pts[i * 3 + 1], pts[i * 3 + 2])) { ArrayList() } += i }
        fun key(x: Float, y: Float, z: Float): Long = (floor(x / cell).toLong() and 0xFFFFF) or ((floor(y / cell).toLong() and 0xFFFFF) shl 20) or ((floor(z / cell).toLong() and 0xFFFFF) shl 40)
        fun near(x: Float, y: Float, z: Float, r: Float, out: ArrayList<Int>) {
            out.clear(); val n = kotlin.math.ceil(r / cell).toInt(); val cx = floor(x / cell).toLong(); val cy = floor(y / cell).toLong(); val cz = floor(z / cell).toLong()
            for (a in -n..n) for (b in -n..n) for (c in -n..n) {
                val k = ((cx + a) and 0xFFFFF) or (((cy + b) and 0xFFFFF) shl 20) or (((cz + c) and 0xFFFFF) shl 40)
                map[k]?.forEach { i -> val dx = pts[i * 3] - x; val dy = pts[i * 3 + 1] - y; val dz = pts[i * 3 + 2] - z; if (dx * dx + dy * dy + dz * dz <= r * r) out += i }
            }
        }
        fun nearest(x: Float, y: Float, z: Float, rmax: Float): Int {
            var best = -1; var bd = rmax * rmax; val n = kotlin.math.ceil(rmax / cell).toInt(); val cx = floor(x / cell).toLong(); val cy = floor(y / cell).toLong(); val cz = floor(z / cell).toLong()
            for (a in -n..n) for (b in -n..n) for (c in -n..n) {
                val k = ((cx + a) and 0xFFFFF) or (((cy + b) and 0xFFFFF) shl 20) or (((cz + c) and 0xFFFFF) shl 40)
                map[k]?.forEach { i -> val dx = pts[i * 3] - x; val dy = pts[i * 3 + 1] - y; val dz = pts[i * 3 + 2] - z; val d = dx * dx + dy * dy + dz * dz; if (d < bd) { bd = d; best = i } }
            }
            return best
        }
    }

    /** 頑健な平面の当てはめ。戻り値：中心(3), 法線(3), MAD（m）。点が足りなければ null */
    private fun fitPlane(P: FloatArray, idx: List<Int>, minP: Int): FloatArray? {
        var w = BooleanArray(idx.size) { true }; var res: FloatArray? = null
        repeat(5) {
            val use = idx.indices.filter { w[it] }; if (use.size < minP) return res
            val c = DoubleArray(3); for (i in use) for (a in 0..2) c[a] += P[idx[i] * 3 + a].toDouble() / use.size
            val M = DoubleArray(9)
            for (i in use) for (a in 0..2) for (b in 0..2) M[a * 3 + b] += (P[idx[i] * 3 + a] - c[a]) * (P[idx[i] * 3 + b] - c[b])
            val (ev, vec) = ScanBA.jacobiEigen(M, 3)
            var mi = 0; for (q in 1..2) if (ev[q] < ev[mi]) mi = q
            val n = doubleArrayOf(vec[mi], vec[3 + mi], vec[6 + mi])
            val r = idx.map { i -> abs((P[i * 3] - c[0]) * n[0] + (P[i * 3 + 1] - c[1]) * n[1] + (P[i * 3 + 2] - c[2]) * n[2]) }
            val rs = use.map { r[it] }.sorted(); val mad = 1.4826 * rs[rs.size / 2] + 1e-5
            w = BooleanArray(idx.size) { r[it] < 2.5 * mad + 0.0003 }
            res = floatArrayOf(c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), n[0].toFloat(), n[1].toFloat(), n[2].toFloat(), mad.toFloat())
        }
        return res
    }

    /** 上向きの面の高さの場で削る。戻り値：削った柱の数 */
    fun heightCap(fl: FloatArray, lo: IntArray, nn: IntArray, voxel: Float, m: Mesh, st: Samples, floorY: Float, imgs: List<ScanImg>): Int {
        if (st.plain) { lastLog += "plain: 実測で削らない\n"; return 0 }
        val nx = nn[0]; val ny = nn[1]; val nz = nn[2]; val p = m.positions; val nrm = vertexNormals(m)
        val roof = (0 until m.vertexCount).filter { nrm[it * 3 + 1] > UP && p[it * 3 + 1] > floorY + 0.02f }
        if (roof.isEmpty()) return 0
        // 屋根の頂点（xz の升目）
        val rc = 0.003f; val roofXZ = HashMap<Long, Float>()   // 升目 → 屋根の高さ（最大）
        fun k2(x: Float, z: Float) = (floor(x / rc).toLong() shl 32) or (floor(z / rc).toLong() and 0xFFFFFFFFL)
        for (v in roof) { val k = k2(p[v * 3], p[v * 3 + 2]); roofXZ[k] = max(roofXZ[k] ?: -1f, p[v * 3 + 1]) }
        fun roofAt(x: Float, z: Float): Float? { var best: Float? = null; for (a in -1..1) for (b in -1..1) { val k = ((floor(x / rc).toLong() + a) shl 32) or ((floor(z / rc).toLong() + b) and 0xFFFFFFFFL); roofXZ[k]?.let { best = max(best ?: -1f, it) } }; return best }
        // 屋根の下の確かな点
        val q = ArrayList<Float>(); val tmp = FloatArray(3)
        for (i in 0 until st.size) { if (!st.good(i) || st.nrm[i * 3 + 1] <= UP) continue; st.point(i, tmp)
            val r = roofAt(tmp[0], tmp[2]) ?: continue; val below = r - tmp[1]; if (below < -0.002f || below > 0.03f) continue
            q += tmp[0]; q += tmp[1]; q += tmp[2] }
        val Q = q.toFloatArray(); val nq = Q.size / 3
        if (nq < 4) { lastLog += "roof: points $nq\n"; return 0 }
        val cell = ROOF_R_M; val grid = HashMap<Long, ArrayList<Int>>()
        for (i in 0 until nq) grid.getOrPut((floor(Q[i * 3] / cell).toLong() shl 32) or (floor(Q[i * 3 + 2] / cell).toLong() and 0xFFFFFFFFL)) { ArrayList() } += i
        val before = fl.copyOf(); var capped = 0; val near = ArrayList<Int>()
        for (iz in 0 until nz) for (ix in 0 until nx) {
            val x = (ix + lo[0]) * voxel; val z = (iz + lo[2]) * voxel
            roofAt(x, z) ?: continue
            near.clear(); val gx = floor(x / cell).toLong(); val gz = floor(z / cell).toLong()
            for (a in -1..1) for (b in -1..1) grid[((gx + a) shl 32) or ((gz + b) and 0xFFFFFFFFL)]?.forEach { i -> val dx = Q[i * 3] - x; val dz = Q[i * 3 + 2] - z; if (dx * dx + dz * dz <= ROOF_R_M * ROOF_R_M) near += i }
            if (near.size < 4) continue
            // y = a dx + b dz + c（頑健）
            var w = BooleanArray(near.size) { true }; var cc = Double.NaN
            repeat(4) {
                val A = DoubleArray(9); val bb = DoubleArray(3); var cnt = 0
                for ((j, i) in near.withIndex()) { if (!w[j]) continue; cnt++; val r = doubleArrayOf((Q[i * 3] - x).toDouble(), (Q[i * 3 + 2] - z).toDouble(), 1.0)
                    for (u in 0..2) { bb[u] += r[u] * Q[i * 3 + 1]; for (v in 0..2) A[u * 3 + v] += r[u] * r[v] } }
                if (cnt < 4) return@repeat
                for (u in 0..2) A[u * 3 + u] += 1e-9
                val sol = ScanBA.solve(A, bb, 3) ?: return@repeat
                cc = sol[2]
                val res = near.map { i -> abs(Q[i * 3 + 1] - (sol[0] * (Q[i * 3] - x) + sol[1] * (Q[i * 3 + 2] - z) + sol[2])) }
                val sr = res.sorted(); val s = 1.4826 * sr[sr.size / 2] + 0.0003
                w = BooleanArray(near.size) { res[it] < 2.5 * s }
            }
            if (cc.isNaN()) continue
            var any = false
            for (iy in 0 until ny) { val y = (iy + lo[1]) * voxel; val cap = ((cc - y) * 1000 + CAP_MARGIN_MM).toFloat(); val id = (iz * ny + iy) * nx + ix; if (cap < fl[id]) { fl[id] = cap; any = true } }
            if (any) capped++
        }
        lastLog += "roof: verts ${roof.size} points $nq columns capped $capped restored ${ScanSil.restore(before, fl, nn, lo, voxel, imgs)}\n"
        return capped
    }

    /** 局所の平面で削る。pts：調整の 3D 点（x, y, z）。戻り値：使った平面の数 */
    fun pointCap(fl: FloatArray, lo: IntArray, nn: IntArray, voxel: Float, m: Mesh, ba: FloatArray, st: Samples?, floorY: Float, imgs: List<ScanImg>): Int {
        if (st?.plain == true) return 0
        val nx = nn[0]; val ny = nn[1]; val nz = nn[2]; val p = m.positions; val nrm = vertexNormals(m); val nv = m.vertexCount
        val all = ArrayList<Float>(); val tmp = FloatArray(3)
        for (i in 0 until ba.size / 3) if (ba[i * 3 + 1] > floorY + 0.004f) { all += ba[i * 3]; all += ba[i * 3 + 1]; all += ba[i * 3 + 2] }
        if (st != null) for (i in 0 until st.size) if (st.good(i)) { st.point(i, tmp); all += tmp[0]; all += tmp[1]; all += tmp[2] }
        val Q0 = all.toFloatArray()
        val vh = Hash3(p, 0.005f)
        // 面に結びつける（最寄りの頂点の法線に沿って −1.5〜25 mm 内側、横 8 mm 以内）
        val keep = ArrayList<Int>(); val qn = ArrayList<Int>()
        for (i in 0 until Q0.size / 3) {
            val j = vh.nearest(Q0[i * 3], Q0[i * 3 + 1], Q0[i * 3 + 2], 0.03f); if (j < 0) continue
            val dx = p[j * 3] - Q0[i * 3]; val dy = p[j * 3 + 1] - Q0[i * 3 + 1]; val dz = p[j * 3 + 2] - Q0[i * 3 + 2]
            val dep = dx * nrm[j * 3] + dy * nrm[j * 3 + 1] + dz * nrm[j * 3 + 2]
            val lat = sqrt(max(0f, dx * dx + dy * dy + dz * dz - dep * dep))
            if (dep > -0.0015f && dep < 0.025f && lat < 0.008f) { keep += i; qn += j }
        }
        val Q = FloatArray(keep.size * 3) { Q0[keep[it / 3] * 3 + it % 3] }
        val qh = Hash3(Q, PC_R_M)
        val cosN = cos(Math.toRadians(PC_NANG_DEG)).toFloat()
        // 5 mm おきの錨
        val seen = HashSet<Long>(); val anchors = ArrayList<Int>()
        for (v in 0 until nv) { if (p[v * 3 + 1] < floorY + PC_ANCHOR_MIN_M) continue
            val k = (floor(p[v * 3] / PC_SPACING_M).toLong() and 0xFFFFF) or ((floor(p[v * 3 + 1] / PC_SPACING_M).toLong() and 0xFFFFF) shl 20) or ((floor(p[v * 3 + 2] / PC_SPACING_M).toLong() and 0xFFFFF) shl 40)
            if (seen.add(k)) anchors += v }
        val near = ArrayList<Int>(); var planes = 0
        // v0.80.0：円柱で硬く削ると段差が残り、減らし・貼り付けが細切れになった（切れ端 263 → 2578）。
        // 錨ごとの平面の「削る値」を横の距離のガウスの重みで平均し、場と min を取る（なめらかにつなぐ）
        val SIG = 0.7f * PC_SPACING_M; val RL = 2f * SIG
        val wsum = HashMap<Int, Float>(); val csum = HashMap<Int, Float>()
        for (a in anchors) {
            qh.near(p[a * 3], p[a * 3 + 1], p[a * 3 + 2], PC_R_M, near)
            val ks = near.filter { i -> val j = qn[i]; nrm[j * 3] * nrm[a * 3] + nrm[j * 3 + 1] * nrm[a * 3 + 1] + nrm[j * 3 + 2] * nrm[a * 3 + 2] > cosN }
            if (ks.size < PC_MINP) continue
            val pl = fitPlane(Q, ks, PC_MINP) ?: continue
            var n0 = pl[3]; var n1 = pl[4]; var n2 = pl[5]
            val dn = n0 * nrm[a * 3] + n1 * nrm[a * 3 + 1] + n2 * nrm[a * 3 + 2]
            if (dn < 0) { n0 = -n0; n1 = -n1; n2 = -n2 }
            if (abs(dn) < cosN || pl[6] > PC_MAXMAD_M) continue
            val t = (p[a * 3] - pl[0]) * n0 + (p[a * 3 + 1] - pl[1]) * n1 + (p[a * 3 + 2] - pl[2]) * n2
            if (t < 0.0005f || t > PC_MAXCUT_M) continue
            planes++
            val ext = RL + t + 0.004f
            val i0 = IntArray(3) { max(0, floor((p[a * 3 + it] - ext) / voxel).toInt() - lo[it]) }
            val i1 = IntArray(3) { min(nn[it] - 1, floor((p[a * 3 + it] + ext) / voxel).toInt() + 1 - lo[it]) }
            for (iz in i0[2]..i1[2]) for (iy in i0[1]..i1[1]) for (ix in i0[0]..i1[0]) {
                val x = (ix + lo[0]) * voxel; val y = (iy + lo[1]) * voxel; val z = (iz + lo[2]) * voxel
                val s = (x - pl[0]) * n0 + (y - pl[1]) * n1 + (z - pl[2]) * n2
                if (s <= -0.003f || s >= t + 0.004f) continue
                val vx = x - p[a * 3]; val vy = y - p[a * 3 + 1]; val vz = z - p[a * 3 + 2]
                val along = vx * nrm[a * 3] + vy * nrm[a * 3 + 1] + vz * nrm[a * 3 + 2]
                val lt2 = max(0f, vx * vx + vy * vy + vz * vz - along * along)
                if (lt2 >= RL * RL) continue
                val w = kotlin.math.exp(-lt2 / (2 * SIG * SIG))
                val id = (iz * ny + iy) * nx + ix
                wsum[id] = (wsum[id] ?: 0f) + w; csum[id] = (csum[id] ?: 0f) + w * (-s * 1000 + CAP_MARGIN_MM)
            }
        }
        val before = fl.copyOf(); var cut = 0
        for ((id, w) in wsum) { if (w < 0.3f) continue; val cap = csum[id]!! / w; if (cap < fl[id]) { fl[id] = cap; cut++ } }
        lastLog += "planes: points ${keep.size} anchors ${anchors.size} planes $planes voxels $cut restored ${ScanSil.restore(before, fl, nn, lo, voxel, imgs)}\n"
        return planes
    }
}
