package com.myfilmcamera.scan3d

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 減らした面に写真を貼る（v0.67.0）。
 * 1) 写真ごとに面を描いて（三角形の番号の奥行きバッファ）、見えている三角形を知る
 * 2) 三角形ごとに一番よい写真（写る面積 × 向きの cos、白飛びの多い写真は除く）を選び、隣と同じ写真になるようにならす
 * 3) 同じ写真のつながった三角形を「切れ端」にまとめ、写真から四角く切り出してアトラス（正方形）に詰める
 *    （v0.74.0：棚詰め → 90° 回転ありのスカイライン詰め、アトラスは最大 4096。手元で 2048 の 39% しか使っていなかった）
 * 色の段差（写真ごとの明るさの違い）は直さない。写真のない三角形は頂点色の平均で塗る
 */
object ScanTexture {
    const val MIN_COS = 0.2f
    const val MIN_VISIBLE = 0.6f
    const val PAD = 2
    const val MAX_ATLAS = 4096
    const val SMOOTH_ITERS = 4
    const val COLOR_MIN_VIEWS = 3
    const val COLOR_OUTLIER_MIN = 25f   // 平均色（0〜255）の中央値からのずれがこれ未満なら外れ値にしない
    const val COLOR_OUTLIER_SCORE = 0.05f

    class Result(
        val positions: FloatArray, val normals: FloatArray, val uvs: FloatArray, val colors: IntArray, val indices: IntArray,
        val atlas: IntArray, val size: Int, val log: String,
    ) {
        val vertexCount get() = positions.size / 3
        val triangleCount get() = indices.size / 3
        fun png(): ByteArray = encodePng(atlas, size, size)
        /** アプリの中で見る形（v0.70.0）：減らした面と、貼った写真 */
        fun viewMesh() = Mesh(positions, normals, colors, FloatArray(vertexCount), indices)
        fun viewTex() = ViewTex(uvs, atlas, size, size)
    }

