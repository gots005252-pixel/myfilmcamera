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
    const val MIN_VISIBLE = 0.6f; const val MIN_SOFT = 0.03f
    const val PAD = 2
    const val MAX_ATLAS = 4096
    const val SMOOTH_ITERS = 10
    const val SMOOTH_BONUS = 1.0f       // 隣と同じ写真 1 辺ごとの得点の上乗せ（v0.83.0：0.6 → 1.0）
    const val REGION_DEG = 25f          // 平らな面とみなす法線の角度（v0.84.0）
    const val SIL_PEN = 0.8
    val BAND_IN = floatArrayOf(6f, 12f); const val BAND_OUT = 4f; const val BAND_NEAR = 12f; const val BAND_PLAIN = 0.1; const val BAND_MORE = 0.75f /* 境目の混ざった画素 */   // 物の色・背景の色を見る所（縁から内・外へ。imgs の画素、約 1 mm）
    const val BAND_TOL = 28
    const val TILT_W = 4.0                // 平らな面の写真の傾き（tan）に掛ける
    const val REGION_LUM_SCALE = 8.0
    const val BAND_SCALE = 1.5f
    const val REGION_MERGE_DEG = 30.0
    const val REGION_COVER = 0.8       // 面の面積のこれ以上を写す写真があれば面全体を 1 枚に
    const val LEVEL_TINT = 0.3
    const val REGION_MIN_TRIS = 8
    const val REGION_WORST = 0.05
    val DBG = System.getProperty("s3d.texdbg") == "1"
    const val SMALL_CHART = 3           // これ以下の三角形の切れ端は隣の写真へ寄せる（v0.83.0）
    const val LUM_SIGMA = 15f           // 明るさの多数決：中央値からのずれ（0〜255）の幅（v0.83.0）
    const val SEAM_W = 1.0              // 境目のならし：境目で色を合わせる重み
    const val LEVEL_SMOOTH_W = 0.2      // 　　　　　　　切れ端の中で補正をなめらかにする重み
    const val PLATED_W = 10.0
    const val LEVEL_ANCHOR_W = 1.0     // 　　　　　　　写真の中央値の色に寄せる重み
    const val COLOR_MIN_VIEWS = 3
    const val COLOR_OUTLIER_MIN = 25f   // 平均色（0〜255）の中央値からのずれがこれ未満なら外れ値にしない
    const val COLOR_OUTLIER_SCORE = 0.05f

    class Result(
        val positions: FloatArray, val normals: FloatArray, val uvs: FloatArray, val colors: IntArray, val indices: IntArray,
        val atlas: IntArray, val size: Int, val log: String, val height: Int = size,
    ) {
        /** v0.112.0：抜けた画素（ScanVeil.HOLE）があるか */
        val holes = height > size
        /** 透ける層の面と絵を、絵の下に継ぎ足す */
        fun plus(ls: List<ScanVeil.Layer>): Result {
            // v0.120.0：絵の幅が足す層より狭ければ、先に広げる（以前は黙って層を捨てていた）
            val need = ls.maxOfOrNull { it.w / 2 } ?: 0; if (need > size) { val a = IntArray(need * height); for (y in 0 until height) atlas.copyInto(a, y * need, y * size, (y + 1) * size)
                return Result(positions, normals, FloatArray(uvs.size) { if (it % 2 == 0) uvs[it] * size / need else uvs[it] }, colors, indices, a, need, log, height).also { it.clear = clear; it.clearTint = clearTint }.plus(ls) }
            // 絵の左半分（手前）と右半分（奥）を別々に、左から詰めて並べる
            class T(val l: ScanVeil.Layer, val s: Int, val x: Int, val y: Int); val ts = ArrayList<T>(); var x = 0; var y = height; var row = 0
            for (l in ls) for (s in 0..1) { val w = l.w / 2; if (x + w > size) { x = 0; y += row; row = 0 }; ts += T(l, s, x, y); x += w; row = max(row, l.h) }
            val hh = y + row; val at = IntArray(size * hh); atlas.copyInto(at)
            for (t in ts) for (r in 0 until t.l.h) t.l.tex.copyInto(at, (t.y + r) * size + t.x, r * t.l.w + t.s * t.l.w / 2, r * t.l.w + (t.s + 1) * t.l.w / 2)
            val pos = ls.fold(positions) { a, l -> a + l.pos }; val nv = pos.size / 3; val uv = uvs.copyOf(nv * 2); for (i in 0 until vertexCount) uv[2 * i + 1] = uvs[2 * i + 1] * height / hh
            val idx = ls.fold(indices to vertexCount) { (a, b), l -> (a + IntArray(l.idx.size) { l.idx[it] + b }) to b + l.pos.size / 3 }.first; val col = colors.copyOf(nv)
            var o = vertexCount; for ((k, l) in ls.withIndex()) for (i in 0 until l.pos.size / 3) { val s = if (l.uv[2 * i] < 0.5f) 0 else 1; val t = ts[2 * k + s]; val u = t.x + l.uv[2 * i] * l.w - s * l.w / 2; val v = t.y + l.uv[2 * i + 1] * l.h
                uv[2 * o] = u / size; uv[2 * o + 1] = v / hh; col[o] = at[min(hh - 1, v.toInt()) * size + min(size - 1, u.toInt())] and 0xFFFFFF; o++ }
            val m = Mesh(pos, FloatArray(pos.size), col, FloatArray(nv), idx); ScanSimplify.vertexNormals(m); normals.copyInto(m.normals)
            return Result(pos, m.normals, uv, col, idx, at, size, log, hh).also { it.clear = clear; it.clearTint = clearTint }
        }
        val vertexCount get() = positions.size / 3
        val triangleCount get() = indices.size / 3
        fun png(): ByteArray = encodePng(atlas, size, height, holes)
        /** アプリの中で見る形（v0.70.0）：減らした面と、貼った写真 */
        fun viewMesh() = Mesh(positions, normals, colors, FloatArray(vertexCount), indices)
        fun viewTex() = ViewTex(uvs, atlas, size, height).also { it.clear = clear; it.clearTint = clearTint }
        /** v0.108.0：透けて見える壁（透明な容器の外側）。写真は貼らず、半透明で描く */
        var clear: Mesh? = null
        /** その色と透け具合（透明な壁は白っぽく薄く、スピーカーの網は黒っぽく） */
        var clearTint = floatArrayOf(0.85f, 0.9f, 0.93f, 0.22f)
    }

    /**
     * hi：写真 k を元の大きさ（歪み取り・明るさの補正済み）で返す。null なら imgs から貼る（v0.72.0）。
     * hiScale：hi の幅 ÷ imgs の幅。貼る解像度をそこまで上げる（アトラスは MAX_ATLAS まで）
     */
    fun run(m: Mesh, imgs: List<ScanImg>, hiScale: Float = 1f, hi: ((Int) -> ScanImg?)? = null,
            planeSeg: IntArray? = null, cardFrom: Int = Int.MAX_VALUE, signs: List<ScanSign.View> = emptyList(), hide: Set<Int> = emptySet(), /** 貼り付けず、隠れの判定だけに使う面 */ others: Mesh? = null): Result {
        // hide：この番号の平面は、隠れの判定だけに使い、貼り付けも出力もしない（別に貼る曲面。v0.113.0）
        // signs：imgs の終わりに足した仮の写真（ScanSign）。札の、その面だけに使う
        val sign0 = imgs.size - signs.size
        // cardFrom：この番号から後の三角形は貼り紙・札（ScanCard）。白い紙は「光の反射」「色の外れ」とみなさない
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
        // 面はどれも外向き（SurfaceNets・式の部品とも）。重心からの多数決だと、くぼんだ面が半分を超える形（器の中だけ残った面）で表裏が逆になる
        val sgn = 1f

        // 1)・2) 写真ごとの得点
        val score = FloatArray(nt * ni)
        val meanCol = FloatArray(nt * ni * 3)
        val uvPx = FloatArray(ni * m.vertexCount * 2)
        val soft = FloatArray(nt) { MIN_SOFT }; val softK = IntArray(nt) { -1 }   // どの写真でも条件に届かない三角形の、いちばんましな写真（手前の物に半分隠れた面など。灰色で残すよりよい）
        val back = Array(ni) { java.util.BitSet() }   // 写真ごとの、模型の写らない画素（背景）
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
            if (others != null) { val q = others.positions; val nq = others.vertexCount; val ou = FloatArray(nq * 2); val oz = FloatArray(nq)
                for (v in 0 until nq) { im.pose.toCam(q[v * 3], q[v * 3 + 1], q[v * 3 + 2], c3); oz[v] = c3[2]; if (c3[2] > 0.05f) { ou[v * 2] = im.k.fx * c3[0] / c3[2] + im.k.cx - im.k.centerOffset; ou[v * 2 + 1] = im.k.fy * c3[1] / c3[2] + im.k.cy - im.k.centerOffset } }
                val G = others.indices; for (t in 0 until others.triangleCount) { val a = G[t * 3]; val b = G[t * 3 + 1]; val c = G[t * 3 + 2]; if (oz[a] <= 0.05f || oz[b] <= 0.05f || oz[c] <= 0.05f) continue
                    raster(ou, 0, a, b, c, w, h) { x, y, l0, l1, l2 -> val zz = l0 * oz[a] + l1 * oz[b] + l2 * oz[c]; val i = y * w + x; if (zz < zb[i]) zb[i] = zz } } }
            val cnt = IntArray(nt); val spec = IntArray(nt); val area = FloatArray(nt)
            for (t in 0 until nt) {
                val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
                if (z[a] <= 0.05f || z[b] <= 0.05f || z[c] <= 0.05f) continue
                raster(uvPx, off, a, b, c, w, h) { x, y, l0, l1, l2 ->
                    val zz = l0 * z[a] + l1 * z[b] + l2 * z[c]; val i = y * w + x
                    if (zz < zb[i]) { zb[i] = zz; id[i] = t }
                }
            }
            for (i in 0 until w * h) if (id[i] < 0) back[k].set(i)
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
                // 裏返った切れ端（穴の奥・薄い膜の裏）でも、写真から見えていればその写真で貼る
                if (cs < MIN_COS) { if (t < cardFrom && k < sign0 && cs < -MIN_COS && cnt[t] > 0) { val v = min(1f, cnt[t] / max(ar, 1f)) * cs * cs / 2; if (v > soft[t]) { soft[t] = v; softK[t] = k } }; continue }
                if (k >= sign0) { if (t >= cardFrom && (t - cardFrom) / ScanCard.TRIS == signs[k - sign0].key) score[t * ni + k] = 1e6f * cs; continue }
                val vis = if (ar < 1f) 1f else min(1f, cnt[t] / ar)
                if (vis < MIN_VISIBLE || (t < cardFrom && cnt[t] > 0 && spec[t] * 3 > cnt[t])) { if (t < cardFrom && vis * cs * cs > soft[t]) { soft[t] = vis * cs * cs; softK[t] = k }; continue }
                // 1 画素も当たらない小さな三角形は、中央の色（前は 0＝黒のまま多数決に入っていた）
                if (cnt[t] == 0) { val c0 = bilinear(im, (uvPx[off + a * 2] + uvPx[off + b * 2] + uvPx[off + c * 2]) / 3, (uvPx[off + a * 2 + 1] + uvPx[off + b * 2 + 1] + uvPx[off + c * 2 + 1]) / 3); for (q in 0..2) meanCol[(t * ni + k) * 3 + q] = ((c0 shr (16 - 8 * q)) and 255).toFloat() }
                score[t * ni + k] = max(ar, 0.5f) * cs * cs * (if (t >= cardFrom && cnt[t] > 0) 1.05f - spec[t].toFloat() / cnt[t] else 1f)
            }
        }
        // v0.79.3：色の多数決。三角形を写した写真の平均色の中央値から大きく外れる写真（輪郭の外の床や、ずれた面の別の場所を写した写真）は得点を下げる
        var demoted = 0; val outlier = BooleanArray(nt * ni)
        for (t in 0 until min(nt, cardFrom)) {
            val ks = (0 until ni).filter { score[t * ni + it] > 0f }
            if (ks.size < COLOR_MIN_VIEWS) continue
            val med = FloatArray(3) { c -> ks.map { meanCol[(t * ni + it) * 3 + c] }.sorted()[ks.size / 2] }
            val dist = ks.map { k -> ((0..2).sumOf { c -> abs(meanCol[(t * ni + k) * 3 + c] - med[c]).toDouble() } / 3).toFloat() }
            val mad = dist.sorted()[ks.size / 2]
            val thr = max(COLOR_OUTLIER_MIN, 3f * mad)
            for ((j, k) in ks.withIndex()) if (dist[j] > thr) { score[t * ni + k] *= COLOR_OUTLIER_SCORE; demoted++; outlier[t * ni + k] = true }
        }
        // v0.83.0：明るさの多数決。黒い光沢面は写真ごとに映り込み・露出で明るさが変わるので、中央値に近い写真を選ぶ
        for (t in 0 until min(nt, cardFrom)) {
            val ks = (0 until ni).filter { score[t * ni + it] > 0f }
            if (ks.size < COLOR_MIN_VIEWS) continue
            val lum = ks.map { k -> val o = (t * ni + k) * 3; meanCol[o] * 0.299f + meanCol[o + 1] * 0.587f + meanCol[o + 2] * 0.114f }
            val med = lum.sorted()[ks.size / 2]
            for ((j, k) in ks.withIndex()) { val d = (lum[j] - med) / LUM_SIGMA; score[t * ni + k] *= exp(-0.5f * d * d) }
        }
        for (t in 0 until nt) if (softK[t] >= 0 && (0 until ni).none { score[t * ni + it] > 0f }) score[t * ni + softK[t]] = 1e-6f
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
        val region = IntArray(nt) { -1 }; val locked = BooleanArray(nt); var nReg = 0; var regOne = 0; var regArea = 0.0; var regOneArea = 0.0; var grown = 0; var filled = 0
        run {
            val ta = FloatArray(nt) { t -> val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
                val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
                val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
                val x = uy * vz - uz * vy; val y = uz * vx - ux * vz; val z = ux * vy - uy * vx; sqrt(x * x + y * y + z * z) / 2 }
            val cosT = kotlin.math.cos(Math.toRadians(REGION_DEG.toDouble())).toFloat()
            val q = IntArray(nt)
            // v0.85.0：平面（ScanPlanes）はそのまま 1 つの面に
            if (planeSeg != null) {
                val ids = planeSeg.filter { it >= 0 }.distinct()
                val base = nReg
                for (t in 0 until nt) if (planeSeg[t] >= 0) region[t] = base + ids.indexOf(planeSeg[t])
                nReg += ids.size
            }
            fun pickRegion(ts: IntArray): Boolean {
                // 箱の平らな面：一部の三角形だけ別の写真に替えると、三角や四角の境目が見える（220745 の前面）。外れた三角形も同じ写真で貼り、写真の方を外れの少ないものにする
                val flat = planeSeg != null && planeSeg[ts[0]] >= 0
                val A = ts.sumOf { ta[it].toDouble() }; regArea += A
                if (ts.size < REGION_MIN_TRIS) return false
                // v0.85.0：面の縁が写真の輪郭（向こうに床が見える縁）になる写真は避ける。縁の外の隣の面も写る写真なら、
                //  形が少しずれても隣の面の色（同じ物）が入るだけで、床の帯が出ない
                val inR = HashSet<Int>(ts.size * 2); for (t in ts) inR += t
                val be = ArrayList<IntArray>()   // (面の三角形, 外の三角形)
                for (t in ts) for (j in 0..2) { val o = nb[t * 3 + j]; if (o < 0 || o in inR) continue
                    if ((0 until ni).none { score[o * ni + it] > 0f }) continue   // 外がどこからも見えない（底）縁は数えない
                    be += intArrayOf(t, o) }
                var bk = -1; var bs = 0.0; val cand = ArrayList<Pair<Int, Double>>()
                for (k in 0 until ni) {
                    var cov = 0.0; var sc = 0.0
                    for (t in ts) if (score[t * ni + k] > 0f) { cov += ta[t]; sc += score[t * ni + k] }
                    if (cov < REGION_COVER * A) continue
                    if (be.isNotEmpty()) {
                        val C = imgs[k].pose.t; var sil = 0
                        for (e in be) { val o = e[1]
                            if (sgn * ((C[0] - tc[o * 3]) * tn[o * 3] + (C[1] - tc[o * 3 + 1]) * tn[o * 3 + 1] + (C[2] - tc[o * 3 + 2]) * tn[o * 3 + 2]) <= 0f) sil++ }
                        sc *= 1.0 - SIL_PEN * sil / be.size
                    }
                    if (flat) { var bad = 0.0; for (t in ts) if (outlier[t * ni + k]) bad += ta[t]; sc *= exp(-8 * bad / A) }
                    if (sc > bs * 0.3) cand += k to sc
                    if (sc > bs) { bs = sc; bk = k }
                }
                // v0.85.0：輪郭の縁の内側に背景（床）が入り込む写真を避ける（側面の前の縁に床の帯が出ていた）。
                //  縁に沿って内向きに、面の色に戻るまでの幅（imgs の画素）を測り、得点に exp(-幅/BAND_SCALE) を掛けて選び直す
                if (cand.size > 1) {
                    val ts0 = ts; val rc = regionChart(ts, nt); var best = -1; var bv = 0.0; val dbg = StringBuilder()
                    for ((k, sc) in cand) {
                        val bands = silBands(m, F, nb, rc, ts0, 0, k, imgs[k], uvPx, back[k]) { x, y -> bilinear(imgs[k], x, y) }
                        val bw = if (bands.isEmpty()) 0f else bands.map { it[6] }.sorted()[bands.size * 3 / 4]
                        // 映り込み（白い光の帯）：面の三角形の明るさが、写っている写真の中央値からどれだけずれるか（面積の重みの平均）
                        var dev = 0.0; var aw = 0.0
                        for (t in ts0) { val ks = (0 until ni).filter { score[t * ni + it] > 0f }; if (ks.size < 3) continue
                            val lum = ks.map { kk -> val o = (t * ni + kk) * 3; meanCol[o] * 0.299f + meanCol[o + 1] * 0.587f + meanCol[o + 2] * 0.114f }
                            val med = lum.sorted()[ks.size / 2]; val o = (t * ni + k) * 3
                            dev += abs(meanCol[o] * 0.299f + meanCol[o + 1] * 0.587f + meanCol[o + 2] * 0.114f - med) * ta[t]; aw += ta[t] }
                        val ld = if (aw > 0) dev / aw else 0.0
                        // v0.113.0：面から出っ張った部品（ホーン・枠）は、斜めの写真では「高さ × tan（傾き）」だけ横にずれて面に二重に写る。正面の写真を優先する
                        val fr = if (flat) { var nx = 0.0; var ny = 0.0; var nz = 0.0; var gx = 0.0; var gy = 0.0; var gz = 0.0; for (t in ts0) { val q = ta[t]; nx += tn[t * 3] * q; ny += tn[t * 3 + 1] * q; nz += tn[t * 3 + 2] * q; gx += tc[t * 3] * q; gy += tc[t * 3 + 1] * q; gz += tc[t * 3 + 2] * q }
                            val C = imgs[k].pose.t; gx = C[0] - gx / A; gy = C[1] - gy / A; gz = C[2] - gz / A; val cs = abs(nx * gx + ny * gy + nz * gz) / sqrt((nx * nx + ny * ny + nz * nz) * (gx * gx + gy * gy + gz * gz)); exp(-TILT_W * sqrt(max(0.0, 1 / (cs * cs) - 1))) } else 1.0
                        val v = sc * exp(-bw / BAND_SCALE) * exp(-ld / REGION_LUM_SCALE) * fr
                        if (DBG) dbg.append(" %d:%.0f/%.1f/%.0f/%.2f".format(k, sc, bw, ld, fr))
                        if (v > bv) { bv = v; best = k }
                    }
                    if (DBG) System.err.println("  band cand$dbg -> $best")
                    if (best >= 0) bk = best
                }
                // 1 枚にする写真が、三角形ごとの一番よい写真に比べてずっと悪い（画素 × 向きの cos² の和）なら、面をまとめない。
                //  札の下など、どの写真からも隠れる所があると上から見た写真が候補に残らず、面を横から見た 1 枚が選ばれて天面がぼけた（水飲み場）
                if (bk >= 0) { var got = 0.0; var top = 0.0; for (t in ts) if (score[t * ni + bk] > 0f) { got += score[t * ni + bk]; var m1 = 0f; for (k in 0 until ni) m1 = max(m1, score[t * ni + k]); top += m1 }
                    if (got < top * REGION_WORST) return false }
                // 面の中で写真 bk の判定から落ちた細い三角形も、bk に写る所にあり表を向いていれば bk で（側面の黒い破片）
                if (bk >= 0) { val im = imgs[bk]; val off = bk * m.vertexCount * 2; val C = im.pose.t
                    for (t in ts) { if (score[t * ni + bk] > 0f) continue
                        val inside = (0..2).all { val v = F[t * 3 + it]; val u = uvPx[off + v * 2]; val vv = uvPx[off + v * 2 + 1]; u >= 0 && vv >= 0 && u <= im.w - 1 && vv <= im.h - 1 }
                        val face = (C[0] - tc[t * 3]) * tn[t * 3] + (C[1] - tc[t * 3 + 1]) * tn[t * 3 + 1] + (C[2] - tc[t * 3 + 2]) * tn[t * 3 + 2]
                        val far = sqrt((C[0] - tc[t * 3]) * (C[0] - tc[t * 3]) + (C[1] - tc[t * 3 + 1]) * (C[1] - tc[t * 3 + 1]) + (C[2] - tc[t * 3 + 2]) * (C[2] - tc[t * 3 + 2]))
                        // ほぼ真横の面は数画素が引き伸ばされて白い板になる（水飲み場の札の後ろ）ので、向きの条件は外さない
                        if (inside && sgn * face > MIN_COS * far) score[t * ni + bk] = 1e-6f } }
                if (bk >= 0) { for (t in ts) if (score[t * ni + bk] > 0f && (!outlier[t * ni + bk] || flat)) { label[t] = bk; locked[t] = true }; regOne++; regOneArea += A }

                if (DBG && A > 0.002) { var bc = 0.0; for (k in 0 until ni) { var c = 0.0; for (t in ts) if (score[t * ni + k] > 0f) c += ta[t]; bc = max(bc, c / A) }
                    val n = DoubleArray(3); for (t in ts) for (j in 0..2) n[j] += tn[t * 3 + j] * ta[t]
                    System.err.println("region tris %d area %.0f cm2 n %.2f %.2f %.2f bestCover %.3f view %d".format(ts.size, A * 1e4, n[0] / A, n[1] / A, n[2] / A, bc, bk)) }
                return bk >= 0
            }
            for (s0 in (0 until nt).sortedByDescending { ta[it] }) {
                if (region[s0] >= 0) continue
                var mx = tn[s0 * 3] * ta[s0]; var my = tn[s0 * 3 + 1] * ta[s0]; var mz = tn[s0 * 3 + 2] * ta[s0]
                var h = 0; var tl = 0; q[tl++] = s0; region[s0] = nReg
                while (h < tl) { val t = q[h++]
                    for (k in 0..2) { val o = nb[t * 3 + k]; if (o < 0 || region[o] >= 0) continue
                        val l = sqrt(mx * mx + my * my + mz * mz)
                        if ((tn[o * 3] * mx + tn[o * 3 + 1] * my + tn[o * 3 + 2] * mz) / l < cosT) continue
                        region[o] = nReg; q[tl++] = o; mx += tn[o * 3] * ta[o]; my += tn[o * 3 + 1] * ta[o]; mz += tn[o * 3 + 2] * ta[o] } }
                nReg++
            }
            // v0.85.0：向きの近い隣どうしの面（REGION_MERGE_DEG 以内）をまとめて 1 つの写真に（前面が 2 つの面に割れ、ドームの所で写真が替わっていた）
            val rn = DoubleArray(nReg * 3); val ra = DoubleArray(nReg)
            for (t in 0 until nt) if (region[t] >= 0) { val r = region[t]; ra[r] += ta[t]; for (j in 0..2) rn[r * 3 + j] += tn[t * 3 + j] * ta[t] }
            val par = IntArray(nReg) { it }
            fun find(x: Int): Int { var y = x; while (par[y] != y) { par[y] = par[par[y]]; y = par[y] }; return y }
            val cosM = kotlin.math.cos(Math.toRadians(REGION_MERGE_DEG))
            for ((a0, b0) in (0 until nt).flatMap { t -> (0..2).mapNotNull { j -> val o = nb[t * 3 + j]; if (o > t && region[o] != region[t]) region[t] to region[o] else null } }
                .distinct().sortedByDescending { (a, b) -> ra[a] + ra[b] }) {
                val a = find(a0); val b = find(b0); if (a == b) continue
                if (ra[a] < 0.002 || ra[b] < 0.002) continue   // 20 cm² 未満の小さな面は合わせず、写真の広げで扱う
                val la = sqrt(rn[a * 3] * rn[a * 3] + rn[a * 3 + 1] * rn[a * 3 + 1] + rn[a * 3 + 2] * rn[a * 3 + 2])
                val lb = sqrt(rn[b * 3] * rn[b * 3] + rn[b * 3 + 1] * rn[b * 3 + 1] + rn[b * 3 + 2] * rn[b * 3 + 2])
                if ((rn[a * 3] * rn[b * 3] + rn[a * 3 + 1] * rn[b * 3 + 1] + rn[a * 3 + 2] * rn[b * 3 + 2]) / (la * lb) < cosM) continue
                par[b] = a; ra[a] += ra[b]; for (j in 0..2) rn[a * 3 + j] += rn[b * 3 + j]
            }
            val members = HashMap<Int, ArrayList<Int>>()
            for (t in 0 until nt) if (region[t] >= 0) members.getOrPut(find(region[t])) { ArrayList() } += t
            for (ts in members.values.sortedByDescending { l -> l.sumOf { ta[it].toDouble() } }) {
                if (pickRegion(ts.toIntArray())) continue
                val subs = ts.groupBy { region[it] }; if (subs.size > 1) for (sub in subs.values) pickRegion(sub.toIntArray())
            }
            // v0.85.0：1 枚に決めた面の写真を、写っている隣の三角形へ広げる（ホーン・縁・シールの凹凸の小さな切れ端をなくす）
            val qq = ArrayDeque<Int>(); for (t in 0 until nt) if (locked[t]) qq.addLast(t)
            while (qq.isNotEmpty()) { val t = qq.removeFirst(); val k = label[t]
                for (j in 0..2) { val o = nb[t * 3 + j]; if (o < 0 || locked[o] || score[o * ni + k] <= 0f || outlier[o * ni + k]) continue
                    label[o] = k; locked[o] = true; grown++; qq.addLast(o) } }
            // 写真のない三角形（向き・隠れの判定で落ちた細い三角形）：隣の写真に写る所にあり、表を向いていればその写真で
            repeat(3) { for (t in 0 until nt) { if (label[t] >= 0) continue
                for (j in 0..2) { val o = nb[t * 3 + j]; if (o < 0) continue; val k = label[o]; if (k < 0) continue
                    val off = k * m.vertexCount * 2; val im = imgs[k]
                    val inside = (0..2).all { val v = F[t * 3 + it]; val u = uvPx[off + v * 2]; val vv = uvPx[off + v * 2 + 1]; u >= 0 && vv >= 0 && u <= im.w - 1 && vv <= im.h - 1 }
                    val C = im.pose.t; val face = (C[0] - tc[t * 3]) * tn[t * 3] + (C[1] - tc[t * 3 + 1]) * tn[t * 3 + 1] + (C[2] - tc[t * 3 + 2]) * tn[t * 3 + 2]
                    if (inside && sgn * face > 0) { label[t] = k; filled++; break } } } }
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
        if (DBG && planeSeg != null) for (id in planeSeg.distinct().sorted()) System.err.println("plane $id " + (0 until nt).filter { planeSeg[it] == id }.groupBy { label[it] }.map { (k, l) -> "$k:${l.size}(${l.count { t -> k >= 0 && score[t * ni + k] <= 1e-5f }}/${l.count { t -> locked[t] }})" }.take(14).joinToString(" "))
        val hid = BooleanArray(nt) { planeSeg != null && planeSeg[it] in hide }; for (t in 0 until nt) if (hid[t]) label[t] = -1
        // 3) 切れ端（同じ写真のつながり）
        val chart = IntArray(nt) { -1 }; var nc = 0; val q = IntArray(nt)
        val charts = ArrayList<IntArray>()
        // v0.112.1：箱の平らな面で同じ写真に決めた三角形は、つながっていなくても 1 枚の切れ端。部品の穴を切り抜いたまわりは辺を共有せず、
        //  1 枚ずつ別の切れ端になって、色の倍率・縁の塗り足し・明るさの補正がばらばらに掛かり、四角く目立っていた（220745）
        if (planeSeg != null) for (ts in (0 until nt).filter { planeSeg[it] >= 0 && locked[it] && label[it] >= 0 }.groupBy { planeSeg[it] to label[it] }.values) { if (ts.size < REGION_MIN_TRIS) continue; for (t in ts) chart[t] = nc; charts += ts.toIntArray(); nc++ }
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
        val noTex = (0 until nt).filter { label[it] < 0 && !hid[it] }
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
        if (DBG) for ((ci, ts) in charts.withIndex().sortedByDescending { it.value.size }.take(25)) System.err.println("chart $ci tris ${ts.size} view ${label[ts[0]]} gain ${gain[ci].toList()}")
        val atlas = IntArray(size * size) { 0xFF808080.toInt() }
        var hiUsed = 0
        for ((k, rs) in rects.groupBy { it.k }) {
            // 写真は 1 枚ずつ元の大きさで読み、その写真の切れ端を全部貼ってから捨てる
            val src = if (hi != null && scale > 1.05f) runCatching { hi(k) }.getOrNull() else null
            // v0.77.1：hi が別の姿勢（静止画）なら、写真 k の深度（模型を描いた z）で 3D に戻し、hi に写して色を取る
            val zb = if (src != null && !samePose(src.pose, imgs[k].pose)) depthBuffer(p, F, nt, imgs[k]) else null
            val q = FloatArray(3); val wq = FloatArray(3); val ik = imgs[k].k
            fun colorAt(im: ScanImg, zb: FloatArray?, f: Float, sx: Float, sy: Float): Int =
                if (zb == null) bilinear(im, (sx + 0.5f) * f - 0.5f, (sy + 0.5f) * f - 0.5f) else {
                    val z = zb[sy.toInt().coerceIn(0, imgs[k].h - 1) * imgs[k].w + sx.toInt().coerceIn(0, imgs[k].w - 1)]
                    if (z <= 0f || z == Float.MAX_VALUE) bilinear(imgs[k], sx, sy) else {
                        imgs[k].pose.toWorld((sx - ik.cx + ik.centerOffset) / ik.fx * z, (sy - ik.cy + ik.centerOffset) / ik.fy * z, z, wq)
                        im.pose.toCam(wq[0], wq[1], wq[2], q)
                        if (q[2] <= 0.02f) bilinear(imgs[k], sx, sy)
                        else bilinear(im, im.k.fx * q[0] / q[2] + im.k.cx - im.k.centerOffset, im.k.fy * q[1] / q[2] + im.k.cy - im.k.centerOffset)
                    }
                }
            if (src != null) hiUsed++
            val f0 = (src ?: imgs[k]).w.toFloat() / imgs[k].w
            for (r in rs) {
            val im = src ?: imgs[k]; val zr = zb; val f = f0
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
        val plated = BooleanArray(charts.size)
        // 平らな面は、多くの写真を重ねた絵に置き換える（ScanPlate）。メモリが足りなければ 1 枚の写真のまま
        val plateLog = if (planeSeg == null || hi == null || System.getProperty("s3d.plate") == "0") "" else try { ScanPlate.run(rects.asSequence().mapNotNull { plate(it.k, it.x0, it.y0, it.w, it.h, it.ax, it.ay, it.rot, charts[it.c], scale, planeSeg, min(nt, cardFrom), sign0, imgs, F, p, tn, tc, uvPx, m.vertexCount, sgn, atlas, size, gain[it.c]) { plated[it.c] = true } }, imgs, sign0, hi) { depthBuffer(p, F, nt, it) } } catch (e: OutOfMemoryError) { "plate failed: out of memory\n" }
        // v0.137.0：輪郭の縁に入り込んだ背景の帯を、すぐ内側の絵で塗り直す（明るい床に置いた黒い箱の縁が白く光っていた）
        var trimmed = 0
        if (System.getProperty("s3d.trim") != "0") for (r in rects) { if (r.k >= sign0 || planeSeg == null || planeSeg[charts[r.c][0]] < 0) continue   // 平らな面だけ。曲面の細かい切れ端は、折り返すと模様が崩れて写真から離れる（リンゴ 0.900→0.894、岩 0.760→0.751）
            val bands = silBands(m, F, nb, chart, charts[r.c], r.c, r.k, imgs[r.k], uvPx, back[r.k]) { x, y -> bilinear(imgs[r.k], x, y) }
            if (bands.isNotEmpty()) trimmed += trim(bands, r.x0, r.y0, max(1, (r.w * scale).toInt() + 1), max(1, (r.h * scale).toInt() + 1), scale, atlas) { x, y -> if (r.rot) (r.ay + x) * size + r.ax + y else (r.ay + y) * size + r.ax + x } }
        // 灰色の場所（右下の 4×4）
        var gr = 0L; var gg = 0L; var gb = 0L; var gn = 0
        for (t in noTex) for (j in 0..2) { val c = m.colors[F[t * 3 + j]]; gr += (c shr 16) and 255; gg += (c shr 8) and 255; gb += c and 255; gn++ }
        val gray = if (gn == 0) 0x808080 else ((gr / gn).toInt() shl 16) or ((gg / gn).toInt() shl 8) or (gb / gn).toInt()
        for (yy in size - 4 until size) for (xx in size - 4 until size) atlas[yy * size + xx] = gray or (0xFF shl 24)
        // 頂点を（頂点, 切れ端）ごとに作り直す
        // v0.112.1：どの写真にも写らない小さな三角形は、近く（1 cm 以内）の貼れた三角形の中央の色。灰色だと部品の縁に三日月のように目立つ
        // v0.116.0：1 cm の升に分けて近くだけを見る（総当たりは、三角形の多い物＝水飲み場で 15 分以上かかっていた）
        val near = HashMap<Int, Int>(); fun cell(t: Int, a: Int) = Math.floor(tc[t * 3 + a] / 0.01).toInt()
        fun key(x: Int, y: Int, z: Int) = (x.toLong() and 0x1FFFFF shl 42) or (y.toLong() and 0x1FFFFF shl 21) or (z.toLong() and 0x1FFFFF)
        val okIn = HashMap<Long, ArrayList<Int>>(); if (noTex.isNotEmpty()) for (o in 0 until nt) if (chart[o] >= 0) okIn.getOrPut(key(cell(o, 0), cell(o, 1), cell(o, 2))) { ArrayList() } += o
        for (t in noTex) { var b = 1e-4f; for (cx in -1..1) for (cy in -1..1) for (cz in -1..1) for (o in okIn[key(cell(t, 0) + cx, cell(t, 1) + cy, cell(t, 2) + cz)] ?: continue) { val dx = tc[o * 3] - tc[t * 3]; if (dx * dx >= b) continue; val dy = tc[o * 3 + 1] - tc[t * 3 + 1]; val dz = tc[o * 3 + 2] - tc[t * 3 + 2]; val d = dx * dx + dy * dy + dz * dz; if (d < b) { b = d; near[t] = o } } }
        val vmap = HashMap<Long, Int>()
        val pos = ArrayList<Float>(); val uv = ArrayList<Float>(); val idx = IntArray(nt * 3)
        for (t in 0 until nt) for (j in 0..2) {
            val v = F[t * 3 + j]; val ci = chart[t]
            val nr = near[t]; val key = (v.toLong() shl 32) or (if (nr != null) 0x40000000L + t else (ci + 1).toLong())
            idx[t * 3 + j] = vmap.getOrPut(key) {
                for (a in 0..2) pos += p[v * 3 + a]
                if (nr != null) { val r = rects[chart[nr]]; val off = r.k * m.vertexCount * 2; val a = (0..2).map { F[nr * 3 + it] }
                    val du = (a.map { uvPx[off + it * 2] }.average().toFloat() - r.x0 + 0.5f) * scale; val dv = (a.map { uvPx[off + it * 2 + 1] }.average().toFloat() - r.y0 + 0.5f) * scale
                    if (r.rot) { uv += (r.ax + dv) / size; uv += (r.ay + du) / size } else { uv += (r.ax + du) / size; uv += (r.ay + dv) / size } }
                else if (ci < 0) { uv += (size - 2f) / size; uv += (size - 2f) / size }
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
        val levelLog = runCatching { level(m, F, nt, ni, score, meanCol, label, gain, plated, chart, charts, vmap, idx, UV, nv, atlas, size, planeSeg) }.getOrElse { "level failed $it" }
        val shown = if (hide.isEmpty()) idx else (0 until nt).filter { !hid[it] }.flatMap { t -> (0..2).map { idx[t * 3 + it] } }.toIntArray()
        val mesh = Mesh(P, FloatArray(nv * 3), IntArray(nv), FloatArray(nv), shown)
        ScanSimplify.vertexNormals(mesh)
        // アプリの中で見る用の頂点色（貼った色の、その頂点の位置の値）
        val col = IntArray(nv) { v -> val x = (UV[v * 2] * size).toInt().coerceIn(0, size - 1); val y = (UV[v * 2 + 1] * size).toInt().coerceIn(0, size - 1); atlas[y * size + x] and 0xFFFFFF }
        val log = "texture tris $nt charts ${charts.size} regions $nReg single $regOne (area %.2f) grown $grown filled $filled merged $merged untextured ${noTex.size} colorDemoted $demoted atlas $size scale %.2f hi $hiUsed verts $nv $fillLog\n".format(regOneArea / max(1e-9, regArea), scale) +
            "texture $levelLog trimmed $trimmed\n" + plateLog
        return Result(P, mesh.normals, UV, col, shown, atlas, size, log)
    }

    /** 平らな面の切れ端 1 枚を ScanPlate の仕事にする（仕事にならなければ null） */
    private fun plate(k: Int, x0: Int, y0: Int, rw: Int, rh: Int, ax: Int, ay: Int, rot: Boolean, ts: IntArray, scale: Float, planeSeg: IntArray, nt: Int, sign0: Int, imgs: List<ScanImg>, F: IntArray, p: FloatArray, tn: FloatArray, tc: FloatArray, uvPx: FloatArray, nv: Int, sgn: Float, atlas: IntArray, size: Int, gain: FloatArray, done: () -> Unit): ScanPlate.Job? {
        if (k >= sign0 || planeSeg[ts[0]] < 0 || ts.any { it >= nt || planeSeg[it] != planeSeg[ts[0]] }) return null
        val w = max(1, (rw * scale).toInt() + 1); val h = max(1, (rh * scale).toInt() + 1); val off = k * nv * 2; val im = imgs[k]
        // 面：写真の上でいちばん広い三角形の面。丸めた縁・凹凸で 1 mm 以上離れた三角形は除く
        fun sz(t: Int): Float { val a = F[t * 3] * 2 + off; val b = F[t * 3 + 1] * 2 + off; val c = F[t * 3 + 2] * 2 + off; return abs((uvPx[b] - uvPx[a]) * (uvPx[c + 1] - uvPx[a + 1]) - (uvPx[c] - uvPx[a]) * (uvPx[b + 1] - uvPx[a + 1])) }
        val o = ts.maxByOrNull { sz(it) }!!; val n = FloatArray(3) { tn[o * 3 + it] }; val d = (0..2).sumOf { (n[it] * tc[o * 3 + it]).toDouble() }.toFloat()
        val fl = ts.filter { t -> (0..2).all { j -> val v = F[t * 3 + j]; abs(n[0] * p[v * 3] + n[1] * p[v * 3 + 1] + n[2] * p[v * 3 + 2] - d) < 0.001f } }
        if (DBG && w * h > 9000) System.err.println("plate plane ${planeSeg[ts[0]]} view $k tris ${fl.size}/${ts.size} share ${fl.sumOf { sz(it).toDouble() } / ts.sumOf { sz(it).toDouble() }} px ${w}x$h n ${n.toList()}")
        val on = BooleanArray(w * h); val q = FloatArray(6)
        for (t in fl) { for (j in 0..2) { val v = F[t * 3 + j]; q[j * 2] = (uvPx[off + v * 2] - x0) * scale; q[j * 2 + 1] = (uvPx[off + v * 2 + 1] - y0) * scale }; raster(q, 0, 0, 1, 2, w, h) { x, y, _, _, _ -> on[y * w + x] = true } }
        // 縁の外へ 2 画素広げる（補間で外の色を拾わないように）
        repeat(2) { val a = on.copyOf(); for (y in 0 until h) for (x in 0 until w) if (a[y * w + x]) for (e in 0..3) { val xx = x + intArrayOf(1, -1, 0, 0)[e]; val yy = y + intArrayOf(0, 0, 1, -1)[e]; if (xx in 0 until w && yy in 0 until h) on[yy * w + xx] = true } }
        // 画素の視線と面の交わり
        val X = FloatArray(w * h * 3); val r = FloatArray(3); val C = im.pose.t; val e = d - (n[0] * C[0] + n[1] * C[1] + n[2] * C[2])
        for (y in 0 until h) for (x in 0 until w) { val i = y * w + x; if (!on[i]) continue; im.pose.toWorld((x0 + x / scale - im.k.cx + im.k.centerOffset) / im.k.fx, (y0 + y / scale - im.k.cy + im.k.centerOffset) / im.k.fy, 1f, r)
            val g = n[0] * (r[0] - C[0]) + n[1] * (r[1] - C[1]) + n[2] * (r[2] - C[2]); if (abs(g) < 1e-4f) { on[i] = false; continue }; for (a in 0..2) X[i * 3 + a] = C[a] + (r[a] - C[a]) * e / g }
        return ScanPlate.Job(w, h, X, on, k, FloatArray(3) { n[it] * sgn }) { out, add -> done(); for (y in 0 until h) for (x in 0 until w) { val i = if (rot) (ay + x) * size + ax + y else (ay + y) * size + ax + x; val c = out[y * w + x]
            // 丸めた縁など、面の外の画素：写真の色の倍率を戻し、面と同じ差を足して段を出さない
            atlas[i] = if (c != 0) c else (0..2).fold(0xFF) { a, e -> (a shl 8) or (((atlas[i] shr (16 - 8 * e)) and 255) / gain[e] + add(x, y, e) + 0.5f).toInt().coerceIn(0, 255) } } }
    }

    /** 帯 bands（[silBands]、写真の画素）の中と外 3 画素を、帯の内側の端で折り返した所の絵に置き換える。at は切れ端の画素 → アトラスの番号。戻り値は塗り直した画素数 */
    private fun trim(bands: List<FloatArray>, x0: Int, y0: Int, w: Int, h: Int, scale: Float, atlas: IntArray, at: (Int, Int) -> Int): Int {
        val px = FloatArray(w * h) { x0 + it % w / scale }; val py = FloatArray(w * h) { y0 + it / w / scale }; val hit = BooleanArray(w * h)
        repeat(2) { for (b in bands) { val lx = b[2] - b[0]; val ly = b[3] - b[1]; val l = sqrt(lx * lx + ly * ly); val g = b[6]; val m = 2 * BAND_IN.last()   // 2 回：角では 2 本の縁の帯が重なる
            val xa = (((min(b[0], b[2]) - m - x0) * scale).toInt()).coerceIn(0, w - 1); val xb = (((max(b[0], b[2]) + m - x0) * scale).toInt()).coerceIn(0, w - 1); val ya = (((min(b[1], b[3]) - m - y0) * scale).toInt()).coerceIn(0, h - 1); val yb = (((max(b[1], b[3]) + m - y0) * scale).toInt()).coerceIn(0, h - 1)
            for (y in ya..yb) for (x in xa..xb) { val i = y * w + x; val dx = px[i] - b[0]; val dy = py[i] - b[1]; val s = (dx * lx + dy * ly) / l; if (s < -1f || s > l + 1f) continue; val d = dx * b[4] + dy * b[5]; if (d >= g || d < -3f) continue
                px[i] += 2 * (g - d) * b[4]; py[i] += 2 * (g - d) * b[5]; hit[i] = true } } }
        val was = IntArray(w * h) { atlas[at(it % w, it / w)] }; var n = 0
        for (i in hit.indices) if (hit[i]) { val u = ((px[i] - x0) * scale).coerceIn(0f, w - 1.001f); val v = ((py[i] - y0) * scale).coerceIn(0f, h - 1.001f); val a = u.toInt(); val b = v.toInt(); val fu = u - a; val fv = v - b; val a1 = min(w - 1, a + 1); val b1 = min(h - 1, b + 1)
            atlas[at(i % w, i / w)] = (0..2).fold(0xFF) { c, e -> val s = 16 - 8 * e; fun q(xx: Int, yy: Int): Float { return ((was[yy * w + xx] shr s) and 255).toFloat() }; (c shl 8) or ((q(a, b) * (1 - fu) + q(a1, b) * fu) * (1 - fv) + (q(a, b1) * (1 - fu) + q(a1, b1) * fu) * fv + 0.5f).toInt() }; n++ }
        return n }

    private fun regionChart(ts: IntArray, nt: Int): IntArray = IntArray(nt) { -1 }.also { a -> for (t in ts) a[t] = 0 }

    /**
     * v0.85.0：切れ端の縁のうち、写真 k で輪郭になる所（すぐ外が背景 back）で、背景が内側に入り込んだ幅を測る。
     * 縁に沿って 7 か所、内向きに 0.25 画素ずつ歩き、外（背景）より内側（物）の色に近くなる所までを帯とする（v0.137.0。前は切れ端全体の中央の色と比べていて、模様のある物で使えなかった）。
     * 戻り値は 1 本につき (x0, y0, x1, y1, 内向き nx, ny, 帯の幅) [imgs の画素]、背景との色の差、物の側の明るさ
     */
    private fun silBands(m: Mesh, F: IntArray, nb: IntArray, chart: IntArray, ts: IntArray, ci: Int, k: Int, im: ScanImg, uvPx: FloatArray, back: java.util.BitSet, col: (Float, Float) -> Int): List<FloatArray> {
        val off = k * m.vertexCount * 2
        fun dif(a: Int, b: Int) = (0..2).sumOf { s -> abs(((a shr (16 - 8 * s)) and 255) - ((b shr (16 - 8 * s)) and 255)) }
        val out = ArrayList<FloatArray>(); val all = ArrayList<FloatArray>()
        for (t in ts) for (j in 0..2) {
            val o = nb[t * 3 + j]
            if (o >= 0 && chart[o] == ci) continue
            val a = F[t * 3 + j]; val b = F[t * 3 + (j + 1) % 3]; val c = F[t * 3 + (j + 2) % 3]
            val x0 = uvPx[off + a * 2]; val y0 = uvPx[off + a * 2 + 1]; val x1 = uvPx[off + b * 2]; val y1 = uvPx[off + b * 2 + 1]
            val ex = x1 - x0; val ey = y1 - y0; val l = sqrt(ex * ex + ey * ey); if (l < 0.1f) continue
            var nx = -ey / l; var ny = ex / l
            if ((uvPx[off + c * 2] - x0) * nx + (uvPx[off + c * 2 + 1] - y0) * ny < 0) { nx = -nx; ny = -ny }
            // すぐ外が背景の縁だけ
            val ox = ((x0 + x1) / 2 - nx * BAND_OUT + 0.5f).toInt(); val oy = ((y0 + y1) / 2 - ny * BAND_OUT + 0.5f).toInt(); if (ox < 0 || oy < 0 || ox >= im.w || oy >= im.h || !back[oy * im.w + ox]) continue
            val ds = ArrayList<Float>(); var step = 0f; var tone = 0f; var mn = 0
            for (q in 1..7) {
                val px = x0 + ex * q / 8f; val py = y0 + ey * q / 8f
                // すぐ外（背景）と、少し内側（物）の色を比べ、物の色に近くなる所までが帯。2 つの色が近ければ、入り込んでも目立たないので 0
                val bg = col(px - nx * BAND_OUT, py - ny * BAND_OUT); var g = -1f   // −1：背景と物の色が近い（入り込んでも目立たない）
                for (far in BAND_IN) { val own = col(px + nx * far, py + ny * far); if (dif(bg, own) <= 3 * BAND_TOL) continue; g = 0f; mn++; step += dif(bg, own) / 3f; tone += ((own shr 16) and 255) * 0.299f + ((own shr 8) and 255) * 0.587f + (own and 255) * 0.114f; while (g < far) { val c = col(px + nx * g, py + ny * g); if (dif(c, own) < dif(c, bg)) break; g += 0.25f }; break }
                ds += g
            }
            out += floatArrayOf(x0, y0, x1, y1, nx, ny, 0f, step / max(1, mn), tone / max(1, mn)); all += ds.toFloatArray()
        }
        // 帯の幅は、近く（BAND_NEAR）の縁の測り値をまとめた中央値（丸い角の短い縁、傷や模様で測れない所も、まわりと同じ幅にする）
        for (b in out) { val x = (b[0] + b[2]) / 2; val y = (b[1] + b[3]) / 2; val l = ArrayList<Float>(); for ((i, o) in out.withIndex()) { val dx = (o[0] + o[2]) / 2 - x; val dy = (o[1] + o[3]) / 2 - y; if (o === b || dx * dx + dy * dy < BAND_NEAR * BAND_NEAR && o[4] * b[4] + o[5] * b[5] > 0.3f) for (d in all[i]) l += d }; l.sort(); b[6] = l[l.size / 2] + BAND_MORE }
        out.removeAll { it[6] < BAND_MORE }
        // 物の側の模様が、背景との差に比べて小さいときだけ（粗いコンクリートなどは、模様を帯と取り違える）
        if (out.isEmpty()) return out; val mid = out.map { it[8] }.sorted()[out.size / 2]; if (out.map { abs(it[8] - mid) }.average() > BAND_PLAIN * out.map { it[7] }.average()) out.clear()
        return out
    }

    /**
     * v0.83.0：境目の明るさをならす（Waechter ほか 2014 の全体の色合わせ）。
     * 頂点×切れ端ごとに色の足し算 g を未知数にし、①境目では両側の色（貼った色＋g）が等しい ②切れ端の中では g がなめらか
     * ③頂点の色が、写っている写真の中央値に近い、を最小二乗で解く（色ごとに共役勾配法）。g は三角形の中で重心座標で補間してアトラスに足す
     */
    private fun level(m: Mesh, F: IntArray, nt: Int, ni: Int, score: FloatArray, meanCol: FloatArray, label: IntArray, gain: Array<FloatArray>, plated: BooleanArray,
                      chart: IntArray, charts: List<IntArray>, vmap: HashMap<Long, Int>, idx: IntArray, UV: FloatArray, nv: Int,
                      atlas: IntArray, size: Int, planeSeg: IntArray?): String {
        val orig = IntArray(nv); val vch = IntArray(nv)
        for ((key, i) in vmap) { orig[i] = (key shr 32).toInt(); vch[i] = (key and 0xFFFFFFFFL).toInt() - 1 }
        // v0.137.0：頂点の色は 1 点で拾わず、まわりの三角形の平均の色（写真ごと meanCol）で比べる。同じ所どうしの比べ合いになり、粗い模様（砂利・コンクリート）の拾い方のぶれが色むらにならない
        val vt = Array(m.vertexCount) { ArrayList<Int>(6) }
        for (t in 0 until nt) for (j in 0..2) vt[F[t * 3 + j]] += t
        /** 頂点 v のまわりの、写真 k での平均の色。写っていなければ null */
        fun around(v: Int, k: Int): FloatArray? { var n = 0; val o = FloatArray(3); for (t in vt[v]) if (score[t * ni + k] > 0f) { n++; for (c in 0..2) o[c] += meanCol[(t * ni + k) * 3 + c] }; if (n == 0) return null; for (c in 0..2) o[c] /= n; return o }
        // 写真の中央値（明るさ順）
        val ref = Array(m.vertexCount) { v -> val cs = (0 until ni).mapNotNull { around(v, it) }; if (cs.size < 2) null else cs.sortedBy { it[0] * 0.299f + it[1] * 0.587f + it[2] * 0.114f }[cs.size / 2] }
        // 貼った色。多くの写真を重ねた面（ScanPlate）は、色がもう中央値になっている
        val f = DoubleArray(nv * 3); val fn = IntArray(nv)
        for (i in 0 until nv) { val c = vch[i]; if (c !in charts.indices) continue; val a = (if (plated[c]) ref[orig[i]] else around(orig[i], label[charts[c][0]])) ?: continue; fn[i] = 1; for (ch in 0..2) f[i * 3 + ch] = a[ch].toDouble() * (if (plated[c]) 1f else gain[c][ch]) }
        // 項：(a, b, 重み, 目標(g_a - g_b) の色 3 つ)。目標は色ごとなので 3 つ持つ
        val ia = ArrayList<Int>(); val ib = ArrayList<Int>(); val wt = ArrayList<Double>(); val tg = ArrayList<Double>()
        val groups = HashMap<Int, ArrayList<Int>>()
        for (i in 0 until nv) if (fn[i] > 0) groups.getOrPut(orig[i]) { ArrayList(2) } += i
        var seamPairs = 0; var seamBefore = 0.0
        // v0.114.0：折れた稜（30° 以上）の両側は光の当たり方が違うので、色をそろえない（天面が側面に合わせて真っ黒になった）。なめらかにつながる面の継ぎ目だけそろえる
        val cn = if (planeSeg == null) null else Array(charts.size) { c -> val n = DoubleArray(3); for (t in charts[c]) { val q = m.positions; val i = F[t * 3] * 3; val j = F[t * 3 + 1] * 3; val k = F[t * 3 + 2] * 3
            val x = cross(DoubleArray(3) { (q[j + it] - q[i + it]).toDouble() }, DoubleArray(3) { (q[k + it] - q[i + it]).toDouble() }); for (d in 0..2) n[d] += x[d] }; unit(n) }
        fun crease(a: Int, b: Int) = cn != null && planeSeg!![charts[vch[a]][0]].let { p -> p >= 0 && p != planeSeg[charts[vch[b]][0]] && planeSeg[charts[vch[b]][0]] >= 0 } && (0..2).sumOf { cn[vch[a]][it] * cn[vch[b]][it] } < 0.87
        for (g in groups.values) if (g.size > 1) for (x in g.indices) for (y in x + 1 until g.size) {
            if (crease(g[x], g[y])) continue
            val a = g[x]; val b = g[y]; ia += a; ib += b; wt += SEAM_W
            for (ch in 0..2) tg += f[b * 3 + ch] - f[a * 3 + ch]
            seamPairs++; seamBefore += (0..2).sumOf { abs(f[a * 3 + it] - f[b * 3 + it]) } / 3
        }
        for (t in 0 until nt) {
            if (chart[t] < 0) continue
            for (j in 0..2) { val a = idx[t * 3 + j]; val b = idx[t * 3 + (j + 1) % 3]; ia += a; ib += b; wt += LEVEL_SMOOTH_W; repeat(3) { tg += 0.0 } }
        }
        val np = ia.size
        // v0.112.1：平らな面の切れ端は、足す色を面全体で 1 つにする（rep＝代表の頂点）。大きい三角形の頂点ごとに違う色を足すと、
        //  端の頂点が拾った背景の色が三角形いっぱいに広がる。中央値に寄せる項も、面の内側の頂点だけで
        val rep = IntArray(nv) { it }; val rim = BooleanArray(nv)
        if (planeSeg != null) { val seg = IntArray(m.vertexCount) { v -> vt[v].map { planeSeg[it] }.distinct().singleOrNull() ?: -1 }
            for (ts in charts) { val id = planeSeg[ts[0]]; if (id < 0 || ts.any { planeSeg[it] != id }) continue
                val vs = ts.flatMap { t -> (0..2).map { idx[t * 3 + it] } }.distinct(); for (v in vs) { rep[v] = vs[0]; rim[v] = seg[orig[v]] != id } } }
        val diag = DoubleArray(nv); val un = DoubleArray(nv); val ut = DoubleArray(nv * 3)
        for (i in 0 until nv) { val q = rep[i]; val r = ref[orig[i]]
            if (r != null && fn[i] > 0 && !rim[i]) { un[q] += LEVEL_ANCHOR_W; for (ch in 0..2) ut[q * 3 + ch] += LEVEL_ANCHOR_W * (r[ch] - f[i * 3 + ch]) } else un[q] += 1e-3
            if (vch[i] in charts.indices && plated[vch[i]]) un[q] += PLATED_W }   // 重ねた絵の色はもう中央値なので、隣に引かれて動かさない
        for (e in 0 until np) { val x = rep[ia[e]]; val y = rep[ib[e]]; if (x != y) { diag[x] += wt[e]; diag[y] += wt[e] } }
        for (i in 0 until nv) { diag[i] += un[i]; if (diag[i] == 0.0) diag[i] = 1.0 }
        val g = DoubleArray(nv * 3)
        fun mul(x: DoubleArray, y: DoubleArray) {
            for (i in 0 until nv) y[i] = un[i] * x[i]
            for (e in 0 until np) { val p = rep[ia[e]]; val q = rep[ib[e]]; val d = wt[e] * (x[p] - x[q]); y[p] += d; y[q] -= d }
        }
        for (ch in 0..2) {
            val b = DoubleArray(nv) { ut[it * 3 + ch] }
            for (e in 0 until np) { val c = wt[e] * tg[e * 3 + ch]; b[rep[ia[e]]] += c; b[rep[ib[e]]] -= c }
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
            for (i in 0 until nv) g[i * 3 + ch] = x[rep[i]]
        }
        // 平らな面に足す色の色味は弱める：写真どうしの色味の違いは 3 % ほどしか無く、大きな色味の差は粗い模様の拾い方のぶれ（水飲み場の縁が青緑になった）
        if (planeSeg != null) for (i in 0 until nv) { if (vch[i] !in charts.indices || planeSeg[charts[vch[i]][0]] < 0) continue; val e = (g[i * 3] + g[i * 3 + 1] + g[i * 3 + 2]) / 3; for (ch in 0..2) g[i * 3 + ch] = e + LEVEL_TINT * (g[i * 3 + ch] - e) }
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
            // v0.113.0：平らな面を暗くするときは引き算でなく比で（黒い物の側面で、暗い所が 0 に張り付いて黒い染みになった）
            val ratio = FloatArray(3) { -1f }
            if (planeSeg != null && planeSeg[ts[0]] >= 0 && ts.all { t -> rep[idx[t * 3]] == rep[idx[ts[0] * 3]] }) { val q = idx[ts[0] * 3]
                for (ch in 0..2) if (g[q * 3 + ch] < 0) { var s = 0.0; var n = 0; for (yy in 0 until bh step 3) for (xx in 0 until bw step 3) if (cov[yy * bw + xx]) { s += (atlas[(yy + y0) * size + xx + x0] shr (16 - 8 * ch)) and 255; n++ }; val mu = s / max(1, n); if (mu > 1) ratio[ch] = max(0.2, (mu + g[q * 3 + ch]) / mu).toFloat() } }
            for (yy in 0 until bh) for (xx in 0 until bw) {
                val o = yy * bw + xx; if (!cov[o]) continue
                val ai = (yy + y0) * size + xx + x0; val c0 = atlas[ai]
                var out = 0xFF shl 24
                for (ch in 0..2) { val s = 16 - 8 * ch; val c1 = (c0 shr s) and 255; out = out or ((if (ratio[ch] > 0) c1 * ratio[ch] + 0.5f else c1 + cr[o * 3 + ch] + 0.5f).toInt().coerceIn(0, 255) shl s) }
                atlas[ai] = out
            }
        }
        return "level seams %d diff %.1f -> %.1f mean|g| %.1f".format(seamPairs, seamBefore / max(1, seamPairs), seamAfter / max(1, seamPairs), gAbs / max(1, nv))
    }

    private fun samePose(a: Pose, b: Pose): Boolean = (0..8).all { abs(a.r[it] - b.r[it]) < 1e-6f } && (0..2).all { abs(a.t[it] - b.t[it]) < 1e-6f }

    /** 模型を写真 im に描いた奥行き（カメラの z、写っていなければ MAX） */
    private fun depthBuffer(p: FloatArray, F: IntArray, nt: Int, im: ScanImg): FloatArray {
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

    private fun bilinear(im: ScanImg, x: Float, y: Float): Int {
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
    /** alpha なら、上位 8 ビットが ScanVeil.HOLE の画素を透明にする */
    fun encodePng(px: IntArray, w: Int, h: Int, alpha: Boolean = false): ByteArray {
        val raw = ByteArray((w * (if (alpha) 4 else 3) + 1) * h)
        var o = 0
        for (y in 0 until h) { raw[o++] = 0; for (x in 0 until w) { val c = px[y * w + x]; raw[o++] = (c shr 16).toByte(); raw[o++] = (c shr 8).toByte(); raw[o++] = c.toByte(); if (alpha) raw[o++] = if (c ushr 24 == ScanVeil.HOLE) 0 else -1 } }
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
        chunk("IHDR", ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(if (alpha) 6 else 2).put(0).put(0).put(0).array())
        chunk("IDAT", z.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}

/** アプリの中で見るテクスチャ（v0.70.0）。uvs は頂点ごとの (u, v)（glTF と同じく左上が原点）、rgb は 0xRRGGBB で上の行から */
class ViewTex(val uvs: FloatArray, val rgb: IntArray, val w: Int, val h: Int) { var clear: Mesh? = null; var clearTint = floatArrayOf(0.85f, 0.9f, 0.93f, 0.22f) }
