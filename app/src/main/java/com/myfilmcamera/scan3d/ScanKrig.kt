package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.77.1：輪郭の交わりを基準点で直す（測量の考え方：輪郭は物の外側の上限、調整の 3D 点は精度つきの実測）。
 *
 * 輪郭の交わりは、どの写真からも真横に見えない平らな面がふくらむ（実機 203446 で基準点が面の 2〜4 mm 内側）。
 * 基準点ごとの残差 r（点 − 面、外向き法線の向き）から、単純クリギングで面全体の補正の場を作り、頂点を法線の向きに動かす。
 *  - 共分散：s²·exp(−d²/2ρ²)（ρ = RANGE_M）。ナゲット：点の精度 σ_p²（交会角から）＋ σ0²
 *  - 外れ値：残差の中央値から 3·MAD を超える点は使わない
 *  - 輪郭の交わりは上限なので、外向きの補正は CLAMP_OUT_M まで
 * 手元の検証（実機 203446、検証写真の半分は調整に使わず）：基準点の 1 点抜きの誤差 3.6 → 1.8 mm、検証写真の輪郭 1.9 → 1.8 mm。
 */
object ScanKrig {
    const val MIN_RIM = 20 // 縁の点がこれより少なければクリギングを使わない
    const val RANGE_M = 0.030f
    const val CLAMP_OUT_M = 0.0005f
    const val SIGMA0_M = 0.0005
    const val MAX_SIGMA_M = 0.002f
    const val MIN_TRACK = 3
    const val PX_SIGMA = 0.7
    // v0.77.2：輪郭の縁を「残差 0 の実測」として足す（実機 Scan_20261214_184301：裏板が 5〜6 mm 引っ込んだ箱で、
    // 基準点の凹みが 30 mm の範囲で縁まで広がり、検証写真の輪郭が 2〜2.5 mm 細くなった）
    // 輪郭が通る写真が「使った写真の RIM_FRAC」以上の頂点を縁とする。実機 184301（58 枚）で 8・12・16 枚を比べ、
    // 偶数の検証写真で選んで 16 枚（≒0.27）、奇数で確認：基準点 0.85→1.02 mm、輪郭 2.12→1.02 mm、写真の明暗の段差で見た細り +2.5→+1.0 mm
    const val RIM_FRAC = 0.27f
    const val RIM_GRID_M = 0.010f  // 縁の点を間引く升目
    const val RIM_SIGMA_M = 0.0007

