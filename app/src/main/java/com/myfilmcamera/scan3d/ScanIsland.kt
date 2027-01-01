package com.myfilmcamera.scan3d

import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.131.0：三角点網から離れた写真（島）を、確かな点に合わせ直す。
 *
 * リンゴの記録では、机すれすれの低い写真 12 枚（90 枚中）が他の写真とほとんど点を共有せず、うち 7 枚は物の所で 2〜6 mm ずれていた（輪郭で測って平均 3.6 → 1.2 mm）
 * （島の中では合っているので、残差には出ない）。上位（本体の点）を動かさず、島をひとまとまりの剛体として、弱い点も含む本体の点に合わせる。
 * 偶然の一致（対応を近くの点と取り替えた数）の CHANCE 倍以上が合い、合った点を半分ずつで解いた差が小さいときだけ採る。島が無ければ何もしない
 */
object ScanIsland {
    const val LINK = 30          // 共有する点がこれ以上ある写真どうしを、つながっているとみなす
    const val RAD = 80.0         // 探す範囲（作業の幅の px）
    const val TH = 2.5; const val SOURCES = 25; const val TRIES = 2000; const val CHANCE = 3; const val MIN_FIT = 15
    const val MAX_SPLIT_M = 0.002
    private const val RATIO2 = 0.64f; private const val MAX_D2 = 0.5f
    private const val ROT_SD = 0.035; private const val MOVE_SD = 0.05; private const val PRIOR_W = 0.25

    private fun key(a: FloatArray, j: Int) = Triple(a[j].toRawBits(), a[j + 1].toRawBits(), a[j + 2].toRawBits())

    /** 点を LINK 個以上共有する写真のまとまり。大きい順 */
    fun groups(obs3d: List<FloatArray>): List<List<Int>> {
        val n = obs3d.size; val seen = HashMap<Triple<Int, Int, Int>, ArrayList<Int>>()
        for (i in 0 until n) for (j in 0 until obs3d[i].size / 4) seen.getOrPut(key(obs3d[i], j * 4 + 1)) { ArrayList(4) }.add(i)
        val w = IntArray(n * n); for (v in seen.values) for (a in v) for (b in v) if (a < b) w[a * n + b]++
        val p = IntArray(n) { it }; fun root(x: Int): Int { var r = x; while (p[r] != r) r = p[r]; return r }
        for (a in 0 until n) for (b in a + 1 until n) if (w[a * n + b] >= LINK) p[root(b)] = root(a)
        return (0 until n).groupBy { root(it) }.values.sortedByDescending { it.size }
    }

    /** 本体の点と島の写真の対応（島の写真 g、世界の点 x、歪みを除いた画素 uv、その写真の特徴点の番号 j） */
    class Tie(val g: Int, val x: DoubleArray, val uv: DoubleArray, val j: Int = -1)
    class Cam(val r: DoubleArray, val p: DoubleArray)

