package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.77.0：静止画を「消さずに直す」。
 *
 * 静止画は撮った時刻の姿勢が補間でしか分からず（実機 Scan_20261213_203446 で同じ写真のプレビューと 3〜10°・28〜68 mm 違う）、
 * 露出も物に合わせて上げるので色がプレビューと合わない。そのまま使うと輪郭の交わりで物が全部削られた（hull kept 0）。
 * そこで 1 枚ごとに
 *  1) 形：静止画の特徴点を同じ写真のプレビューの特徴点（調整で 3D 点がついたもの）と照合し、3D→2D で姿勢を直す（RANSAC＋再調整）
 *  2) 色：対応する点の色から、色ごとのトーンの曲線（log の 1 次式）を求め、静止画の色をプレビューの色にそろえる
 *  3) 直せない（照合が足りない・白とびが多い）ときは、捨てずにプレビューの写真（調整済みの姿勢）に置き換える
 */
object ScanStillFix {
    /** 白とびとみなす値、白とびの割合の上限（ほぼ真っ白な静止画は照合せずにプレビューへ。実機 203446 のバックテストで 0.25 より 1.0 が良かった） */
    const val CLIP_LEVEL = 250
    val MAX_CLIP = (System.getProperty("s3d.maxclip") ?: "0.95").toFloat()
    const val MIN_INLIERS = 30
    const val INLIER_PX = 3.0
    const val MIN_COLOR = 20

    class Fix(val pose: Pose?, val lut: Array<IntArray>?, val inliers: Int, val clip: Float, val reason: String)

    /** 白とびの割合（4 画素おき） */
    fun clipFrac(px: IntArray, w: Int, h: Int): Float {
        var n = 0; var c = 0; var y = 0
        while (y < h) { var x = 0; while (x < w) { val p = px[y * w + x]; n++
            if (max(max((p shr 16) and 255, (p shr 8) and 255), p and 255) >= CLIP_LEVEL) c++; x += 4 }; y += 4 }
        return c.toFloat() / max(1, n)
    }

    /**
     * prevF：プレビューの特徴点（作業の幅）、obs3d：その 3D（ScanBA.Result.obs3d の 1 枚分）、prevPx：プレビューの画素、
     * stillPx：静止画の画素（どの幅でもよい）、k：作業の幅の fx, fy, cx, cy, k1, k2（OpenCV の約束）、inits：姿勢の初期値（カメラ→世界）
     */
    fun fix(prevF: ScanMatch.Features, obs3d: FloatArray, prevPx: IntArray, pw: Int, ph: Int,
            stillPx: IntArray, sw: Int, sh: Int, k: DoubleArray, inits: List<Pose>, seed: Long): Fix {
        val clip = clipFrac(stillPx, sw, sh)
        if (clip > MAX_CLIP) return Fix(null, null, 0, clip, "clip")
        val sf = ScanMatch.extract(stillPx, sw, sh)
        val m = ScanMatch.mutual(prevF, sf)
        val x3 = HashMap<Int, FloatArray>()
        var j = 0; while (j < obs3d.size) { x3[obs3d[j].toInt()] = floatArrayOf(obs3d[j + 1], obs3d[j + 2], obs3d[j + 3]); j += 4 }
        val X = ArrayList<FloatArray>(); val uv = ArrayList<FloatArray>(); val pi = ArrayList<Int>(); val si = ArrayList<Int>()
        var q = 0
        while (q < m.size) {
            val a = m[q]; val b = m[q + 1]; q += 2
            val p = x3[a] ?: continue
            X += p; uv += floatArrayOf(sf.kp[b * 2], sf.kp[b * 2 + 1]); pi += a; si += b
        }
        if (X.size < MIN_INLIERS) return Fix(null, null, X.size, clip, "few ${X.size}")
        val reg = register(X, uv, k, inits, seed) ?: return Fix(null, null, 0, clip, "noreg ${X.size}")
        val (pose, inl) = reg
        if (inl.size < MIN_INLIERS) return Fix(null, null, inl.size, clip, "inl ${inl.size}/${X.size}")
        val lut = toneLut(prevPx, pw, ph, prevF.kp, stillPx, sw, sh, sf.kp, inl.map { pi[it] }, inl.map { si[it] })
            ?: return Fix(null, null, inl.size, clip, "color")
        return Fix(pose, lut, inl.size, clip, "ok ${inl.size}/${X.size}")
    }

    // ---------------------------------------------------------------- 姿勢

