package com.myfilmcamera.scan3d

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 写真の特徴点と照合（v0.61.0：OpenCV をやめて Kotlin だけで）。
 * 特徴点は ScanSift（横 1280 の灰色、最大 5000 点、RootSIFT）。
 * 照合は「線の近くだけを探す」：ARCore の姿勢と箱の奥行きの範囲から、写真 a の点が写真 b に写りうる線分を出し、
 * その線分から EPI_PX 以内の点だけを候補にして、記述子の 1 位と 2 位の比（RATIO）で選ぶ。全探索より速く、取り違えが少ない。
 */
object ScanMatch {
    const val WORK_WIDTH = 1280
    const val FEATURES = 5000
    const val RATIO = 0.85f
    /** 検出の幅とコントラストの下限：作業環境で 1280・0.02 が 1920・0.04 より点が多く速かった（OpenCV の既定は画像を 2 倍に広げる分、点が多い） */
    const val DETECT_WIDTH = 1280
    const val CONTRAST = 0.02
    const val EPI_PX = 16.0
    /** 弱い点の下限（物の範囲だけ）。姿勢には使わず、決まった姿勢で後から足す（ScanJointBA.extend） */
    val CONTRAST_IN = System.getProperty("s3d.cin")?.toDouble() ?: 0.005
    private const val CELL = 16

    class Features(val kp: FloatArray, des: FloatArray, val width: Int, val height: Int) {
        /** 記述子（1 点 128 個の float）。照合が済んだら [dropDescriptors] で捨てる（v0.78.1：90 枚で約 230 MB になりヒープ 512 MB を超えた） */
        var des: FloatArray = des
            private set
        val count get() = kp.size / 2
        /** 物の範囲で拾った弱い点（姿勢には使わない）。使い終わったら null に */
        var weak: Features? = null
        /** 記述子を残している特徴点の番号（null＝全部）。[keepDescriptors] の後は des がこの順に詰まっている */
        var desIdx: IntArray? = null
            private set
        fun dropDescriptors() { des = FloatArray(0); desIdx = IntArray(0) }
        /** v0.78.2：照合で組になった点の記述子だけ残す（静止画の補正 ScanStillFix が使う。全部捨てると mutual が長さ 0 の配列を読んで落ちた） */
        fun keepDescriptors(idx: IntArray) {
            val d = FloatArray(idx.size * 128)
            for ((j, i) in idx.withIndex()) System.arraycopy(des, i * 128, d, j * 128, 128)
            des = d; desIdx = idx
        }
    }