    /** q＝回転ベクトル 3・移動 3。島の写真を中心 c のまわりに動かす */
    fun moved(q: DoubleArray, a: Cam, c: DoubleArray): Cam { val e = rot(q); val d = DoubleArray(3) { a.p[it] - c[it] }
        return Cam(DoubleArray(9) { k -> (0..2).sumOf { e[k / 3 * 3 + it] * a.r[it * 3 + k % 3] } }, DoubleArray(3) { k -> (0..2).sumOf { e[k * 3 + it] * d[it] } + c[k] + q[3 + k] }) }
    private fun rot(q: DoubleArray): DoubleArray { val t = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2]); if (t < 1e-12) return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val x = q[0] / t; val y = q[1] / t; val z = q[2] / t; val s = sin(t); val c = cos(t); val v = 1 - c
        return doubleArrayOf(c + x * x * v, x * y * v - z * s, x * z * v + y * s, y * x * v + z * s, c + y * y * v, y * z * v - x * s, z * x * v - y * s, z * y * v + x * s, c + z * z * v) }

    private fun project(a: Cam, k: DoubleArray, x: DoubleArray, o: DoubleArray) { val dx = x[0] - a.p[0]; val dy = x[1] - a.p[1]; val dz = x[2] - a.p[2]; val r = a.r
        val z = max(1e-3, r[2] * dx + r[5] * dy + r[8] * dz); o[0] = k[0] * (r[0] * dx + r[3] * dy + r[6] * dz) / z + k[2]; o[1] = k[1] * (r[1] * dx + r[4] * dy + r[7] * dz) / z + k[3]; o[2] = z }
    private fun err(t: Tie, cs: List<Cam>, k: DoubleArray, o: DoubleArray): Double { project(cs[t.g], k, t.x, o); o[0] -= t.uv[0]; o[1] -= t.uv[1]; return sqrt(o[0] * o[0] + o[1] * o[1]) }

    /** ガウス・ニュートン法。soft なら外れの重みを下げる。弱い事前分布で、少ない点で大きく飛ぶのを防ぐ */
    private fun solve(q0: DoubleArray, ts: List<Tie>, cs: List<Cam>, k: DoubleArray, c: DoubleArray, iters: Int, soft: Boolean): DoubleArray? {
        var q = q0; val e = DoubleArray(3); val f = DoubleArray(3); val jac = DoubleArray(12); val h = 1e-5
        repeat(iters) { val a = DoubleArray(36); val b = DoubleArray(6); val now = cs.map { moved(q, it, c) }; val step = List(6) { m -> val p = q.copyOf(); p[m] += h; cs.map { moved(p, it, c) } }
            for (t in ts) { val d = err(t, now, k, e); for (m in 0..5) { err(t, step[m], k, f); jac[m] = (f[0] - e[0]) / h; jac[6 + m] = (f[1] - e[1]) / h }
                val w = if (soft) 1 / (1 + d * d / (TH * TH)).let { it * it } else 1.0
                for (m in 0..5) { b[m] -= w * (jac[m] * e[0] + jac[6 + m] * e[1]); for (n in 0..5) a[m * 6 + n] += w * (jac[m] * jac[n] + jac[6 + m] * jac[6 + n]) } }
            for (m in 0..5) { val s = if (m < 3) ROT_SD else MOVE_SD; a[m * 7] += PRIOR_W / (s * s); b[m] -= PRIOR_W / (s * s) * q[m] }
            val dq = ScanBA.solve(a, b, 6) ?: return null; q = DoubleArray(6) { q[it] + dq[it] } }
        return if (q.all { it.isFinite() }) q else null
    }
    fun count(q: DoubleArray, ts: List<Tie>, cs: List<Cam>, k: DoubleArray, c: DoubleArray): Int { val m = cs.map { moved(q, it, c) }; val o = DoubleArray(3); return ts.count { err(it, m, k, o) < TH } }

    /** 4 点ずつの無作為抽出 → 全部の点で詰める */
    fun fit(ts: List<Tie>, cs: List<Cam>, k: DoubleArray, c: DoubleArray, tries: Int, rnd: Random): DoubleArray? {
        if (ts.size < 6) return null; var best: DoubleArray? = null; var bs = -1.0; val o = DoubleArray(3)
        repeat(tries) { val s = HashSet<Int>(); while (s.size < 4) s += rnd.nextInt(ts.size)
            val q = solve(DoubleArray(6), s.map { ts[it] }, cs, k, c, 3, false) ?: return@repeat; val m = cs.map { moved(q, it, c) }; val v = ts.sumOf { TH - min(TH, err(it, m, k, o)) }; if (v > bs) { bs = v; best = q } }
        return best?.let { solve(it, ts, cs, k, c, 8, true) }
    }

    /** 偶然の一致の数：点を、写る位置の近い別の点と取り替えて同じ計算をする（いちばん多い回） */
    private fun chance(ts: List<Tie>, cs: List<Cam>, k: DoubleArray, c: DoubleArray, rnd: Random): Int { val at = ts.map { t -> DoubleArray(3).also { project(cs[t.g], k, t.x, it) } }
        val near = ts.indices.map { i -> ts.indices.filter { it != i && ts[it].g == ts[i].g }.sortedBy { j -> (at[i][0] - at[j][0]).let { it * it } + (at[i][1] - at[j][1]).let { it * it } }.take(12) }
        return (0 until 3).maxOf { val s = ts.indices.mapNotNull { i -> if (near[i].isEmpty()) null else Tie(ts[i].g, ts[near[i][rnd.nextInt(near[i].size)]].x, ts[i].uv) }; fit(s, cs, k, c, TRIES / 3, rnd)?.let { count(it, s, cs, k, c) } ?: 0 } }

    /** 点と写真の対応を探す（weak＝弱い点の 3D、weakToo＝写真の側の弱い特徴点も使う） */
    private class Look(val feats: List<ScanMatch.Features>, val ba: ScanBA.Result, val weak: ScanBA.Result?, weakToo: Boolean) { val k = doubleArrayOf(ba.fx, ba.fy, ba.cx, ba.cy)
        private fun und(f: ScanMatch.Features?) = if (f == null) FloatArray(0) else ScanJointBA.undistort(f.kp, ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2)
        val ux = feats.map { und(it) + (if (weakToo) und(it.weak) else FloatArray(0)) }; val cam = feats.indices.map { i -> Cam(DoubleArray(9) { ba.rot[i][it].toDouble() }, DoubleArray(3) { ba.pos[i][it].toDouble() }) }
        private fun des(i: Int, j: Int): Pair<FloatArray, Int> = feats[i].let { f -> if (j < f.count) f.des to j * 128 else f.weak!!.des to (j - f.count) * 128 }
        private fun d2(a: Pair<FloatArray, Int>, b: Pair<FloatArray, Int>, lim: Float): Float { var s = 0f; var i = 0; while (i < 128) { for (q in i until i + 8) { val d = a.first[a.second + q] - b.first[b.second + q]; s += d * d }; if (s >= lim) return s; i += 8 }; return s }
        /** 写真 i の対応：向きの近い写真（from のうち）が使った点を、今の位置から RAD の範囲で探す。両方向で一番・比率の検査。once＝もう探した点は飛ばす（速い） */
        fun ties(i: Int, g: Int, from: List<Int>, once: Boolean = false): List<Tie> { val best = HashMap<Int, Pair<Float, DoubleArray>>(); val o = DoubleArray(3); val u = ux[i]; val cw = RAD.toInt(); val cells = HashMap<Int, ArrayList<Int>>(); val seen = HashSet<Triple<Int, Int, Int>>(); fun cell(v: Double) = Math.floorDiv(v.toInt(), cw) + 8
            for (j in 0 until u.size / 2) cells.getOrPut(cell(u[j * 2 + 1].toDouble()) * 4096 + cell(u[j * 2].toDouble())) { ArrayList() }.add(j)
            for (s in from.sortedByDescending { s -> (0..2).sumOf { cam[i].r[it * 3 + 2] * cam[s].r[it * 3 + 2] } }.take(SOURCES)) {
                val id = ArrayList<Int>(); val xs = ArrayList<DoubleArray>(); fun add(ob: FloatArray, off: Int) { for (j in 0 until ob.size / 4) { if (once && !seen.add(key(ob, j * 4 + 1))) continue; id += ob[j * 4].toInt() + off; xs += DoubleArray(3) { ob[j * 4 + 1 + it].toDouble() } } }
                add(ba.obs3d[s], 0); weak?.let { add(it.obs3d[s], feats[s].count) }
                val pick = IntArray(id.size) { -1 }; val dist = FloatArray(id.size); val back = HashMap<Int, Int>()
                for (m in id.indices) { project(cam[i], k, xs[m], o); if (o[2] < 0.05 || abs(o[0]) > 1e4 || abs(o[1]) > 1e4) continue; val px = o[0]; val py = o[1]; val da = des(s, id[m]); var b1 = 9f; var b2 = 9f; var bj = -1
                    for (cy in cell(py) - 1..cell(py) + 1) for (cx in cell(px) - 1..cell(px) + 1) cells[cy * 4096 + cx]?.forEach { j -> val ex = u[j * 2] - px; val ey = u[j * 2 + 1] - py
                        if (ex * ex + ey * ey <= RAD * RAD) { val d = d2(da, des(i, j), b2); if (d < b1) { b2 = b1; b1 = d; bj = j } else if (d < b2) b2 = d } }
                    if (bj < 0) continue; pick[m] = if (b1 < RATIO2 * b2 && b1 < MAX_D2) bj else -1; dist[m] = b1; if (bj !in back || dist[back[bj]!!] > b1) back[bj] = m }
                for (m in id.indices) { val j = pick[m]; if (j >= 0 && back[j] == m && (best[j]?.first ?: 9f) > dist[m]) best[j] = dist[m] to xs[m] } }
            return best.entries.sortedBy { it.key }.map { (j, v) -> Tie(g, v.second, doubleArrayOf(u[j * 2].toDouble(), u[j * 2 + 1].toDouble()), j) } } }

    fun join(feats: List<ScanMatch.Features>, ba: ScanBA.Result, threads: Int): ScanBA.Result {
        val gs = groups(ba.obs3d); val main = gs[0]; if (gs.size < 2 || main.size * 2 < feats.size) return ba
        val t0 = System.nanoTime(); val log = StringBuilder("島：本体 ${main.size} 枚、離れた写真 ${feats.size - main.size} 枚\n"); val k = doubleArrayOf(ba.fx, ba.fy, ba.cx, ba.cy)
        val look = Look(feats, ba, ScanJointBA.weakPoints(feats, ba, threads, StringBuilder()), true); val cam = look.cam; fun ties(i: Int, g: Int) = look.ties(i, g, main)
        val out = cam.toMutableList(); val turn = HashMap<Int, Pair<DoubleArray, DoubleArray>>(); val rnd = Random(7)
        for (isl in gs.drop(1)) { if (Thread.interrupted()) throw InterruptedException()
            val cs = isl.map { cam[it] }; val ts = isl.flatMapIndexed { g, i -> ties(i, g) }; val name = "  写真 ${isl.joinToString(",")}：候補 ${ts.size}"
            if (ts.size < MIN_FIT) { log.append("$name 裏づけなし\n"); continue }
            val c0 = DoubleArray(3) { a -> ts.map { it.x[a] }.sorted()[ts.size / 2] }; val q = fit(ts, cs, k, c0, TRIES, rnd); val ch = chance(ts, cs, k, c0, rnd); val now = count(DoubleArray(6), ts, cs, k, c0); val n = q?.let { count(it, ts, cs, k, c0) } ?: 0
            val need = max(MIN_FIT, CHANCE * ch); var split = Double.NaN; var c = c0
            if (q != null && n >= need) { val m = cs.map { moved(q, it, c0) }; val o = DoubleArray(3); val ok = ts.filter { err(it, m, k, o) < TH }; c = DoubleArray(3) { a -> ok.map { it.x[a] }.sorted()[ok.size / 2] }
                val h = ok.indices.groupBy { it % 2 }.values.map { v -> solve(q, v.map { ok[it] }, cs, k, c0, 5, true) }; val (h1, h2) = h; if (h1 != null && h2 != null) split = apart(h1, h2, cs, k, c0, c) }
            val take = n > now && split < MAX_SPLIT_M
            log.append("$name 合う $now→$n（偶然 $ch）" + (if (split.isNaN()) "" else " 半分ずつの差 %.1f mm".format(split * 1000)) + " " + (if (take) "合わせ直し %.1f mm".format(apart(DoubleArray(6), q!!, cs, k, c0, c) * 1000) else if (now >= need) "今の位置でよい" else "裏づけなし") + "\n")
            if (take) for (i in isl) { out[i] = moved(q!!, cam[i], c0); turn[i] = q to c0 } }
        log.append("島：合わせ直し ${turn.size} 枚 %.1f s\n".format((System.nanoTime() - t0) / 1e9))
        if (turn.isEmpty()) return ScanBA.Result(ba.rot, ba.pos, ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2, ba.reproj, ba.points, ba.log + log, ba.xyz, ba.obs3d, ba.sigma)
        // 島だけが写した点は島と一緒に動かす。動かさない写真にも写る点はそのまま（動かした写真からは外す）
        val fixed = HashSet<Triple<Int, Int, Int>>(); val own = HashMap<Triple<Int, Int, Int>, Int>()
        for (i in feats.indices) for (j in 0 until ba.obs3d[i].size / 4) { val t = key(ba.obs3d[i], j * 4 + 1); if (i !in turn) fixed += t else own.putIfAbsent(t, i) }
        fun go(a: FloatArray, j: Int, i: Int): FloatArray { val (q, c) = turn[i]!!; val p = moved(q, Cam(DoubleArray(9), DoubleArray(3) { a[j + it].toDouble() }), c).p; return FloatArray(3) { p[it].toFloat() } }
        val xyz = ba.xyz.copyOf(); for (t in 0 until xyz.size / 3) { val kk = key(xyz, t * 3); val i = own[kk] ?: continue; if (kk !in fixed) go(ba.xyz, t * 3, i).copyInto(xyz, t * 3) }
        val obs = ba.obs3d.mapIndexed { i, a -> if (i !in turn) a else { val r = ArrayList<Float>(a.size); for (j in 0 until a.size / 4) { val kk = key(a, j * 4 + 1); if (kk in fixed || turn[own[kk]!!]!!.first !== turn[i]!!.first) continue; r += a[j * 4]; go(a, j * 4 + 1, own[kk]!!).forEach { r += it } }; r.toFloatArray() } }
        return ScanBA.Result(out.map { o -> FloatArray(9) { o.r[it].toFloat() } }, out.map { o -> FloatArray(3) { o.p[it].toFloat() } }, ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2, ba.reproj, ba.points, ba.log + log, xyz, obs, ba.sigma)
    }
    const val NEAR = 0.5; const val NEAR_GAIN = 1.2; const val SIDE_TRIES = 600; const val REST_PX = 4.0

    /**
     * 撮影の途中で、まわりの物（新聞など）が机に対して動いたとき、動いた方に合ってしまった写真を、物の側に合わせ直す。
     * マグの記録では新聞が約 5 mm 動き、新聞の点が多い写真がマグに対して 1〜3 mm ずれていた（残差には出ない。輪郭で確認）。
     * 写真ごとに、今の位置に合わない残りの点だけで、もう 1 つの位置を探す。偶然より十分多く合い、物の近く（箱の大きさの NEAR 倍で重みをつけた数）で勝つときだけ替える
     */
    fun side(feats: List<ScanMatch.Features>, ba: ScanBA.Result, center: FloatArray, size: Float, threads: Int): ScanBA.Result {
        val t0 = System.nanoTime(); val n = feats.size; val k = doubleArrayOf(ba.fx, ba.fy, ba.cx, ba.cy); val look = Look(feats, ba, null, false); val s2 = (size * NEAR).let { it * it }; val log = StringBuilder()
        class Fix(val cam: Cam, val good: List<Tie>, val text: String)
        fun near(v: List<Tie>) = v.sumOf { t -> val dx = t.x[0] - center[0]; val dz = t.x[2] - center[2]; kotlin.math.exp(-(dx * dx + dz * dz) / s2) }
        fun one(i: Int): Fix? { if (Thread.interrupted()) throw InterruptedException()
            val cs = listOf(look.cam[i]); val ts = look.ties(i, 0, (0 until n).filter { it != i }, true); val o = DoubleArray(3); val e1 = ts.associateWith { err(it, cs, k, o) }; val rest = ts.filter { e1[it]!! > REST_PX }; if (rest.size < MIN_FIT) return null
            val c0 = DoubleArray(3) { a -> rest.map { it.x[a] }.sorted()[rest.size / 2] }; val rnd = Random(7L + i); val q = fit(rest, cs, k, c0, SIDE_TRIES, rnd) ?: return null; val m = listOf(moved(q, cs[0], c0))
            val good = ts.filter { err(it, m, k, o) < TH }; val ok = rest.filter { err(it, m, k, o) < TH }; val n1 = near(ts.filter { e1[it]!! < TH && err(it, m, k, o) >= TH }); val n2 = near(good.filter { e1[it]!! >= TH })
            if (ok.size < MIN_FIT || n2 < NEAR_GAIN * n1) return null
            val ch = chance(rest, cs, k, c0, rnd); if (ok.size < CHANCE * ch) return null
            val h = ok.indices.groupBy { it % 2 }.values.map { v -> solve(q, v.map { ok[it] }, cs, k, c0, 5, true) ?: return null }; val cc = DoubleArray(3) { center[it].toDouble() }; val sp = apart(h[0], h[1], cs, k, c0, cc); if (sp > MAX_SPLIT_M) return null
            return Fix(m[0], good, "  写真 $i：残り ${rest.size} のうち ${ok.size} が合う（偶然 $ch）、物の近く %.1f→%.1f、半分ずつの差 %.1f mm、合わせ直し %.1f mm\n".format(n1, n2, sp * 1000, apart(DoubleArray(6), q, cs, k, c0, cc) * 1000)) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(max(1, threads))
        val fix = try { (0 until n).map { i -> pool.submit<Fix?> { one(i) } }.map { it.get() } } finally { pool.shutdownNow() }
        val moved = (0 until n).filter { fix[it] != null }; for (i in moved) log.append(fix[i]!!.text)
        log.append("物の側に合わせ直した写真 ${moved.size} 枚 %.1f s\n".format((System.nanoTime() - t0) / 1e9))
        if (moved.isEmpty()) return ScanBA.Result(ba.rot, ba.pos, ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2, ba.reproj, ba.points, ba.log + log, ba.xyz, ba.obs3d, ba.sigma)
        // 直した写真の観測は、新しい位置に合う点だけにする。写す写真が 1 枚以下になった点は外す
        val obs = ba.obs3d.mapIndexed { i, a -> val f = fix[i]; if (f == null) a else f.good.filter { it.j < feats[i].count }.flatMap { listOf(it.j.toFloat(), it.x[0].toFloat(), it.x[1].toFloat(), it.x[2].toFloat()) }.toFloatArray() }
        fun count(v: List<FloatArray>) = HashMap<Triple<Int, Int, Int>, Int>().also { h -> for (a in v) for (j in 0 until a.size / 4) h.merge(key(a, j * 4 + 1), 1, Int::plus) }
        val was = count(ba.obs3d); val now = count(obs); val dead = was.keys.filter { was[it]!! > 1 && (now[it] ?: 0) < 2 }.toHashSet()
        val keep = (0 until ba.xyz.size / 3).filter { key(ba.xyz, it * 3) !in dead }
        return ScanBA.Result(ba.rot.mapIndexed { i, r -> fix[i]?.let { f -> FloatArray(9) { f.cam.r[it].toFloat() } } ?: r }, ba.pos.mapIndexed { i, p -> fix[i]?.let { f -> FloatArray(3) { f.cam.p[it].toFloat() } } ?: p },
            ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2, ba.reproj, keep.size, ba.log + log, FloatArray(keep.size * 3) { ba.xyz[keep[it / 3] * 3 + it % 3] },
            obs.map { a -> val r = ArrayList<Float>(a.size); for (j in 0 until a.size / 4) if (key(a, j * 4 + 1) !in dead) for (q in 0..3) r += a[j * 4 + q]; r.toFloatArray() }, FloatArray(keep.size) { ba.sigma[keep[it]] })
    }
    /** 回転の中心は c0 のまま、合った点の中央 c の見かけの差 */
    private fun apart(a: DoubleArray, b: DoubleArray, cs: List<Cam>, k: DoubleArray, c0: DoubleArray, c: DoubleArray): Double { val u = DoubleArray(3); val v = DoubleArray(3)
        return cs.maxOf { project(moved(a, it, c0), k, c, u); project(moved(b, it, c0), k, c, v); sqrt(((u[0] - v[0]) / k[0]).let { d -> d * d } + ((u[1] - v[1]) / k[1]).let { d -> d * d }) * u[2] } }
}
