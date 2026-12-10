package com.myfilmcamera.scan3d

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 写真の特徴点と照合（v0.61.0：OpenCV をやめて Kotlin だけで）。
 * 特徴点は ScanSift（横 1280 の灰色、最大 5000 点、RootSIFT）。
 * 照合は「線の近くだけを探す」：ARCore の姿勢と箱の奥行きの範囲から、写真 a の点が写真 b に写りうる線分を出し、
 * その線分から EPI_PX 以内の点だけを候補にして、記述子の 1 位と 2 位の比（RATIO）で選ぶ。全探索より速く、取り違えが少ない。
 */
object ScanMatch {
    const val WORK_WIDTH = 1280
    const val FEATURES = 5000
    const val RATIO = 0.85f
    /** 検出の幅とコントラストの下限：作業環境で 1280・0.02 が 1920・0.04 より点が多く速かった（OpenCV の既定は画像を 2 倍に広げる分、点が多い） */
    const val DETECT_WIDTH = 1280
    const val CONTRAST = 0.02
    const val EPI_PX = 16.0
    private const val CELL = 16

    class Features(val kp: FloatArray, val des: FloatArray, val width: Int, val height: Int) {
        val count get() = kp.size / 2
    }

    /** ARGB の画素（w×h）を横 WORK_WIDTH の灰色（0〜1）に面積平均で縮めて特徴点を取る */
    fun extract(px: IntArray, w: Int, h: Int, detW: Int = DETECT_WIDTH, contrast: Double = CONTRAST): Features {
        val ow = min(detW, w); val oh = Math.round(ow.toDouble() * h / w).toInt()
        val g = FloatArray(ow * oh)
        val sx = w.toDouble() / ow; val sy = h.toDouble() / oh
        for (oy in 0 until oh) {
            val y0 = floor(oy * sy).toInt(); val y1 = max(y0 + 1, min(h, ceil((oy + 1) * sy).toInt()))
            for (ox in 0 until ow) {
                val x0 = floor(ox * sx).toInt(); val x1 = max(x0 + 1, min(w, ceil((ox + 1) * sx).toInt()))
                var s = 0; var n = 0
                for (y in y0 until y1) for (x in x0 until x1) {
                    val c = px[y * w + x]
                    s += (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8; n++
                }
                g[oy * ow + ox] = s / (255f * n)
            }
        }
        val f = ScanSift.detect(g, ow, oh, FEATURES, contrast)
        val s = WORK_WIDTH.toFloat() / ow
        for (i in f.kp.indices) f.kp[i] = (f.kp[i] + 0.5f) * s - 0.5f
        return Features(f.kp, f.des, WORK_WIDTH, Math.round(WORK_WIDTH.toDouble() * h / w).toInt())
    }

    /**
     * 組ごとに照合（並列）。rot・pos：カメラ→世界（CV の約束）、k：作業の幅での fx, fy, cx, cy（OpenCV の約束）、
     * zr：写真ごとの奥行きの範囲（近, 遠、m）。
     */
    fun match(f: List<Features>, pairs: List<kotlin.Pair<Int, Int>>, rot: List<FloatArray>, pos: List<FloatArray>,
              k: DoubleArray, zr: List<FloatArray>, threads: Int, progress: (Int, Int) -> Unit): List<ScanBA.Pair> {
        val grids = f.map { Grid(it) }
        val pool = Executors.newFixedThreadPool(threads)
        val done = AtomicInteger(0)
        val futs = pairs.map { (a, b) ->
            pool.submit<ScanBA.Pair?> {
                val ab = guided(f[a], f[b], grids[b], a, b, rot, pos, k, zr[a])
                val ba = guided(f[b], f[a], grids[a], b, a, rot, pos, k, zr[b])
                // 両方向で一致したものだけ
                val out = ArrayList<Int>()
                for (i in ab.indices) { val j = ab[i]; if (j >= 0 && ba[j] == i) { out += i; out += j } }
                progress(done.incrementAndGet(), pairs.size)
                if (out.size >= 60) ScanBA.Pair(a, b, out.toIntArray()) else null
            }
        }
        val res = futs.mapNotNull { it.get() }
        pool.shutdown()
        return res
    }

    /** 箱（中心 c、辺 size）が写る奥行きの範囲（近, 遠、m）。箱の 8 隅のカメラ座標の z の最小・最大 */
    fun zRange(rot: FloatArray, pos: FloatArray, c: FloatArray, size: Float): FloatArray {
        var lo = Float.MAX_VALUE; var hi = 0f; val h = size / 2
        for (m in 0 until 8) {
            val x = c[0] + (if (m and 1 != 0) h else -h) - pos[0]
            val y = c[1] + (if (m and 2 != 0) h else -h) - pos[1]
            val z = c[2] + (if (m and 4 != 0) h else -h) - pos[2]
            val zc = rot[2] * x + rot[5] * y + rot[8] * z
            lo = min(lo, zc); hi = max(hi, zc)
        }
        return floatArrayOf(max(0.05f, lo), max(0.1f, hi))
    }

    private class Grid(f: Features) {
        val gw = (f.width + CELL - 1) / CELL; val gh = (f.height + CELL - 1) / CELL
        val start = IntArray(gw * gh + 1); val idx = IntArray(f.count)
        init {
            val cell = IntArray(f.count) { cellOf(f.kp[it * 2], f.kp[it * 2 + 1]) }
            for (c in cell) start[c + 1]++
            for (i in 0 until gw * gh) start[i + 1] += start[i]
            val fill = start.copyOf()
            for (i in cell.indices) idx[fill[cell[i]]++] = i
        }
        fun cellOf(x: Float, y: Float): Int {
            val cx = (x / CELL).toInt().coerceIn(0, gw - 1); val cy = (y / CELL).toInt().coerceIn(0, gh - 1)
            return cy * gw + cx
        }
    }

    /** a の各点に b の点の番号（なければ −1） */
    private fun guided(fa: Features, fb: Features, gb: Grid, a: Int, b: Int, rot: List<FloatArray>, pos: List<FloatArray>,
                       k: DoubleArray, z: FloatArray): IntArray {
        val out = IntArray(fa.count) { -1 }
        val Ra = rot[a]; val Rb = rot[b]; val pa = pos[a]; val pb = pos[b]
        // b のカメラでの a の中心と、a の向きを b に直す回転
        val ob = DoubleArray(3) { r -> (Rb[r] * (pa[0] - pb[0]) + Rb[3 + r] * (pa[1] - pb[1]) + Rb[6 + r] * (pa[2] - pb[2])).toDouble() }
        val M = DoubleArray(9) { val r = it / 3; val c = it % 3; (Rb[r] * Ra[c] + Rb[3 + r] * Ra[3 + c] + Rb[6 + r] * Ra[6 + c]).toDouble() }
        val fx = k[0]; val fy = k[1]; val cx = k[2]; val cy = k[3]
        val seen = IntArray(fb.count) { -1 }
        val p0 = DoubleArray(2); val p1 = DoubleArray(2)
        fun proj(d: DoubleArray, zz: Double, o: DoubleArray): Boolean {
            val X = ob[0] + d[0] * zz; val Y = ob[1] + d[1] * zz; val Z = ob[2] + d[2] * zz
            if (Z < 0.02) return false
            o[0] = fx * X / Z + cx; o[1] = fy * Y / Z + cy; return true
        }
        val d = DoubleArray(3)
        for (i in 0 until fa.count) {
            val u = (fa.kp[i * 2] - cx) / fx; val v = (fa.kp[i * 2 + 1] - cy) / fy
            for (r in 0..2) d[r] = M[r * 3] * u + M[r * 3 + 1] * v + M[r * 3 + 2]
            var zn = z[0].toDouble(); val zf = z[1].toDouble()
            // b の前に出るまで近い端を進める
            var okN = proj(d, zn, p0)
            if (!okN) { var t = zn; while (t < zf && !proj(d, t, p0)) t += (zf - zn) / 16; zn = t; okN = proj(d, zn, p0) }
            if (!okN || !proj(d, zf, p1)) continue
            val lx = p1[0] - p0[0]; val ly = p1[1] - p0[1]; val len = sqrt(lx * lx + ly * ly)
            val nx = if (len > 1e-6) -ly / len else 0.0; val ny = if (len > 1e-6) lx / len else 1.0
            val steps = max(1, ceil(len / CELL).toInt())
            var best = Float.MAX_VALUE; var second = Float.MAX_VALUE; var bi = -1
            for (s in 0..steps) {
                val x = p0[0] + lx * s / steps; val y = p0[1] + ly * s / steps
                if (x < -EPI_PX || y < -EPI_PX || x > fb.width + EPI_PX || y > fb.height + EPI_PX) continue
                val gx = (x / CELL).toInt(); val gy = (y / CELL).toInt()
                for (yy in gy - 1..gy + 1) {
                    if (yy < 0 || yy >= gb.gh) continue
                    for (xx in gx - 1..gx + 1) {
                        if (xx < 0 || xx >= gb.gw) continue
                        val c = yy * gb.gw + xx
                        for (q in gb.start[c] until gb.start[c + 1]) {
                            val j = gb.idx[q]
                            if (seen[j] == i) continue
                            seen[j] = i
                            val qx = fb.kp[j * 2] - p0[0]; val qy = fb.kp[j * 2 + 1] - p0[1]
                            if (abs(qx * nx + qy * ny) > EPI_PX) continue
                            val along = if (len > 1e-6) (qx * lx + qy * ly) / len else 0.0
                            if (along < -EPI_PX || along > len + EPI_PX) continue
                            var dist = 0f
                            val oa = i * 128; val obb = j * 128
                            for (t in 0 until 128) { val e = fa.des[oa + t] - fb.des[obb + t]; dist += e * e }
                            if (dist < best) { second = best; best = dist; bi = j } else if (dist < second) second = dist
                        }
                    }
                }
            }
            if (bi >= 0 && best < RATIO * RATIO * second) out[i] = bi
        }
        return out
    }
}
