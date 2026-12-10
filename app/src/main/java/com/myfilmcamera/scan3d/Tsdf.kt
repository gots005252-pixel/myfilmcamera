package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 深度の積み上げ（TSDF）。疎なボクセル：8×8×8 のブロックを位置のハッシュで持つ。
 *
 *  - ボクセル (i, j, k) の中心は世界の (i, j, k) × voxel。範囲の箱（世界の軸にそろえた立方体、+Y が上）の中だけ持つ
 *  - 値は面までの符号付き距離 ÷ 切り捨て幅（−1〜1）。カメラ側（面の手前）が正、奥が負
 *  - 重みは 確からしさ × 入射角の cos の和（WEIGHT_MAX で頭打ち）。色は重みで平均（sRGB、0xFFRRGGBB。0 はまだ色がない）
 *  - 1 ボクセル 12 バイト（距離 4・重み 4・色 4）。maxVoxels を超えたら新しいブロックは作らない（full）
 */
class Tsdf(val params: ScanParams, val boxCenter: FloatArray, boxSizeM: Float) {
    val boxSize = params.clampBox(boxSizeM)
    val voxel = params.voxelFor(boxSize)
    val trunc = ScanParams.TRUNC_VOXELS * voxel

    class Block {
        val dist = FloatArray(N3) { 1f }
        val weight = FloatArray(N3)
        val color = IntArray(N3)
    }

    internal val blocks = HashMap<Long, Block>()
    var full = false; private set
    val voxelCount get() = blocks.size * N3

    // 箱のボクセル番号の範囲（両端を含む）
    internal val lo = IntArray(3) { floor((boxCenter[it] - boxSize / 2) / voxel).toInt() }
    internal val hi = IntArray(3) { ceil((boxCenter[it] + boxSize / 2) / voxel).toInt() }

    /** 箱の底の中心（書き出しの原点） */
    fun origin() = floatArrayOf(boxCenter[0], boxCenter[1] - boxSize / 2, boxCenter[2])

    private fun inBox(i: Int, j: Int, k: Int) =
        i >= lo[0] && i <= hi[0] && j >= lo[1] && j <= hi[1] && k >= lo[2] && k <= hi[2]

    /**
     * 1 コマを積む。
     * depth：深度 [m]（行優先、0 以下は無効）。conf：確からしさ 0〜1（null なら 1）。
     * color：色（0xRRGGBB）。colorK はその画像の内部パラメータ（深度と同じカメラ・同じ姿勢。縦横比が違ってもよい）。
     * 戻り値：更新したボクセルの数。
     */
    fun integrate(depth: FloatArray, conf: FloatArray?, k: Intrinsics, pose: Pose,
                  color: IntArray? = null, colorK: Intrinsics? = null, colorPose: Pose? = null): Int {
        val w = k.width; val h = k.height
        require(depth.size >= w * h)
        val wmap = weightMap(depth, conf, k)

        // 1) 切り捨て幅の帯にかかるブロックを集める（無ければ作る）
        val touched = HashSet<Long>()
        val p = FloatArray(3)
        for (v in 0 until h) for (u in 0 until w) {
            val idx = v * w + u
            if (wmap[idx] <= 0f) continue
            val d = depth[idx]
            val rx = (u + k.centerOffset - k.cx) / k.fx
            val ry = (v + k.centerOffset - k.cy) / k.fy
            var z = d - trunc
            val zEnd = d + trunc
            while (z <= zEnd) {
                pose.toWorld(rx * z, ry * z, z, p)
                val i = Math.round(p[0] / voxel); val j = Math.round(p[1] / voxel); val kk = Math.round(p[2] / voxel)
                if (inBox(i, j, kk)) {
                    val key = blockKey(Math.floorDiv(i, N), Math.floorDiv(j, N), Math.floorDiv(kk, N))
                    if (touched.add(key) && !blocks.containsKey(key)) {
                        if ((blocks.size + 1) * N3 > params.maxVoxels) { full = true; touched.remove(key) }
                        else blocks[key] = Block()
                    }
                }
                z += voxel
            }
        }

        // 2) 触れたブロックのボクセルを、深度画像に投影して更新する
        var updated = 0
        val c = FloatArray(3)
        val cc = FloatArray(3)
        for (key in touched) {
            val b = blocks[key] ?: continue
            val bx = keyX(key) * N; val by = keyY(key) * N; val bz = keyZ(key) * N
            for (n in 0 until N3) {
                val i = bx + (n and 7); val j = by + ((n shr 3) and 7); val kk = bz + (n shr 6)
                if (!inBox(i, j, kk)) continue
                pose.toCam(i * voxel, j * voxel, kk * voxel, c)
                val z = c[2]
                if (z <= 0f) continue
                val uf = k.fx * c[0] / z + k.cx - k.centerOffset + 0.5f
                val vf = k.fy * c[1] / z + k.cy - k.centerOffset + 0.5f
                val u = floor(uf).toInt(); val v = floor(vf).toInt()
                if (u < 0 || v < 0 || u >= w || v >= h) continue
                val idx = v * w + u
                val ww = wmap[idx]
                if (ww <= 0f) continue
                val sdf = depth[idx] - z
                if (sdf < -trunc) continue
                val t = min(1f, sdf / trunc)
                val W = b.weight[n]
                b.dist[n] = (b.dist[n] * W + t * ww) / (W + ww)
                b.weight[n] = min(W + ww, ScanParams.WEIGHT_MAX)
                if (color != null && colorK != null && abs(sdf) < trunc * 0.5f) {
                    // 色は色の画像へ投影し直す（v0.56.3 までは深度の画素を縦横の比で拡大していた）
                    // 色の画像は深度と別の時刻のコマのことがある（v0.58.1）。その姿勢で投影する
                    if (colorPose != null) colorPose.toCam(i * voxel, j * voxel, kk * voxel, cc) else { cc[0] = c[0]; cc[1] = c[1]; cc[2] = c[2] }
                    val cz = cc[2]
                    val cu = if (cz > 0f) floor(colorK.fx * cc[0] / cz + colorK.cx - colorK.centerOffset + 0.5f).toInt() else -1
                    val cv = if (cz > 0f) floor(colorK.fy * cc[1] / cz + colorK.cy - colorK.centerOffset + 0.5f).toInt() else -1
                    if (cu >= 0 && cv >= 0 && cu < colorK.width && cv < colorK.height)
                        b.color[n] = blend(b.color[n], W, color[cv * colorK.width + cu], ww)
                }
                updated++
            }
        }
        return updated
    }

