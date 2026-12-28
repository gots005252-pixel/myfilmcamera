package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.80.0：同時の調整（カメラ・3D 点・内部パラメータを 1 つの最小二乗で解く Levenberg–Marquardt、Schur 補元）。
 *
 * 実機 Scan_20261217_233852 の解析：ScanBA（交互の調整）の後でも、追跡の区切り（ARCore の位置の飛び）ごとに
 * 写真の組が 1〜3 mm ずれていた（輪郭の段差・床の点の高さが区切りで違う）。3D 点の 6 割が 2 枚だけの観測で、
 * 区切りどうしのつながりが弱く、交互の調整は全体の剛体のずれ（低い周波数の誤差）がほとんど縮まない。
 * 対策：① 視線の角度 60° 以内の全部の組を、ScanBA の姿勢で絞った狭いエピポーラ帯（作業の幅で 3 px、歪みを除いた座標）で照合し、
 * 長い追跡を作る ② カメラ 6・点 3・内部 6 を同時に解く（点は Schur 補元で消す）。ゲージはカメラの位置の弱い事前分布（ARCore に合わせた
 * ScanBA の位置、σ = PRIOR_M）で固定する。
 * 手元（Python の試作、同じ手順）：輪郭の残差の写真ごとの偏り p10〜p90 −2.1〜+2.2 mm → −0.6〜+0.6 mm、区切りごとの差が消えた。
 */
object ScanJointBA {
    const val PAIR_MAX_DEG = 60.0
    const val EPI_PX = 3.0          // 作業の幅（1280）での帯
    const val MIN_MATCHES = 12
    const val PRIOR_M = 0.02
    const val HUBER_PX = 1.0
    const val OUTLIER_PX = 2.0
    const val ITERS = 25
    const val STRONG_MIN = 40
    /** 費用の減りがこの割合を切ったら止める（1 回目は外れ値を除く前なので粗く）。1e-6 では 25＋13 回、これで 6＋5 回。箱の輪郭との合いは同じ（222515） */
    const val STOP1 = 1e-3; const val STOP2 = 1e-4
    /** 板の角の外れ（作業の幅の px）。検出の取り違え（記号の誤読）を捨てる */
    const val BOARD_OUTLIER_PX = 3.0
    /** 直前の照合の組（記述子を残す点を決めるのに使う） */
    @Volatile var lastPairs: List<ScanBA.Pair> = emptyList()

    private fun undistort(kp: FloatArray, fx: Double, fy: Double, cx: Double, cy: Double, k1: Double, k2: Double): FloatArray {
        val out = FloatArray(kp.size)
        var i = 0
        while (i < kp.size) {
            val x = (kp[i] - cx) / fx; val y = (kp[i + 1] - cy) / fy
            var xu = x; var yu = y
            repeat(8) { val r2 = xu * xu + yu * yu; val d = 1 + k1 * r2 + k2 * r2 * r2; xu = x / d; yu = y / d }
            out[i] = (fx * xu + cx).toFloat(); out[i + 1] = (fy * yu + cy).toFloat(); i += 2
        }
        return out
    }

    fun run(feats: List<ScanMatch.Features>, init: ScanBA.Result, threads: Int, extra: List<ScanBA.Pair> = emptyList(),
            board: List<ScanBoard.Obs?>? = null, given: List<ScanBA.Pair>? = null, iters: Int = ITERS, fixK: Boolean = false, tight: Set<Int> = emptySet(), progress: (Int, Int) -> Unit = { _, _ -> }): ScanBA.Result {
        val n = feats.size; val log = StringBuilder()
        val t0 = System.nanoTime()
        // 1) 歪みを除いた特徴点で、全部の組を狭い帯で照合
        val und = feats.map { f -> ScanMatch.Features(undistort(f.kp, init.fx, init.fy, init.cx, init.cy, init.k1, init.k2), f.des, f.width, f.height) }
        val cand = ArrayList<kotlin.Pair<Int, Int>>()
        val cosMax = cos(Math.toRadians(PAIR_MAX_DEG))
        if (given == null) for (a in 0 until n) for (b in a + 1 until n) {
            val ra = init.rot[a]; val rb = init.rot[b]
            val c = ra[2] * rb[2] + ra[5] * rb[5] + ra[8] * rb[8]
            if (c > cosMax) cand += a to b
        }
        val zr = depths(und, init, false)
        val k = doubleArrayOf(init.fx, init.fy, init.cx, init.cy)
        // 姿勢に頼らない組（記述子＋基礎行列、ScanMatch.matchFree）も足す：追跡が戻ったあと区切りごと姿勢がずれていてもつながる
        val pairs = given ?: (matchAll(und, cand, init.rot, init.pos, k, zr, threads, progress) + extra).also { lastPairs = it }
        log.append("joint: candidate pairs ${cand.size} matched ${pairs.size} (free ${extra.size}) matches ${pairs.sumOf { it.m.size / 2 }} %.1f s\n".format((System.nanoTime() - t0) / 1e9))
        // 2) 追跡（同じ写真の点が 2 つ入るものは捨てる）
        val (trackImg, trackFeat) = tracks(n, feats, pairs)
        log.append("joint: tracks ${trackImg.size} (len>=3 ${trackImg.count { it.size >= 3 }})\n")
        // 3) 最小二乗
        // v0.114.0：姿勢は 3 枚以上に写った点（強い点）だけで決め、2 枚だけの点は決まった姿勢で最後に 1 度だけ交会する（繰り返しに入れない）。
        // 強い点が STRONG_MIN 未満の写真は、2 枚だけの点も姿勢に使う
        val sn = IntArray(n); for (t in trackImg) if (t.size >= 3) for (i in t) sn[i]++
        val (strong, weak) = trackImg.indices.partition { t -> trackImg[t].size >= 3 || board != null || trackImg[t].any { sn[it] < STRONG_MIN } }
        val st = State(n, init, threads); st.fixK = fixK
        st.setTracks(strong.map { trackImg[it] }, strong.map { trackFeat[it] }, feats)
        st.triangulate()
        st.prefilter(8.0)
        if (board != null) st.setBoard(board)?.let { log.append(it) }
        // 箱の輪郭で直した写真（tight）は、まず動かさずに解いて合わない点を捨て、そのあと全部を自由にする（はじめから自由にすると、誤った点に引き戻される）
        st.frozen = tight; var it1 = st.lm(iters, STOP1); st.frozen = emptySet()
        st.removeOutliers(OUTLIER_PX)
        st.removeBoardOutliers(BOARD_OUTLIER_PX)
        val it2 = st.lm(iters, STOP2)
        val rep = st.reprojMedian()
        st.boardLog()?.let { log.append(it) }
        log.append("joint: obs ${st.nObs} points ${st.nP} iters $it1+$it2 reproj med %.3f px fx %.1f fy %.1f cx %.1f cy %.1f k1 %.4f k2 %.4f move med %.1f mm max %.1f mm %.1f s\n".format(
            rep, st.K[0], st.K[1], st.K[2], st.K[3], st.K[4], st.K[5], st.moveMed() * 1000, st.moveMax() * 1000, (System.nanoTime() - t0) / 1e9))
        val r = st.result("", rep); val w = State(n, r); w.setTracks(weak.map { trackImg[it] }, weak.map { trackFeat[it] }, feats); w.triangulate(); w.prefilter(OUTLIER_PX); val e = w.result("", rep)
        log.append("joint: 後から交会した点 ${w.nP}/${weak.size}\n")
        return ScanBA.Result(r.rot, r.pos, r.fx, r.fy, r.cx, r.cy, r.k1, r.k2, rep, r.points + e.points, init.log + log.toString(), r.xyz + e.xyz, List(n) { r.obs3d[it] + e.obs3d[it] }, r.sigma + e.sigma)
    }

