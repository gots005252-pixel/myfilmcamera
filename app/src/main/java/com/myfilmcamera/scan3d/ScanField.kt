package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 面のもとになる場（mm、+ が中）と中身の削り出し：カービング・輪郭の交わりとの合成・TSDF への書き込み・面のなめらか化（v0.130.0 に ScanRefine から分けた。担当：6 面づくり） */
object ScanField {
    /**
     * スペースカービング。格子は tsdf と同じボクセル・同じ番号。戻り値は中身（1）の配列（x 速い順）。
     * floorY より 6 mm 上から上だけ。床に接した（floorY + 1 cm 以内に入る）一番大きな塊だけ残す
     */
    fun carve(imgs: List<ScanImg>, depths: List<FloatArray>, far: List<FloatArray>, voxel: Float, lo: IntArray, n: IntArray, floorY: Float): ByteArray {
        val nx = n[0]; val ny = n[1]; val nz = n[2]; val nv = nx * ny * nz
        val free = ByteArray(nv); val seen = ByteArray(nv)   // 写真は 90 枚までなので 1 バイトで数える（モミの 512 MB で、ここが一番苦しかった）
        require(imgs.size <= 127)
        val mark = BooleanArray(nv)
        // v0.62.1：深度の取れた視線だけで空けた回数。黒い面は「遠い」と判定されやすく、遠い視線は物を突き抜けて空けてしまう
        val freeV = ByteArray(nv); val markV = BooleanArray(nv)
        val c = FloatArray(3)
        for ((k, im) in imgs.withIndex()) {
            java.util.Arrays.fill(mark, false); java.util.Arrays.fill(markV, false)
            val d = depths[k]; val fd = far[k]; val R = im.pose.r; val C = im.pose.t
            // 箱（格子）の範囲 [m]
            val bmin = FloatArray(3) { (lo[it] - 0.5f) * voxel }; val bmax = FloatArray(3) { (lo[it] + n[it] - 0.5f) * voxel }
            for (y in 0 until im.h) {
                for (x in 0 until im.w) {
                    val z = d[y * im.w + x]
                    val isFar = fd[y * im.w + x] == ScanStereo.FAR
                    if (z > 0f || isFar) {
                        val cx = (x + im.k.centerOffset - im.k.cx) / im.k.fx; val cy = (y + im.k.centerOffset - im.k.cy) / im.k.fy
                        val rw0 = R[0] * cx + R[1] * cy + R[2]; val rw1 = R[3] * cx + R[4] * cy + R[5]; val rw2 = R[6] * cx + R[7] * cy + R[8]
                        val L = sqrt(rw0 * rw0 + rw1 * rw1 + rw2 * rw2)
                        val dir = floatArrayOf(rw0 / L, rw1 / L, rw2 / L)
                        // 視線と箱の交わる区間だけ調べる
                        var t0 = 0.05f; var t1 = if (isFar) 10f else z * L - 3 * voxel
                        for (a in 0 until 3) {
                            if (abs(dir[a]) < 1e-6f) { if (C[a] < bmin[a] || C[a] > bmax[a]) t1 = -1f; continue }
                            var ta = (bmin[a] - C[a]) / dir[a]; var tb = (bmax[a] - C[a]) / dir[a]
                            if (ta > tb) { val tmp = ta; ta = tb; tb = tmp }
                            t0 = max(t0, ta); t1 = min(t1, tb)
                        }
                        var s = t0
                        val end = t1
                        while (s < end) {
                            val ix = Math.round((C[0] + rw0 / L * s) / voxel) - lo[0]
                            val iy = Math.round((C[1] + rw1 / L * s) / voxel) - lo[1]
                            val iz = Math.round((C[2] + rw2 / L * s) / voxel) - lo[2]
                            if (ix in 0 until nx && iy in 0 until ny && iz in 0 until nz) { val q = (iz * ny + iy) * nx + ix; mark[q] = true; if (!isFar) markV[q] = true }
                            s += voxel * 0.7f
                        }
                    }
                }
            }
            for (iz in 0 until nz) for (iy in 0 until ny) for (ix in 0 until nx) {
                val id = (iz * ny + iy) * nx + ix
                if (mark[id]) free[id]++
                if (markV[id]) freeV[id]++
                im.pose.toCam((ix + lo[0]) * voxel, (iy + lo[1]) * voxel, (iz + lo[2]) * voxel, c)
                if (c[2] <= 0.05f) continue
                val u = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; val v = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset
                if (u >= 0 && v >= 0 && u < im.w && v < im.h) seen[id]++
            }
        }
        val need = max(8, ceil(imgs.size / 3.0).toInt())
        val occ = ByteArray(nv)
        for (iz in 0 until nz) for (iy in 0 until ny) for (ix in 0 until nx) {
            val id = (iz * ny + iy) * nx + ix
            if (free[id] <= 1 && seen[id] >= need && (iy + lo[1]) * voxel > floorY + 0.006f) occ[id] = 1
        }
        lastFree = ByteArray(nv) { if (freeV[it] >= max(3, seen[it] * FREE_HULL_PCT / 100)) 1 else 0 }
        val out = keepFloorComponent(occ, nx, ny, nz, ((floorY + 0.01f) / voxel).toInt() - lo[1])
        // 2＝空けた視線が少ない（深度の取れた視線で写った回数の WEAK_PCT 未満、遠い視線は数えない）。
        // 黒い面の誤った深度や「遠い」判定が突き抜けた所。物の輪郭の内側でだけ中身とみなす（mergeCarve）
        for (id in 0 until nv) if (out[id].toInt() == 0 && freeV[id] < max(3, seen[id] * WEAK_PCT / 100) && seen[id] >= need && (id / nx % ny + lo[1]) * voxel > floorY + 0.006f) out[id] = 2
        return out
    }

