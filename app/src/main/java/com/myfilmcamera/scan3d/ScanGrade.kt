package com.myfilmcamera.scan3d

import kotlin.math.max
import kotlin.math.sqrt

/**
 * v0.121.0：特徴点（三角点）の等級。枚数ではなく、予測誤差 σ＝「視線の交わり方だけで決まる誤差（1 画素あたり）× その点の残差」[m] で決める。
 *
 * 1 級 σ≤1 mm、2 級 σ≤3 mm、3 級 それより大きい。箱とマグの面からのずれで 1〜8 段と連続の重みを比べ、2 段で効果のほとんど（面の位置の誤差
 * 0.46→0.31、0.50→0.29 mm）が出て、3 段より細かくしても変わらなかった。2 級と 3 級を分けるのは、使い道が違うため（3 級は地面の傾き・ふたに使わず、床の高さでは重みを下げ、物の範囲の目安にだけ同じ重みで使う）。
 * 撮影位置の計算には使わない：等級で点を絞ると、検査用の点の誤差が 3 記録とも増えた（画素の誤差で解けば、不確かな点の影響は自動的に小さくなる）
 */
object ScanGrade {
    const val G1_M = 0.001f; const val G2_M = 0.003f
    const val PX_MIN = 0.35          // 残差の下限（作業の幅の px）。2 枚だけの点は残差が偶然 0 に近くなる
    const val BIG = 0.01f            // 大きな物では、物の大きさのこの割合までを 2 級とみなす
    const val MAX_SHIFT_M = 0.02     // 交会し直した点がこれより動いたら、元のまま
    private val WEIGHT = floatArrayOf(1f, 0.25f, 0.04f)

    fun weight(sigma: Float) = WEIGHT[if (sigma <= G1_M) 0 else if (sigma <= G2_M) 1 else 2]
    /** 2 級までの点だけ。等級が無ければ（同時の調整に失敗したとき）全部 */
    fun upper(xyz: FloatArray, sigma: FloatArray, size: Float): FloatArray { if (sigma.size * 3 != xyz.size) return xyz; val lim = max(G2_M, BIG * size)
        val id = sigma.indices.filter { sigma[it] <= lim }; return FloatArray(id.size * 3) { xyz[id[it / 3] * 3 + it % 3] } }

    /** 1 級の点だけ */
    fun sure(xyz: FloatArray, sigma: FloatArray): FloatArray { val id = sigma.indices.filter { sigma[it] <= G1_M }; return FloatArray(id.size * 3) { xyz[id[it / 3] * 3 + it % 3] } }

    /** 視線の正規行列 A＝Σ(I−ddᵀ)/z² から、1 画素の誤差で点がいちばん悪い向きに動く量 [m] */
    fun spread(A: DoubleArray, f: Double): Double { val I = ScanJointBA.inv3(A) ?: return 9.9; var v = doubleArrayOf(0.5, 0.6, 0.62); var l = 0.0
        repeat(30) { val w = DoubleArray(3) { r -> (0..2).sumOf { I[r * 3 + it] * v[it] } }; l = sqrt(w.sumOf { it * it }); if (l <= 0) return 9.9; for (i in 0..2) v[i] = w[i] / l }
        return sqrt(l) / f }

    /**
     * 撮影位置を from から to へ直したあと、点を同じ視線（カメラから見た向き）で交会し直す。点の並び・等級はそのまま。戻り値は xyz と obs3d
     */
    fun move(xyz: FloatArray, obs3d: List<FloatArray>, from: List<Pose>, to: List<Pose>): Pair<FloatArray, List<FloatArray>> {
        fun key(a: FloatArray, j: Int) = Triple(a[j].toRawBits(), a[j + 1].toRawBits(), a[j + 2].toRawBits())
        val id = HashMap<Triple<Int, Int, Int>, Int>(); for (t in 0 until xyz.size / 3) id[key(xyz, t * 3)] = t
        val A = Array(xyz.size / 3) { DoubleArray(9) }; val b = Array(xyz.size / 3) { DoubleArray(3) }; val n = IntArray(xyz.size / 3); val c = FloatArray(3); val w = FloatArray(3)
        for ((i, o) in obs3d.withIndex()) for (j in 0 until o.size / 4) { val t = id[key(o, j * 4 + 1)] ?: continue
            from[i].toCam(o[j * 4 + 1], o[j * 4 + 2], o[j * 4 + 3], c); to[i].toWorld(c[0], c[1], c[2], w); val p = to[i].t
            val d = DoubleArray(3) { (w[it] - p[it]).toDouble() }; val z2 = d.sumOf { it * it }; if (z2 < 1e-6) continue; n[t]++
            for (r in 0..2) for (k in 0..2) { val m = ((if (r == k) 1.0 else 0.0) - d[r] * d[k] / z2) / z2; A[t][r * 3 + k] += m; b[t][r] += m * p[k] } }
        val out = xyz.copyOf()
        for (t in n.indices) { if (n[t] < 2) continue; val I = ScanJointBA.inv3(A[t]) ?: continue; val q = DoubleArray(3) { r -> (0..2).sumOf { I[r * 3 + it] * b[t][it] } }
            if (sqrt((0..2).sumOf { (q[it] - xyz[t * 3 + it]).let { v -> v * v } }) < MAX_SHIFT_M) for (r in 0..2) out[t * 3 + r] = q[r].toFloat() }
        return out to obs3d.map { o -> val r = o.copyOf(); for (j in 0 until o.size / 4) id[key(o, j * 4 + 1)]?.let { t -> for (k in 0..2) r[j * 4 + 1 + k] = out[t * 3 + k] }; r }
    }
}