    /**
     * hi：写真 k を元の大きさ（歪み取り・明るさの補正済み）で返す。null なら imgs から貼る（v0.72.0）。
     * hiScale：hi の幅 ÷ imgs の幅。貼る解像度をそこまで上げる（アトラスは MAX_ATLAS まで）
     */
    fun run(m: Mesh, imgs: List<ScanRefine.Img>, hiScale: Float = 1f, hi: ((Int) -> ScanRefine.Img?)? = null): Result {
        val nt = m.triangleCount; val ni = imgs.size; val p = m.positions; val F = m.indices
        // 三角形の法線と重心
        val tn = FloatArray(nt * 3); val tc = FloatArray(nt * 3)
        for (t in 0 until nt) {
            val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
            val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
            val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
            var nx = uy * vz - uz * vy; var ny = uz * vx - ux * vz; var nz = ux * vy - uy * vx
            val l = sqrt(nx * nx + ny * ny + nz * nz); if (l > 0) { nx /= l; ny /= l; nz /= l }
            tn[t * 3] = nx; tn[t * 3 + 1] = ny; tn[t * 3 + 2] = nz
            for (k in 0..2) tc[t * 3 + k] = (p[a * 3 + k] + p[b * 3 + k] + p[c * 3 + k]) / 3
        }
        // 面の向きが外向きか（重心から見て法線が外を向くか）。SurfaceNets の向きに依らないよう、全体の重心で決める
        val cx = (0 until nt).map { tc[it * 3] }.average().toFloat(); val cy = (0 until nt).map { tc[it * 3 + 1] }.average().toFloat(); val cz = (0 until nt).map { tc[it * 3 + 2] }.average().toFloat()
        var outward = 0
        for (t in 0 until nt) if ((tc[t * 3] - cx) * tn[t * 3] + (tc[t * 3 + 1] - cy) * tn[t * 3 + 1] + (tc[t * 3 + 2] - cz) * tn[t * 3 + 2] > 0) outward++
        val sgn = if (outward * 2 >= nt) 1f else -1f

        // 1)・2) 写真ごとの得点
        val score = FloatArray(nt * ni)
        val meanCol = FloatArray(nt * ni * 3)
        val uvPx = FloatArray(ni * m.vertexCount * 2)
        val c3 = FloatArray(3)
        for ((k, im) in imgs.withIndex()) {
            val w = im.w; val h = im.h
            val z = FloatArray(m.vertexCount); val off = k * m.vertexCount * 2
            for (v in 0 until m.vertexCount) {
                im.pose.toCam(p[v * 3], p[v * 3 + 1], p[v * 3 + 2], c3)
                z[v] = c3[2]
                uvPx[off + v * 2] = if (c3[2] > 0.05f) im.k.fx * c3[0] / c3[2] + im.k.cx - im.k.centerOffset else -1e6f
                uvPx[off + v * 2 + 1] = if (c3[2] > 0.05f) im.k.fy * c3[1] / c3[2] + im.k.cy - im.k.centerOffset else -1e6f
            }
            val id = IntArray(w * h) { -1 }; val zb = FloatArray(w * h) { Float.MAX_VALUE }
            val cnt = IntArray(nt); val spec = IntArray(nt); val area = FloatArray(nt)
            for (t in 0 until nt) {
                val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
                if (z[a] <= 0.05f || z[b] <= 0.05f || z[c] <= 0.05f) continue
                raster(uvPx, off, a, b, c, w, h) { x, y, l0, l1, l2 ->
                    val zz = l0 * z[a] + l1 * z[b] + l2 * z[c]; val i = y * w + x
                    if (zz < zb[i]) { zb[i] = zz; id[i] = t }
                }
            }
            val sr = FloatArray(nt); val sg = FloatArray(nt); val sb = FloatArray(nt)
            for (i in 0 until w * h) { val t = id[i]; if (t >= 0) { cnt[t]++; if (im.spec[i]) spec[t]++; val c = im.rgb[i]; sr[t] += ((c shr 16) and 255).toFloat(); sg[t] += ((c shr 8) and 255).toFloat(); sb[t] += (c and 255).toFloat() } }
            for (t in 0 until nt) if (cnt[t] > 0) { meanCol[(t * ni + k) * 3] = sr[t] / cnt[t]; meanCol[(t * ni + k) * 3 + 1] = sg[t] / cnt[t]; meanCol[(t * ni + k) * 3 + 2] = sb[t] / cnt[t] }
            val C = im.pose.t
            for (t in 0 until nt) {
                val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
                if (z[a] <= 0.05f || z[b] <= 0.05f || z[c] <= 0.05f) continue
                var inside = true
                for (v in intArrayOf(a, b, c)) { val u = uvPx[off + v * 2]; val vv = uvPx[off + v * 2 + 1]; if (u < PAD || vv < PAD || u > w - 1 - PAD || vv > h - 1 - PAD) inside = false }
                if (!inside) continue
                val ar = kotlin.math.abs((uvPx[off + b * 2] - uvPx[off + a * 2]) * (uvPx[off + c * 2 + 1] - uvPx[off + a * 2 + 1]) -
                    (uvPx[off + c * 2] - uvPx[off + a * 2]) * (uvPx[off + b * 2 + 1] - uvPx[off + a * 2 + 1])) / 2
                area[t] = ar
                var dx = C[0] - tc[t * 3]; var dy = C[1] - tc[t * 3 + 1]; var dz = C[2] - tc[t * 3 + 2]
                val l = sqrt(dx * dx + dy * dy + dz * dz); dx /= l; dy /= l; dz /= l
                val cs = sgn * (dx * tn[t * 3] + dy * tn[t * 3 + 1] + dz * tn[t * 3 + 2])
                if (cs < MIN_COS) continue
                val vis = if (ar < 1f) 1f else min(1f, cnt[t] / ar)
                if (vis < MIN_VISIBLE || (cnt[t] > 0 && spec[t] * 3 > cnt[t])) continue
                score[t * ni + k] = max(ar, 0.5f) * cs * cs
            }
        }
        // v0.79.3：色の多数決。三角形を写した写真の平均色の中央値から大きく外れる写真（輪郭の外の床や、ずれた面の別の場所を写した写真）は得点を下げる
        var demoted = 0
        for (t in 0 until nt) {
            val ks = (0 until ni).filter { score[t * ni + it] > 0f }
            if (ks.size < COLOR_MIN_VIEWS) continue
            val med = FloatArray(3) { c -> ks.map { meanCol[(t * ni + it) * 3 + c] }.sorted()[ks.size / 2] }
            val dist = ks.map { k -> ((0..2).sumOf { c -> abs(meanCol[(t * ni + k) * 3 + c] - med[c]).toDouble() } / 3).toFloat() }
            val mad = dist.sorted()[ks.size / 2]
            val thr = max(COLOR_OUTLIER_MIN, 3f * mad)
            for ((j, k) in ks.withIndex()) if (dist[j] > thr) { score[t * ni + k] *= COLOR_OUTLIER_SCORE; demoted++ }
        }
        // 隣（辺を共有する三角形）
        val nb = IntArray(nt * 3) { -1 }
        run {
            val e = HashMap<Long, Int>()
            for (t in 0 until nt) for (k in 0..2) {
                val a = F[t * 3 + k]; val b = F[t * 3 + (k + 1) % 3]
                val key = if (a < b) (a.toLong() shl 32) or b.toLong() else (b.toLong() shl 32) or a.toLong()
                val o = e.remove(key)
                if (o == null) e[key] = t * 3 + k else { nb[t * 3 + k] = o / 3; nb[o] = t }
            }
        }
        val label = IntArray(nt) { t -> var bk = -1; var bs = 0f; for (k in 0 until ni) if (score[t * ni + k] > bs) { bs = score[t * ni + k]; bk = k }; bk }
        repeat(SMOOTH_ITERS) {
            val nl = label.copyOf()
            for (t in 0 until nt) {
                val best = label[t]; if (best < 0) continue
                val bs = score[t * ni + best]
                var pick = best; var pv = bs * (1 + 0.6f * (0..2).count { nb[t * 3 + it] >= 0 && label[nb[t * 3 + it]] == best })
                for (q in 0..2) {
                    val o = nb[t * 3 + q]; if (o < 0) continue
                    val k = label[o]; if (k < 0 || k == pick) continue
                    val s = score[t * ni + k]; if (s <= 0f) continue
                    val v = s * (1 + 0.6f * (0..2).count { nb[t * 3 + it] >= 0 && label[nb[t * 3 + it]] == k })
                    if (v > pv) { pv = v; pick = k }
                }
                nl[t] = pick
            }
            System.arraycopy(nl, 0, label, 0, nt)
        }
        // 3) 切れ端（同じ写真のつながり）
        val chart = IntArray(nt) { -1 }; var nc = 0; val q = IntArray(nt)
        val charts = ArrayList<IntArray>()
        for (s in 0 until nt) {
            if (chart[s] >= 0 || label[s] < 0) continue
            var head = 0; var tail = 0; q[tail++] = s; chart[s] = nc
            while (head < tail) { val t = q[head++]; for (k in 0..2) { val o = nb[t * 3 + k]; if (o >= 0 && chart[o] < 0 && label[o] == label[s]) { chart[o] = nc; q[tail++] = o } } }
            charts += q.copyOf(tail); nc++
        }
        // 切れ端ごとの写真の四角
        class Rect(val c: Int, val k: Int, val x0: Int, val y0: Int, val w: Int, val h: Int) { var ax = 0; var ay = 0; var rot = false }
        val rects = charts.mapIndexed { ci, ts ->
            val k = label[ts[0]]; val off = k * m.vertexCount * 2
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            for (t in ts) for (j in 0..2) { val v = F[t * 3 + j]; x0 = min(x0, uvPx[off + v * 2]); x1 = max(x1, uvPx[off + v * 2]); y0 = min(y0, uvPx[off + v * 2 + 1]); y1 = max(y1, uvPx[off + v * 2 + 1]) }
            val ix0 = (x0.toInt() - PAD).coerceAtLeast(0); val iy0 = (y0.toInt() - PAD).coerceAtLeast(0)
            val ix1 = (x1.toInt() + 1 + PAD).coerceAtMost(imgs[k].w - 1); val iy1 = (y1.toInt() + 1 + PAD).coerceAtMost(imgs[k].h - 1)
            Rect(ci, k, ix0, iy0, ix1 - ix0 + 1, iy1 - iy0 + 1)
        }
        // 写真のない三角形用の 4×4（灰色の平均）
        val noTex = (0 until nt).filter { label[it] < 0 }
        val totalArea = rects.sumOf { it.w.toLong() * it.h } + 16
        val want = if (hi != null) max(1f, hiScale) else 1f
        // 詰め方の効率（スカイライン＋回転で約 0.8）を見込んで大きさを決め、入らなければ大きく、最大でも入らなければ縮める
        var size = 256; while (size < MAX_ATLAS && size.toLong() * size * PACK_EFF < totalArea * want * want) size *= 2
        var scale = want
        fun pack(sc: Float): Boolean = skyline(rects.map { max(1, (it.w * sc).toInt() + 1) to max(1, (it.h * sc).toInt() + 1) }, size, size - 4)
            ?.also { pl -> for (i in rects.indices) { rects[i].ax = pl[i * 3]; rects[i].ay = pl[i * 3 + 1]; rects[i].rot = pl[i * 3 + 2] == 1 } } != null
        while (!pack(scale)) { if (size < MAX_ATLAS) size *= 2 else scale *= 0.95f }
        // 記録用：切れ端の四角のうち三角形が占める割合、アトラスのうち四角が占める割合
        val triPx = run {
            var sum = 0.0
            for (r in rects) { val off = r.k * m.vertexCount * 2
                for (t in charts[r.c]) { val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
                    sum += kotlin.math.abs((uvPx[off + b * 2] - uvPx[off + a * 2]) * (uvPx[off + c * 2 + 1] - uvPx[off + a * 2 + 1]) -
                        (uvPx[off + c * 2] - uvPx[off + a * 2]) * (uvPx[off + b * 2 + 1] - uvPx[off + a * 2 + 1])) / 2 } }
            sum
        }
        val fillLog = "rectFill %.2f atlasFill %.2f".format(triPx / (totalArea - 16), totalArea * scale * scale / (size.toDouble() * size))
        // 明るさをそろえる：三角形の重心の色を、写っているすべての写真で見て中央値（明るさ順）を基準にし、
        // 切れ端ごとに「基準の和 ÷ 選んだ写真の和」を色ごとの倍率にする（0.6〜1.6）
        val gain = Array(charts.size) { floatArrayOf(1f, 1f, 1f) }
        run {
            val ref = FloatArray(nt * 3); val own = FloatArray(nt * 3); val okT = BooleanArray(nt)
            val cs = IntArray(ni); val ls = FloatArray(ni)
            for (t in 0 until nt) {
                if (label[t] < 0) continue
                var n = 0
                for (k in 0 until ni) {
                    if (score[t * ni + k] <= 0f) continue
                    val off = k * m.vertexCount * 2; val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
                    val u = (uvPx[off + a * 2] + uvPx[off + b * 2] + uvPx[off + c * 2]) / 3; val v = (uvPx[off + a * 2 + 1] + uvPx[off + b * 2 + 1] + uvPx[off + c * 2 + 1]) / 3
                    val col = bilinear(imgs[k], u, v); cs[n] = col
                    ls[n] = ((col shr 16) and 255) * 0.299f + ((col shr 8) and 255) * 0.587f + (col and 255) * 0.114f
                    if (k == label[t]) for (ch in 0..2) own[t * 3 + ch] = ((col shr (16 - 8 * ch)) and 255).toFloat()
                    n++
                }
                if (n < 2) continue
                val ord = (0 until n).sortedBy { ls[it] }; val med = cs[ord[n / 2]]
                for (ch in 0..2) ref[t * 3 + ch] = ((med shr (16 - 8 * ch)) and 255).toFloat()
                okT[t] = true
            }
            for ((ci, ts) in charts.withIndex()) {
                val sr = FloatArray(3); val so = FloatArray(3)
                for (t in ts) if (okT[t]) for (ch in 0..2) { sr[ch] += ref[t * 3 + ch]; so[ch] += own[t * 3 + ch] }
                for (ch in 0..2) if (so[ch] > 1f && sr[ch] > 1f) gain[ci][ch] = (sr[ch] / so[ch]).coerceIn(0.6f, 1.6f)
            }
        }
        val atlas = IntArray(size * size) { 0xFF808080.toInt() }
        var hiUsed = 0
        for ((k, rs) in rects.groupBy { it.k }) {
            // 写真は 1 枚ずつ元の大きさで読み、その写真の切れ端を全部貼ってから捨てる
            val src = if (hi != null && scale > 1.05f) runCatching { hi(k) }.getOrNull() else null
            if (src != null) hiUsed++
            val im = src ?: imgs[k]; val f = im.w.toFloat() / imgs[k].w
            // v0.77.1：hi が別の姿勢（静止画）なら、写真 k の深度（模型を描いた z）で 3D に戻し、hi に写して色を取る
            val zb = if (src != null && !samePose(src.pose, imgs[k].pose)) depthBuffer(p, F, nt, imgs[k]) else null
            val q = FloatArray(3); val wq = FloatArray(3); val ik = imgs[k].k
            for (r in rs) {
            val g = gain[r.c]
            val rw = max(1, (r.w * scale).toInt() + 1); val rh = max(1, (r.h * scale).toInt() + 1)
            for (yy in 0 until rh) for (xx in 0 until rw) {
                val sx = r.x0 + xx / scale; val sy = r.y0 + yy / scale
                val c = if (zb == null) bilinear(im, (sx + 0.5f) * f - 0.5f, (sy + 0.5f) * f - 0.5f) else {
                    val z = zb[sy.toInt().coerceIn(0, imgs[k].h - 1) * imgs[k].w + sx.toInt().coerceIn(0, imgs[k].w - 1)]
                    if (z <= 0f || z == Float.MAX_VALUE) bilinear(imgs[k], sx, sy) else {
                        imgs[k].pose.toWorld((sx - ik.cx + ik.centerOffset) / ik.fx * z, (sy - ik.cy + ik.centerOffset) / ik.fy * z, z, wq)
                        im.pose.toCam(wq[0], wq[1], wq[2], q)
                        if (q[2] <= 0.02f) bilinear(imgs[k], sx, sy)
                        else bilinear(im, im.k.fx * q[0] / q[2] + im.k.cx - im.k.centerOffset, im.k.fy * q[1] / q[2] + im.k.cy - im.k.centerOffset)
                    }
                }
                // 回転した切れ端は縦横を入れ替えて置く（写真の x → アトラスの y）
                atlas[if (r.rot) (r.ay + xx) * size + r.ax + yy else (r.ay + yy) * size + r.ax + xx] = (0xFF shl 24) or ((((c shr 16) and 255) * g[0]).toInt().coerceIn(0, 255) shl 16) or
                    ((((c shr 8) and 255) * g[1]).toInt().coerceIn(0, 255) shl 8) or (((c and 255) * g[2]).toInt().coerceIn(0, 255))
            }
            }
        }
        // 灰色の場所（右下の 4×4）
        var gr = 0L; var gg = 0L; var gb = 0L; var gn = 0
        for (t in noTex) for (j in 0..2) { val c = m.colors[F[t * 3 + j]]; gr += (c shr 16) and 255; gg += (c shr 8) and 255; gb += c and 255; gn++ }
        val gray = if (gn == 0) 0x808080 else ((gr / gn).toInt() shl 16) or ((gg / gn).toInt() shl 8) or (gb / gn).toInt()
        for (yy in size - 4 until size) for (xx in size - 4 until size) atlas[yy * size + xx] = gray or (0xFF shl 24)
        // 頂点を（頂点, 切れ端）ごとに作り直す
        val vmap = HashMap<Long, Int>()
        val pos = ArrayList<Float>(); val uv = ArrayList<Float>(); val idx = IntArray(nt * 3)
        for (t in 0 until nt) for (j in 0..2) {
            val v = F[t * 3 + j]; val ci = chart[t]
            val key = (v.toLong() shl 32) or (ci + 1).toLong()
            idx[t * 3 + j] = vmap.getOrPut(key) {
                for (a in 0..2) pos += p[v * 3 + a]
                if (ci < 0) { uv += (size - 2f) / size; uv += (size - 2f) / size }
                else {
                    val r = rects[ci]; val off = r.k * m.vertexCount * 2
                    val du = (uvPx[off + v * 2] - r.x0 + 0.5f) * scale; val dv = (uvPx[off + v * 2 + 1] - r.y0 + 0.5f) * scale
                    if (r.rot) { uv += (r.ax + dv) / size; uv += (r.ay + du) / size }
                    else { uv += (r.ax + du) / size; uv += (r.ay + dv) / size }
                }
                pos.size / 3 - 1
            }
        }
        val P = pos.toFloatArray(); val UV = uv.toFloatArray(); val nv = P.size / 3
        val mesh = Mesh(P, FloatArray(nv * 3), IntArray(nv), FloatArray(nv), idx)
        ScanSimplify.vertexNormals(mesh)
        // アプリの中で見る用の頂点色（貼った色の、その頂点の位置の値）
        val col = IntArray(nv) { v -> val x = (UV[v * 2] * size).toInt().coerceIn(0, size - 1); val y = (UV[v * 2 + 1] * size).toInt().coerceIn(0, size - 1); atlas[y * size + x] and 0xFFFFFF }
        val log = "texture tris $nt charts ${charts.size} untextured ${noTex.size} colorDemoted $demoted atlas $size scale %.2f hi $hiUsed verts $nv $fillLog\n".format(scale)
        return Result(P, mesh.normals, UV, col, idx, atlas, size, log)
    }

