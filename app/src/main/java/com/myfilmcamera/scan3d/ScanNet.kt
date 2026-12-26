package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.116.0：撮影位置と特徴点を 1 つの三角点網とみて、追跡の見失い（ARCore の位置の跳び）を照合の前に直す（Android に依存しない）。
 *
 * 位置に頼らない照合（ScanMatch.matchFree：記述子と基礎行列だけ）は、位置が跳んでいても正しい。この「視線の組」を網の辺とし、
 *  1) 辺ごとに、ARCore の位置で 2 本の視線が同じ平面に載るか（エピポーラ線からのずれ [px]）を見て、合う・合わないに分ける
 *  2) 写真は撮った順に並ぶので、合わない辺が中に残らないように、いくつかの続いた区間に切る（切る数は少ないほどよい：動的計画法）
 *  3) はじめの区間（箱を決めたときの座標。短すぎればいちばん長い区間）を基準に、辺の多い区間から順に、区間を固まりのまま動かす。未知数は鉛直まわりの向きと移動（重力は狂わない）。
 *     向きを決めれば、視線の組の共面の条件 (Cb + t − Ca)·(ra × rb) = 0 は t の一次式なので、繰り返しの初期値が要らない
 * 切る所がなければ何もしない
 */
internal object ScanNet {
    const val BAD_PX = 12.0; const val CUT = 4.0; const val MIN_SEG = 3; const val MIN_BAD = 6; const val MIN_RAYS = 60
    private const val MAX_RAYS = 60; private const val SOFT_M = 0.004; private const val MAX_YAW = 20.0

    /** 直した向き・位置。moved：動かした写真の区間（始め, 終わり, 移動 [m], 回転 [°]） */
    class Out(val rot: List<FloatArray>, val pos: List<FloatArray>, val moved: List<DoubleArray>)