    private fun project(R: DoubleArray, t: DoubleArray, p: FloatArray, k: DoubleArray, out: DoubleArray): Boolean {
        val x = R[0] * p[0] + R[1] * p[1] + R[2] * p[2] + t[0]; val y = R[3] * p[0] + R[4] * p[1] + R[5] * p[2] + t[1]
        val z = R[6] * p[0] + R[7] * p[1] + R[8] * p[2] + t[2]
        if (z <= 1e-4) return false
        val a = x / z; val b = y / z; val r2 = a * a + b * b; val d = 1 + k[4] * r2 + k[5] * r2 * r2
        out[0] = k[0] * a * d + k[2]; out[1] = k[1] * b * d + k[3]; return true
    }

    private fun err(R: DoubleArray, t: DoubleArray, p: FloatArray, u: FloatArray, k: DoubleArray, o: DoubleArray): Double =
        if (!project(R, t, p, k, o)) 1e9 else sqrt((o[0] - u[0]) * (o[0] - u[0]) + (o[1] - u[1]) * (o[1] - u[1]))

    /** idx の点で Gauss-Newton（Huber の重み、hub px）。cam_from_world の R, t を直す */
    private fun gn(R0: DoubleArray, t0: DoubleArray, X: List<FloatArray>, uv: List<FloatArray>, idx: List<Int>, k: DoubleArray, iters: Int, hub: Double): kotlin.Pair<DoubleArray, DoubleArray>? {
        var R = R0; var t = t0; val o = DoubleArray(2); val o2 = DoubleArray(2)
        repeat(iters) {
            val H = DoubleArray(36); val g = DoubleArray(6)
            val J = DoubleArray(12)
            for (i in idx) {
                if (!project(R, t, X[i], k, o)) continue
                val rx = o[0] - uv[i][0]; val ry = o[1] - uv[i][1]
                val e = sqrt(rx * rx + ry * ry); val w = if (e < hub) 1.0 else hub / e
                for (p in 0 until 6) {
                    val d = DoubleArray(6); d[p] = 1e-6
                    val dR = ScanBA.rodrigues(d[0], d[1], d[2]); val Rn = ScanBA.mul3(dR, R)
                    val tn = DoubleArray(3) { r -> dR[r * 3] * t[0] + dR[r * 3 + 1] * t[1] + dR[r * 3 + 2] * t[2] + d[3 + r] }
                    if (!project(Rn, tn, X[i], k, o2)) return null
                    J[p] = (o2[0] - o[0]) / 1e-6; J[6 + p] = (o2[1] - o[1]) / 1e-6
                }
                for (a in 0 until 6) { g[a] -= w * (J[a] * rx + J[6 + a] * ry); for (b in 0 until 6) H[a * 6 + b] += w * (J[a] * J[b] + J[6 + a] * J[6 + b]) }
            }
            for (a in 0 until 6) H[a * 6 + a] = H[a * 6 + a] * 1.001 + 1e-6
            val d = ScanBA.solve(H, g, 6) ?: return null
            val dR = ScanBA.rodrigues(d[0], d[1], d[2]); val Rn = ScanBA.mul3(dR, R)
            t = DoubleArray(3) { r -> dR[r * 3] * t[0] + dR[r * 3 + 1] * t[1] + dR[r * 3 + 2] * t[2] + d[3 + r] }; R = Rn
            if (abs(d[0]) + abs(d[1]) + abs(d[2]) < 1e-7 && abs(d[3]) + abs(d[4]) + abs(d[5]) < 1e-7) return R to t
        }
        return R to t
    }

    /** RANSAC（3 点で初期値から直す）→ 残った点で再調整。戻り値：カメラ→世界の姿勢と、残った対応の番号 */
    fun register(X: List<FloatArray>, uv: List<FloatArray>, k: DoubleArray, inits: List<Pose>, seed: Long): kotlin.Pair<Pose, List<Int>>? {
        val n = X.size; val rnd = java.util.Random(seed); val o = DoubleArray(2)
        fun inliers(R: DoubleArray, t: DoubleArray, thr: Double) = (0 until n).filter { err(R, t, X[it], uv[it], k, o) < thr }
        var bestR: DoubleArray? = null; var bestT: DoubleArray? = null; var best = emptyList<Int>()
        for (init in inits) {
            val R0 = DoubleArray(9) { val r = it / 3; val c = it % 3; init.r[c * 3 + r].toDouble() }
            val t0 = DoubleArray(3) { r -> -(R0[r * 3] * init.t[0] + R0[r * 3 + 1] * init.t[1] + R0[r * 3 + 2] * init.t[2]) }
            run { val i0 = inliers(R0, t0, 8.0); if (i0.size > best.size) { best = i0; bestR = R0; bestT = t0 } }
            repeat(150) {
                val s = IntArray(4) { rnd.nextInt(n) }.distinct(); if (s.size < 3) return@repeat
                val (R, t) = gn(R0, t0, X, uv, s, k, 8, 1e9) ?: return@repeat
                val inl = inliers(R, t, 8.0)
                if (inl.size > best.size) { best = inl; bestR = R; bestT = t }
            }
        }
        var R = bestR ?: return null; var t = bestT!!
        if (best.size < 4) return null
        for (thr in doubleArrayOf(8.0, 5.0, INLIER_PX, INLIER_PX)) {
            val (R2, t2) = gn(R, t, X, uv, best, k, 10, 1.0) ?: break
            R = R2; t = t2; best = inliers(R, t, thr)
            if (best.size < 4) return null
        }
        val rot = FloatArray(9) { val r = it / 3; val c = it % 3; R[c * 3 + r].toFloat() }
        val pos = FloatArray(3) { a -> (-(R[a] * t[0] + R[3 + a] * t[1] + R[6 + a] * t[2])).toFloat() }
        return Pose(rot, pos) to best
    }