    private fun samePose(a: Pose, b: Pose): Boolean = (0..8).all { abs(a.r[it] - b.r[it]) < 1e-6f } && (0..2).all { abs(a.t[it] - b.t[it]) < 1e-6f }

    /** 模型を写真 im に描いた奥行き（カメラの z、写っていなければ MAX） */
    private fun depthBuffer(p: FloatArray, F: IntArray, nt: Int, im: ScanRefine.Img): FloatArray {
        val w = im.w; val h = im.h; val zb = FloatArray(w * h) { Float.MAX_VALUE }
        val c = FloatArray(3); val u = FloatArray(3); val v = FloatArray(3); val z = FloatArray(3)
        for (t in 0 until nt) {
            var ok = true
            for (j in 0..2) {
                val a = F[t * 3 + j]; im.pose.toCam(p[a * 3], p[a * 3 + 1], p[a * 3 + 2], c)
                if (c[2] <= 0.02f) { ok = false; break }
                z[j] = c[2]; u[j] = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; v[j] = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset
            }
            if (!ok) continue
            val den = (v[1] - v[2]) * (u[0] - u[2]) + (u[2] - u[1]) * (v[0] - v[2])
            if (abs(den) < 1e-9f) continue
            val x0 = max(0, kotlin.math.floor(minOf(u[0], u[1], u[2])).toInt()); val x1 = min(w - 1, kotlin.math.ceil(maxOf(u[0], u[1], u[2])).toInt())
            val y0 = max(0, kotlin.math.floor(minOf(v[0], v[1], v[2])).toInt()); val y1 = min(h - 1, kotlin.math.ceil(maxOf(v[0], v[1], v[2])).toInt())
            for (yy in y0..y1) for (xx in x0..x1) {
                val w0 = ((v[1] - v[2]) * (xx - u[2]) + (u[2] - u[1]) * (yy - v[2])) / den
                val w1 = ((v[2] - v[0]) * (xx - u[2]) + (u[0] - u[2]) * (yy - v[2])) / den
                val w2 = 1 - w0 - w1
                if (w0 < -0.01f || w1 < -0.01f || w2 < -0.01f) continue
                val zz = 1f / (w0 / z[0] + w1 / z[1] + w2 / z[2])
                if (zz < zb[yy * w + xx]) zb[yy * w + xx] = zz
            }
        }
        return zb
    }

