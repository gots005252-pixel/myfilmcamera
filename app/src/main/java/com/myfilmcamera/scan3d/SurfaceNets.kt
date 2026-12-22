package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.sqrt

/** 三角形のメッシュ。位置・法線は世界の座標 [m]、色は sRGB（0xRRGGBB）、重みは積み上げの重み */
class Mesh(
    val positions: FloatArray,
    val normals: FloatArray,
    val colors: IntArray,
    val weights: FloatArray,
    val indices: IntArray,
) {
    val vertexCount get() = positions.size / 3
    val triangleCount get() = indices.size / 3
}

/**
 * TSDF から面を取り出す（Surface Nets）。
 * 8 隅の符号が分かれるセルに頂点を 1 つ置き（隅の間の 0 の点の平均）、符号の変わる辺を囲む 4 セルを四角形でつなぐ。
 * マーチングキューブより表が要らず（256 通りの表を写し間違える危険がない）、頂点が少なく面がなめらか。
 * 向きは符号の変わる辺の向き（中→外）で決める（全体で一貫する）。三角形の数が全体の SMALL_PART_RATIO 未満の塊は捨てる。
 */
object SurfaceNets {
    /** 0 の点として扱う隅の重みの下限（1 回でも見えた隅） */
    private const val W_MIN = 1e-4f

    /** minWeight：これ未満の重みの隅は「見えていない」とみなす（1 回しか見えていない面を捨てるのに使う） */
    fun extract(tsdf: Tsdf, removeSmallParts: Boolean = true, minWeight: Float = W_MIN): Mesh {
        val vox = tsdf.voxel
        val cellVertex = HashMap<Long, Int>()
        val pos = FloatList(); val nrm = FloatList(); val wts = FloatList(); val cols = IntList()
        val cd = FloatArray(8); val cw = FloatArray(8); val cc = IntArray(8)

        // v0.100.0：続けて同じブロックを引くことがほとんどなので、直前のブロックを覚えておく（引くたびの Long の箱詰めを省く）
        var lastKey = Long.MIN_VALUE; var lastBlock: Tsdf.Block? = null
        fun find(i: Int, j: Int, k: Int): Tsdf.Block? {
            val key = Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(k, Tsdf.N))
            if (key != lastKey) { lastKey = key; lastBlock = tsdf.blocks[key] }
            return lastBlock
        }

        fun corners(i: Int, j: Int, k: Int): Boolean {
            for (n in 0 until 8) {
                val ii = i + (n and 1); val jj = j + ((n shr 1) and 1); val kk = k + ((n shr 2) and 1)
                val b = find(ii, jj, kk) ?: return false
                val l = tsdf.local(ii, jj, kk)
                if (b.weight[l] < minWeight) return false
                cd[n] = b.dist[l]; cw[n] = b.weight[l]; cc[n] = b.color[l]
            }
            return true
        }