    /** v0.107.0：深度の取れた視線が十分通って「空き」と確かめた所（carve の結果。fuse が使う） */
    internal var lastFree: ByteArray? = null

    /** 写真どうしの照合で測った面（積み上げた TSDF）の写し：符号つきの距離（切り捨て幅を 127）と重み（1.0 を 50） */
    internal class Measured(val dist: ByteArray, val w: ByteArray, val truncMm: Float)
    internal fun measured(t: Tsdf, lo: IntArray, n: IntArray): Measured { val d = ByteArray(n[0] * n[1] * n[2]); val w = ByteArray(d.size); var id = 0
        for (z in 0 until n[2]) for (y in 0 until n[1]) for (x in 0 until n[0]) { val i = x + lo[0]; val j = y + lo[1]; val k = z + lo[2]; t.find(i, j, k)?.let { b -> val l = t.local(i, j, k); d[id] = (b.dist[l].coerceIn(-1f, 1f) * 127).toInt().toByte(); w[id] = min(127f, b.weight[l] * 50).toInt().toByte() }; id++ }
        return Measured(d, w, t.trunc * 1000) }

    /**
     * v0.107.0：輪郭の交わりの場 f（mm、+ が中）を、測れた所では測った面に置き換える。輪郭だけではへこみ・平らな面・張り出しの下が丸く埋まり、
     * 模様のある物（水道のコンクリート）ではせっかく正しく測れた面を捨てていた。模様の少ない物では割合が低いので何もしない
     */
    internal fun fuse(f: FloatArray, m: Measured, lo: IntArray, n: IntArray, voxel: Float, floorY: Float, log: StringBuilder): Boolean {
        val nx = n[0]; val ny = n[1]; val y0 = max(0, ceil((floorY + 0.006f) / voxel).toInt() - lo[1]); var hull = 0; var meas = 0
        for (id in f.indices) { val y = id / nx % ny; if (y < y0) continue; if (m.w[id] >= 30 && abs(m.dist[id].toInt()) < 22) meas++; if (id % nx > 0 && (f[id] > 0) != (f[id - 1] > 0) || y > 0 && (f[id] > 0) != (f[id - nx] > 0) || id >= nx * ny && (f[id] > 0) != (f[id - nx * ny] > 0)) hull++ }
        val share = meas / max(1f, hull.toFloat()); val ok = share > MIN_MEASURED; log.append("measured surface %.2f of hull (use if > %.2f)\n".format(share, MIN_MEASURED)); if (!ok) return false
        val free = lastFree
        for (id in f.indices) { if (id / nx % ny < y0) continue
            if (free != null && free[id].toInt() == 1) f[id] = min(f[id], -m.truncMm / 2)
            val a = min(1f, m.w[id] / 50f); if (a > 0f) f[id] = a * (-m.dist[id] / 127f * m.truncMm) + (1 - a) * f[id] }
        return true
    }
    const val MIN_MEASURED = 0.3f