    /** 調整の 3D 点（写真ごとの obs3d）から基準点 (x, y, z, σ) を作る。fx は作業の幅の焦点距離、pos はカメラの位置 */
    fun controlPoints(obs3d: List<FloatArray>, pos: List<FloatArray>, fx: Double): List<FloatArray> {
        val tracks = HashMap<Triple<Int, Int, Int>, ArrayList<Int>>()
        val xyz = HashMap<Triple<Int, Int, Int>, FloatArray>()
        for ((i, a) in obs3d.withIndex()) {
            var j = 0
            while (j < a.size) {
                val k = Triple(a[j + 1].toRawBits(), a[j + 2].toRawBits(), a[j + 3].toRawBits())
                tracks.getOrPut(k) { ArrayList() } += i; xyz[k] = floatArrayOf(a[j + 1], a[j + 2], a[j + 3]); j += 4
            }
        }
        val out = ArrayList<FloatArray>()
        for ((k, cams) in tracks) {
            if (cams.size < MIN_TRACK) continue
            val p = xyz[k]!!
            val dirs = cams.map { c -> val d = FloatArray(3) { pos[c][it] - p[it] }; val l = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]); floatArrayOf(d[0] / l, d[1] / l, d[2] / l, l) }
            var th = 0.0
            for (a in dirs.indices) for (b in a + 1 until dirs.size) {
                val c = (dirs[a][0] * dirs[b][0] + dirs[a][1] * dirs[b][1] + dirs[a][2] * dirs[b][2]).toDouble().coerceIn(-1.0, 1.0)
                th = max(th, acos(c))
            }
            val z = dirs.map { it[3] }.average()
            val sig = PX_SIGMA * z / fx / max(sin(th), 1e-3)
            if (sig < MAX_SIGMA_M) out += floatArrayOf(p[0], p[1], p[2], sig.toFloat())
        }
        return out
    }

    /** 頂点を動かす。戻り値はログ */
    fun apply(m: Mesh, ctrl: List<FloatArray>, floorY: Float, rimAt: ((Float, Float, Float) -> Int)? = null): String {
        val p = m.positions; val nv = m.vertexCount
        if (nv == 0) return ""
        // 外向きの頂点法線（面から）
        val nrm = FloatArray(p.size); val idx = m.indices
        for (t in 0 until idx.size / 3) {
            val a = idx[t * 3]; val b = idx[t * 3 + 1]; val c = idx[t * 3 + 2]
            val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
            val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            for (v in intArrayOf(a, b, c)) { nrm[v * 3] += nx; nrm[v * 3 + 1] += ny; nrm[v * 3 + 2] += nz }
        }
        val cen = FloatArray(3); for (v in 0 until nv) for (c in 0..2) cen[c] += p[v * 3 + c] / nv
        var dot = 0.0
        for (v in 0 until nv) {
            val l = sqrt(nrm[v * 3] * nrm[v * 3] + nrm[v * 3 + 1] * nrm[v * 3 + 1] + nrm[v * 3 + 2] * nrm[v * 3 + 2]) + 1e-12f
            for (c in 0..2) nrm[v * 3 + c] /= l
            for (c in 0..2) dot += (p[v * 3 + c] - cen[c]) * nrm[v * 3 + c]
        }
        if (dot < 0) for (i in nrm.indices) nrm[i] = -nrm[i]
        val lo = FloatArray(3) { Float.MAX_VALUE }; val hi = FloatArray(3) { -Float.MAX_VALUE }
        for (v in 0 until nv) for (c in 0..2) { lo[c] = min(lo[c], p[v * 3 + c]); hi[c] = max(hi[c], p[v * 3 + c]) }
        // 基準点の残差
        val P = ArrayList<FloatArray>(); val R = ArrayList<Double>(); val S = ArrayList<Double>()
        for (q in ctrl) {
            if ((0..2).any { q[it] < lo[it] - 0.002f || q[it] > hi[it] + 0.002f } || q[1] < floorY + 0.008f) continue
            var best = -1; var bd = Float.MAX_VALUE
            for (v in 0 until nv) { val dx = p[v * 3] - q[0]; val dy = p[v * 3 + 1] - q[1]; val dz = p[v * 3 + 2] - q[2]; val d = dx * dx + dy * dy + dz * dz; if (d < bd) { bd = d; best = v } }
            val r = ((q[0] - p[best * 3]) * nrm[best * 3] + (q[1] - p[best * 3 + 1]) * nrm[best * 3 + 1] + (q[2] - p[best * 3 + 2]) * nrm[best * 3 + 2]).toDouble()
            if (abs(r) < 0.010) { P += q; R += r; S += q[3].toDouble() }
        }
        if (R.size < 5) return "krig points ${R.size} < 5, not used\n"
        val med = R.sorted()[R.size / 2]; val mad = 1.4826 * R.map { abs(it - med) }.sorted()[R.size / 2] + 1e-4
        val keep = R.indices.filter { abs(R[it] - med) < 3 * mad }
        val n = keep.size
        if (n < 5) return "krig points $n < 5, not used\n"
        val nf = n
        val rf = DoubleArray(nf) { R[keep[it]] }
        val mean = rf.average(); val s2 = max(rf.sumOf { (it - mean) * (it - mean) } / nf, 1e-8)
        val pts = ArrayList(keep.map { P[it] }); val sig = ArrayList(keep.map { S[it] })
        // 縁の点（残差 0）：升目ごとに 1 点
        var nRim = 0
        if (rimAt != null) {
            val rimViews = (System.getProperty("s3d.rimv")?.toInt()) ?: max(3, Math.round(RIM_FRAC * (ScanSil.lastGood?.size ?: 0)))
            val cells = HashSet<Long>()
            for (v in 0 until nv) {
                val x = p[v * 3]; val y = p[v * 3 + 1]; val z = p[v * 3 + 2]
                if (y < floorY + 0.008f || rimAt(x, y, z) < rimViews) continue
                fun c(a: Float) = kotlin.math.floor(a / RIM_GRID_M).toLong() and 0xFFFFF
                val key = c(x) or (c(y) shl 20) or (c(z) shl 40)
                if (!cells.add(key)) continue
                // 基準点のすぐ近く（升目の半分）には置かない（基準点の実測を優先）
                if (pts.subList(0, nf).any { q -> val dx = q[0] - x; val dy = q[1] - y; val dz = q[2] - z; dx * dx + dy * dy + dz * dz < RIM_GRID_M * RIM_GRID_M * 0.25f }) continue
                pts += floatArrayOf(x, y, z, RIM_SIGMA_M.toFloat()); sig += RIM_SIGMA_M; nRim++
            }
        }
        // v0.79.1：縁が足りないと、1 面の凹み（基準点）だけが 30 mm の範囲で全体を引っ込める（実機 201958：縁 0・平均 3.3 mm 動かした）。
        // HANDOFF の決定「凹みと縁は両方そろって 1 つのクリギング」に合わせ、縁が少なければ使わない
        if (rimAt != null && nRim < MIN_RIM) return "krig rim $nRim < $MIN_RIM, points $n, not used\n"
        val nAll = pts.size
        val r = DoubleArray(nAll) { if (it < nf) rf[it] else 0.0 }
        val rho2 = 2.0 * RANGE_M * RANGE_M
        fun cov(a: FloatArray, bx: Float, by: Float, bz: Float): Double { val dx = a[0] - bx; val dy = a[1] - by; val dz = a[2] - bz; return s2 * exp(-(dx * dx + dy * dy + dz * dz) / rho2) }
        val C = DoubleArray(nAll * nAll) { val i = it / nAll; val j = it % nAll; cov(pts[i], pts[j][0], pts[j][1], pts[j][2]) + if (i == j) sig[i] * sig[i] + SIGMA0_M * SIGMA0_M else 0.0 }
        val w = ScanBA.solve(C, r, nAll) ?: return "krig solve failed\n"
        // 1 点抜きの誤差（Dubrule）：e_i = w_i / (C⁻¹)_ii
        var looIn = 0; val looAbs = DoubleArray(n)
        for (i in 0 until n) {
            val e = DoubleArray(nAll); e[i] = 1.0
            val col = ScanBA.solve(C, e, nAll) ?: continue
            looAbs[i] = abs(w[i] / col[i]); if (looAbs[i] <= 0.003) looIn++
        }
        var moved = 0.0; var outMax = 0f
        for (v in 0 until nv) {
            var d = 0.0
            for (i in 0 until nAll) d += cov(pts[i], p[v * 3], p[v * 3 + 1], p[v * 3 + 2]) * w[i]
            val dd = min(d.toFloat(), CLAMP_OUT_M)
            for (c in 0..2) p[v * 3 + c] += dd * nrm[v * 3 + c]
            moved += abs(dd); outMax = max(outMax, dd)
        }
        return "krig rim %d, points %d r med %.2f |r| med %.2f mm -> LOO |e| med %.2f mm in3 %.2f, mean move %.2f mm\n".format(
            nRim, n, rf.sorted()[n / 2] * 1000, rf.map { abs(it) }.sorted()[n / 2] * 1000, looAbs.sorted()[n / 2] * 1000, looIn.toFloat() / n, moved / nv * 1000)
    }
}