    private fun bilinear(im: ScanRefine.Img, x: Float, y: Float): Int {
        val x0 = x.toInt().coerceIn(0, im.w - 1); val y0 = y.toInt().coerceIn(0, im.h - 1)
        val x1 = min(x0 + 1, im.w - 1); val y1 = min(y0 + 1, im.h - 1)
        val fx = (x - x0).coerceIn(0f, 1f); val fy = (y - y0).coerceIn(0f, 1f)
        fun ch(c: Int, s: Int) = (c shr s) and 255
        var out = 0xFF shl 24
        for (s in intArrayOf(16, 8, 0)) {
            val a = ch(im.rgb[y0 * im.w + x0], s) * (1 - fx) + ch(im.rgb[y0 * im.w + x1], s) * fx
            val b = ch(im.rgb[y1 * im.w + x0], s) * (1 - fx) + ch(im.rgb[y1 * im.w + x1], s) * fx
            out = out or ((a * (1 - fy) + b * fy + 0.5f).toInt().coerceIn(0, 255) shl s)
        }
        return out
    }

    /** 三角形の内側の画素（中心）ごとに重心座標を渡す */
    private inline fun raster(uv: FloatArray, off: Int, a: Int, b: Int, c: Int, w: Int, h: Int, f: (Int, Int, Float, Float, Float) -> Unit) {
        val ax = uv[off + a * 2]; val ay = uv[off + a * 2 + 1]; val bx = uv[off + b * 2]; val by = uv[off + b * 2 + 1]; val cx = uv[off + c * 2]; val cy = uv[off + c * 2 + 1]
        val d = (bx - ax) * (cy - ay) - (cx - ax) * (by - ay); if (kotlin.math.abs(d) < 1e-6f) return
        val x0 = max(0, kotlin.math.floor(min(ax, min(bx, cx))).toInt()); val x1 = min(w - 1, kotlin.math.ceil(max(ax, max(bx, cx))).toInt())
        val y0 = max(0, kotlin.math.floor(min(ay, min(by, cy))).toInt()); val y1 = min(h - 1, kotlin.math.ceil(max(ay, max(by, cy))).toInt())
        if (x1 - x0 > w || y1 - y0 > h) return
        for (y in y0..y1) for (x in x0..x1) {
            val px = x.toFloat(); val py = y.toFloat()
            val l1 = ((px - ax) * (cy - ay) - (cx - ax) * (py - ay)) / d
            val l2 = ((bx - ax) * (py - ay) - (px - ax) * (by - ay)) / d
            val l0 = 1 - l1 - l2
            if (l0 >= -1e-4f && l1 >= -1e-4f && l2 >= -1e-4f) f(x, y, l0, l1, l2)
        }
    }