    /** pairs：位置に頼らない照合の組。写真は撮った順。k は作業の幅の fx, fy, cx, cy */
    fun fix(kp: List<FloatArray>, pairs: List<ScanBA.Pair>, rot: List<FloatArray>, pos: List<FloatArray>, k: DoubleArray, log: StringBuilder): Out? {
        val n = kp.size; if (pairs.size < n / 2) return null
        fun ray(i: Int, f: Int): DoubleArray { val x = (kp[i][f * 2] - k[2]) / k[0]; val y = (kp[i][f * 2 + 1] - k[3]) / k[1]; val r = rot[i]; val d = DoubleArray(3) { r[it * 3] * x + r[it * 3 + 1] * y + r[it * 3 + 2] }; val l = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]); return DoubleArray(3) { d[it] / l } }
        val es = pairs.map { p -> val m = p.m.size / 2; val st = max(1, m / MAX_RAYS); val id = (0 until m step st).toList(); val ra = Array(id.size) { ray(p.a, p.m[id[it] * 2]) }; val rb = Array(id.size) { ray(p.b, p.m[id[it] * 2 + 1]) }
            val c = DoubleArray(3) { (pos[p.b][it] - pos[p.a][it]).toDouble() }
            // 視線 b と、a の視線・2 つのカメラを含む平面の角度 → 画素
            val e = id.indices.map { q -> val nn = ScanSurf.crossD(c, ra[q]); val l = sqrt(dot(nn, nn)); if (l < 1e-6) 0.0 else abs(dot(nn, rb[q])) / l * k[0] }.sorted(); E(p.a, p.b, ra, rb, e[e.size / 2] > BAD_PX) }
        val nBad = es.count { it.bad }; log.append("網：位置に頼らない辺 ${es.size} ARCore の位置と合わない辺 $nBad\n"); if (nBad < MIN_BAD) return null
        // 区間 [s, e) の中に残る合わない辺の数（2 次元の累積）
        val cnt = Array(n + 1) { IntArray(n + 1) }; for (e in es) if (e.bad) cnt[min(e.a, e.b)][max(e.a, e.b)]++
        val inside = Array(n + 1) { IntArray(n + 1) }; for (e in 1..n) for (s in e - 1 downTo 0) inside[s][e] = inside[s][e - 1] + (s until e - 1).sumOf { cnt[it][e - 1] }
        val best = DoubleArray(n + 1) { 1e18 }; val from = IntArray(n + 1); best[0] = 0.0; for (e in 1..n) for (s in 0 until e) { if (e - s < MIN_SEG) continue; val v = best[s] + inside[s][e] + (if (s > 0) CUT else 0.0); if (v < best[e]) { best[e] = v; from[e] = s } }
        val seg = ArrayList<IntArray>(); var e0 = n; while (e0 > 0) { seg += intArrayOf(from[e0], e0); e0 = from[e0] }; seg.reverse(); if (seg.size < 2) return null
        val of = IntArray(n); for ((g, s) in seg.withIndex()) for (i in s[0] until s[1]) of[i] = g
        val R = rot.toMutableList(); val P = pos.toMutableList(); val base = if (seg[0][1] >= max(8, n / 6)) 0 else seg.indices.maxByOrNull { seg[it][1] - seg[it][0] }!!; val done = hashSetOf(base); val moved = ArrayList<DoubleArray>()
        while (done.size < seg.size) {
            val g = seg.indices.filter { it !in done }.maxByOrNull { q -> es.filter { (of[it.a] == q && of[it.b] in done) || (of[it.b] == q && of[it.a] in done) }.sumOf { it.ra.size } }!!; done += g
            // 固まりのままでは合いが悪い区間は、中にも跳びがある（進む向きの跳びは、2 枚ずつの検査では見えない）。いちばん合う切れ目で 2 つに分ける
            var z0 = place(seg[g][0], seg[g][1], es, of, g, done, rot, pos, R, P)
            if ((z0?.fit ?: 0.0) < SPLIT_FIT && seg[g][1] - seg[g][0] >= 2 * MIN_SEG) { val a = seg[g][0]; val b = seg[g][1]; val len = (b - a).toDouble()
                val c = (a + MIN_SEG..b - MIN_SEG).toList().parallelStream().map { m -> val u = place(a, m, es, of, g, done, rot, pos, R, P); val v = place(m, b, es, of, g, done, rot, pos, R, P); m to ((u?.fit ?: 0.0) * (m - a) + (v?.fit ?: 0.0) * (b - m)) / len }.collect(java.util.stream.Collectors.toList()).maxByOrNull { it.second }!!
                if (c.second > (z0?.fit ?: 0.0) + SPLIT_GAIN) { log.append("  区間 $a〜${b - 1} を ${c.first} で切る（合う視線 %.2f → %.2f）\n".format(z0?.fit ?: 0.0, c.second)); seg[g] = intArrayOf(a, c.first); seg += intArrayOf(c.first, b); for (q in c.first until b) of[q] = seg.size - 1; z0 = place(a, c.first, es, of, g, done, rot, pos, R, P) } }
            val z = z0; if (z == null) { log.append("  区間 ${seg[g][0]}〜${seg[g][1] - 1}：つながる視線が足りない\n"); continue }
            val mid = z.mid; val by = z.yaw; val c = cos(by); val s = sin(by); val mv = sqrt((0..2).sumOf { (z.t[it] - mid[it]).let { d -> d * d } })
            log.append("  区間 %d〜%d：移動 %.0f mm 向き %.1f° 合う視線 %.2f（%d 本）%s\n".format(seg[g][0], seg[g][1] - 1, mv * 1000, Math.toDegrees(by), z.fit, z.n, if (z.fit < MIN_FIT) " 採らない" else "")); if (z.fit < MIN_FIT) continue
            for (i in seg[g][0] until seg[g][1]) { val r = rot[i]; R[i] = FloatArray(9) { val q = it % 3; when (it / 3) { 0 -> c * r[q] + s * r[6 + q]; 1 -> r[3 + q].toDouble(); else -> -s * r[q] + c * r[6 + q] }.toFloat() }
                val x = pos[i][0] - mid[0]; val y = pos[i][1] - mid[1]; val w = pos[i][2] - mid[2]; P[i] = floatArrayOf((z.t[0] + c * x + s * w).toFloat(), (z.t[1] + y).toFloat(), (z.t[2] - s * x + c * w).toFloat()) }
            moved += doubleArrayOf(seg[g][0].toDouble(), seg[g][1] - 1.0, mv, Math.toDegrees(by)) }
        return if (moved.isEmpty()) null else Out(R, P, moved)
    }
    /** 観測のばらつき：画素、移動 [m/√m]（1 軸。ARCore の実測 13〜20 mm/√m）、向き [°/√m]。5 倍に緩めても 1/3 に締めても結果はほぼ同じ */
    private const val SIG_PX = 1.0; private const val SIG_MOVE = 0.010; private const val SIG_YAW = 0.3

    /**
     * 網平均：写真 1 枚ごとの位置と鉛直まわりの向きを、性質の違う 2 種類の観測で同時に解く。
     *  角度（写真）：視線 2 本の食い違い。角度の誤差は距離によらず一定（実測 0.2〜0.3 画素）、mm では距離に比例する（0.8 m 以下で 0.3 mm、3.5 m より先で 2 mm）ので、角度で測る
     *  移動（ARCore）：続く 2 枚の間の移動量。ばらつきは 移動した距離の平方根に比例。跳びは外れとして重みが 0 に近づく
     * 未知数はほかにレンズの歪み 2 つ（照合の前なので、ここで初めて分かる）。照合の前の位置のずれ 中央 5.6 → 2.4 mm（スピーカー）、12.7 → 3.7 mm（水飲み場）。
     * rot0・pos0：ARCore のまま。rot・pos：fix の後。食い違いが減らなければ null
     */
    fun adjust(kp: List<FloatArray>, pairs: List<ScanBA.Pair>, rot0: List<FloatArray>, pos0: List<FloatArray>, rot: List<FloatArray>, pos: List<FloatArray>, k: DoubleArray, log: StringBuilder): Out? {
        val n = kp.size; val N = 4 * n + 2; val C = Array(n) { i -> DoubleArray(3) { pos[i][it].toDouble() } }; val yaw = DoubleArray(n); val kd = DoubleArray(2)
        class M(val a: Int, val b: Int, val xa: Double, val ya: Double, val xb: Double, val yb: Double)
        val ms = ArrayList<M>(); for (p in pairs) { val m = p.m.size / 2; for (q in 0 until m step max(1, m / MAX_RAYS)) { val i = p.m[q * 2]; val j = p.m[q * 2 + 1]; ms += M(p.a, p.b, (kp[p.a][i * 2] - k[2]) / k[0], (kp[p.a][i * 2 + 1] - k[3]) / k[1], (kp[p.b][j * 2] - k[2]) / k[0], (kp[p.b][j * 2 + 1] - k[3]) / k[1]) } }
        if (n < 3 || ms.size < MIN_RAYS * 2) return null
        fun turn(i: Int, v: DoubleArray): DoubleArray { val r = rot[i]; val w = DoubleArray(3) { r[it * 3] * v[0] + r[it * 3 + 1] * v[1] + r[it * 3 + 2] * v[2] }; val c = cos(yaw[i]); val s = sin(yaw[i]); return doubleArrayOf(c * w[0] + s * w[2], w[1], -s * w[0] + c * w[2]) }
        // 区間を直したときに変わった向きの分だけ、ARCore の移動量も回す
        val y0 = DoubleArray(n) { i -> val a = rot0[i]; val b = rot[i]; var c = 0.0; var s = 0.0; for (q in 0..2) { c += a[q] * b[q] + a[6 + q] * b[6 + q]; s += b[q] * a[6 + q] - b[6 + q] * a[q] }; Math.atan2(s, c) }
        val ix = IntArray(10); val J = DoubleArray(10)
        var before = 0.0; var after = 0.0
        for (it0 in 0..14) { val H = DoubleArray(N * N); val g = DoubleArray(N); val sc = max(2.0, 40 * Math.pow(0.6, it0.toDouble())); val all = DoubleArrayList()
            fun add(m: Int, r: Double, w: Double) { for (p in 0 until m) { val v = w * J[p]; g[ix[p]] -= v * r; val o = ix[p] * N; for (q in 0 until m) H[o + ix[q]] += v * J[q] } }
            for (m in ms) { val c = DoubleArray(3) { C[m.b][it] - C[m.a][it] }
                fun un(x: Double, y: Double): Double { val q = x * x + y * y; return 1 - kd[0] * q - kd[1] * q * q }
                val fa = un(m.xa, m.ya); val fb = un(m.xb, m.yb); val la = sqrt(m.xa * m.xa * fa * fa + m.ya * m.ya * fa * fa + 1); val lb = sqrt(m.xb * m.xb * fb * fb + m.yb * m.yb * fb * fb + 1)
                val ra = turn(m.a, doubleArrayOf(m.xa * fa / la, m.ya * fa / la, 1 / la)); val rb = turn(m.b, doubleArrayOf(m.xb * fb / lb, m.yb * fb / lb, 1 / lb)); val nn = ScanSurf.crossD(ra, rb); val l2 = dot(nn, nn); if (l2 < 9e-4) continue
                // 食い違いを角度で測る（Sampson）：c·(ra×rb) / √(|c×ra|²+|c×rb|²)。距離で割ったのと同じで、しかも全体を縮めても値が変わらない
                val ca = dot(c, ra); val cb = dot(c, rb); val D2 = 2 * dot(c, c) - ca * ca - cb * cb; if (D2 < 1e-6) continue; val D = sqrt(D2); val sg = SIG_PX / k[0]; val r = dot(c, nn) / D; all.add(abs(r) / sg)
                for (q in 0..2) { ix[q] = m.a * 4 + q; ix[4 + q] = m.b * 4 + q; val v = (nn[q] / D - r / D2 * (2 * c[q] - ca * ra[q] - cb * rb[q])) / sg; J[q] = -v; J[4 + q] = v }
                fun d(da: DoubleArray?, db: DoubleArray?): Double { var v = 0.0; if (da != null) v += dot(c, ScanSurf.crossD(da, rb)); if (db != null) v += dot(c, ScanSurf.crossD(ra, db)); return v / D / sg }
                ix[3] = m.a * 4 + 3; ix[7] = m.b * 4 + 3; J[3] = d(doubleArrayOf(ra[2], 0.0, -ra[0]), null); J[7] = d(null, doubleArrayOf(rb[2], 0.0, -rb[0]))
                val qa = m.xa * m.xa + m.ya * m.ya; val qb = m.xb * m.xb + m.yb * m.yb; val va = turn(m.a, doubleArrayOf(-qa * m.xa / la, -qa * m.ya / la, 0.0)); val vb = turn(m.b, doubleArrayOf(-qb * m.xb / lb, -qb * m.yb / lb, 0.0)); ix[8] = 4 * n; ix[9] = 4 * n + 1; J[8] = d(va, vb); J[9] = d(DoubleArray(3) { va[it] * qa }, DoubleArray(3) { vb[it] * qb }); 
                val e = r / sg / sc; add(10, r / sg, 1 / (1 + e * e).let { it * it }) }
            val md = all.median(); if (it0 == 0) before = md; if (it0 == 14) { after = md; break }   // 最後の回は確かめるだけ
            for (i in 0 until n - 1) { val d0 = DoubleArray(3) { (pos0[i + 1][it] - pos0[i][it]).toDouble() }; val len = sqrt(dot(d0, d0)); val t = y0[i] + yaw[i]; val c = cos(t); val s = sin(t); val d = doubleArrayOf(c * d0[0] + s * d0[2], d0[1], -s * d0[0] + c * d0[2]); val sg = sqrt(4e-6 + SIG_MOVE * SIG_MOVE * len)
                val r = DoubleArray(3) { (C[i + 1][it] - C[i][it] - d[it]) / sg }; val w = 1 / (1 + dot(r, r) / (9 * 3)).let { it * it }; val dy = doubleArrayOf(d[2], 0.0, -d[0])
                for (q in 0..2) { ix[0] = i * 4 + q; ix[1] = (i + 1) * 4 + q; ix[2] = i * 4 + 3; J[0] = -1 / sg; J[1] = 1 / sg; J[2] = -dy[q] / sg; add(3, r[q], w) }
                val sy = Math.toRadians(SIG_YAW) * sqrt(0.02 + len); val ry = (yaw[i + 1] + y0[i + 1] - yaw[i] - y0[i]) / sy; ix[0] = i * 4 + 3; ix[1] = i * 4 + 7; J[0] = -1 / sy; J[1] = 1 / sy; add(2, ry, 1 / (1 + ry * ry / 9).let { it * it }) }
            for (i in 0 until n) for (q in 0..2) { H[(i * 4 + q) * (N + 1)] += 1.0 / (0.5 * 0.5); g[i * 4 + q] -= (C[i][q] - pos[i][q]) / (0.5 * 0.5) }; for (i in 0 until n) { H[(i * 4 + 3) * (N + 1)] += 1.0 / (0.1 * 0.1); g[i * 4 + 3] -= yaw[i] / (0.1 * 0.1) }
            for (q in 0..1) { H[(4 * n + q) * (N + 1)] += 1 / (0.1 * 0.1); g[4 * n + q] -= kd[q] / (0.1 * 0.1) }
            val x = ScanBA.solve(H, g, N) ?: return null; for (i in 0 until n) { for (q in 0..2) C[i][q] += x[i * 4 + q]; yaw[i] += x[i * 4 + 3] }; kd[0] += x[4 * n]; kd[1] += x[4 * n + 1] }
        log.append("網平均：角度の食い違い %.2f → %.2f 画素 歪み %.3f %.3f 動き 中央 %.1f mm%s\n".format(before, after, kd[0], kd[1], (0 until n).map { i -> 1000 * sqrt((0..2).sumOf { (C[i][it] - pos[i][it]).let { d -> d * d } }) }.sorted()[n / 2], if (after < before) "" else " 採らない")); if (!(after < before)) return null
        return Out(List(n) { i -> val e = Array(3) { q -> turn(i, DoubleArray(3) { if (it == q) 1.0 else 0.0 }) }; FloatArray(9) { e[it % 3][it / 3].toFloat() } }, List(n) { i -> FloatArray(3) { C[i][it].toFloat() } }, emptyList())
    }
    private class DoubleArrayList { var a = DoubleArray(1024); var n = 0; fun add(x: Double) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = x }; fun median(): Double { if (n == 0) return 0.0; val s = a.copyOf(n); s.sort(); return s[n / 2] } }

    const val MIN_FIT = 0.3; const val SPLIT_FIT = 0.6; const val SPLIT_GAIN = 0.1

    private class E(val a: Int, val b: Int, val ra: Array<DoubleArray>, val rb: Array<DoubleArray>, val bad: Boolean)
    private class Placed(val mid: DoubleArray, val t: DoubleArray, val yaw: Double, val fit: Double, val n: Int)

    /** 写真 s0 until s1（区間 g の一部）を固まりとして、決まった区間 done に合わせる */
    private fun place(s0: Int, s1: Int, es: List<E>, of: IntArray, g: Int, done: Set<Int>, rot: List<FloatArray>, pos: List<FloatArray>, R: List<FloatArray>, P: List<FloatArray>): Placed? {
            // （決まった側のカメラ・視線, 動かす側のカメラ・視線）。決まった側は直した後の値で
            class Q(val c: DoubleArray, val r: DoubleArray, val cm: DoubleArray, val rm: DoubleArray)
            val mid = DoubleArray(3) { a -> (s0 until s1).sumOf { pos[it][a].toDouble() } / (s1 - s0) }; val qs = ArrayList<Q>()
            fun now(i: Int, r: DoubleArray): DoubleArray { val a = rot[i]; val b = R[i]; if (a === b) return r; val c = DoubleArray(3) { q -> (0..2).sumOf { a[it * 3 + q] * r[it] } }; return DoubleArray(3) { q -> (0..2).sumOf { b[q * 3 + it] * c[it] } } }
            for (e in es) { val fa = e.a in s0 until s1 && of[e.b] in done && of[e.b] != g; val fb = e.b in s0 until s1 && of[e.a] in done && of[e.a] != g; if (!fa && !fb) continue; val s = if (fa) e.b else e.a; val m = if (fa) e.a else e.b
                for (q in e.ra.indices) qs += Q(DoubleArray(3) { P[s][it].toDouble() }, now(s, if (fa) e.rb[q] else e.ra[q]), DoubleArray(3) { pos[m][it] - mid[it] }, if (fa) e.ra[q] else e.rb[q]) }
            if (qs.size < MIN_RAYS) return null
            /** 向き yaw [rad] での移動 t（mid からの位置）と、合う視線の割合 */
            fun solve(yaw: Double): Pair<DoubleArray, Double>? { val c = cos(yaw); val s = sin(yaw); fun rt(v: DoubleArray) = doubleArrayOf(c * v[0] + s * v[2], v[1], -s * v[0] + c * v[2])
                val A = ArrayList<DoubleArray>(); for (q in qs) { val rb = rt(q.rm); val nn = ScanSurf.crossD(q.r, rb); val l = sqrt(dot(nn, nn)); if (l < 0.03) continue; val cb = rt(q.cm); val u = DoubleArray(3) { nn[it] / l }; A += doubleArrayOf(u[0], u[1], u[2], dot(u, DoubleArray(3) { q.c[it] - cb[it] })) }
                if (A.size < MIN_RAYS) return null; var t = DoubleArray(3) { mid[it] }; var sc = 0.3
                repeat(14) { val H = DoubleArray(9); val b = DoubleArray(3); for (a in A) { val e = dot(a, t) - a[3]; val w = 1 / (1 + (e / sc) * (e / sc)).let { it * it }; for (i in 0..2) { b[i] += w * a[i] * a[3]; for (j in 0..2) H[i * 3 + j] += w * a[i] * a[j] } }; t = ScanBA.solve(H, b, 3) ?: return null; sc = max(SOFT_M, sc * 0.6) }
                return t to A.sumOf { a -> val e = (dot(a, t) - a[3]) / SOFT_M; 1 / (1 + e * e) } / A.size }
            var bs: Pair<DoubleArray, Double>? = null; var by = 0.0; var st = Math.toRadians(1.0); var lo = -MAX_YAW.toInt(); var hi = MAX_YAW.toInt(); var c0 = 0.0
            repeat(3) { for (q in lo..hi) { val y = c0 + q * st; val z = solve(y) ?: continue; if (bs == null || z.second > bs!!.second) { bs = z; by = y } }; c0 = by; st /= 5; lo = -5; hi = 5 }
            return bs?.let { Placed(mid, it.first, by, it.second, qs.size) }
    }
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}