    /** 組をつないで、同じ点の観測のまとまり（写真の番号, 特徴点の番号）にする */
    private fun tracks(n: Int, feats: List<ScanMatch.Features>, pairs: List<ScanBA.Pair>): kotlin.Pair<List<IntArray>, List<IntArray>> {
        val base = IntArray(n + 1); for (i in 0 until n) base[i + 1] = base[i] + feats[i].count
        val parent = IntArray(base[n]) { it }
        fun root(x0: Int): Int { var x = x0; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        fun imgOf(id: Int): Int { var lo = 0; var hi = n; while (hi - lo > 1) { val m = (lo + hi) / 2; if (base[m] <= id) lo = m else hi = m }; return lo }
        // 根ごとの写真の集合（同じ写真の 2 点を 1 つの追跡にしない：ScanBA と同じ）
        val imgsOf = HashMap<Int, HashSet<Int>>()
        for (p in pairs.sortedByDescending { it.m.size }) {
            var i = 0
            while (i < p.m.size) {
                val na = base[p.a] + p.m[i]; val nb = base[p.b] + p.m[i + 1]; i += 2
                val ra = root(na); val rb = root(nb); if (ra == rb) continue
                val sa = imgsOf.getOrPut(ra) { hashSetOf(p.a) }; val sb = imgsOf.getOrPut(rb) { hashSetOf(p.b) }
                if (sa.any { it in sb }) continue
                parent[rb] = ra; sa.addAll(sb); imgsOf.remove(rb)
            }
        }
        val groups = HashMap<Int, IntArrayList>()
        for (r in imgsOf.keys) groups[r] = IntArrayList()
        for (id in 0 until base[n]) { val r = root(id); groups[r]?.addUnique(id) }
        val trackImg = ArrayList<IntArray>(); val trackFeat = ArrayList<IntArray>()
        for (g in groups.values) {
            if (g.size < 2) continue
            val ims = IntArray(g.size) { imgOf(g[it]) }
            trackImg += ims; trackFeat += IntArray(g.size) { g[it] - base[ims[it]] }
        }
        return trackImg to trackFeat
    }

    /** extend の組：視線の角度がこの範囲で近い順に EXT_PAIRS 枚 */
    const val EXT_MIN_DEG = 3.0; const val EXT_MAX_DEG = 40.0; const val EXT_PAIRS = 10; const val EXT_MIN_LEN = 3; const val EXT_PX = 1.5

    /**
     * v0.114.0：姿勢が決まった後で、弱い特徴点（Features.weak、物の範囲だけ）を足す。姿勢は動かさない（弱い点を姿勢に混ぜると、
     * 箱の輪郭との合いが 0.89→0.86 に悪化した：222515）。エピポーラ線の ±EPI_PX だけで照合 → 1 点ずつ交会（線形の 3×3）→ 外れを捨てる。
     * 誤りを防ぐため EXT_MIN_LEN 枚以上で合う点だけ。戻り値は点（x, y, z の並び）と、写真ごとの観測（番号は −1、x, y, z）
     */
    fun extend(feats: List<ScanMatch.Features>, ba: ScanBA.Result, threads: Int, log: StringBuilder): Triple<FloatArray, List<FloatArray>, FloatArray>? {
        val t0 = System.nanoTime(); val n = feats.size; val wf = feats.map { it.weak ?: return null }
        val und = wf.map { f -> ScanMatch.Features(undistort(f.kp, ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2), f.des, f.width, f.height) }
        val cand = HashSet<kotlin.Pair<Int, Int>>(); val lo = cos(Math.toRadians(EXT_MAX_DEG)); val hi = cos(Math.toRadians(EXT_MIN_DEG))
        for (a in 0 until n) (0 until n).filter { it != a }.map { b -> val p = ba.rot[a]; val q = ba.rot[b]; b to p[2] * q[2] + p[5] * q[5] + p[8] * q[8] }.filter { it.second > lo && it.second < hi }.sortedByDescending { it.second }.take(EXT_PAIRS).forEach { (b, _) -> cand += min(a, b) to max(a, b) }
        val pairs = matchAll(und, cand.toList(), ba.rot, ba.pos, doubleArrayOf(ba.fx, ba.fy, ba.cx, ba.cy), depths(und, ba, true), threads) { _, _ -> }
        val (ti, tf) = tracks(n, wf, pairs); val w = State(n, ba); w.setTracks(ti, tf, wf); w.triangulate(); w.prefilter(EXT_PX, EXT_MIN_LEN); val r = w.result("", 0.0)
        log.append("弱い点 ${wf.sumOf { it.count } / n}/枚 組 ${pairs.size}/${cand.size} まとまり ${ti.size} → 採用 ${w.nP} 点 %.1f s\n".format((System.nanoTime() - t0) / 1e9))
        return Triple(r.xyz, r.obs3d.map { o -> FloatArray(o.size) { if (it % 4 == 0) -1f else o[it] } }, r.sigma)
    }

    const val WIDE_PX = 24.0       // 比率の 2 番目を探す帯（狭い帯の外の似た点も競争相手にする）
    const val RATIO = 0.8f
    private const val CELL = 16

    private class Grid(f: ScanMatch.Features) {
        val gw = (f.width + CELL - 1) / CELL; val gh = (f.height + CELL - 1) / CELL
        val start = IntArray(gw * gh + 1); val idx = IntArray(f.count)
        init {
            val cell = IntArray(f.count) { val cx = (f.kp[it * 2] / CELL).toInt().coerceIn(0, gw - 1); val cy = (f.kp[it * 2 + 1] / CELL).toInt().coerceIn(0, gh - 1); cy * gw + cx }
            for (c in cell) start[c + 1]++
            for (i in 0 until gw * gh) start[i + 1] += start[i]
            val fill = start.copyOf(); for (i in cell.indices) idx[fill[cell[i]]++] = i
        }
    }

    /** エピポーラ線（歪みを除いた座標）に沿って探す。狭い帯（EPI_PX）の一番近い点を、広い帯（WIDE_PX）の 2 番目と比べる */
    private fun guided(fa: ScanMatch.Features, fb: ScanMatch.Features, gb: Grid, Ra: FloatArray, pa: FloatArray, Rb: FloatArray, pb: FloatArray, k: DoubleArray, z: FloatArray, only: BooleanArray? = null): IntArray {
        val out = IntArray(fa.count) { -1 }
        val ob = DoubleArray(3) { r -> (Rb[r] * (pa[0] - pb[0]) + Rb[3 + r] * (pa[1] - pb[1]) + Rb[6 + r] * (pa[2] - pb[2])).toDouble() }
        val M = DoubleArray(9) { val r = it / 3; val c = it % 3; (Rb[r] * Ra[c] + Rb[3 + r] * Ra[3 + c] + Rb[6 + r] * Ra[6 + c]).toDouble() }
        val fx = k[0]; val fy = k[1]; val cx = k[2]; val cy = k[3]
        val seen = IntArray(gb.start.size) { -1 }; val d = DoubleArray(3); val p0 = DoubleArray(2); val p1 = DoubleArray(2)
        fun proj(zz: Double, o: DoubleArray): Boolean { val X = ob[0] + d[0] * zz; val Y = ob[1] + d[1] * zz; val Z = ob[2] + d[2] * zz; if (Z < 0.03) return false; o[0] = fx * X / Z + cx; o[1] = fy * Y / Z + cy; return true }
        val da = fa.des; val db = fb.des; var tried = 0L
        for (i in 0 until fa.count) {
            if (only != null && !only[i]) continue
            val u = (fa.kp[i * 2] - cx) / fx; val v = (fa.kp[i * 2 + 1] - cy) / fy
            for (r in 0..2) d[r] = M[r * 3] * u + M[r * 3 + 1] * v + M[r * 3 + 2]
            var zn = z[i * 2].toDouble(); val zf = z[i * 2 + 1].toDouble()
            if (!proj(zn, p0)) { var t = zn; while (t < zf && !proj(t, p0)) t += 0.05; zn = t; if (!proj(zn, p0)) continue }
            if (!proj(zf, p1)) continue
            val lx = p1[0] - p0[0]; val ly = p1[1] - p0[1]; val len = sqrt(lx * lx + ly * ly)
            val nx = if (len > 1e-6) -ly / len else 0.0; val ny = if (len > 1e-6) lx / len else 1.0
            val steps = max(1, kotlin.math.ceil(len / CELL).toInt())
            var best = Float.MAX_VALUE; var bi = -1; var second = Float.MAX_VALUE
            for (st in 0..steps) {
                val x = p0[0] + lx * st / steps; val y = p0[1] + ly * st / steps
                if (x < -WIDE_PX || y < -WIDE_PX || x > fb.width + WIDE_PX || y > fb.height + WIDE_PX) continue
                val gx = (x / CELL).toInt(); val gy = (y / CELL).toInt()
                for (yy in gy - 2..gy + 2) { if (yy < 0 || yy >= gb.gh) continue
                    for (xx in gx - 2..gx + 2) { if (xx < 0 || xx >= gb.gw) continue
                        val c = yy * gb.gw + xx
                        if (seen[c] == i) continue; seen[c] = i   // 升ごとに省く（v0.126.0）
                        for (q in gb.start[c] until gb.start[c + 1]) {
                            val j = gb.idx[q]
                            val qx = fb.kp[j * 2] - p0[0]; val qy = fb.kp[j * 2 + 1] - p0[1]
                            val off = abs(qx * nx + qy * ny); if (off > WIDE_PX) continue
                            val along = if (len > 1e-6) (qx * lx + qy * ly) / len else 0.0
                            if (along < -WIDE_PX || along > len + WIDE_PX) continue
                            val dist = ScanMatch.dist2(da, i * 128, db, j * 128, second); tried++
                            if (off <= EPI_PX && along >= -EPI_PX && along <= len + EPI_PX) {
                                if (dist < best) { if (bi >= 0) second = min(second, best); best = dist; bi = j } else second = min(second, dist)
                            } else second = min(second, dist)
                        }
                    }
                }
            }
            if (bi >= 0 && best < RATIO * RATIO * second) out[i] = bi
        }
        tries.addAndGet(tried); return out
    }

    /** 比べた記述子の数（試験用） */
    val tries = java.util.concurrent.atomic.AtomicLong()
    private const val DEPTH_CELL = 80; private const val DEPTH_MIN = 6; private const val DEPTH_PAD = 1.35f; private const val TRI_Z = 1.1f; private const val DEPTH_PAD_ALL = 1.6f
    /**
     * v0.115.0：特徴点ごとの、視線の上で探す範囲（近, 遠）。これまでは全部の点を 0.08〜4 m で探していた。
     * 決まっている 3D の点（写真に写る位置と奥行き）を 80 画素の升に入れ、まわり 3×3 升の最小÷PAD〜最大×PAD。点が少ない所は、その写真全体の範囲（端の 2 % を除く）に余裕をつける
     */
    fun depths(f: List<ScanMatch.Features>, b: ScanBA.Result, each: Boolean): List<FloatArray> = f.indices.map { i -> val o = b.obs3d.getOrNull(i) ?: FloatArray(0); val kp = f[i].kp; val r = b.rot[i]; val p = b.pos[i]
        val m = o.size / 4; val mode = System.getProperty("s3d.depth") ?: "2"; if (mode == "0" || m < 30) return@map FloatArray(kp.size) { if (it % 2 == 0) 0.08f else 4f }
        val z = FloatArray(m) { q -> r[2] * (o[q * 4 + 1] - p[0]) + r[5] * (o[q * 4 + 2] - p[1]) + r[8] * (o[q * 4 + 3] - p[2]) }; val s = z.sortedArray(); val lo = max(0.08f, s[m / 50] / DEPTH_PAD_ALL); val hi = min(6f, s[m - 1 - m / 50] * DEPTH_PAD_ALL)
        val gw = f[i].width / DEPTH_CELL + 1; val gh = f[i].height / DEPTH_CELL + 1; val a = FloatArray(gw * gh) { 9f }; val e = FloatArray(gw * gh); val c = IntArray(gw * gh)
        fun cell(k: Int) = (kp[k * 2 + 1] / DEPTH_CELL).toInt().coerceIn(0, gh - 1) * gw + (kp[k * 2] / DEPTH_CELL).toInt().coerceIn(0, gw - 1)
        // 点の写る位置は投影で求める（特徴点の番号がない点もあるため）
        for (q in 0 until m) { val x = o[q * 4 + 1] - p[0]; val y = o[q * 4 + 2] - p[1]; val w = o[q * 4 + 3] - p[2]; val u = ((r[0] * x + r[3] * y + r[6] * w) / z[q] * b.fx + b.cx) / DEPTH_CELL; val v = ((r[1] * x + r[4] * y + r[7] * w) / z[q] * b.fy + b.cy) / DEPTH_CELL
            if (u < 0 || v < 0 || u >= gw || v >= gh) continue; val k = v.toInt() * gw + u.toInt(); a[k] = min(a[k], z[q]); e[k] = max(e[k], z[q]); c[k]++ }
        val out = FloatArray(kp.size)
        // v0.123.0：姿勢に使う強い点は、決まっている点の三角網で、入る三角形と隣の三角形の奥行きの範囲だけを探す（比べる回数 1/3〜）。網の外は写真全体の範囲
        if (!each && mode != "3") { val id = (0 until m).filter { z[it] > 0.05f }; val xy = FloatArray(id.size * 2); for ((h, q) in id.withIndex()) { val x = o[q * 4 + 1] - p[0]; val y = o[q * 4 + 2] - p[1]; val w = o[q * 4 + 3] - p[2]; xy[h * 2] = ((r[0] * x + r[3] * y + r[6] * w) / z[q] * b.fx + b.cx).toFloat(); xy[h * 2 + 1] = ((r[1] * x + r[4] * y + r[7] * w) / z[q] * b.fy + b.cy).toFloat() }
            val T = ScanTri(xy, f[i].width, f[i].height)
            for (k in 0 until kp.size / 2) { val t = T.find(kp[k * 2], kp[k * 2 + 1]); if (t < 0) { out[k * 2] = lo; out[k * 2 + 1] = hi; continue }; var x = 9f; var y = 0f
                for (e in -1..2) { val u = if (e < 0) t else T.nbr[t * 3 + e]; if (u >= 0) for (c2 in 0..2) { val v = z[id[T.tri[u * 3 + c2]]]; x = min(x, v); y = max(y, v) } }; out[k * 2] = max(0.08f, x / TRI_Z); out[k * 2 + 1] = y * TRI_Z }
            return@map out }
        for (k in 0 until kp.size / 2) { val g = cell(k); var n = 0; var x = 9f; var y = 0f; for (dy in -1..1) for (dx in -1..1) { val cx = g % gw + dx; val cy = g / gw + dy; if (cx < 0 || cy < 0 || cx >= gw || cy >= gh) continue; val j = cy * gw + cx; n += c[j]; x = min(x, a[j]); y = max(y, e[j]) }
            if ((each || mode == "1") && n >= DEPTH_MIN) { out[k * 2] = max(0.08f, x / DEPTH_PAD); out[k * 2 + 1] = y * DEPTH_PAD } else { out[k * 2] = lo; out[k * 2 + 1] = hi } }
        out }

    private fun matchAll(f: List<ScanMatch.Features>, pairs: List<kotlin.Pair<Int, Int>>, rot: List<FloatArray>, pos: List<FloatArray>, k: DoubleArray, z: List<FloatArray>,
                         threads: Int, progress: (Int, Int) -> Unit): List<ScanBA.Pair> {
        val grids = f.map { Grid(it) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(max(1, threads)); val done = java.util.concurrent.atomic.AtomicInteger(0)
        val futs = pairs.map { (a, b) -> pool.submit<ScanBA.Pair?> {
            val ab = guided(f[a], f[b], grids[b], rot[a], pos[a], rot[b], pos[b], k, z[a])
            val back = BooleanArray(f[b].count); for (j in ab) if (j >= 0) back[j] = true   // 逆向きは選ばれた点だけ（結果は同じ）
            val ba = guided(f[b], f[a], grids[a], rot[b], pos[b], rot[a], pos[a], k, z[b], back)
            val o = ArrayList<Int>(); for (i in ab.indices) { val j = ab[i]; if (j >= 0 && ba[j] == i) { o += i; o += j } }
            progress(done.incrementAndGet(), pairs.size)
            if (o.size >= 2 * MIN_MATCHES) ScanBA.Pair(a, b, o.toIntArray()) else null
        } }
        val res = futs.mapNotNull { it.get() }; pool.shutdown(); return res
    }

    class IntArrayList { var a = IntArray(4); var size = 0
        operator fun get(i: Int) = a[i]
        fun addUnique(v: Int) { for (i in 0 until size) if (a[i] == v) return; if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
    }

    private class State(val n: Int, init: ScanBA.Result, val threads: Int = 1) {
        val R = Array(n) { i -> DoubleArray(9) { init.rot[i][it].toDouble() } }        // カメラ→世界
        val C = Array(n) { i -> DoubleArray(3) { init.pos[i][it].toDouble() } }
        /** 動かさない写真（lm の間） */
        var frozen: Set<Int> = emptySet()
        val C0 = Array(n) { i -> DoubleArray(3) { init.pos[i][it].toDouble() } }
        val K = doubleArrayOf(init.fx, init.fy, init.cx, init.cy, init.k1, init.k2)
        // 観測（追跡ごとに連続）
        var obsImg = IntArray(0); var obsFeat = IntArray(0); var obsU = DoubleArray(0); var obsV = DoubleArray(0); var obsT = IntArray(0)
        var tStart = IntArray(0); var nP = 0; var P = DoubleArray(0)
        val nObs get() = obsImg.size
        // 板（ScanBoard）：板→世界の姿勢と、角の観測（写真・u・v・板の座標）
        var fixK = false   // 内部パラメータを動かさない（コマが少なく視点の幅が狭いとき、焦点距離・歪みと奥行きが入れ替わって狂う）
        var hasBoard = false; val Rb = DoubleArray(9); val tb = DoubleArray(3)
        var bImg = IntArray(0); var bU = DoubleArray(0); var bV = DoubleArray(0); var bX = DoubleArray(0)
        val nB get() = bImg.size

        fun setBoard(obs: List<ScanBoard.Obs?>): String? {
            val d = DoubleArray(3)
            val init = ScanBoard.initPose(obs, C.toList()) { i, u, v, o -> normRay(i, u, v, o) } ?: return "joint: board not enough corners\n"
            System.arraycopy(init, 0, Rb, 0, 9); System.arraycopy(init, 9, tb, 0, 3)
            val im = ArrayList<Int>(); val us = ArrayList<Double>(); val vs = ArrayList<Double>(); val xs = ArrayList<Double>()
            for (i in obs.indices) { val o = obs[i] ?: continue
                if (o.ids.size < ScanBoard.MIN_CORNERS) continue
                for (k in o.ids.indices) { ScanBoard.corner(o.ids[k], d); im += i; us += o.uv[k * 2].toDouble(); vs += o.uv[k * 2 + 1].toDouble(); xs += d[0]; xs += d[1]; xs += d[2] } }
            bImg = im.toIntArray(); bU = us.toDoubleArray(); bV = vs.toDoubleArray(); bX = xs.toDoubleArray(); hasBoard = bImg.isNotEmpty()
            return "joint: board imgs ${obs.count { it != null && it.ids.size >= ScanBoard.MIN_CORNERS }} corners ${bImg.size} init reproj med %.2f px\n".format(boardMedian())
        }

        private fun boardResidual(q: Int, Rm: Array<DoubleArray>, Cm: Array<DoubleArray>, Km: DoubleArray, Rbm: DoubleArray, tbm: DoubleArray, out: DoubleArray): Boolean {
            val x = bX[q * 3]; val y = bX[q * 3 + 1]; val z = bX[q * 3 + 2]
            val i = bImg[q]; val r = Rm[i]; val c = Cm[i]
            val X = Rbm[0] * x + Rbm[1] * y + Rbm[2] * z + tbm[0] - c[0]; val Y = Rbm[3] * x + Rbm[4] * y + Rbm[5] * z + tbm[1] - c[1]; val Z = Rbm[6] * x + Rbm[7] * y + Rbm[8] * z + tbm[2] - c[2]
            val px = r[0] * X + r[3] * Y + r[6] * Z; val py = r[1] * X + r[4] * Y + r[7] * Z; val pz = r[2] * X + r[5] * Y + r[8] * Z
            if (pz < 0.05) return false
            val xn = px / pz; val yn = py / pz; val r2 = xn * xn + yn * yn; val dd = 1 + Km[4] * r2 + Km[5] * r2 * r2
            out[0] = Km[0] * xn * dd + Km[2] - bU[q]; out[1] = Km[1] * yn * dd + Km[3] - bV[q]
            return true
        }
        fun boardMedian(): Double { val e = DoubleArray(2); val a = ArrayList<Double>()
            for (q in 0 until nB) if (boardResidual(q, R, C, K, Rb, tb, e)) a += sqrt(e[0] * e[0] + e[1] * e[1])
            a.sort(); return if (a.isEmpty()) 0.0 else a[a.size / 2] }
        fun removeBoardOutliers(thr: Double) {
            if (!hasBoard) return
            val e = DoubleArray(2); val keep = (0 until nB).filter { boardResidual(it, R, C, K, Rb, tb, e) && sqrt(e[0] * e[0] + e[1] * e[1]) < thr }
            bImg = IntArray(keep.size) { bImg[keep[it]] }; bU = DoubleArray(keep.size) { bU[keep[it]] }; bV = DoubleArray(keep.size) { bV[keep[it]] }
            bX = DoubleArray(keep.size * 3) { bX[keep[it / 3] * 3 + it % 3] }; hasBoard = bImg.isNotEmpty()
        }
        fun boardLog(): String? = if (!hasBoard) null else
            "joint: board corners ${nB} reproj med %.2f px weight %.1f square %.1f mm normal %.3f %.3f %.3f\n".format(boardMedian(), ScanBoard.weight, ScanBoard.squareM * 1000, Rb[2], Rb[5], Rb[8])
        /** 板の観測の Huber 込みの費用 */
        private fun boardCost(Rm: Array<DoubleArray>, Cm: Array<DoubleArray>, Km: DoubleArray, Rbm: DoubleArray, tbm: DoubleArray): Double {
            if (!hasBoard) return 0.0
            val e = DoubleArray(2); var s = 0.0
            for (q in 0 until nB) {
                if (!boardResidual(q, Rm, Cm, Km, Rbm, tbm, e)) { s += 4 * HUBER_PX * 50; continue }
                val r = sqrt(e[0] * e[0] + e[1] * e[1]); s += if (r < HUBER_PX) r * r else 2 * HUBER_PX * r - HUBER_PX * HUBER_PX
            }
            return s * ScanBoard.weight
        }

        fun setTracks(ti: List<IntArray>, tf: List<IntArray>, feats: List<ScanMatch.Features>) {
            val tot = ti.sumOf { it.size }
            obsImg = IntArray(tot); obsFeat = IntArray(tot); obsU = DoubleArray(tot); obsV = DoubleArray(tot); obsT = IntArray(tot)
            tStart = IntArray(ti.size + 1); var q = 0
            for (t in ti.indices) {
                tStart[t] = q
                for (j in ti[t].indices) { val im = ti[t][j]; val f = tf[t][j]; obsImg[q] = im; obsFeat[q] = f; obsU[q] = feats[im].kp[f * 2].toDouble(); obsV[q] = feats[im].kp[f * 2 + 1].toDouble(); obsT[q] = t; q++ }
            }
            tStart[ti.size] = q; nP = ti.size; P = DoubleArray(nP * 3)
        }

        private fun normRay(i: Int, u: Double, v: Double, out: DoubleArray) {
            val x = (u - K[2]) / K[0]; val y = (v - K[3]) / K[1]; var xu = x; var yu = y
            repeat(8) { val r2 = xu * xu + yu * yu; val d = 1 + K[4] * r2 + K[5] * r2 * r2; xu = x / d; yu = y / d }
            val r = R[i]; var dx = r[0] * xu + r[1] * yu + r[2]; var dy = r[3] * xu + r[4] * yu + r[5]; var dz = r[6] * xu + r[7] * yu + r[8]
            val l = sqrt(dx * dx + dy * dy + dz * dz); dx /= l; dy /= l; dz /= l; out[0] = dx; out[1] = dy; out[2] = dz
        }

        fun triangulate() {
            val d = DoubleArray(3)
            for (t in 0 until nP) {
                val A = DoubleArray(9); val b = DoubleArray(3)
                for (q in tStart[t] until tStart[t + 1]) {
                    val i = obsImg[q]; normRay(i, obsU[q], obsV[q], d)
                    for (r in 0..2) for (c in 0..2) { val m = (if (r == c) 1.0 else 0.0) - d[r] * d[c]; A[r * 3 + c] += m; b[r] += m * C[i][c] }
                }
                val x = ScanBA.solve(A.copyOf().also { for (r in 0..2) it[r * 3 + r] += 1e-12 }, b, 3) ?: continue
                for (r in 0..2) P[t * 3 + r] = x[r]
            }
        }

        /** 観測の残差（px）と点のカメラ座標の z。z が小さいものは NaN */
        private fun residual(q: Int, Rm: Array<DoubleArray>, Cm: Array<DoubleArray>, Pm: DoubleArray, Km: DoubleArray, out: DoubleArray): Boolean {
            val i = obsImg[q]; val t = obsT[q]; val r = Rm[i]; val c = Cm[i]
            val X = Pm[t * 3] - c[0]; val Y = Pm[t * 3 + 1] - c[1]; val Z = Pm[t * 3 + 2] - c[2]
            val px = r[0] * X + r[3] * Y + r[6] * Z; val py = r[1] * X + r[4] * Y + r[7] * Z; val pz = r[2] * X + r[5] * Y + r[8] * Z
            if (pz < 0.05) return false
            val xn = px / pz; val yn = py / pz; val r2 = xn * xn + yn * yn; val d = 1 + Km[4] * r2 + Km[5] * r2 * r2
            out[0] = Km[0] * xn * d + Km[2] - obsU[q]; out[1] = Km[1] * yn * d + Km[3] - obsV[q]
            return true
        }

        fun prefilter(thr: Double, minLen: Int = 2) {
            val e = DoubleArray(2); val keep = BooleanArray(nObs)
            for (q in 0 until nObs) keep[q] = residual(q, R, C, P, K, e) && sqrt(e[0] * e[0] + e[1] * e[1]) < thr
            compact(keep, minLen)
        }
        fun removeOutliers(thr: Double) = prefilter(thr)

        private fun compact(keep: BooleanArray, minLen: Int) {
            val ti = ArrayList<IntArray>(); val tf = ArrayList<IntArray>(); val np = ArrayList<Double>()
            for (t in 0 until nP) {
                val qs = (tStart[t] until tStart[t + 1]).filter { keep[it] }
                if (qs.size < minLen) continue
                ti += IntArray(qs.size) { obsImg[qs[it]] }; tf += IntArray(qs.size) { obsFeat[qs[it]] }
                for (r in 0..2) np += P[t * 3 + r]
                // u, v は特徴点の位置のまま
            }
            val u = HashMap<Long, Double>(); val v = HashMap<Long, Double>()
            for (q in 0 until nObs) { val key = obsImg[q].toLong() shl 32 or obsFeat[q].toLong(); u[key] = obsU[q]; v[key] = obsV[q] }
            val tot = ti.sumOf { it.size }
            val oi = IntArray(tot); val of = IntArray(tot); val ou = DoubleArray(tot); val ov = DoubleArray(tot); val ot = IntArray(tot); val ts = IntArray(ti.size + 1)
            var q = 0
            for (t in ti.indices) { ts[t] = q; for (j in ti[t].indices) { val key = ti[t][j].toLong() shl 32 or tf[t][j].toLong(); oi[q] = ti[t][j]; of[q] = tf[t][j]; ou[q] = u[key]!!; ov[q] = v[key]!!; ot[q] = t; q++ } }
            ts[ti.size] = q
            obsImg = oi; obsFeat = of; obsU = ou; obsV = ov; obsT = ot; tStart = ts; nP = ti.size; P = DoubleArray(nP * 3) { np[it] }
        }

        private fun cost(Rm: Array<DoubleArray>, Cm: Array<DoubleArray>, Pm: DoubleArray, Km: DoubleArray): Double {
            val e = DoubleArray(2); var s = 0.0; var bad = 0
            for (q in 0 until nObs) {
                if (!residual(q, Rm, Cm, Pm, Km, e)) { bad++; s += 4 * HUBER_PX * 50; continue }
                val r = sqrt(e[0] * e[0] + e[1] * e[1])
                s += if (r < HUBER_PX) r * r else 2 * HUBER_PX * r - HUBER_PX * HUBER_PX
            }
            for (i in 0 until n) for (a in 0..2) { val d = Cm[i][a] - C0[i][a]; s += d * d / (PRIOR_M * PRIOR_M) }
            return s
        }

        fun lm(iters: Int, stop: Double): Int {
            var lam = 1e-3; var c0 = cost(R, C, P, K) + boardCost(R, C, K, Rb, tb); var used = 0
            val NB = if (hasBoard) 6 else 0
            val NN = 6 * n + 6 + NB
            for (it in 0 until iters) {
                used = it + 1
                // ブロックを積む
                val U = DoubleArray(n * 36); val gc = DoubleArray(n * 6)
                val Vb = DoubleArray(nP * 9); val gp = DoubleArray(nP * 3)
                val Wq = DoubleArray(nObs * 18)            // 観測ごとの W（6×3）
                val Ukk = DoubleArray(36); val gk = DoubleArray(6); val Uck = DoubleArray(n * 36); val Wkp = DoubleArray(nP * 18)
                val e = DoubleArray(2)
                val Jc = DoubleArray(12); val Jx = DoubleArray(6); val Jk = DoubleArray(12)
                for (q in 0 until nObs) {
                    val i = obsImg[q]; val t = obsT[q]; val r = R[i]; val c = C[i]
                    val X = P[t * 3] - c[0]; val Y = P[t * 3 + 1] - c[1]; val Z = P[t * 3 + 2] - c[2]
                    val px = r[0] * X + r[3] * Y + r[6] * Z; val py = r[1] * X + r[4] * Y + r[7] * Z; val pz = r[2] * X + r[5] * Y + r[8] * Z
                    if (pz < 0.05) continue
                    val xn = px / pz; val yn = py / pz; val r2 = xn * xn + yn * yn; val d = 1 + K[4] * r2 + K[5] * r2 * r2
                    e[0] = K[0] * xn * d + K[2] - obsU[q]; e[1] = K[1] * yn * d + K[3] - obsV[q]
                    val en = sqrt(e[0] * e[0] + e[1] * e[1]); val w = if (en < HUBER_PX) 1.0 else HUBER_PX / en; val sw = sqrt(w)
                    val dd = 2 * K[4] + 4 * K[5] * r2
                    val n00 = K[0] * (d + xn * dd * xn); val n01 = K[0] * xn * dd * yn; val n10 = K[1] * yn * dd * xn; val n11 = K[1] * (d + yn * dd * yn)
                    // d(xn,yn)/d(pc)
                    val iz = 1 / pz
                    val p00 = iz; val p02 = -px * iz * iz; val p11 = iz; val p12 = -py * iz * iz
                    // J_uvp (2x3)
                    val a00 = n00 * p00; val a01 = n01 * p11; val a02 = n00 * p02 + n01 * p12
                    val a10 = n10 * p00; val a11 = n11 * p11; val a12 = n10 * p02 + n11 * p12
                    // JX = J_uvp R^T  (R^T rows are R columns): (R^T)[k][m] = r[m*3+k]
                    for (m in 0..2) {
                        Jx[m] = (a00 * r[m * 3] + a01 * r[m * 3 + 1] + a02 * r[m * 3 + 2]) * sw
                        Jx[3 + m] = (a10 * r[m * 3] + a11 * r[m * 3 + 1] + a12 * r[m * 3 + 2]) * sw
                    }
                    // Jw = J_uvp [pc]x ; [pc]x = [[0,-z,y],[z,0,-x],[-y,x,0]]
                    Jc[0] = (a01 * pz - a02 * py) * sw; Jc[1] = (-a00 * pz + a02 * px) * sw; Jc[2] = (a00 * py - a01 * px) * sw
                    Jc[6] = (a11 * pz - a12 * py) * sw; Jc[7] = (-a10 * pz + a12 * px) * sw; Jc[8] = (a10 * py - a11 * px) * sw
                    for (m in 0..2) { Jc[3 + m] = -Jx[m]; Jc[9 + m] = -Jx[3 + m] }
                    Jk[0] = xn * d * sw; Jk[1] = 0.0; Jk[2] = sw; Jk[3] = 0.0; Jk[4] = K[0] * xn * r2 * sw; Jk[5] = K[0] * xn * r2 * r2 * sw
                    Jk[6] = 0.0; Jk[7] = yn * d * sw; Jk[8] = 0.0; Jk[9] = sw; Jk[10] = K[1] * yn * r2 * sw; Jk[11] = K[1] * yn * r2 * r2 * sw
                    val r0 = e[0] * sw; val r1 = e[1] * sw
                    for (a in 0 until 6) {
                        gc[i * 6 + a] += Jc[a] * r0 + Jc[6 + a] * r1
                        gk[a] += Jk[a] * r0 + Jk[6 + a] * r1
                        for (b in 0 until 6) {
                            U[i * 36 + a * 6 + b] += Jc[a] * Jc[b] + Jc[6 + a] * Jc[6 + b]
                            Ukk[a * 6 + b] += Jk[a] * Jk[b] + Jk[6 + a] * Jk[6 + b]
                            Uck[i * 36 + a * 6 + b] += Jc[a] * Jk[b] + Jc[6 + a] * Jk[6 + b]
                        }
                        for (b in 0 until 3) {
                            Wq[q * 18 + a * 3 + b] = Jc[a] * Jx[b] + Jc[6 + a] * Jx[3 + b]
                            Wkp[t * 18 + a * 3 + b] += Jk[a] * Jx[b] + Jk[6 + a] * Jx[3 + b]
                        }
                    }
                    for (a in 0 until 3) {
                        gp[t * 3 + a] += Jx[a] * r0 + Jx[3 + a] * r1
                        for (b in 0 until 3) Vb[t * 9 + a * 3 + b] += Jx[a] * Jx[b] + Jx[3 + a] * Jx[3 + b]
                    }
                }
                // 板の角：カメラ 6・内部 6・板 6（点は既知なので Schur に入らない）
                val Ucb = DoubleArray(n * 36); val Ukb = DoubleArray(36); val Ubb = DoubleArray(36); val gb = DoubleArray(6)
                if (hasBoard) {
                    val Jb = DoubleArray(12); val xb = DoubleArray(3)
                    for (q in 0 until nB) {
                        val i = bImg[q]; val r = R[i]; val c = C[i]
                        xb[0] = bX[q * 3]; xb[1] = bX[q * 3 + 1]; xb[2] = bX[q * 3 + 2]
                        val X = Rb[0] * xb[0] + Rb[1] * xb[1] + Rb[2] * xb[2] + tb[0] - c[0]; val Y = Rb[3] * xb[0] + Rb[4] * xb[1] + Rb[5] * xb[2] + tb[1] - c[1]; val Z = Rb[6] * xb[0] + Rb[7] * xb[1] + Rb[8] * xb[2] + tb[2] - c[2]
                        val px = r[0] * X + r[3] * Y + r[6] * Z; val py = r[1] * X + r[4] * Y + r[7] * Z; val pz = r[2] * X + r[5] * Y + r[8] * Z
                        if (pz < 0.05) continue
                        val xn = px / pz; val yn = py / pz; val r2 = xn * xn + yn * yn; val d = 1 + K[4] * r2 + K[5] * r2 * r2
                        e[0] = K[0] * xn * d + K[2] - bU[q]; e[1] = K[1] * yn * d + K[3] - bV[q]
                        val en = sqrt(e[0] * e[0] + e[1] * e[1]); val w = (if (en < HUBER_PX) 1.0 else HUBER_PX / en) * ScanBoard.weight; val sw = sqrt(w)
                        val dd = 2 * K[4] + 4 * K[5] * r2
                        val n00 = K[0] * (d + xn * dd * xn); val n01 = K[0] * xn * dd * yn; val n10 = K[1] * yn * dd * xn; val n11 = K[1] * (d + yn * dd * yn)
                        val iz = 1 / pz
                        val p00 = iz; val p02 = -px * iz * iz; val p11 = iz; val p12 = -py * iz * iz
                        val a00 = n00 * p00; val a01 = n01 * p11; val a02 = n00 * p02 + n01 * p12
                        val a10 = n10 * p00; val a11 = n11 * p11; val a12 = n10 * p02 + n11 * p12
                        for (m in 0..2) {
                            Jx[m] = (a00 * r[m * 3] + a01 * r[m * 3 + 1] + a02 * r[m * 3 + 2]) * sw
                            Jx[3 + m] = (a10 * r[m * 3] + a11 * r[m * 3 + 1] + a12 * r[m * 3 + 2]) * sw
                        }
                        Jc[0] = (a01 * pz - a02 * py) * sw; Jc[1] = (-a00 * pz + a02 * px) * sw; Jc[2] = (a00 * py - a01 * px) * sw
                        Jc[6] = (a11 * pz - a12 * py) * sw; Jc[7] = (-a10 * pz + a12 * px) * sw; Jc[8] = (a10 * py - a11 * px) * sw
                        for (m in 0..2) { Jc[3 + m] = -Jx[m]; Jc[9 + m] = -Jx[3 + m] }
                        Jk[0] = xn * d * sw; Jk[1] = 0.0; Jk[2] = sw; Jk[3] = 0.0; Jk[4] = K[0] * xn * r2 * sw; Jk[5] = K[0] * xn * r2 * r2 * sw
                        Jk[6] = 0.0; Jk[7] = yn * d * sw; Jk[8] = 0.0; Jk[9] = sw; Jk[10] = K[1] * yn * r2 * sw; Jk[11] = K[1] * yn * r2 * r2 * sw
                        // 板：P = Rb x + tb、Rb ← Rb exp([ω])：dP/dω = −Rb [x]×、dP/dtb = I
                        val Mx = doubleArrayOf(0.0, -xb[2], xb[1], xb[2], 0.0, -xb[0], -xb[1], xb[0], 0.0)
                        val RM = DoubleArray(9) { val rr = it / 3; val cc = it % 3; -(Rb[rr * 3] * Mx[cc] + Rb[rr * 3 + 1] * Mx[3 + cc] + Rb[rr * 3 + 2] * Mx[6 + cc]) }
                        for (row in 0..1) for (m in 0..2) {
                            Jb[row * 6 + m] = Jx[row * 3] * RM[m] + Jx[row * 3 + 1] * RM[3 + m] + Jx[row * 3 + 2] * RM[6 + m]
                            Jb[row * 6 + 3 + m] = Jx[row * 3 + m]
                        }
                        val r0 = e[0] * sw; val r1 = e[1] * sw
                        for (a in 0 until 6) {
                            gc[i * 6 + a] += Jc[a] * r0 + Jc[6 + a] * r1
                            gk[a] += Jk[a] * r0 + Jk[6 + a] * r1
                            gb[a] += Jb[a] * r0 + Jb[6 + a] * r1
                            for (b in 0 until 6) {
                                U[i * 36 + a * 6 + b] += Jc[a] * Jc[b] + Jc[6 + a] * Jc[6 + b]
                                Ukk[a * 6 + b] += Jk[a] * Jk[b] + Jk[6 + a] * Jk[6 + b]
                                Uck[i * 36 + a * 6 + b] += Jc[a] * Jk[b] + Jc[6 + a] * Jk[6 + b]
                                Ucb[i * 36 + a * 6 + b] += Jc[a] * Jb[b] + Jc[6 + a] * Jb[6 + b]
                                Ukb[a * 6 + b] += Jk[a] * Jb[b] + Jk[6 + a] * Jb[6 + b]
                                Ubb[a * 6 + b] += Jb[a] * Jb[b] + Jb[6 + a] * Jb[6 + b]
                            }
                        }
                    }
                }
                // 事前分布（カメラの位置）
                for (i in 0 until n) for (a in 0..2) { val ip = 1 / (PRIOR_M * PRIOR_M); U[i * 36 + (3 + a) * 6 + 3 + a] += ip; gc[i * 6 + 3 + a] += (C[i][a] - C0[i][a]) * ip }
                for (i in frozen) for (a in 0..5) U[i * 36 + a * 7] += 1e15
                // 減衰と V の逆
                val Vinv = DoubleArray(nP * 9)
                for (t in 0 until nP) {
                    val m = DoubleArray(9) { Vb[t * 9 + it] }
                    for (a in 0..2) m[a * 3 + a] = m[a * 3 + a] * (1 + lam) + 1e-9
                    inv3(m)?.let { System.arraycopy(it, 0, Vinv, t * 9, 9) }
                }
                val S = DoubleArray(NN * NN); val g = DoubleArray(NN)
                for (i in 0 until n) for (a in 0 until 6) {
                    g[i * 6 + a] = gc[i * 6 + a]
                    for (b in 0 until 6) S[(i * 6 + a) * NN + i * 6 + b] = U[i * 36 + a * 6 + b] * (if (a == b) 1 + lam else 1.0)
                    for (b in 0 until 6) { S[(i * 6 + a) * NN + 6 * n + b] = Uck[i * 36 + a * 6 + b]; S[(6 * n + b) * NN + i * 6 + a] = Uck[i * 36 + a * 6 + b] }
                }
                for (a in 0 until 6) { g[6 * n + a] = gk[a]; for (b in 0 until 6) S[(6 * n + a) * NN + 6 * n + b] = Ukk[a * 6 + b] * (if (a == b) 1 + lam else 1.0) + (if (a == b) (if (fixK) 1e15 else 1e-6) else 0.0) }
                if (hasBoard) { val B0 = 6 * n + 6
                    for (a in 0 until 6) { g[B0 + a] = gb[a]
                        for (b in 0 until 6) {
                            S[(B0 + a) * NN + B0 + b] = Ubb[a * 6 + b] * (if (a == b) 1 + lam else 1.0)
                            S[(6 * n + a) * NN + B0 + b] = Ukb[a * 6 + b]; S[(B0 + b) * NN + 6 * n + a] = Ukb[a * 6 + b]
                        }
                        for (i in 0 until n) for (b in 0 until 6) { val v = Ucb[i * 36 + b * 6 + a]; S[(i * 6 + b) * NN + B0 + a] = v; S[(B0 + a) * NN + i * 6 + b] = v }
                    } }
                // Schur：S -= W V^-1 W^T（同じ点の観測の組）、g -= W V^-1 gp
                // v0.114.0：点ごとに独立なので、点を threads 組に分けて並列に足す。S は対称なので上三角（ib ≥ ia）だけ計算して写す
                fun schur(t0: Int, t1: Int, S: DoubleArray, g: DoubleArray) { val WV = DoubleArray(18); val KV = DoubleArray(18); val vi = Vinv
                    for (t in t0 until t1) { val o = t * 9
                        for (a in 0 until 6) for (b in 0 until 3) { var s = 0.0; for (c in 0 until 3) s += Wkp[t * 18 + a * 3 + c] * vi[o + c * 3 + b]; KV[a * 3 + b] = s }
                        for (a in 0 until 6) { var s = 0.0; for (b in 0 until 3) s += KV[a * 3 + b] * gp[t * 3 + b]; g[6 * n + a] -= s
                            for (b in 0 until 6) { var s2 = 0.0; for (c in 0 until 3) s2 += KV[a * 3 + c] * Wkp[t * 18 + b * 3 + c]; S[(6 * n + a) * NN + 6 * n + b] -= s2 } }
                        for (qa in tStart[t] until tStart[t + 1]) { val ia = obsImg[qa]
                            for (a in 0 until 6) for (b in 0 until 3) { var s = 0.0; for (c in 0 until 3) s += Wq[qa * 18 + a * 3 + c] * vi[o + c * 3 + b]; WV[a * 3 + b] = s }
                            for (a in 0 until 6) { var s = 0.0; for (b in 0 until 3) s += WV[a * 3 + b] * gp[t * 3 + b]; g[ia * 6 + a] -= s }
                            for (a in 0 until 6) for (b in 0 until 6) { var s = 0.0; for (c in 0 until 3) s += WV[a * 3 + c] * Wkp[t * 18 + b * 3 + c]; S[(ia * 6 + a) * NN + 6 * n + b] -= s }
                            for (qb in tStart[t] until tStart[t + 1]) { val ib = obsImg[qb]; if (ib < ia) continue; val w = qb * 18
                                for (a in 0 until 6) { val w0 = WV[a * 3]; val w1 = WV[a * 3 + 1]; val w2 = WV[a * 3 + 2]; val r = (ia * 6 + a) * NN + ib * 6
                                    for (b in 0 until 6) S[r + b] -= w0 * Wq[w + b * 3] + w1 * Wq[w + b * 3 + 1] + w2 * Wq[w + b * 3 + 2] } } } } }
                val nt = min(max(1, threads), 6)
                if (nt == 1) schur(0, nP, S, g) else java.util.stream.IntStream.range(0, nt).parallel().mapToObj { k -> val s1 = DoubleArray(NN * NN); val g1 = DoubleArray(NN); schur((nP.toLong() * k / nt).toInt(), (nP.toLong() * (k + 1) / nt).toInt(), s1, g1); s1 to g1 }
                    .collect(java.util.stream.Collectors.toList()).forEach { (s1, g1) -> for (q in S.indices) S[q] += s1[q]; for (q in g.indices) g[q] += g1[q] }
                for (r in 0 until 6 * n) for (c in 6 * (r / 6 + 1) until 6 * n + 6) S[c * NN + r] = S[r * NN + c]
                for (a in 0 until NN) S[a * NN + a] += 1e-3
                val dx = cholSolve(S, g, NN)
                if (dx == null) { lam *= 10; continue }
                for (a in dx.indices) dx[a] = -dx[a]
                // 点の戻し代入：dp = -V^-1 (gp + W^T dc + Wkp^T dk)
                val dP = DoubleArray(nP * 3)
                val rhs = DoubleArray(nP * 3) { gp[it] }
                for (q in 0 until nObs) { val i = obsImg[q]; val t = obsT[q]; for (b in 0 until 3) { var s = 0.0; for (a in 0 until 6) s += Wq[q * 18 + a * 3 + b] * dx[i * 6 + a]; rhs[t * 3 + b] += s } }
                for (t in 0 until nP) for (b in 0 until 3) { var s = 0.0; for (a in 0 until 6) s += Wkp[t * 18 + a * 3 + b] * dx[6 * n + a]; rhs[t * 3 + b] += s }
                for (t in 0 until nP) for (a in 0 until 3) { var s = 0.0; for (b in 0 until 3) s += Vinv[t * 9 + a * 3 + b] * rhs[t * 3 + b]; dP[t * 3 + a] = -s }
                val R2 = Array(n) { i -> ScanBA.mul3(R[i], ScanBA.rodrigues(dx[i * 6], dx[i * 6 + 1], dx[i * 6 + 2])) }
                val C2 = Array(n) { i -> DoubleArray(3) { C[i][it] + dx[i * 6 + 3 + it] } }
                val P2 = DoubleArray(nP * 3) { P[it] + dP[it] }
                val K2 = DoubleArray(6) { K[it] + dx[6 * n + it] }
                val Rb2 = if (hasBoard) ScanBA.mul3(Rb, ScanBA.rodrigues(dx[6 * n + 6], dx[6 * n + 7], dx[6 * n + 8])) else Rb
                val tb2 = if (hasBoard) DoubleArray(3) { tb[it] + dx[6 * n + 9 + it] } else tb
                val c1 = cost(R2, C2, P2, K2) + boardCost(R2, C2, K2, Rb2, tb2)
                if (c1 < c0) {
                    if (hasBoard) { System.arraycopy(Rb2, 0, Rb, 0, 9); System.arraycopy(tb2, 0, tb, 0, 3) }
                    for (i in 0 until n) { R[i] = R2[i]; C[i] = C2[i] }
                    System.arraycopy(P2, 0, P, 0, P.size); System.arraycopy(K2, 0, K, 0, 6)
                    val rel = (c0 - c1) / c0; c0 = c1; lam = max(lam / 3, 1e-7)
                    if (rel < stop) break
                } else lam *= 5
                if (lam > 1e8) break
            }
            return used
        }

        fun reprojMedian(): Double {
            val e = DoubleArray(2); val a = ArrayList<Double>()
            for (q in 0 until nObs) if (residual(q, R, C, P, K, e)) a += sqrt(e[0] * e[0] + e[1] * e[1])
            a.sort(); return if (a.isEmpty()) 0.0 else a[a.size / 2]
        }
        fun moveMed(): Double { val m = (0 until n).map { i -> sqrt((0..2).sumOf { (C[i][it] - C0[i][it]).let { d -> d * d } }) }.sorted(); return m[m.size / 2] }
        fun moveMax(): Double = (0 until n).maxOf { i -> sqrt((0..2).sumOf { (C[i][it] - C0[i][it]).let { d -> d * d } }) }

        fun result(log: String, rep: Double): ScanBA.Result {
            val rot = (0 until n).map { i -> FloatArray(9) { R[i][it].toFloat() } }
            val pos = (0 until n).map { i -> FloatArray(3) { C[i][it].toFloat() } }
            val xyz = FloatArray(nP * 3) { P[it].toFloat() }
            val per = Array(n) { ArrayList<Float>() }
            for (q in 0 until nObs) { val i = obsImg[q]; val t = obsT[q]; per[i] += obsFeat[q].toFloat(); for (c in 0..2) per[i] += P[t * 3 + c].toFloat() }
            return ScanBA.Result(rot, pos, K[0], K[1], K[2], K[3], K[4], K[5], rep, nP, log, xyz, per.map { it.toFloatArray() }, FloatArray(nP) { sigma(it) })
        }

        /** 点 t の予測誤差 [m]（[ScanGrade]） */
        private fun sigma(t: Int): Float { val A = DoubleArray(9); val d = DoubleArray(3); val e = DoubleArray(2); var s = 0.0
            for (q in tStart[t] until tStart[t + 1]) { val i = obsImg[q]; for (r in 0..2) d[r] = P[t * 3 + r] - C[i][r]; val z2 = d.sumOf { it * it }
                for (r in 0..2) for (c in 0..2) A[r * 3 + c] += ((if (r == c) 1.0 else 0.0) - d[r] * d[c] / z2) / z2
                if (residual(q, R, C, P, K, e)) s += e[0] * e[0] + e[1] * e[1] }
            return (ScanGrade.spread(A, K[0]) * max(ScanGrade.PX_MIN, sqrt(s / max(1, 2 * (tStart[t + 1] - tStart[t]) - 3)))).toFloat() }
    }

    fun inv3(m: DoubleArray): DoubleArray? {
        val a = m[0]; val b = m[1]; val c = m[2]; val d = m[3]; val e = m[4]; val f = m[5]; val g = m[6]; val h = m[7]; val i = m[8]
        val A = e * i - f * h; val B = -(d * i - f * g); val C = d * h - e * g
        val det = a * A + b * B + c * C
        if (abs(det) < 1e-30) return null
        val id = 1 / det
        return doubleArrayOf(A * id, -(b * i - c * h) * id, (b * f - c * e) * id, B * id, (a * i - c * g) * id, -(a * f - c * d) * id, C * id, -(a * h - b * g) * id, (a * e - b * d) * id)
    }

    /** 対称正定値の連立方程式（コレスキー）。失敗なら null */
    fun cholSolve(S: DoubleArray, b: DoubleArray, n: Int): DoubleArray? {
        val L = S.copyOf()
        for (j in 0 until n) {
            var s = L[j * n + j]
            for (k in 0 until j) s -= L[j * n + k] * L[j * n + k]
            if (s <= 1e-300) return null
            val d = sqrt(s); L[j * n + j] = d
            for (i in j + 1 until n) { var t = L[i * n + j]; for (k in 0 until j) t -= L[i * n + k] * L[j * n + k]; L[i * n + j] = t / d }
        }
        val y = DoubleArray(n)
        for (i in 0 until n) { var t = b[i]; for (k in 0 until i) t -= L[i * n + k] * y[k]; y[i] = t / L[i * n + i] }
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) { var t = y[i]; for (k in i + 1 until n) t -= L[k * n + i] * x[k]; x[i] = t / L[i * n + i] }
        return x
    }
}