    /** 6 近傍でつながる塊のうち、y 番号 floorLayer 以下に入る一番大きなものだけ残す */
    fun keepFloorComponent(occ: ByteArray, nx: Int, ny: Int, nz: Int, floorLayer: Int): ByteArray {
        val nv = occ.size; val lab = IntArray(nv); var next = 0
        val sizes = ArrayList<Int>(); val touch = ArrayList<Boolean>()
        var queue = IntArray(1 shl 16)   // 積む形（向きは結果に関わらない）なので、升の数だけ用意しなくてよい
        for (s in 0 until nv) {
            if (occ[s].toInt() == 0 || lab[s] != 0) continue
            next++; var tail = 0; queue[tail++] = s; lab[s] = next; var size = 0; var t = false
            while (tail > 0) {
                val id = queue[--tail]; size++
                val ix = id % nx; val iy = (id / nx) % ny; val iz = id / (nx * ny)
                if (iy <= floorLayer) t = true
                fun visit(j: Int) { if (occ[j].toInt() != 0 && lab[j] == 0) { lab[j] = next; if (tail == queue.size) queue = queue.copyOf(tail * 2); queue[tail++] = j } }
                if (ix > 0) visit(id - 1); if (ix < nx - 1) visit(id + 1)
                if (iy > 0) visit(id - nx); if (iy < ny - 1) visit(id + nx)
                if (iz > 0) visit(id - nx * ny); if (iz < nz - 1) visit(id + nx * ny)
            }
            sizes += size; touch += t
        }
        var best = -1
        for (i in sizes.indices) if (touch[i] && (best < 0 || sizes[i] > sizes[best])) best = i
        val out = ByteArray(nv)
        if (best >= 0) for (i in 0 until nv) if (lab[i] == best + 1) out[i] = 1
        return out
    }