    /** 詰め方の効率の見込み（大きさを決めるときだけ使う） */
    const val PACK_EFF = 0.8

    /**
     * スカイライン（下から積む）詰め、90° 回転あり（v0.74.0）。sizes は (幅, 高さ)。大きい順に、置いた上端が一番低くなる所へ置く。
     * 戻り値は 1 つにつき (x, y, 回転なら 1)。入らなければ null
     */
    fun skyline(sizes: List<Pair<Int, Int>>, width: Int, height: Int): IntArray? {
        val out = IntArray(sizes.size * 3)
        // 空の上端の折れ線：x の昇順に (x, y, 幅)
        val sx = ArrayList<Int>(); val sy = ArrayList<Int>(); val sw = ArrayList<Int>()
        sx += 0; sy += 0; sw += width
        val order = sizes.indices.sortedByDescending { max(sizes[it].first, sizes[it].second) * 4096L + min(sizes[it].first, sizes[it].second) }
        for (i in order) {
            val (w0, h0) = sizes[i]
            var bestTop = Int.MAX_VALUE; var bestX = 0; var bestY = 0; var bestRot = false; var bestSeg = -1; var bestWaste = Int.MAX_VALUE
            for (rot in booleanArrayOf(false, true)) {
                val w = if (rot) h0 else w0; val h = if (rot) w0 else h0
                if (rot && w0 == h0) continue
                for (j in sx.indices) {
                    val x = sx[j]; if (x + w > width) break
                    var y = 0; var k = j; var covered = 0
                    while (covered < w) { y = max(y, sy[k]); covered += if (k == j) sw[k] else sw[k]; k++; if (covered < w && k >= sx.size) { y = Int.MAX_VALUE; break } }
                    if (y == Int.MAX_VALUE || y + h > height) continue
                    // 下にできる隙間（無駄）が少なく、上端が低い所
                    var waste = 0; var c2 = 0; k = j
                    while (c2 < w) { val take = min(sw[k], w - c2); waste += (y - sy[k]) * take; c2 += take; k++ }
                    val top = y + h
                    if (top < bestTop || (top == bestTop && waste < bestWaste)) { bestTop = top; bestX = x; bestY = y; bestRot = rot; bestSeg = j; bestWaste = waste }
                }
            }
            if (bestSeg < 0) return null
            val w = if (bestRot) h0 else w0; val h = if (bestRot) w0 else h0
            out[i * 3] = bestX; out[i * 3 + 1] = bestY; out[i * 3 + 2] = if (bestRot) 1 else 0
            // 折れ線を更新：[bestX, bestX + w) を高さ bestY + h に
            val nx = ArrayList<Int>(); val ny = ArrayList<Int>(); val nw = ArrayList<Int>()
            fun add(x: Int, y: Int, ww: Int) {
                if (ww <= 0) return
                if (nx.isNotEmpty() && ny[ny.size - 1] == y && nx[nx.size - 1] + nw[nw.size - 1] == x) nw[nw.size - 1] += ww
                else { nx += x; ny += y; nw += ww }
            }
            val e = bestX + w; var placed = false
            for (j in sx.indices) {
                val a = sx[j]; val b = sx[j] + sw[j]
                if (b <= bestX || a >= e) { if (a >= e && !placed) { add(bestX, bestY + h, w); placed = true }; add(a, sy[j], sw[j]); continue }
                if (a < bestX) add(a, sy[j], bestX - a)
                if (!placed) { add(bestX, bestY + h, w); placed = true }
                if (b > e) add(e, sy[j], b - e)
            }
            if (!placed) add(bestX, bestY + h, w)
            sx.clear(); sy.clear(); sw.clear(); sx.addAll(nx); sy.addAll(ny); sw.addAll(nw)
        }
        return out
    }

