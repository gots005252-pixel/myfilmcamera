package com.myfilmcamera.scan3d

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 減らした面に写真を貼る（v0.67.0）。
 * 1) 写真ごとに面を描いて（三角形の番号の奥行きバッファ）、見えている三角形を知る
 * 2) 三角形ごとに一番よい写真（写る面積 × 向きの cos、白飛びの多い写真は除く）を選び、隣と同じ写真になるようにならす
 * 3) 同じ写真のつながった三角形を「切れ端」にまとめ、写真から四角く切り出してアトラス（正方形）に詰める
 *    （v0.74.0：棚詰め → 90° 回転ありのスカイライン詰め、アトラスは最大 4096。手元で 2048 の 39% しか使っていなかった）
 * 写真のない三角形は頂点色の平均で塗る
 * v0.83.0（Scan_20261220_091358 の破綻の原因）：①切れ端ごとの明るさの段差（隣の差 13、実物 3.6）②静止画の色合わせのずれ
 * ③三角形 1 枚の切れ端が 216/417。→ 明るさの多数決で写真を選ぶ・小さな切れ端を隣へ寄せる・合わない静止画はプレビューで貼る・
 * 境目の明るさを頂点ごとの足し算でならす（Waechter ほか 2014 の全体の色合わせ）
 */