    /** 中身の場をならし、積み上げで見えていない所だけに補う。色は遮られていない写真から取る。補ったボクセル数を返す */
    /**
     * 物の輪郭（v0.62.1）：確かめた面のうち床（y0 より下）を除いた、一番大きなつながり（26 近傍）を物とみなし、
     * 高さの層ごとに（上下 3 層の点で）水平の凸包を作って、その内側を印す。黒い面のように深度の取れない面も、
     * 縁が取れていれば凸包の内側として穴埋めできる。背景の切れ端は物とつながらないので凸包を広げない
     */
    fun sliceHull(seeds: BooleanArray, nx: Int, ny: Int, nz: Int, y0: Int, /** v0.133.0：一番大きな塊だけでなく、これ以上の升の塊をそれぞれ別の凸包で残す（0＝一番大きな塊だけ） */ minPart: Int = 0): BooleanArray {
        val lab = IntArray(seeds.size); val queue = IntArray(seeds.size); var best = 0; var bestSize = 0; var next = 0; val parts = ArrayList<IntArray>()
        for (s0 in seeds.indices) {
            if (!seeds[s0] || lab[s0] != 0 || (s0 / nx) % ny < y0) continue
            next++; var head = 0; var tail = 0; queue[tail++] = s0; lab[s0] = next
            while (head < tail) {
                val id = queue[head++]; val x = id % nx; val y = (id / nx) % ny; val z = id / (nx * ny)
                for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) {
                    val xx = x + dx; val yy = y + dy; val zz = z + dz
                    if (xx < 0 || yy < y0 || zz < 0 || xx >= nx || yy >= ny || zz >= nz) continue
                    val q = (zz * ny + yy) * nx + xx
                    if (seeds[q] && lab[q] == 0) { lab[q] = next; queue[tail++] = q }
                }
            }
            if (minPart > 0 && tail >= minPart) parts += queue.copyOf(tail)
            if (tail > bestSize) { bestSize = tail; best = next }
        }
        val out = BooleanArray(seeds.size)
        if (best == 0) return out
        if (minPart == 0) parts += seeds.indices.filter { lab[it] == best }.toIntArray()
        for (part in parts) {
        val layers = Array(ny) { ArrayList<Long>() }
        for (id in part) { val x = id % nx; val y = (id / nx) % ny; val z = id / (nx * ny); layers[y] += (x.toLong() shl 32) or z.toLong() }
        for (y in y0 until ny) {
            val pts = ArrayList<Long>()
            for (yy in max(y0, y - 3)..min(ny - 1, y + 3)) pts += layers[yy]
            if (pts.size < 3) continue
            val p = pts.distinct().sorted()
            fun X(a: Long) = (a shr 32).toInt()
            fun Z(a: Long) = (a and 0xFFFFFFFFL).toInt()
            fun cross(o: Long, a: Long, b: Long) = (X(a) - X(o)).toLong() * (Z(b) - Z(o)) - (Z(a) - Z(o)).toLong() * (X(b) - X(o))
            val h = ArrayList<Long>()
            for (q in p) { while (h.size >= 2 && cross(h[h.size - 2], h[h.size - 1], q) <= 0) h.removeAt(h.size - 1); h += q }
            val lower = h.size + 1
            for (q in p.asReversed()) { while (h.size >= lower && cross(h[h.size - 2], h[h.size - 1], q) <= 0) h.removeAt(h.size - 1); h += q }
            h.removeAt(h.size - 1)
            if (h.size < 3) continue
            val xs = h.map { X(it) }; val zs = h.map { Z(it) }
            for (z in zs.minOrNull()!!..zs.maxOrNull()!!) for (x in xs.minOrNull()!!..xs.maxOrNull()!!) {
                var inside = true
                for (e in h.indices) {
                    val a = h[e]; val b = h[(e + 1) % h.size]
                    if ((X(b) - X(a)).toLong() * (z - Z(a)) - (Z(b) - Z(a)).toLong() * (x - X(a)) < 0) { inside = false; break }
                }
                if (inside) out[(z * ny + y) * nx + x] = true
            }
        } }
        return out
    }

    /** 物の選び出し（[ScanObject]）が済んでいるときに残す塊の大きさ [升]。細い茎でつながりの切れた花を捨てない */
    const val MIN_PART = 30

    /** 輪郭の内側で空とみなす、深度の取れた視線で空いた割合 [%]（10 と 50 を比べ、10 の方がウーファーのくぼみが残り、床の板も出なかった） */
    const val FREE_HULL_PCT = 10
    /** 中身とみなす「空けた視線が少ない」所の上限 [%]。10 だと、裏を見上げた写真が少ない張り出しの下（水飲み場の流し）が 25〜40 mm 膨れた */
    const val WEAK_PCT = 4

    /** 輪郭の内側で、写真の深度による「空」を上書きしてよい重みの上限 */
    const val OVERRIDE_W = 6f

    /** 穴埋めしてよい、確かめた面からの距離（ボクセル）。1.6 mm で約 13 mm */
    const val NEAR_VOX = 8

    /** 輪郭の交わりで形を作れたか（v0.66.0〜。作れなければ v0.65 までの削り出しの面） */
    @Volatile var lastHull = false
    /** v0.80.0：輪郭の交わりの場（mm、+ が中）と格子。合わせ直し（ScanEdgeHull）・実測で削る（ScanCap）に使う */
    @Volatile var lastField: FloatArray? = null
    @Volatile var lastFieldLo = IntArray(3)
    @Volatile var lastFieldN = IntArray(3)
    /** v0.80.0：高い解像度の輪郭・実測で削る（-Ds3d.edge=0 で旧方式） */
    val EDGE_HULL = System.getProperty("s3d.edge") != "0"

    /**
     * 連続値（mm、+ が中）を TSDF に書く。面は値 0 の位置（Surface Nets が線形に補間）。
     * v0.81.0：符号が隣（6 近傍）と変わるボクセルは、値が切り捨て幅を超えても ±0.998 で必ず書く。
     * 旧：|値| ≥ 3 ボクセルは書かず、削り（ScanCap の min）や合わせ直し（ScanEdgeHull の max）で場が急に変わる所では
     * 面の両側のボクセルが欠け、Surface Nets がその升を飛ばして側面に穴が開いていた（実機 201239：縁の辺 2723、高さ 5〜200 mm 全体）
     */
    fun writeField(t: Tsdf, fld0: FloatArray, lo: IntArray, n: IntArray, sigmaVox: Float = FIELD_SIGMA_VOX): Int {
        val fld = smoothField(fld0, n, sigmaVox)
        val nx = n[0]; val ny = n[1]; val nz = n[2]; val sc = 3f * t.voxel * 1000f
        t.blocks.clear(); var cnt = 0
        fun inside(x: Int, y: Int, z: Int) = fld[(z * ny + y) * nx + x] > 0f
        fun crosses(x: Int, y: Int, z: Int): Boolean {
            val s = inside(x, y, z)
            return (x > 0 && inside(x - 1, y, z) != s) || (x < nx - 1 && inside(x + 1, y, z) != s) ||
                (y > 0 && inside(x, y - 1, z) != s) || (y < ny - 1 && inside(x, y + 1, z) != s) ||
                (z > 0 && inside(x, y, z - 1) != s) || (z < nz - 1 && inside(x, y, z + 1) != s)
        }
        // 符号の変わるボクセルと、その 26 近傍（Surface Nets の升は 8 隅すべてが要る）
        val near = BooleanArray(fld.size)
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) if (crosses(x, y, z))
            for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) {
                val xx = x + dx; val yy = y + dy; val zz = z + dz
                if (xx in 0 until nx && yy in 0 until ny && zz in 0 until nz) near[(zz * ny + yy) * nx + xx] = true
            }
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
            var v = (-fld[(z * ny + y) * nx + x] / sc).coerceIn(-1f, 1f)
            if (abs(v) >= 0.999f) { if (!near[(z * ny + y) * nx + x]) continue; v = if (v > 0f) 0.998f else -0.998f }
            val i = x + lo[0]; val j = y + lo[1]; val kk = z + lo[2]
            val blk = t.blocks.getOrPut(Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(kk, Tsdf.N))) { Tsdf.Block() }
            val l = t.local(i, j, kk); blk.dist[l] = v; blk.weight[l] = 2f; blk.color[l] = Tsdf.SET or 0x808080; cnt++
        }
        return cnt
    }

    /** v0.81.0：面を取り出す前に場をならす幅（ボクセル）。201239 で 3 枚以上が共有する辺 796→3、減らしが目標の 3000 三角形に届く。寸法は ±0.1 mm */
    const val FIELD_SIGMA_VOX = 1.0f

    /**
     * v0.81.0：場を 3 軸に分けたガウスでならす（σ ボクセル）。符号が 1 ボクセルおきに入れ替わる所（薄い切れ端・輪郭の交わりの筋）を消し、
     * Surface Nets の 3 枚以上が共有する辺を減らす。平らな面の位置はほぼ変わらない（線形の場はガウスで不変）
     */
    fun smoothField(fld: FloatArray, n: IntArray, sigmaVox: Float): FloatArray {
        val r = kotlin.math.ceil(2.5f * sigmaVox).toInt(); if (r < 1) return fld
        val k = FloatArray(2 * r + 1) { kotlin.math.exp(-((it - r) * (it - r)) / (2f * sigmaVox * sigmaVox)) }
        val ks = k.sum(); for (i in k.indices) k[i] /= ks
        var a = fld.copyOf(); var b = FloatArray(fld.size)
        val nx = n[0]; val ny = n[1]; val nz = n[2]
        val stride = intArrayOf(1, nx, nx * ny); val len = intArrayOf(nx, ny, nz)
        for (ax in 0..2) {
            val st = stride[ax]; val L = len[ax]
            for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
                val c = intArrayOf(x, y, z)[ax]; val base = (z * ny + y) * nx + x - c * st
                var sum = 0f
                for (j in -r..r) { val cc = (c + j).coerceIn(0, L - 1); sum += k[j + r] * a[base + cc * st] }
                b[base + c * st] = sum
            }
            val t = a; a = b; b = t
        }
        return a
    }

    /** 0/1 の中身（ScanSil.field が作れなかったとき）を ±1 ボクセルの場にして writeField で書く（v0.81.0：同じ書き方に統一） */
    fun writeSolid(t: Tsdf, solid: BooleanArray, lo: IntArray, n: IntArray): Int {
        val h = t.voxel * 1000f
        return writeField(t, FloatArray(solid.size) { if (solid[it]) h else -h }, lo, n, 1.5f)
    }

    fun mergeCarve(t: Tsdf, occ: ByteArray, lo: IntArray, n: IntArray, imgs: List<ScanImg>, depths: List<FloatArray>, floorY: Float, threads: Int = 2, shape: ScanPrior.Shape? = null, /** depths と同じ大きさの写真 */ dimg: List<ScanImg> = imgs, /** 物でありうる升（[ScanObject]） */ body: BooleanArray? = null): Int {
        val nx = n[0]; val ny = n[1]; val nz = n[2]
        // 輪郭（凸包）は先に作る：中身は「1」か、輪郭の内側の「2」
        val seeds0 = BooleanArray(occ.size)
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
            val i = x + lo[0]; val j = y + lo[1]; val kk = z + lo[2]
            val blk = t.blocks[Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(kk, Tsdf.N))] ?: continue
            val l = t.local(i, j, kk)
            if (blk.weight[l] >= ScanParams.EXTRACT_MIN_WEIGHT && abs(blk.dist[l]) < 0.5f) seeds0[(z * ny + y) * nx + x] = true
        }
        val hull = sliceHull(seeds0, nx, ny, nz, max(0, ((floorY + 0.008f) / t.voxel).toInt() - lo[1]), if (body == null) 0 else MIN_PART)
        // 中身は輪郭の内側だけ。外の「見通せなかった空間」は物ではない（そこを中身にすると、その縁が幕になる）
        val solid0 = BooleanArray(occ.size) { hull[it] && occ[it].toInt() != 0 }
        // v0.64.0：静止画の輪郭で削る（物が全部写った写真が足りなければ使わない）
        val seenObj = BooleanArray(occ.size) { seeds0[it] && hull[it] }
        // v0.66.0：輪郭の交わり（GrabCut の切り抜き）をそのまま形にする。黒い面は深度が出ないので、輪郭だけで決める
        lastHull = false
        run {
            val init = BooleanArray(occ.size) { solid0[it] || seenObj[it] }
            val yMin = kotlin.math.ceil((floorY + 0.003f) / t.voxel).toInt() - lo[1]
            // v0.79.0：調整の点の足跡×高さも「物かもしれない範囲」に入れる（深度が 1 面しか出ない黒い物）
            val extra = shape?.let { sh -> BooleanArray(occ.size) { id ->
                val x = id % nx; val y = (id / nx) % ny; val z = id / (nx * ny)
                y >= yMin && (body == null || body[id]) && (y + lo[1]) * t.voxel <= sh.top && sh.inside((x + lo[0]) * t.voxel, (z + lo[2]) * t.voxel)
            } }
            ScanSil.hull(init, nx, ny, nz, lo, t.voxel, imgs, yMin, threads, extra)?.let { vh ->
                lastHull = true
                // v0.77.1：連続値の交わり（ボクセル以下の位置）。作れなければ従来の 0/1
                ScanSil.field(vh, nx, ny, nz, lo, t.voxel, imgs, floorY, threads)?.let { fl -> lastField = fl; lastFieldLo = lo.copyOf(); lastFieldN = n.copyOf(); return writeField(t, fl, lo, n) }
                return writeSolid(t, vh, lo, n)
            }
        }
        val why = ScanSil.lastLog
        // v0.133.0：手がかりには測れた面も入れる。床につながる中身だけだと、宙に浮いた花が「物の外」の背景になり、写真の輪郭で全部消えていた
        val solid = ScanSil.carve(if (body == null) solid0 else BooleanArray(occ.size) { solid0[it] || seenObj[it] }, seenObj, nx, ny, nz, lo, t.voxel, imgs, threads)?.let { k -> BooleanArray(k.size) { k[it] && solid0[it] } } ?: solid0
        ScanSil.lastLog = why + "\n" + ScanSil.lastLog
        // 輪郭の外の、確かめた面（背景の切れ端・飛び出した雑音・物の根元に付いた床）を消す。床そのもの（floorY + 3 mm より下）は残す
        ScanSil.lastVotes?.let { votes ->
            val yMin = ((floorY + 0.003f) / t.voxel).toInt() - lo[1]
            for (z in 0 until nz) for (y in max(0, yMin) until ny) for (x in 0 until nx) {
                val id = (z * ny + y) * nx + x
                if (votes[id] < ScanSil.VOTES) continue
                val i = x + lo[0]; val j = y + lo[1]; val kk = z + lo[2]
                val blk = t.blocks[Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(kk, Tsdf.N))] ?: continue
                val l = t.local(i, j, kk); blk.weight[l] = 0f
            }
        }
        var fld = FloatArray(occ.size) { if (solid[it]) -1f else 1f }
        repeat(2) {
            val o = FloatArray(fld.size)
            for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
                var s = 0f; var c = 0
                for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) {
                    val xx = x + dx; val yy = y + dy; val zz = z + dz
                    if (xx < 0 || yy < 0 || zz < 0 || xx >= nx || yy >= ny || zz >= nz) continue
                    s += fld[(zz * ny + yy) * nx + xx]; c++
                }
                o[(z * ny + y) * nx + x] = s / c
            }
            fld = o
        }
        // v0.62.1：穴埋めは、写真で確かめた面（重みのある面）から NEAR_VOX 以内だけ。
        // それより遠い所は「見通せなかった空間」の縁で、物の面ではない（v0.62.0 まではここが斜めの幕になり、背景の色が付いていた）
        val near = BooleanArray(occ.size)
        val queue = IntArray(occ.size); var tail = 0
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
            val i = x + lo[0]; val j = y + lo[1]; val kk = z + lo[2]
            val blk = t.blocks[Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(kk, Tsdf.N))] ?: continue
            val l = t.local(i, j, kk)
            if (blk.weight[l] >= ScanParams.EXTRACT_MIN_WEIGHT && abs(blk.dist[l]) < 0.5f) { val id = (z * ny + y) * nx + x; near[id] = true; queue[tail++] = id }
        }
        var head = 0
        repeat(NEAR_VOX) {
            val end = tail
            while (head < end) {
                val id = queue[head++]; val x = id % nx; val y = (id / nx) % ny; val z = id / (nx * ny)
                fun add(q: Int) { if (!near[q]) { near[q] = true; queue[tail++] = q } }
                if (x > 0) add(id - 1); if (x < nx - 1) add(id + 1)
                if (y > 0) add(id - nx); if (y < ny - 1) add(id + nx)
                if (z > 0) add(id - nx * ny); if (z < nz - 1) add(id + nx * ny)
            }
        }
        // 輪郭の外側 2 ボクセルにも「外」を書く（面は内と外の両方に重みがないと作られない）
        val hullBand = hull.copyOf()
        repeat(2) {
            val src = hullBand.copyOf()
            for (z in 1 until nz - 1) for (y in 1 until ny - 1) for (x in 1 until nx - 1) {
                val id = (z * ny + y) * nx + x
                if (!src[id] && (src[id - 1] || src[id + 1] || src[id - nx] || src[id + nx] || src[id - nx * ny] || src[id + nx * ny])) hullBand[id] = true
            }
        }
        var filled = 0
        val c = FloatArray(3)
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
            val hv = fld[(z * ny + y) * nx + x]
            val id = (z * ny + y) * nx + x
            if (abs(hv) > 0.95f || !(near[id] || hullBand[id])) continue
            val i = x + lo[0]; val j = y + lo[1]; val kk = z + lo[2]
            val key = Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(kk, Tsdf.N))
            val blk = t.blocks.getOrPut(key) { Tsdf.Block() }
            val l = t.local(i, j, kk)
            // 輪郭の内側では、弱い「空」（黒い面の誤った深度、重み OVERRIDE_W 未満）を上書きする
            if (blk.weight[l] >= (if (hull[id]) OVERRIDE_W else ScanParams.EXTRACT_MIN_WEIGHT)) continue
            if (blk.weight[l] >= ScanParams.EXTRACT_MIN_WEIGHT && !(hv < 0f && blk.dist[l] > 0f)) continue
            blk.dist[l] = hv; blk.weight[l] = 2f
            if (blk.color[l] == 0) {
                // 遮られていない写真（その画素の深度が無いか、この点より奥）から色を平均（最大 3 枚）
                var r = 0; var g = 0; var b = 0; var cnt = 0
                for ((k, im) in dimg.withIndex()) {
                    im.pose.toCam(i * t.voxel, j * t.voxel, kk * t.voxel, c)
                    if (c[2] <= 0.05f) continue
                    val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val v = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                    if (u < 0 || v < 0 || u >= im.w || v >= im.h) continue
                    val dd = depths[k][v * im.w + u]
                    if (dd > 0f && dd < c[2] - 3 * t.voxel) continue
                    val px = im.rgb[v * im.w + u]; r += (px shr 16) and 255; g += (px shr 8) and 255; b += px and 255
                    if (++cnt >= 3) break
                }
                blk.color[l] = Tsdf.SET or (if (cnt == 0) 0x808080 else ((r / cnt) shl 16) or ((g / cnt) shl 8) or (b / cnt))
            }
            filled++
        }
        return filled
    }

    /** v0.77.2：ScanSil.field が数えた「輪郭が通る写真の枚数」を頂点の位置で引く（近く 3×3×3 の最大）。無ければ null */
    internal fun rimLookup(): ((Float, Float, Float) -> Int)? {
        val rim = ScanSil.lastRim ?: return null; val g = ScanSil.lastRimGrid ?: return null; val vx = ScanSil.lastRimVoxel
        return { x, y, z ->
            val ix = Math.round(x / vx) - g[3]; val iy = Math.round(y / vx) - g[4]; val iz = Math.round(z / vx) - g[5]
            var best = 0
            for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) {
                val a = ix + dx; val b = iy + dy; val c = iz + dz
                if (a < 0 || b < 0 || c < 0 || a >= g[0] || b >= g[1] || c >= g[2]) continue
                best = maxOf(best, rim[(c * g[1] + b) * g[0] + a].toInt())
            }
            best
        }
    }

    /** Taubin のなめらか化（縮まない）。λ 0.5・μ −0.53 を iters 回。法線は面から作り直し、元の向きに合わせる */
    fun smoothMesh(m: Mesh, iters: Int = 4) {
        val nv = m.vertexCount; if (nv == 0) return
        val deg = IntArray(nv + 1); val idx = m.indices
        for (t in 0 until idx.size / 3) for (e in 0 until 3) { deg[idx[t * 3 + e] + 1] += 2 }
        for (i in 0 until nv) deg[i + 1] += deg[i]
        val adj = IntArray(deg[nv]); val fill = deg.copyOf()
        for (t in 0 until idx.size / 3) for (e in 0 until 3) {
            val a = idx[t * 3 + e]; val b = idx[t * 3 + (e + 1) % 3]; val c = idx[t * 3 + (e + 2) % 3]
            adj[fill[a]++] = b; adj[fill[a]++] = c
        }
        val p = m.positions; val tmp = FloatArray(p.size)
        repeat(iters * 2) { it2 ->
            val f = if (it2 % 2 == 0) 0.5f else -0.53f
            for (v in 0 until nv) {
                val a = deg[v]; val b = deg[v + 1]
                if (b == a) { for (c in 0..2) tmp[v * 3 + c] = p[v * 3 + c]; continue }
                for (c in 0..2) {
                    var sum = 0f; for (q in a until b) sum += p[adj[q] * 3 + c]
                    tmp[v * 3 + c] = p[v * 3 + c] + f * (sum / (b - a) - p[v * 3 + c])
                }
            }
            System.arraycopy(tmp, 0, p, 0, p.size)
        }
        val nn = FloatArray(p.size)
        for (t in 0 until idx.size / 3) {
            val a = idx[t * 3]; val b = idx[t * 3 + 1]; val c = idx[t * 3 + 2]
            val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
            val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            for (v in intArrayOf(a, b, c)) { nn[v * 3] += nx; nn[v * 3 + 1] += ny; nn[v * 3 + 2] += nz }
        }
        val no = m.normals
        for (v in 0 until nv) {
            var x = nn[v * 3]; var y = nn[v * 3 + 1]; var z = nn[v * 3 + 2]; val l = sqrt(x * x + y * y + z * z)
            if (l < 1e-12f) continue
            x /= l; y /= l; z /= l
            if (x * no[v * 3] + y * no[v * 3 + 1] + z * no[v * 3 + 2] < 0) { x = -x; y = -y; z = -z }
            no[v * 3] = x; no[v * 3 + 1] = y; no[v * 3 + 2] = z
        }
    }
}
