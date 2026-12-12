package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * 床（机）の高さを、姿勢の調整で残った 3D 点から求める（v0.65.0）。
 *
 * ARCore の平面は黒い物のまわりで数 cm 浮くことがある（Scan_20261211_225242：箱の底が床より約 2〜3 cm 上で、
 * 物の下が切れ、モデル全体が浮いて見えた）。床は模様が多く点がたくさん残るので、水平な面として高さだけを求める。
 * ARCore の世界は +Y が重力の逆なので、床の傾きは小さい（1° で 0.3 m 先 5 mm）。
 */
object ScanFloor {
    const val BIN_M = 0.002f        // 高さのヒストグラムの幅
    const val BAND_M = 0.004f       // 床とみなす厚み（±）
    const val SEARCH_BELOW_M = 0.08f // ARCore の平面よりこれだけ下まで探す
    const val SEARCH_ABOVE_M = 0.03f // 上はこれだけ
    const val MIN_POINTS = 40

    class Result(val y: Float, val count: Int, val log: String)

    /**
     * xyz：点（x, y, z の並び）、center・size：範囲の箱、prior：ARCore の平面の高さ。
     * 箱の中心から水平に size×2 以内の点の高さのうち、一番多い帯を床とする。見つからなければ null
     */
    fun estimate(xyz: FloatArray, center: FloatArray, size: Float, prior: Float): Result? {
        val lo = prior - SEARCH_BELOW_M; val hi = prior + SEARCH_ABOVE_M
        val nb = ((hi - lo) / BIN_M).toInt() + 1
        val hist = IntArray(nb); val ys = ArrayList<Float>()
        val r2 = (size * 2) * (size * 2)
        var i = 0
        while (i + 2 < xyz.size) {
            val dx = xyz[i] - center[0]; val dz = xyz[i + 2] - center[2]; val y = xyz[i + 1]; i += 3
            if (dx * dx + dz * dz > r2 || y < lo || y > hi) continue
            hist[((y - lo) / BIN_M).toInt().coerceIn(0, nb - 1)]++; ys += y
        }
        // ±BAND の窓の合計が最大の位置
        val w = max(1, round(BAND_M / BIN_M).toInt())
        var best = -1; var bestN = 0
        for (b in 0 until nb) { var s = 0; for (d in -w..w) { val q = b + d; if (q in 0 until nb) s += hist[q] }; if (s > bestN) { bestN = s; best = b } }
        if (best < 0 || bestN < MIN_POINTS) return null
        val yc = lo + (best + 0.5f) * BIN_M
        val near = ys.filter { abs(it - yc) <= BAND_M }.sorted()
        val y = near[near.size / 2]
        return Result(y, near.size, "floor y %.4f (ARCore %.4f, %+.1f mm) points %d of %d\n".format(y, prior, (y - prior) * 1000, near.size, ys.size))
    }

    /** 箱の底を床より margin 下まで広げた（中心, 辺）。立方体のまま上は変えない。下げる必要がなければ元のまま */
    fun grownBox(center: FloatArray, size: Float, floorY: Float, margin: Float): Pair<FloatArray, Float> {
        val bottom = center[1] - size / 2; val want = floorY - margin
        if (want >= bottom) return center to size
        val s2 = size + (bottom - want)
        return floatArrayOf(center[0], want + s2 / 2, center[2]) to s2
    }

    const val CUT_ABOVE_M = 0.004f   // 床の点の散らばり（±2 mm）より上で切る

    /**
     * 床の平面より下（重心が y 未満）の三角形を捨て、残りのうち一番大きなつながりだけを残す（床の切れ端を消す）。
     * 物の底は開いたままになる（v0.65.0）
     */
    fun cut(m: Mesh, y: Float): Mesh {
        val idx = m.indices; val pos = m.positions; val nt = idx.size / 3
        val keepT = BooleanArray(nt) { t -> (pos[idx[t * 3] * 3 + 1] + pos[idx[t * 3 + 1] * 3 + 1] + pos[idx[t * 3 + 2] * 3 + 1]) / 3 >= y }
        // 頂点を共有する三角形のつながり（union-find）
        val nv = m.vertexCount; val parent = IntArray(nv) { it }
        fun root(a0: Int): Int { var a = a0; while (parent[a] != a) { parent[a] = parent[parent[a]]; a = parent[a] }; return a }
        for (t in 0 until nt) if (keepT[t]) { val a = root(idx[t * 3]); for (k in 1..2) { val b = root(idx[t * 3 + k]); if (a != b) parent[b] = a } }
        val cnt = HashMap<Int, Int>()
        for (t in 0 until nt) if (keepT[t]) cnt.merge(root(idx[t * 3]), 1, Int::plus)
        val big = cnt.maxByOrNull { it.value }?.key ?: return m
        val map = IntArray(nv) { -1 }; var nn = 0
        val outI = ArrayList<Int>()
        for (t in 0 until nt) if (keepT[t] && root(idx[t * 3]) == big) for (k in 0..2) { val v = idx[t * 3 + k]; if (map[v] < 0) map[v] = nn++; outI += map[v] }
        val p2 = FloatArray(nn * 3); val n2 = FloatArray(nn * 3); val c2 = IntArray(nn); val w2 = FloatArray(nn)
        for (v in 0 until nv) { val q = map[v]; if (q < 0) continue
            for (a in 0..2) { p2[q * 3 + a] = pos[v * 3 + a]; n2[q * 3 + a] = m.normals[v * 3 + a] }; c2[q] = m.colors[v]; w2[q] = m.weights[v] }
        return Mesh(p2, n2, c2, w2, outI.toIntArray())
    }
}