        // 1) セルごとの頂点
        val edges = arrayOf(intArrayOf(0, 1), intArrayOf(2, 3), intArrayOf(4, 5), intArrayOf(6, 7),
            intArrayOf(0, 2), intArrayOf(1, 3), intArrayOf(4, 6), intArrayOf(5, 7),
            intArrayOf(0, 4), intArrayOf(1, 5), intArrayOf(2, 6), intArrayOf(3, 7))
        for ((key, _) in tsdf.blocks) {
            val bx = Tsdf.keyX(key) * Tsdf.N; val by = Tsdf.keyY(key) * Tsdf.N; val bz = Tsdf.keyZ(key) * Tsdf.N
            for (n in 0 until Tsdf.N3) {
                val i = bx + (n and 7); val j = by + ((n shr 3) and 7); val k = bz + (n shr 6)
                if (!corners(i, j, k)) continue
                var sx = 0f; var sy = 0f; var sz = 0f; var cnt = 0
                for (e in edges) {
                    val a = cd[e[0]]; val b = cd[e[1]]
                    if ((a < 0f) == (b < 0f)) continue
                    if (abs(a) >= 0.999f && abs(b) >= 0.999f) continue // 両端とも切り捨て＝本物の面ではない
                    val f = a / (a - b)
                    val pa = e[0]; val pb = e[1]
                    sx += (pa and 1) + f * ((pb and 1) - (pa and 1))
                    sy += ((pa shr 1) and 1) + f * (((pb shr 1) and 1) - ((pa shr 1) and 1))
                    sz += ((pa shr 2) and 1) + f * (((pb shr 2) and 1) - ((pa shr 2) and 1))
                    cnt++
                }
                if (cnt == 0) continue
                pos.add((i + sx / cnt) * vox, (j + sy / cnt) * vox, (k + sz / cnt) * vox)
                // 勾配（正＝外向き）
                var gx = 0f; var gy = 0f; var gz = 0f
                for (c in 0 until 8) {
                    gx += if (c and 1 != 0) cd[c] else -cd[c]
                    gy += if (c and 2 != 0) cd[c] else -cd[c]
                    gz += if (c and 4 != 0) cd[c] else -cd[c]
                }
                val gl = sqrt(gx * gx + gy * gy + gz * gz).takeIf { it > 0f } ?: 1f
                nrm.add(gx / gl, gy / gl, gz / gl)
                var r = 0f; var g = 0f; var bl = 0f; var ws = 0f; var wsum = 0f
                for (c in 0 until 8) {
                    wsum += cw[c]
                    if (cc[c] == 0) continue
                    r += ((cc[c] shr 16) and 255) * cw[c]; g += ((cc[c] shr 8) and 255) * cw[c]; bl += (cc[c] and 255) * cw[c]; ws += cw[c]
                }
                cols.add(if (ws > 0f) ((r / ws + 0.5f).toInt() shl 16) or ((g / ws + 0.5f).toInt() shl 8) or (bl / ws + 0.5f).toInt() else 0x808080)
                wts.add(wsum / 8f)
                cellVertex[cellKey(i, j, k)] = pos.size / 3 - 1
            }
        }

        // 2) 符号の変わる辺を囲む 4 セルを四角形に
        val idx = IntList()
        val q = IntArray(4)
        // v0.81.0：向きは「辺のどちら側が中か」で決める（旧：三角形ごとに頂点の勾配で決め、勾配の乱れる所で隣と向きが食い違い、
        // 減らし（ScanSimplify）の後に裏向きの三角形が 1.5→8 %（面積）に増えて、ビューアで穴に見えた。実機 201239）。
        // flip＝四角形の巡回を逆に。対角は短い方で切る（細い三角形を減らす）
        fun quad(p0: Long, p1: Long, p2: Long, p3: Long, flip: Boolean) {
            q[0] = cellVertex[p0] ?: return; q[1] = cellVertex[p1] ?: return
            q[2] = cellVertex[p2] ?: return; q[3] = cellVertex[p3] ?: return
            if (flip) { val t = q[1]; q[1] = q[3]; q[3] = t }
            val p = pos.data
            fun d2(a: Int, b: Int): Float { val x = p[a * 3] - p[b * 3]; val y = p[a * 3 + 1] - p[b * 3 + 1]; val z = p[a * 3 + 2] - p[b * 3 + 2]; return x * x + y * y + z * z }
            if (d2(q[0], q[2]) <= d2(q[1], q[3])) { idx.add(q[0], q[1], q[2]); idx.add(q[0], q[2], q[3]) }
            else { idx.add(q[0], q[1], q[3]); idx.add(q[1], q[2], q[3]) }
        }
        for ((key, b) in tsdf.blocks) {
            val bx = Tsdf.keyX(key) * Tsdf.N; val by = Tsdf.keyY(key) * Tsdf.N; val bz = Tsdf.keyZ(key) * Tsdf.N
            for (n in 0 until Tsdf.N3) {
                if (b.weight[n] < minWeight) continue
                val i = bx + (n and 7); val j = by + ((n shr 3) and 7); val k = bz + (n shr 6)
                val a = b.dist[n]
                for (axis in 0 until 3) {
                    val ni = i + if (axis == 0) 1 else 0; val nj = j + if (axis == 1) 1 else 0; val nk = k + if (axis == 2) 1 else 0
                    val nb = find(ni, nj, nk) ?: continue
                    val l = tsdf.local(ni, nj, nk)
                    if (nb.weight[l] < minWeight) continue
                    val c = nb.dist[l]
                    if ((a < 0f) == (c < 0f)) continue
                    val inside = a < 0f // 中（負）から外（正）へ向かう辺なら法線は +axis
                    when (axis) {
                        0 -> quad(cellKey(i, j - 1, k - 1), cellKey(i, j, k - 1), cellKey(i, j, k), cellKey(i, j - 1, k), !inside)
                        1 -> quad(cellKey(i - 1, j, k - 1), cellKey(i - 1, j, k), cellKey(i, j, k), cellKey(i, j, k - 1), !inside)
                        else -> quad(cellKey(i - 1, j - 1, k), cellKey(i, j - 1, k), cellKey(i, j, k), cellKey(i - 1, j, k), !inside)
                    }
                }
            }
        }