    /**
     * 画素ごとの重み：確からしさ × 入射角の cos（下限 COS_MIN）。
     * 無効・範囲外・確からしさ不足・隣との深度の飛び（物の縁の浮いた点）は 0。
     */
    internal fun weightMap(depth: FloatArray, conf: FloatArray?, k: Intrinsics): FloatArray {
        val w = k.width; val h = k.height
        val out = FloatArray(w * h)
        fun ok(d: Float) = d >= params.depthMinM && d <= params.depthMaxM
        for (v in 1 until h - 1) for (u in 1 until w - 1) {
            val idx = v * w + u
            val d = depth[idx]
            if (!ok(d)) continue
            val cf = conf?.get(idx) ?: 1f
            if (cf < ScanParams.CONF_MIN) continue
            val dl = depth[idx - 1]; val dr = depth[idx + 1]; val du = depth[idx - w]; val dd = depth[idx + w]
            if (!ok(dl) || !ok(dr) || !ok(du) || !ok(dd)) continue
            val jump = max(ScanParams.EDGE_JUMP_RATIO * d, ScanParams.EDGE_JUMP_VOXELS * voxel)
            if (abs(dl - d) > jump || abs(dr - d) > jump || abs(du - d) > jump || abs(dd - d) > jump) continue
            // 隣の画素の 3D 点から面の向きを出す
            val ox = k.centerOffset - k.cx; val oy = k.centerOffset - k.cy
            val ax = ((u + 1 + ox) * dr - (u - 1 + ox) * dl) / k.fx
            val ay = ((v + oy) * (dr - dl)) / k.fy
            val az = dr - dl
            val bx = ((u + ox) * (dd - du)) / k.fx
            val by = ((v + 1 + oy) * dd - (v - 1 + oy) * du) / k.fy
            val bz = dd - du
            val nx = ay * bz - az * by; val ny = az * bx - ax * bz; val nz = ax * by - ay * bx
            val rx = (u + ox) / k.fx; val ry = (v + oy) / k.fy
            val nl = sqrt(nx * nx + ny * ny + nz * nz); val rl = sqrt(rx * rx + ry * ry + 1f)
            val cos = if (nl > 0f) abs(nx * rx + ny * ry + nz) / (nl * rl) else 0f
            out[idx] = cf * max(cos, ScanParams.COS_MIN)
        }
        return out
    }

    /** ボクセル番号 (i, j, k) の位置（ブロック、中の番号）。無ければ null */
    internal fun find(i: Int, j: Int, kk: Int): Block? = blocks[blockKey(Math.floorDiv(i, N), Math.floorDiv(j, N), Math.floorDiv(kk, N))]

    internal fun local(i: Int, j: Int, kk: Int) = (i and 7) or ((j and 7) shl 3) or ((kk and 7) shl 6)

    companion object {
        const val N = 8
        const val N3 = N * N * N
        private const val OFF = 1 shl 20
        private const val MASK = (1L shl 21) - 1

        fun blockKey(x: Int, y: Int, z: Int): Long =
            ((x + OFF).toLong() and MASK shl 42) or ((y + OFF).toLong() and MASK shl 21) or ((z + OFF).toLong() and MASK)
        fun keyX(k: Long) = ((k shr 42) and MASK).toInt() - OFF
        fun keyY(k: Long) = ((k shr 21) and MASK).toInt() - OFF
        fun keyZ(k: Long) = (k and MASK).toInt() - OFF

        /** 色が入っている印（最上位バイト）。0 は「まだ色がない」 */
        const val SET = -0x1000000

        /** 重み付きの色の平均（sRGB のまま） */
        internal fun blend(c0: Int, w0: Float, c1: Int, w1: Float): Int {
            if (w0 <= 0f || c0 == 0) return (c1 and 0xFFFFFF) or SET
            val s = w0 + w1
            fun ch(sh: Int) = ((((c0 shr sh) and 255) * w0 + ((c1 shr sh) and 255) * w1) / s + 0.5f).toInt().coerceIn(0, 255)
            return (ch(16) shl 16) or (ch(8) shl 8) or ch(0) or SET
        }
    }
}