object ScanTexture {
    const val MIN_COS = 0.2f
    const val MIN_VISIBLE = 0.6f
    const val PAD = 2
    const val MAX_ATLAS = 4096
    const val SMOOTH_ITERS = 10
    const val SMOOTH_BONUS = 1.0f       // 隣と同じ写真 1 辺ごとの得点の上乗せ（v0.83.0：0.6 → 1.0）
    const val REGION_DEG = 25f          // 平らな面とみなす法線の角度（v0.84.0）
    const val REGION_COVER = 0.95       // 面の面積のこれ以上を写す写真があれば面全体を 1 枚に
    const val REGION_MIN_TRIS = 8
    const val SMALL_CHART = 3           // これ以下の三角形の切れ端は隣の写真へ寄せる（v0.83.0）
    val LUM_SIGMA = System.getProperty("s3d.lumsig")?.toFloat() ?: 15f           // 明るさの多数決：中央値からのずれ（0〜255）の幅（v0.83.0）
    const val STILL_RESID_MAX = 12f     // 静止画とプレビューの色の差（倍率を合わせた後の中央値）がこれを超えた切れ端はプレビューで貼る（v0.83.1：写真ごと → 切れ端ごと）
    const val SEAM_W = 1.0              // 境目のならし：境目で色を合わせる重み
    const val LEVEL_SMOOTH_W = 0.2      // 　　　　　　　切れ端の中で補正をなめらかにする重み
    val LEVEL_ANCHOR_W = System.getProperty("s3d.anchor")?.toDouble() ?: 0.2     // 　　　　　　　写真の中央値の色に寄せる重み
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
    fun run(m: Mesh, imgs: List<ScanRefine.Img>, hiScale: Float = 1f, hi: ((Int) -> ScanRefine.Img?)? = null,
            hiAlt: ((Int) -> ScanRefine.Img?)? = null): Result {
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
        // v0.83.0：明るさの多数決。黒い光沢面は写真ごとに映り込み・露出で明るさが変わるので、中央値に近い写真を選ぶ
        for (t in 0 until nt) {
            val ks = (0 until ni).filter { score[t * ni + it] > 0f }
            if (ks.size < COLOR_MIN_VIEWS) continue
            val lum = ks.map { k -> val o = (t * ni + k) * 3; meanCol[o] * 0.299f + meanCol[o + 1] * 0.587f + meanCol[o + 2] * 0.114f }
            val med = lum.sorted()[ks.size / 2]
            for ((j, k) in ks.withIndex()) { val d = (lum[j] - med) / LUM_SIGMA; score[t * ni + k] *= exp(-0.5f * d * d) }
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
        // v0.84.0：平らな面ごとに 1 枚の写真（Scan_20261220_091358：網の奥のドームが 2 つ・側面の裂け目）。
        //  形が実物とずれた所（網の奥のコーン、凹み）は写真ごとに模様が違う場所に写るので、面の中で写真を替えると二重・裂け目になる。
        //  法線が REGION_DEG 以内でつながる面を作り、面の REGION_COVER 以上を写す写真があれば、面全体をその 1 枚にする
        val region = IntArray(nt) { -1 }; val locked = BooleanArray(nt); var nReg = 0; var regOne = 0; var regArea = 0.0; var regOneArea = 0.0
        run {
            val ta = FloatArray(nt) { t -> val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
                val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
                val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
                val x = uy * vz - uz * vy; val y = uz * vx - ux * vz; val z = ux * vy - uy * vx; sqrt(x * x + y * y + z * z) / 2 }
            val cosT = kotlin.math.cos(Math.toRadians(REGION_DEG.toDouble())).toFloat()
            val q = IntArray(nt)
            for (s0 in (0 until nt).sortedByDescending { ta[it] }) {
                if (region[s0] >= 0) continue
                var mx = tn[s0 * 3] * ta[s0]; var my = tn[s0 * 3 + 1] * ta[s0]; var mz = tn[s0 * 3 + 2] * ta[s0]
                var h = 0; var tl = 0; q[tl++] = s0; region[s0] = nReg
                while (h < tl) { val t = q[h++]
                    for (k in 0..2) { val o = nb[t * 3 + k]; if (o < 0 || region[o] >= 0) continue
                        val l = sqrt(mx * mx + my * my + mz * mz)
                        if ((tn[o * 3] * mx + tn[o * 3 + 1] * my + tn[o * 3 + 2] * mz) / l < cosT) continue
                        region[o] = nReg; q[tl++] = o; mx += tn[o * 3] * ta[o]; my += tn[o * 3 + 1] * ta[o]; mz += tn[o * 3 + 2] * ta[o] } }
                val ts = q.copyOf(tl); val A = ts.sumOf { ta[it].toDouble() }; regArea += A
                if (tl >= REGION_MIN_TRIS) {
                    var bk = -1; var bs = 0.0
                    for (k in 0 until ni) {
                        var cov = 0.0; var sc = 0.0
                        for (t in ts) if (score[t * ni + k] > 0f) { cov += ta[t]; sc += score[t * ni + k] }
                        if (cov >= REGION_COVER * A && sc > bs) { bs = sc; bk = k }
                    }
                    if (bk >= 0) { for (t in ts) if (score[t * ni + bk] > 0f) { label[t] = bk; locked[t] = true }; regOne++; regOneArea += A }
                }
                nReg++
            }
        }
        repeat(SMOOTH_ITERS) {
            val nl = label.copyOf()
            for (t in 0 until nt) {
                val best = label[t]; if (best < 0 || locked[t]) continue
                val bs = score[t * ni + best]
                var pick = best; var pv = bs * (1 + SMOOTH_BONUS * (0..2).count { nb[t * 3 + it] >= 0 && label[nb[t * 3 + it]] == best })
                for (q in 0..2) {
                    val o = nb[t * 3 + q]; if (o < 0) continue
                    val k = label[o]; if (k < 0 || k == pick) continue
                    val s = score[t * ni + k]; if (s <= 0f) continue
                    val v = s * (1 + SMOOTH_BONUS * (0..2).count { nb[t * 3 + it] >= 0 && label[nb[t * 3 + it]] == k })
                    if (v > pv) { pv = v; pick = k }
                }
                nl[t] = pick
            }
            System.arraycopy(nl, 0, label, 0, nt)
        }
        // v0.83.0：小さな切れ端（SMALL_CHART 以下）の三角形を、写っている隣の写真へ寄せる
        var merged = 0
        repeat(3) {
            val comp = IntArray(nt) { -1 }; val csz = ArrayList<Int>(); val qq = IntArray(nt)
            for (s0 in 0 until nt) {
                if (comp[s0] >= 0 || label[s0] < 0) continue
                var h = 0; var tl = 0; qq[tl++] = s0; comp[s0] = csz.size
                while (h < tl) { val t = qq[h++]; for (k in 0..2) { val o = nb[t * 3 + k]; if (o >= 0 && comp[o] < 0 && label[o] == label[s0]) { comp[o] = csz.size; qq[tl++] = o } } }
                csz += tl
            }
            var changed = 0
            for (t in 0 until nt) {
                if (label[t] < 0 || locked[t] || csz[comp[t]] > SMALL_CHART) continue
                var pick = -1; var pc = 0; var ps = 0f
                for (q0 in 0..2) {
                    val o = nb[t * 3 + q0]; if (o < 0) continue
                    val k = label[o]; if (k < 0 || k == label[t] || score[t * ni + k] <= 0f) continue
                    val c = (0..2).count { nb[t * 3 + it] >= 0 && label[nb[t * 3 + it]] == k }
                    if (c > pc || (c == pc && score[t * ni + k] > ps)) { pick = k; pc = c; ps = score[t * ni + k] }
                }
                if (pick >= 0) { label[t] = pick; changed++ }
            }
            merged += changed
            if (changed == 0) return@repeat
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
        var hiUsed = 0; var chartsMismatch = 0; val stillRes = ArrayList<Float>()
        for ((k, rs) in rects.groupBy { it.k }) {
            // 写真は 1 枚ずつ元の大きさで読み、その写真の切れ端を全部貼ってから捨てる
            val src = if (hi != null && scale > 1.05f) runCatching { hi(k) }.getOrNull() else null
            // v0.77.1：hi が別の姿勢（静止画）なら、写真 k の深度（模型を描いた z）で 3D に戻し、hi に写して色を取る
            val zb = if (src != null && !samePose(src.pose, imgs[k].pose)) depthBuffer(p, F, nt, imgs[k]) else null
            val q = FloatArray(3); val wq = FloatArray(3); val ik = imgs[k].k
            fun colorAt(im: ScanRefine.Img, zb: FloatArray?, f: Float, sx: Float, sy: Float): Int =
                if (zb == null) bilinear(im, (sx + 0.5f) * f - 0.5f, (sy + 0.5f) * f - 0.5f) else {
                    val z = zb[sy.toInt().coerceIn(0, imgs[k].h - 1) * imgs[k].w + sx.toInt().coerceIn(0, imgs[k].w - 1)]
                    if (z <= 0f || z == Float.MAX_VALUE) bilinear(imgs[k], sx, sy) else {
                        imgs[k].pose.toWorld((sx - ik.cx + ik.centerOffset) / ik.fx * z, (sy - ik.cy + ik.centerOffset) / ik.fy * z, z, wq)
                        im.pose.toCam(wq[0], wq[1], wq[2], q)
                        if (q[2] <= 0.02f) bilinear(imgs[k], sx, sy)
                        else bilinear(im, im.k.fx * q[0] / q[2] + im.k.cx - im.k.centerOffset, im.k.fy * q[1] / q[2] + im.k.cy - im.k.centerOffset)
                    }
                }
            // v0.83.1：静止画の色・位置が形を作った写真と合わない切れ端だけ（三角形の重心で、倍率を合わせた後の差 > STILL_RESID_MAX）、
            //  同じ番号のプレビューを元の大きさ（静止画と同じ 1920×1080）で貼る。v0.83.0 は写真ごと丸ごと替えていた。
            //  くっきりした方を選ぶ案は、勾配がノイズ・圧縮の跡を拾い backtest の ncc が 0.369→0.344 に落ちたので入れない
            var alt: ScanRefine.Img? = null
            val useAlt = BooleanArray(rs.size)
            if (src != null && zb != null) {
                val off = k * m.vertexCount * 2; val fS = src.w.toFloat() / imgs[k].w
                val allA = ArrayList<Int>(); val allB = ArrayList<Int>(); val per = ArrayList<Pair<List<Int>, List<Int>>>()
                for (r in rs) {
                    val A = ArrayList<Int>(); val B = ArrayList<Int>()
                    for (t in charts[r.c]) {
                        val u = (uvPx[off + F[t * 3] * 2] + uvPx[off + F[t * 3 + 1] * 2] + uvPx[off + F[t * 3 + 2] * 2]) / 3
                        val v = (uvPx[off + F[t * 3] * 2 + 1] + uvPx[off + F[t * 3 + 1] * 2 + 1] + uvPx[off + F[t * 3 + 2] * 2 + 1]) / 3
                        A += bilinear(imgs[k], u, v); B += colorAt(src, zb, fS, u, v)
                    }
                    per += A to B; allA += A; allB += B
                }
                val resAll = stillResidual(allA, allB); stillRes += resAll
                for ((j, r) in rs.withIndex()) {
                    val res = if (per[j].first.size >= 8) stillResidual(per[j].first, per[j].second) else resAll
                    if (res > STILL_RESID_MAX) {
                        if (alt == null) alt = hiAlt?.let { runCatching { it(k) }.getOrNull() }
                        if (alt != null) { useAlt[j] = true; chartsMismatch++ }
                    }
                }
            }
            if (src != null) hiUsed++
            val f0 = (src ?: imgs[k]).w.toFloat() / imgs[k].w
            for ((j, r) in rs.withIndex()) {
            val im = if (useAlt[j]) alt!! else src ?: imgs[k]; val zr = if (useAlt[j]) null else zb
            val f = if (useAlt[j]) alt!!.w.toFloat() / imgs[k].w else f0
            val g = gain[r.c]
            val rw = max(1, (r.w * scale).toInt() + 1); val rh = max(1, (r.h * scale).toInt() + 1)
            for (yy in 0 until rh) for (xx in 0 until rw) {
                val sx = r.x0 + xx / scale; val sy = r.y0 + yy / scale
                val c = colorAt(im, zr, f, sx, sy)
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
        val levelLog = runCatching { level(m, imgs, F, nt, ni, score, uvPx, chart, charts, vmap, idx, UV, nv, atlas, size) }.getOrElse { "level failed ${it.javaClass.simpleName}" }
        val mesh = Mesh(P, FloatArray(nv * 3), IntArray(nv), FloatArray(nv), idx)
        ScanSimplify.vertexNormals(mesh)
        // アプリの中で見る用の頂点色（貼った色の、その頂点の位置の値）
        val col = IntArray(nv) { v -> val x = (UV[v * 2] * size).toInt().coerceIn(0, size - 1); val y = (UV[v * 2 + 1] * size).toInt().coerceIn(0, size - 1); atlas[y * size + x] and 0xFFFFFF }
        val sr = stillRes.sorted()
        val stillLog = if (sr.isEmpty()) "" else " stills checked ${sr.size} resid med %.1f max %.1f charts to preview $chartsMismatch".format(sr[sr.size / 2], sr.last())
        val log = "texture tris $nt charts ${charts.size} regions $nReg single $regOne (area %.2f) merged $merged untextured ${noTex.size} colorDemoted $demoted atlas $size scale %.2f hi $hiUsed verts $nv $fillLog$stillLog\n".format(regOneArea / max(1e-9, regArea), scale) +
            "texture $levelLog\n"
        return Result(P, mesh.normals, UV, col, idx, atlas, size, log)
    }

    /** 静止画（B）とプレビュー（A）の色の差：色ごとの倍率（中央値の比）を合わせた後の |差| の中央値（0〜255） */
    private fun stillResidual(A: List<Int>, B: List<Int>): Float {
        if (A.size < 8) return 0f
        var sum = 0f
        for (s in intArrayOf(16, 8, 0)) {
            val a = A.map { ((it shr s) and 255).toFloat() }; val b = B.map { ((it shr s) and 255).toFloat() }
            val g = (a.sorted()[a.size / 2] + 1f) / (b.sorted()[b.size / 2] + 1f)
            sum += a.indices.map { abs(a[it] - b[it] * g) }.sorted()[a.size / 2]
        }
        return sum / 3
    }

    /**
     * v0.83.0：境目の明るさをならす（Waechter ほか 2014 の全体の色合わせ）。
     * 頂点×切れ端ごとに色の足し算 g を未知数にし、①境目では両側の色（貼った色＋g）が等しい ②切れ端の中では g がなめらか
     * ③頂点の色が、写っている写真の中央値に近い、を最小二乗で解く（色ごとに共役勾配法）。g は三角形の中で重心座標で補間してアトラスに足す
     */
    private fun level(m: Mesh, imgs: List<ScanRefine.Img>, F: IntArray, nt: Int, ni: Int, score: FloatArray, uvPx: FloatArray,
                      chart: IntArray, charts: List<IntArray>, vmap: HashMap<Long, Int>, idx: IntArray, UV: FloatArray, nv: Int,
                      atlas: IntArray, size: Int): String {
        val orig = IntArray(nv); val vch = IntArray(nv)
        for ((key, i) in vmap) { orig[i] = (key shr 32).toInt(); vch[i] = (key and 0xFFFFFFFFL).toInt() - 1 }
        fun atl(x: Float, y: Float, ch: Int): Float {
            val x0 = (x - 0.5f).toInt().coerceIn(0, size - 2); val y0 = (y - 0.5f).toInt().coerceIn(0, size - 2)
            val fx = (x - 0.5f - x0).coerceIn(0f, 1f); val fy = (y - 0.5f - y0).coerceIn(0f, 1f); val s = 16 - 8 * ch
            fun c(xx: Int, yy: Int) = ((atlas[yy * size + xx] shr s) and 255).toFloat()
            return (c(x0, y0) * (1 - fx) + c(x0 + 1, y0) * fx) * (1 - fy) + (c(x0, y0 + 1) * (1 - fx) + c(x0 + 1, y0 + 1) * fx) * fy
        }
        // 貼った色：頂点から三角形の重心へ 1/4 入った所（境目の外の余白を拾わない）
        val f = DoubleArray(nv * 3); val fn = IntArray(nv)
        for (t in 0 until nt) {
            if (chart[t] < 0) continue
            val a = idx[t * 3]; val b = idx[t * 3 + 1]; val c = idx[t * 3 + 2]
            val ux = (UV[a * 2] + UV[b * 2] + UV[c * 2]) / 3 * size; val uy = (UV[a * 2 + 1] + UV[b * 2 + 1] + UV[c * 2 + 1]) / 3 * size
            for (v in intArrayOf(a, b, c)) {
                val x = UV[v * 2] * size * 0.75f + ux * 0.25f; val y = UV[v * 2 + 1] * size * 0.75f + uy * 0.25f
                for (ch in 0..2) f[v * 3 + ch] += atl(x, y, ch).toDouble()
                fn[v]++
            }
        }
        for (v in 0 until nv) if (fn[v] > 0) for (ch in 0..2) f[v * 3 + ch] /= fn[v]
        // 写真の中央値（明るさ順）：元の頂点ごと、まわりの三角形が写っている写真で
        val vt = Array(m.vertexCount) { ArrayList<Int>(6) }
        for (t in 0 until nt) for (j in 0..2) vt[F[t * 3 + j]] += t
        val ref = arrayOfNulls<IntArray>(m.vertexCount)
        for (v in 0 until m.vertexCount) {
            if (vt[v].isEmpty()) continue
            val ks = (0 until ni).filter { k -> vt[v].any { score[it * ni + k] > 0f } }
            if (ks.size < 2) continue
            val cs = ks.map { k -> val off = k * m.vertexCount * 2; bilinear(imgs[k], uvPx[off + v * 2], uvPx[off + v * 2 + 1]) }
            val med = cs.sortedBy { ((it shr 16) and 255) * 299 + ((it shr 8) and 255) * 587 + (it and 255) * 114 }[cs.size / 2]
            ref[v] = intArrayOf((med shr 16) and 255, (med shr 8) and 255, med and 255)
        }
        // 項：(a, b, 重み, 目標(g_a - g_b) の色 3 つ)。目標は色ごとなので 3 つ持つ
        val ia = ArrayList<Int>(); val ib = ArrayList<Int>(); val wt = ArrayList<Double>(); val tg = ArrayList<Double>()
        val groups = HashMap<Int, ArrayList<Int>>()
        for (i in 0 until nv) if (vch[i] >= 0 && fn[i] > 0) groups.getOrPut(orig[i]) { ArrayList(2) } += i
        var seamPairs = 0; var seamBefore = 0.0
        for (g in groups.values) if (g.size > 1) for (x in g.indices) for (y in x + 1 until g.size) {
            val a = g[x]; val b = g[y]; ia += a; ib += b; wt += SEAM_W
            for (ch in 0..2) tg += f[b * 3 + ch] - f[a * 3 + ch]
            seamPairs++; seamBefore += (0..2).sumOf { abs(f[a * 3 + it] - f[b * 3 + it]) } / 3
        }
        for (t in 0 until nt) {
            if (chart[t] < 0) continue
            for (j in 0..2) { val a = idx[t * 3 + j]; val b = idx[t * 3 + (j + 1) % 3]; ia += a; ib += b; wt += LEVEL_SMOOTH_W; repeat(3) { tg += 0.0 } }
        }
        val np = ia.size
        val diag = DoubleArray(nv); val un = DoubleArray(nv); val ut = DoubleArray(nv * 3)
        for (i in 0 until nv) {
            val r = ref[orig[i]]
            if (r != null && fn[i] > 0) { un[i] = LEVEL_ANCHOR_W; for (ch in 0..2) ut[i * 3 + ch] = r[ch] - f[i * 3 + ch] } else un[i] = 1e-3
        }
        for (e in 0 until np) { diag[ia[e]] += wt[e]; diag[ib[e]] += wt[e] }
        for (i in 0 until nv) diag[i] += un[i]
        val g = DoubleArray(nv * 3)
        fun mul(x: DoubleArray, y: DoubleArray) {
            for (i in 0 until nv) y[i] = un[i] * x[i]
            for (e in 0 until np) { val d = wt[e] * (x[ia[e]] - x[ib[e]]); y[ia[e]] += d; y[ib[e]] -= d }
        }
        for (ch in 0..2) {
            val b = DoubleArray(nv) { un[it] * ut[it * 3 + ch] }
            for (e in 0 until np) { val c = wt[e] * tg[e * 3 + ch]; b[ia[e]] += c; b[ib[e]] -= c }
            val x = DoubleArray(nv); val r = b.copyOf(); val z = DoubleArray(nv) { r[it] / diag[it] }; val pp = z.copyOf(); val ap = DoubleArray(nv)
            var rz = (0 until nv).sumOf { r[it] * z[it] }
            for (it in 0 until 500) {
                mul(pp, ap); val pap = (0 until nv).sumOf { pp[it] * ap[it] }; if (pap <= 0) break
                val al = rz / pap
                for (i in 0 until nv) { x[i] += al * pp[i]; r[i] -= al * ap[i] }
                if (sqrt((0 until nv).sumOf { r[it] * r[it] }) < 1e-3) break
                for (i in 0 until nv) z[i] = r[i] / diag[i]
                val rz2 = (0 until nv).sumOf { r[it] * z[it] }; val be = rz2 / rz; rz = rz2
                for (i in 0 until nv) pp[i] = z[i] + be * pp[i]
            }
            for (i in 0 until nv) g[i * 3 + ch] = x[i]
        }
        var seamAfter = 0.0
        for (e in 0 until np) if (wt[e] == SEAM_W && e < seamPairs) { val a = ia[e]; val b = ib[e]; seamAfter += (0..2).sumOf { abs(f[a * 3 + it] + g[a * 3 + it] - f[b * 3 + it] - g[b * 3 + it]) } / 3 }
        // アトラスに足す：切れ端ごとに、三角形の中を重心座標で補間し、外側 4 画素へ広げる
        var gAbs = 0.0
        for (i in 0 until nv) gAbs += (abs(g[i * 3]) + abs(g[i * 3 + 1]) + abs(g[i * 3 + 2])) / 3
        for (ts in charts) {
            var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = Int.MIN_VALUE; var y1 = Int.MIN_VALUE
            for (t in ts) for (j in 0..2) { val v = idx[t * 3 + j]; val x = UV[v * 2] * size; val y = UV[v * 2 + 1] * size
                x0 = min(x0, x.toInt()); x1 = max(x1, x.toInt() + 1); y0 = min(y0, y.toInt()); y1 = max(y1, y.toInt() + 1) }
            val D = 4; x0 = max(0, x0 - D); y0 = max(0, y0 - D); x1 = min(size - 1, x1 + D); y1 = min(size - 1, y1 + D)
            val bw = x1 - x0 + 1; val bh = y1 - y0 + 1; if (bw <= 0 || bh <= 0) continue
            val cr = FloatArray(bw * bh * 3); val cov = BooleanArray(bw * bh)
            for (t in ts) {
                val a = idx[t * 3]; val b = idx[t * 3 + 1]; val c = idx[t * 3 + 2]
                val ax = UV[a * 2] * size; val ay = UV[a * 2 + 1] * size; val bx = UV[b * 2] * size; val by = UV[b * 2 + 1] * size; val cx = UV[c * 2] * size; val cy = UV[c * 2 + 1] * size
                val d = (bx - ax) * (cy - ay) - (cx - ax) * (by - ay); if (abs(d) < 1e-6f) continue
                val tx0 = max(x0, min(ax, min(bx, cx)).toInt() - 1); val tx1 = min(x1, max(ax, max(bx, cx)).toInt() + 1)
                val ty0 = max(y0, min(ay, min(by, cy)).toInt() - 1); val ty1 = min(y1, max(ay, max(by, cy)).toInt() + 1)
                for (yy in ty0..ty1) for (xx in tx0..tx1) {
                    val px = xx + 0.5f; val py = yy + 0.5f
                    val l1 = ((px - ax) * (cy - ay) - (cx - ax) * (py - ay)) / d; val l2 = ((bx - ax) * (py - ay) - (px - ax) * (by - ay)) / d; val l0 = 1 - l1 - l2
                    if (l0 < -0.02f || l1 < -0.02f || l2 < -0.02f) continue
                    val o = (yy - y0) * bw + (xx - x0); if (cov[o]) continue
                    cov[o] = true
                    for (ch in 0..2) cr[o * 3 + ch] = (l0 * g[a * 3 + ch] + l1 * g[b * 3 + ch] + l2 * g[c * 3 + ch]).toFloat()
                }
            }
            repeat(D) {
                val add = ArrayList<Int>()
                for (yy in 0 until bh) for (xx in 0 until bw) {
                    val o = yy * bw + xx; if (cov[o]) continue
                    var n = 0; val s3 = FloatArray(3)
                    for (dy in -1..1) for (dx in -1..1) { val x2 = xx + dx; val y2 = yy + dy
                        if (x2 < 0 || y2 < 0 || x2 >= bw || y2 >= bh) continue
                        val o2 = y2 * bw + x2; if (!cov[o2]) continue
                        n++; for (ch in 0..2) s3[ch] += cr[o2 * 3 + ch] }
                    if (n > 0) { for (ch in 0..2) cr[o * 3 + ch] = s3[ch] / n; add += o }
                }
                for (o in add) cov[o] = true
            }
            for (yy in 0 until bh) for (xx in 0 until bw) {
                val o = yy * bw + xx; if (!cov[o]) continue
                val ai = (yy + y0) * size + xx + x0; val c0 = atlas[ai]
                var out = 0xFF shl 24
                for (ch in 0..2) { val s = 16 - 8 * ch; out = out or ((((c0 shr s) and 255) + cr[o * 3 + ch] + 0.5f).toInt().coerceIn(0, 255) shl s) }
                atlas[ai] = out
            }
        }
        return "level seams %d diff %.1f -> %.1f mean|g| %.1f".format(seamPairs, seamBefore / max(1, seamPairs), seamAfter / max(1, seamPairs), gAbs / max(1, nv))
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