    /** RGB の PNG（Android に依らない） */
    fun encodePng(px: IntArray, w: Int, h: Int): ByteArray {
        val raw = ByteArray((w * 3 + 1) * h)
        var o = 0
        for (y in 0 until h) { raw[o++] = 0; for (x in 0 until w) { val c = px[y * w + x]; raw[o++] = (c shr 16).toByte(); raw[o++] = (c shr 8).toByte(); raw[o++] = c.toByte() } }
        val def = Deflater(6); def.setInput(raw); def.finish()
        val z = ByteArrayOutputStream(); val buf = ByteArray(65536)
        while (!def.finished()) { val n = def.deflate(buf); z.write(buf, 0, n) }
        def.end()
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        fun chunk(type: String, data: ByteArray) {
            out.write(ByteBuffer.allocate(4).putInt(data.size).array())
            val t = type.toByteArray(Charsets.US_ASCII); out.write(t); out.write(data)
            val crc = CRC32(); crc.update(t); crc.update(data)
            out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
        }
        chunk("IHDR", ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(2).put(0).put(0).put(0).array())
        chunk("IDAT", z.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}

/** アプリの中で見るテクスチャ（v0.70.0）。uvs は頂点ごとの (u, v)（glTF と同じく左上が原点）、rgb は 0xRRGGBB で上の行から */
class ViewTex(val uvs: FloatArray, val rgb: IntArray, val w: Int, val h: Int)