    // ---------------------------------------------------------------- 色

    private fun mean5(px: IntArray, w: Int, h: Int, x: Float, y: Float, out: FloatArray): Boolean {
        val cx = Math.round(x); val cy = Math.round(y)
        if (cx < 2 || cy < 2 || cx >= w - 2 || cy >= h - 2) return false
        out.fill(0f)
        for (dy in -2..2) for (dx in -2..2) { val c = px[(cy + dy) * w + cx + dx]; out[0] += (c shr 16) and 255; out[1] += (c shr 8) and 255; out[2] += c and 255 }
        for (i in 0..2) out[i] /= 25f
        return true
    }

    /** 対応点の色から、静止画→プレビューの色ごとの曲線 p = e^b · s^a（256 段の表） */
    fun toneLut(prevPx: IntArray, pw: Int, ph: Int, prevKp: FloatArray, stillPx: IntArray, sw: Int, sh: Int, stillKp: FloatArray,
                pIdx: List<Int>, sIdx: List<Int>): Array<IntArray>? {
        val wk = ScanMatch.WORK_WIDTH.toFloat(); val sp = pw / wk; val ss = sw / wk
        val a = FloatArray(3); val b = FloatArray(3)
        val ls = Array(3) { ArrayList<Double>() }; val lp = Array(3) { ArrayList<Double>() }
        for (q in pIdx.indices) {
            if (!mean5(prevPx, pw, ph, prevKp[pIdx[q] * 2] * sp, prevKp[pIdx[q] * 2 + 1] * sp, a)) continue
            if (!mean5(stillPx, sw, sh, stillKp[sIdx[q] * 2] * ss, stillKp[sIdx[q] * 2 + 1] * ss, b)) continue
            if (min(a[0], min(a[1], a[2])) < 3f || max(a[0], max(a[1], a[2])) > 250f) continue
            if (min(b[0], min(b[1], b[2])) < 3f || max(b[0], max(b[1], b[2])) > 245f) continue
            for (c in 0..2) { ls[c] += ln(b[c].toDouble()); lp[c] += ln(a[c].toDouble()) }
        }
        if (ls[0].size < MIN_COLOR) return null
        return Array(3) { c ->
            val n = ls[c].size; val mx = ls[c].average(); val my = lp[c].average()
            var sxy = 0.0; var sxx = 0.0
            for (i in 0 until n) { sxy += (ls[c][i] - mx) * (lp[c][i] - my); sxx += (ls[c][i] - mx) * (ls[c][i] - mx) }
            val slope = (if (sxx > 1e-6) sxy / sxx else 1.0).coerceIn(0.5, 2.0)
            val icpt = my - slope * mx
            IntArray(256) { v -> if (v == 0) 0 else exp(icpt + slope * ln(v.toDouble())).toInt().coerceIn(0, 255) }
        }
    }

    fun applyLut(px: IntArray, lut: Array<IntArray>) {
        for (i in px.indices) { val c = px[i]
            px[i] = (c and -0x1000000) or (lut[0][(c shr 16) and 255] shl 16) or (lut[1][(c shr 8) and 255] shl 8) or lut[2][c and 255] }
    }

    fun log(f: List<Fix>): String {
        val ok = f.count { it.pose != null }
        val why = f.filter { it.pose == null }.groupingBy { it.reason.substringBefore(' ') }.eachCount()
        return "stillfix used $ok/${f.size} preview ${f.size - ok} $why clip avg %.2f inliers avg %.0f\n".format(
            f.map { it.clip }.average(), f.filter { it.pose != null }.map { it.inliers }.average().let { if (it.isNaN()) 0.0 else it })
    }
}