        val mesh = Mesh(pos.toArray(), nrm.toArray(), cols.toArray(), wts.toArray(), idx.toArray())
        return if (removeSmallParts) dropSmallParts(mesh, ScanParams.SMALL_PART_RATIO) else mesh
    }

    /** 三角形でつながる塊のうち、三角形の数が全体の ratio 未満のものを捨てる */
    fun dropSmallParts(m: Mesh, ratio: Float): Mesh {
        val nv = m.vertexCount; val nt = m.triangleCount
        if (nt == 0) return m
        val parent = IntArray(nv) { it }
        fun root(x: Int): Int { var r = x; while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }; return r }
        for (t in 0 until nt) {
            val a = root(m.indices[t * 3]); val b = root(m.indices[t * 3 + 1]); val c = root(m.indices[t * 3 + 2])
            parent[b] = a; parent[root(c)] = a
        }
        val count = HashMap<Int, Int>()
        for (t in 0 until nt) { val r = root(m.indices[t * 3]); count[r] = (count[r] ?: 0) + 1 }
        val minTri = ratio * nt
        val keepT = BooleanArray(nt) { (count[root(m.indices[it * 3])] ?: 0) >= minTri }
        val remap = IntArray(nv) { -1 }
        var nn = 0
        for (t in 0 until nt) if (keepT[t]) for (c in 0 until 3) { val v = m.indices[t * 3 + c]; if (remap[v] < 0) remap[v] = nn++ }
        val p = FloatArray(nn * 3); val n = FloatArray(nn * 3); val col = IntArray(nn); val w = FloatArray(nn)
        for (v in 0 until nv) {
            val r = remap[v]; if (r < 0) continue
            for (c in 0 until 3) { p[r * 3 + c] = m.positions[v * 3 + c]; n[r * 3 + c] = m.normals[v * 3 + c] }
            col[r] = m.colors[v]; w[r] = m.weights[v]
        }
        val idx = IntList()
        for (t in 0 until nt) if (keepT[t]) idx.add(remap[m.indices[t * 3]], remap[m.indices[t * 3 + 1]], remap[m.indices[t * 3 + 2]])
        return Mesh(p, n, col, w, idx.toArray())
    }

    private fun cellKey(i: Int, j: Int, k: Int) = Tsdf.blockKey(i, j, k)
}

internal class FloatList {
    var data = FloatArray(1024); var size = 0
    fun add(a: Float, b: Float, c: Float) { grow(3); data[size++] = a; data[size++] = b; data[size++] = c }
    fun add(a: Float) { grow(1); data[size++] = a }
    private fun grow(n: Int) { if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n)) }
    fun toArray() = data.copyOf(size)
}

internal class IntList {
    var data = IntArray(1024); var size = 0
    fun add(a: Int, b: Int, c: Int) { grow(3); data[size++] = a; data[size++] = b; data[size++] = c }
    fun add(a: Int) { grow(1); data[size++] = a }
    private fun grow(n: Int) { if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n)) }
    fun toArray() = data.copyOf(size)
}