    /** ARGB の画素（w×h）を横 WORK_WIDTH の灰色（0〜1）に面積平均で縮めて特徴点を取る */
    fun extract(px: IntArray, w: Int, h: Int, detW: Int = DETECT_WIDTH, contrast: Double = CONTRAST, roi: FloatArray? = null): Features {
        val ow = min(detW, w); val oh = Math.round(ow.toDouble() * h / w).toInt()
        val g = FloatArray(ow * oh)
        val sx = w.toDouble() / ow; val sy = h.toDouble() / oh
        for (oy in 0 until oh) {
            val y0 = floor(oy * sy).toInt(); val y1 = max(y0 + 1, min(h, ceil((oy + 1) * sy).toInt()))
            for (ox in 0 until ow) {
                val x0 = floor(ox * sx).toInt(); val x1 = max(x0 + 1, min(w, ceil((ox + 1) * sx).toInt()))
                var s = 0; var n = 0
                for (y in y0 until y1) for (x in x0 until x1) {
                    val c = px[y * w + x]
                    s += (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8; n++
                }
                g[oy * ow + ox] = s / (255f * n)
            }
        }
        val f = ScanSift.detect(g, ow, oh, FEATURES, contrast, roi?.let { r -> FloatArray(4) { r[it] * ow / WORK_WIDTH } }, CONTRAST_IN)
        val s = WORK_WIDTH.toFloat() / ow
        for (i in f.kp.indices) f.kp[i] = (f.kp[i] + 0.5f) * s - 0.5f
        // 強い順に並んでいる：先頭 f.count 点が姿勢に使う強い点、残りは弱い点（weak）
        val wh = Math.round(WORK_WIDTH.toDouble() * h / w).toInt(); val n = f.count
        if (n * 2 == f.kp.size) return Features(f.kp, f.des, WORK_WIDTH, wh)
        return Features(f.kp.copyOf(n * 2), f.des.copyOf(n * 128), WORK_WIDTH, wh).also { it.weak = Features(f.kp.copyOfRange(n * 2, f.kp.size), f.des.copyOfRange(n * 128, f.des.size), WORK_WIDTH, wh) }
    }

    /**
     * 組ごとに照合（並列）。rot・pos：カメラ→世界（CV の約束）、k：作業の幅での fx, fy, cx, cy（OpenCV の約束）、
     * zr：写真ごとの奥行きの範囲（近, 遠、m）。
     */
    fun match(f: List<Features>, pairs: List<kotlin.Pair<Int, Int>>, rot: List<FloatArray>, pos: List<FloatArray>,
              k: DoubleArray, zr: List<FloatArray>, threads: Int,
              epiPx: Double = EPI_PX, minMatches: Int = 30, progress: (Int, Int) -> Unit): List<ScanBA.Pair> {
        val grids = f.map { Grid(it) }
        val pool = Executors.newFixedThreadPool(threads)
        val done = AtomicInteger(0)
        val futs = pairs.map { (a, b) ->
            pool.submit<ScanBA.Pair?> {
                val ab = guided(f[a], f[b], grids[b], a, b, rot, pos, k, zr[a], epiPx)
                // 逆向きは、相手に選ばれた点だけ確かめればよい（結果は同じで、計算はほぼ半分。v0.114.0）
                val back = BooleanArray(f[b].count); for (j in ab) if (j >= 0) back[j] = true
                val ba = guided(f[b], f[a], grids[a], b, a, rot, pos, k, zr[b], epiPx, back)
                // 両方向で一致したものだけ
                val out = ArrayList<Int>()
                for (i in ab.indices) { val j = ab[i]; if (j >= 0 && ba[j] == i) { out += i; out += j } }
                progress(done.incrementAndGet(), pairs.size)
                if (out.size >= 2 * minMatches) ScanBA.Pair(a, b, out.toIntArray()) else null
            }
        }
        val res = futs.mapNotNull { it.get() }
        pool.shutdown()
        return res
    }

    // ---------------------------------------------------------------- v0.72.0：ARCore の姿勢に頼らない照合
    /** 自由な照合の比率と、基礎行列の RANSAC のしきい値（作業の幅で px、Sampson 距離） */
    const val FREE_RATIO = 0.8f
    const val FREE_RANSAC_PX = 2.0
    const val FREE_MIN = 40

    /**
     * 記述子だけで照合し、基礎行列の RANSAC で残す。ARCore の姿勢がずれた写真どうし（追跡が戻ったあとの飛び、知らないうちのずれ）もつなげるため。
     * v0.123.0：全部の点どうし（1 枚 4000 点で 1 組 1600 万回）をやめ、三角網の範囲で探す。
     * 1) 写真 a の全体から均等に選んだ SEED 点だけを b の全部の点と比べ、基礎行列に合う組を種とする
     * 2) 種の三角網を作り、残りの点は「入る三角形」から写る位置を、「隣の三角形」との食い違いから探す広さを決めて、その中のエピポーラ線の近くだけを比べる
     * 3) 種の足りない所（三角網の外、食い違いが TRI_MAX を超える所）は、エピポーラ線の全体に広げる
     * 特徴点からの計算（照合〜同時の調整）は 岩 90 枚 618 → 126、水飲み場 260 → 70 s。戻り値の組は free = true
     */
    fun matchFree(f: List<Features>, pairs: List<kotlin.Pair<Int, Int>>, threads: Int, progress: (Int, Int) -> Unit = { _, _ -> }): List<ScanBA.Pair> {
        val grids = f.map { Grid(it) }; val seeds = f.map { spread(it, SEED) }; val pool = Executors.newFixedThreadPool(max(1, threads)); val done = AtomicInteger(0)
        try { return pairs.map { (a, b) -> pool.submit<ScanBA.Pair?> {
            val F = DoubleArray(9); val m = seedMatch(f[a], f[b], seeds[a]); val s = if (m.size / 2 < SEED_MIN) m else ransacF(f[a].kp, f[b].kp, m, a * 7919L + b, outF = F)
            val r = if (s.size / 2 < SEED_MIN || s.size < SEED_SHARE * m.size) IntArray(0) else grow(f[a], f[b], grids[b], s, F)
            progress(done.incrementAndGet(), pairs.size); if (r.size / 2 >= FREE_MIN) ScanBA.Pair(a, b, r, free = true) else null } }.mapNotNull { it.get() } } finally { pool.shutdownNow() }
    }
    private const val SEED = 600; private const val SEED_MIN = 15; private const val SEED_SHARE = 0.4   // 種の数、基礎行列に合うべき種の数と割合
    private const val LINE_PX = 3f; private const val TRI_PAD = 8f; private const val TRI_MAX = 60f; private const val WIDE_PX = 24f   // 線からの距離、探す半径の下限と上限、2 番目を探す帯

    /** 写真を升に分け、升ごとに強い順で 1 点ずつ取る（f は強い順） */
    private fun spread(f: Features, n: Int): IntArray { val c = 160; val g = LinkedHashMap<Int, ArrayList<Int>>(); for (i in 0 until f.count) g.getOrPut((f.kp[i * 2 + 1] / c).toInt() * 100 + (f.kp[i * 2] / c).toInt()) { ArrayList() } += i
        val o = ArrayList<Int>(); var r = 0; while (o.size < min(n, f.count)) { for (l in g.values) if (r < l.size && o.size < n) o += l[r]; r++ }; return o.toIntArray() }
    /** 種の点から b の全部の点へ（比率。同じ相手を選んだら近い方） */
    private fun seedMatch(fa: Features, fb: Features, seed: IntArray): IntArray { val to = HashMap<Int, Int>(); val dd = FloatArray(seed.size)
        for ((h, i) in seed.withIndex()) { var b0 = Float.MAX_VALUE; var b1 = Float.MAX_VALUE; var bi = -1; for (j in 0 until fb.count) { val d = dist2(fa.des, i * 128, fb.des, j * 128, b1); if (d < b0) { b1 = b0; b0 = d; bi = j } else if (d < b1) b1 = d }
            if (bi < 0 || b0 >= FREE_RATIO * FREE_RATIO * b1) continue; dd[h] = b0; val o = to[bi]; if (o == null || dd[o] > b0) to[bi] = h }
        val out = IntArray(to.size * 2); var k = 0; for ((j, h) in to) { out[k++] = seed[h]; out[k++] = j }; return out }

    /** 種の組 s の三角網で、残りの点の相手を探す */
    private fun grow(fa: Features, fb: Features, gb: Grid, s: IntArray, F: DoubleArray): IntArray {
        val n = s.size / 2; val T = ScanTri(FloatArray(n * 2) { fa.kp[s[it / 2 * 2] * 2 + it % 2] }, fa.width, fa.height); val q = FloatArray(n * 2) { fb.kp[s[it / 2 * 2 + 1] * 2 + it % 2] }; val w = FloatArray(3)
        val to = IntArray(fb.count) { -1 }; val dd = FloatArray(fb.count) { Float.MAX_VALUE }; val fixed = BooleanArray(fa.count); for (i in 0 until n) { fixed[s[i * 2]] = true; to[s[i * 2 + 1]] = s[i * 2]; dd[s[i * 2 + 1]] = -1f }
        for (i in 0 until fa.count) { if (fixed[i]) continue; val x = fa.kp[i * 2]; val y = fa.kp[i * 2 + 1]
            var la = (F[0] * x + F[1] * y + F[2]).toFloat(); var lb = (F[3] * x + F[4] * y + F[5]).toFloat(); var lc = (F[6] * x + F[7] * y + F[8]).toFloat(); val l = sqrt(la * la + lb * lb) + 1e-20f; la /= l; lb /= l; lc /= l
            var px = 0f; var py = 0f; var rad = 1e9f; val t = T.find(x, y)
            if (t >= 0) { T.bary(t, x, y, w); for (k in 0..2) { val v = T.tri[t * 3 + k]; px += w[k] * q[v * 2]; py += w[k] * q[v * 2 + 1] }; var df = 0f
                for (e in 0..2) { val o = T.nbr[t * 3 + e]; if (o < 0) continue; T.bary(o, x, y, w); var ux = 0f; var uy = 0f; for (k in 0..2) { val v = T.tri[o * 3 + k]; ux += w[k] * q[v * 2]; uy += w[k] * q[v * 2 + 1] }; df = max(df, sqrt((ux - px) * (ux - px) + (uy - py) * (uy - py))) }
                rad = TRI_PAD + df; if (rad > TRI_MAX) rad = 1e9f }
            var b0 = Float.MAX_VALUE; var b1 = Float.MAX_VALUE; var bi = -1
            fun test(j: Int) { val u = fb.kp[j * 2]; val v = fb.kp[j * 2 + 1]; val off = kotlin.math.abs(la * u + lb * v + lc); if (off > WIDE_PX) return; val far = (u - px) * (u - px) + (v - py) * (v - py); val R2 = max(2 * rad, 40f); if (rad < 1e8f && far > R2 * R2) return
                val d = dist2(fa.des, i * 128, fb.des, j * 128, b1); if (off <= LINE_PX && far <= rad * rad) { if (d < b0) { b1 = min(b1, b0); b0 = d; bi = j } else if (d < b1) b1 = d } else if (d < b1) b1 = d }
            if (rad < 1e8f) { val R2 = max(2 * rad, 40f); for (gy in max(0, ((py - R2) / CELL).toInt())..min(gb.gh - 1, ((py + R2) / CELL).toInt())) for (gx in max(0, ((px - R2) / CELL).toInt())..min(gb.gw - 1, ((px + R2) / CELL).toInt())) for (e in gb.start[gy * gb.gw + gx] until gb.start[gy * gb.gw + gx + 1]) test(gb.idx[e]) }
            else for (j in 0 until fb.count) test(j)
            if (bi >= 0 && b0 < FREE_RATIO * FREE_RATIO * b1 && b0 < dd[bi]) { dd[bi] = b0; to[bi] = i } }
        val out = ArrayList<Int>(); for (j in to.indices) if (to[j] >= 0) { out += to[j]; out += j }; return out.toIntArray() }

    /** v0.78.2：照合が済んだ後、keep(i) の写真は組になった点の記述子だけ残し、ほかは捨てる（ヒープ節約。静止画の補正で使う） */
    fun keepMatched(feats: List<Features>, pairs: List<ScanBA.Pair>, keep: (Int) -> Boolean) {
        val used = feats.map { java.util.BitSet(it.count) }
        for (p in pairs) { var q = 0; while (q + 1 < p.m.size) { used[p.a].set(p.m[q]); used[p.b].set(p.m[q + 1]); q += 2 } }
        for ((i, f) in feats.withIndex()) if (keep(i)) f.keepDescriptors(used[i].stream().toArray()) else f.dropDescriptors()
    }

    /** 記述子の距離の 2 乗。足し算は増える一方なので、途中で lim を超えたら打ち切る（1 番・2 番に入らないことが確定し、結果は変わらない。v0.113.0）。v0.126.0：記述子は差が先頭に集まる並び（ScanSift.compact） */
    internal fun dist2(a: FloatArray, oa: Int, b: FloatArray, ob: Int, lim: Float): Float {
        var d = 0f; var t = 0
        while (t < 128) { val e = t + 8; while (t < e) { val x = a[oa + t] - b[ob + t]; d += x * x; t++ }; if (d >= lim) return d }
        return d
    }

    /** 全部の組の距離から、比率と両方向の一致を満たす組（ia, ib, …） */
    fun mutual(fa: Features, fb: Features): IntArray {
        val ia = fa.desIdx; val ib = fb.desIdx
        val na = ia?.size ?: fa.count; val nb = ib?.size ?: fb.count
        val bestA = IntArray(na) { -1 }; val d1A = FloatArray(na) { Float.MAX_VALUE }; val d2A = FloatArray(na) { Float.MAX_VALUE }
        val bestB = IntArray(nb) { -1 }; val d1B = FloatArray(nb) { Float.MAX_VALUE }; val d2B = FloatArray(nb) { Float.MAX_VALUE }
        val da = fa.des; val db = fb.des
        for (i in 0 until na) {
            val oa = i * 128
            for (j in 0 until nb) {
                val ob = j * 128
                val d = dist2(da, oa, db, ob, max(d2A[i], d2B[j]))
                if (d < d1A[i]) { d2A[i] = d1A[i]; d1A[i] = d; bestA[i] = j } else if (d < d2A[i]) d2A[i] = d
                if (d < d1B[j]) { d2B[j] = d1B[j]; d1B[j] = d; bestB[j] = i } else if (d < d2B[j]) d2B[j] = d
            }
        }
        val r2 = FREE_RATIO * FREE_RATIO
        val out = ArrayList<Int>()
        for (i in 0 until na) {
            val j = bestA[i]; if (j < 0 || bestB[j] != i) continue
            if (d1A[i] < r2 * d2A[i] && d1B[j] < r2 * d2B[j]) { out += ia?.get(i) ?: i; out += ib?.get(j) ?: j }
        }
        return out.toIntArray()
    }

    /** 8 点法の基礎行列の RANSAC（Hartley の正規化）。Sampson 距離が FREE_RANSAC_PX 未満の組だけ返す。outF には画素の座標での行列（xbᵀ F xa = 0） */
    fun ransacF(ka: FloatArray, kb: FloatArray, m: IntArray, seed: Long, iters: Int = 400, outF: DoubleArray? = null): IntArray {
        val n = m.size / 2
        fun norm(k: FloatArray, off: Int): DoubleArray {
            var mx = 0.0; var my = 0.0
            for (q in 0 until n) { mx += k[m[q * 2 + off] * 2]; my += k[m[q * 2 + off] * 2 + 1] }
            mx /= n; my /= n
            var d = 0.0; for (q in 0 until n) { val x = k[m[q * 2 + off] * 2] - mx; val y = k[m[q * 2 + off] * 2 + 1] - my; d += sqrt(x * x + y * y) }
            val s = sqrt(2.0) / max(1e-9, d / n)
            return doubleArrayOf(s, -s * mx, -s * my)
        }
        val Ta = norm(ka, 0); val Tb = norm(kb, 1)
        val xa = DoubleArray(n * 2) { val q = it / 2; if (it % 2 == 0) Ta[0] * ka[m[q * 2] * 2] + Ta[1] else Ta[0] * ka[m[q * 2] * 2 + 1] + Ta[2] }
        val xb = DoubleArray(n * 2) { val q = it / 2; if (it % 2 == 0) Tb[0] * kb[m[q * 2 + 1] * 2] + Tb[1] else Tb[0] * kb[m[q * 2 + 1] * 2 + 1] + Tb[2] }
        // しきい値は正規化した座標に直す（a と b の倍率の平均）
        val thr = FREE_RANSAC_PX * (Ta[0] + Tb[0]) / 2; val thr2 = thr * thr
        val rnd = java.util.Random(seed)
        fun fit(idx: IntArray): DoubleArray? {
            val A = DoubleArray(81)
            for (q in idx) {
                val x1 = xa[q * 2]; val y1 = xa[q * 2 + 1]; val x2 = xb[q * 2]; val y2 = xb[q * 2 + 1]
                val r = doubleArrayOf(x2 * x1, x2 * y1, x2, y2 * x1, y2 * y1, y2, x1, y1, 1.0)
                for (i in 0 until 9) for (j in 0 until 9) A[i * 9 + j] += r[i] * r[j]
            }
            val (ev, V) = ScanBA.jacobiEigen(A, 9)
            var mi = 0; for (i in 1 until 9) if (ev[i] < ev[mi]) mi = i
            return DoubleArray(9) { V[it * 9 + mi] }
        }
        fun sampson(F: DoubleArray, q: Int): Double {
            val x1 = xa[q * 2]; val y1 = xa[q * 2 + 1]; val x2 = xb[q * 2]; val y2 = xb[q * 2 + 1]
            val a0 = F[0] * x1 + F[1] * y1 + F[2]; val a1 = F[3] * x1 + F[4] * y1 + F[5]; val a2 = F[6] * x1 + F[7] * y1 + F[8]
            val b0 = F[0] * x2 + F[3] * y2 + F[6]; val b1 = F[1] * x2 + F[4] * y2 + F[7]
            val e = x2 * a0 + y2 * a1 + a2
            return e * e / max(1e-18, a0 * a0 + a1 * a1 + b0 * b0 + b1 * b1)
        }
        var best: BooleanArray? = null; var bestN = 0
        val sample = IntArray(8)
        repeat(iters) {
            var c = 0
            while (c < 8) { val r = rnd.nextInt(n); var dup = false; for (t in 0 until c) if (sample[t] == r) dup = true; if (!dup) sample[c++] = r }
            val F = fit(sample) ?: return@repeat
            val inl = BooleanArray(n); var k = 0
            for (q in 0 until n) if (sampson(F, q) < thr2) { inl[q] = true; k++ }
            if (k > bestN) { bestN = k; best = inl }
        }
        val b0 = best ?: return IntArray(0)
        // 残った組で当て直して、もう一度選ぶ
        val F = fit((0 until n).filter { b0[it] }.toIntArray()) ?: return IntArray(0)
        val out = ArrayList<Int>()
        for (q in 0 until n) if (sampson(F, q) < thr2) { out += m[q * 2]; out += m[q * 2 + 1] }
        if (outF != null) { val A = doubleArrayOf(Ta[0], 0.0, Ta[1], 0.0, Ta[0], Ta[2], 0.0, 0.0, 1.0); val B = doubleArrayOf(Tb[0], 0.0, Tb[1], 0.0, Tb[0], Tb[2], 0.0, 0.0, 1.0)
            for (r in 0..2) for (c in 0..2) { var s = 0.0; for (i in 0..2) for (j in 0..2) s += B[i * 3 + r] * F[i * 3 + j] * A[j * 3 + c]; outF[r * 3 + c] = s } }
        return out.toIntArray()
    }

    /** 箱（中心 c、辺 size）が写る奥行きの範囲（近, 遠、m）。箱の 8 隅のカメラ座標の z の最小・最大 */
    fun zRange(rot: FloatArray, pos: FloatArray, c: FloatArray, size: Float): FloatArray {
        var lo = Float.MAX_VALUE; var hi = 0f; val h = size / 2
        for (m in 0 until 8) {
            val x = c[0] + (if (m and 1 != 0) h else -h) - pos[0]
            val y = c[1] + (if (m and 2 != 0) h else -h) - pos[1]
            val z = c[2] + (if (m and 4 != 0) h else -h) - pos[2]
            val zc = rot[2] * x + rot[5] * y + rot[8] * z
            lo = min(lo, zc); hi = max(hi, zc)
        }
        return floatArrayOf(max(0.05f, lo), max(0.1f, hi))
    }

    private class Grid(f: Features) {
        val gw = (f.width + CELL - 1) / CELL; val gh = (f.height + CELL - 1) / CELL
        val start = IntArray(gw * gh + 1); val idx = IntArray(f.count)
        init {
            val cell = IntArray(f.count) { cellOf(f.kp[it * 2], f.kp[it * 2 + 1]) }
            for (c in cell) start[c + 1]++
            for (i in 0 until gw * gh) start[i + 1] += start[i]
            val fill = start.copyOf()
            for (i in cell.indices) idx[fill[cell[i]]++] = i
        }
        fun cellOf(x: Float, y: Float): Int {
            val cx = (x / CELL).toInt().coerceIn(0, gw - 1); val cy = (y / CELL).toInt().coerceIn(0, gh - 1)
            return cy * gw + cx
        }
    }

    /** a の各点に b の点の番号（なければ −1） */
    private fun guided(fa: Features, fb: Features, gb: Grid, a: Int, b: Int, rot: List<FloatArray>, pos: List<FloatArray>,
                       k: DoubleArray, z: FloatArray, epi: Double = EPI_PX, only: BooleanArray? = null): IntArray {
        val out = IntArray(fa.count) { -1 }
        val Ra = rot[a]; val Rb = rot[b]; val pa = pos[a]; val pb = pos[b]
        // b のカメラでの a の中心と、a の向きを b に直す回転
        val ob = DoubleArray(3) { r -> (Rb[r] * (pa[0] - pb[0]) + Rb[3 + r] * (pa[1] - pb[1]) + Rb[6 + r] * (pa[2] - pb[2])).toDouble() }
        val M = DoubleArray(9) { val r = it / 3; val c = it % 3; (Rb[r] * Ra[c] + Rb[3 + r] * Ra[3 + c] + Rb[6 + r] * Ra[6 + c]).toDouble() }
        val fx = k[0]; val fy = k[1]; val cx = k[2]; val cy = k[3]
        val seen = IntArray(gb.start.size) { -1 }   // もう見た升（点ごとでなく升ごとに省く。v0.126.0）
        val p0 = DoubleArray(2); val p1 = DoubleArray(2)
        fun proj(d: DoubleArray, zz: Double, o: DoubleArray): Boolean {
            val X = ob[0] + d[0] * zz; val Y = ob[1] + d[1] * zz; val Z = ob[2] + d[2] * zz
            if (Z < 0.02) return false
            o[0] = fx * X / Z + cx; o[1] = fy * Y / Z + cy; return true
        }
        val d = DoubleArray(3)
        for (i in 0 until fa.count) {
            if (only != null && !only[i]) continue
            val u = (fa.kp[i * 2] - cx) / fx; val v = (fa.kp[i * 2 + 1] - cy) / fy
            for (r in 0..2) d[r] = M[r * 3] * u + M[r * 3 + 1] * v + M[r * 3 + 2]
            var zn = z[0].toDouble(); val zf = z[1].toDouble()
            // b の前に出るまで近い端を進める
            var okN = proj(d, zn, p0)
            if (!okN) { var t = zn; while (t < zf && !proj(d, t, p0)) t += (zf - zn) / 16; zn = t; okN = proj(d, zn, p0) }
            if (!okN || !proj(d, zf, p1)) continue
            val lx = p1[0] - p0[0]; val ly = p1[1] - p0[1]; val len = sqrt(lx * lx + ly * ly)
            val nx = if (len > 1e-6) -ly / len else 0.0; val ny = if (len > 1e-6) lx / len else 1.0
            val steps = max(1, ceil(len / CELL).toInt())
            var best = Float.MAX_VALUE; var second = Float.MAX_VALUE; var bi = -1
            for (s in 0..steps) {
                val x = p0[0] + lx * s / steps; val y = p0[1] + ly * s / steps
                if (x < -epi || y < -epi || x > fb.width + epi || y > fb.height + epi) continue
                val gx = (x / CELL).toInt(); val gy = (y / CELL).toInt()
                for (yy in gy - 1..gy + 1) {
                    if (yy < 0 || yy >= gb.gh) continue
                    for (xx in gx - 1..gx + 1) {
                        if (xx < 0 || xx >= gb.gw) continue
                        val c = yy * gb.gw + xx
                        if (seen[c] == i) continue; seen[c] = i
                        for (q in gb.start[c] until gb.start[c + 1]) {
                            val j = gb.idx[q]
                            val qx = fb.kp[j * 2] - p0[0]; val qy = fb.kp[j * 2 + 1] - p0[1]
                            if (abs(qx * nx + qy * ny) > epi) continue
                            val along = if (len > 1e-6) (qx * lx + qy * ly) / len else 0.0
                            if (along < -epi || along > len + epi) continue
                            val dist = dist2(fa.des, i * 128, fb.des, j * 128, second)
                            if (dist < best) { second = best; best = dist; bi = j } else if (dist < second) second = dist
                        }
                    }
                }
            }
            if (bi >= 0 && best < RATIO * RATIO * second) out[i] = bi
        }
        return out
    }
}
