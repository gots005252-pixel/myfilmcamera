package com.myfilmcamera.scan3d

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.109.0：箱の面に付いた部品を、輪郭から式で決まる形として見いだす（Android に依存しない）。
 * 黒い光沢の面（スピーカーの前面）は、写真どうしの照合では高さが半分も測れず、ホーンもユニットも平らになっていた。
 * 面に垂直な高さ h と形を仮定し、写るはずの所に輪郭があるかを多くの写真で平均して決める（ScanLathe と同じ考え）：
 *  ユニット＝同じ軸の輪の組（枠の外周・立ち上がった縁・網の奥のキャップ）、ホーン＝両わきの円弧の縁＋上下の縁＋喉へすぼまる稜、
 *  奥まった板＝照合の高さが一様に低い面。どれもしきい値に届かなければ何もしない
 */
object ScanFront {
    /** patches：面と、その表の向き（法線の平均がこちらを向く） */
    class Part(val hole: List<DoubleArray>, val patches: List<Pair<ScanBake.Patch, DoubleArray>>, val film: ScanBake.Patch?, val rim: DoubleArray? = null, val bake: Boolean = false)
    /** rims：ユニットの縁の輪（中心 3・表の向き 3・半径）。網は縁の外側の斜面まで張ってある */
    class Out(val mesh: Mesh, val plane: IntArray, val clear: Mesh?, val handled: Set<Int>, val rims: List<DoubleArray>,
        /** v0.113.0：多数の写真を重ねて貼る曲面（ホーン）。mesh の中の平面の番号と、表の向きにそろえた格子 */
        val bake: List<Pair<Int, ScanBake.Patch>> = emptyList())
    private class F(val id: Int, val n: DoubleArray, val o: DoubleArray, val ex: DoubleArray, val ey: DoubleArray, val hu: Double, val hv: Double, val vs: List<ScanLathe.View>, val cs: List<ScanLathe.Cam>) {
        fun at(u: Double, v: Double, h: Double) = DoubleArray(3) { o[it] + u * ex[it] + v * ey[it] + h * n[it] } }
    const val MIN_RING = 0.55; const val MIN_ARC = 0.55; const val MIN_LINE = 0.4; const val MIN_CORNER = 0.42; const val MIN_OUT = 0.004

    internal fun run(m: Mesh, plane: IntArray, planes: List<DoubleArray>, maps: List<ScanRelief.Map>, poses: List<Pose>, seen: (Int) -> ScanRound.Seen?, threads: Int, log: StringBuilder): Out? {
        var mesh = m; var pl = plane; val done = HashSet<Int>(); val films = ArrayList<Pair<ScanBake.Patch, DoubleArray>>(); val rims = ArrayList<DoubleArray>(); val bake = ArrayList<Pair<Int, ScanBake.Patch>>(); val pool = Executors.newFixedThreadPool(max(1, threads))
        try { for ((i, p) in planes.withIndex()) { val f = face(m, plane, i, p, poses, seen) ?: continue
            val parts = ArrayList<Part>(); val unit = unit(f, pool, log); unit?.let { parts += it.second }; horn(f, unit?.first, pool, log)?.let { parts += it }
            if (parts.isEmpty()) maps.firstOrNull { it.plane == i }?.let { inset(f, it, log) }?.let { parts += it }
            if (parts.isEmpty()) continue; done += i; val sg = facing(m, plane, i, f.n)
            for (q in parts) { val r = cut(mesh, pl, i, f, q.hole); mesh = r.first; pl = r.second; if (q.bake) { val id = (pl.maxOrNull() ?: -1) + 1; for ((j, x) in q.patches.withIndex()) bake += id + j to outward(x.first, x.second) }; val a = append(mesh, pl, q.patches, sg); mesh = a.first; pl = a.second; q.film?.let { films += it to f.n }; q.rim?.let { rims += it } } }
        } finally { pool.shutdownNow() }
        if (done.isEmpty()) return null
        return Out(mesh, pl, if (films.isEmpty()) null else append(Mesh(FloatArray(0), FloatArray(0), IntArray(0), FloatArray(0), IntArray(0)), IntArray(0), films, 1.0).first, done, rims, bake)
    }

    private fun face(m: Mesh, plane: IntArray, id: Int, p: DoubleArray, poses: List<Pose>, seen: (Int) -> ScanRound.Seen?): F? {
        val n = doubleArrayOf(p[0], p[1], p[2]); if (abs(n[1]) > 0.8) return null   // 天面・底面は対象外
        val ex = ScanSurf.unit(ScanSurf.crossD(doubleArrayOf(0.0, 1.0, 0.0), n)); val ey = ScanSurf.crossD(n, ex); var u0 = 1e9; var u1 = -1e9; var v0 = 1e9; var v1 = -1e9; val q = m.positions
        for (t in 0 until m.triangleCount) if (plane[t] == id) for (j in 0..2) { val a = m.indices[t * 3 + j] * 3; val u = q[a] * ex[0] + q[a + 1] * ex[1] + q[a + 2] * ex[2]; val v = q[a] * ey[0] + q[a + 1] * ey[1] + q[a + 2] * ey[2]; u0 = min(u0, u); u1 = max(u1, u); v0 = min(v0, v); v1 = max(v1, v) }
        if (u1 - u0 < 0.05 || v1 - v0 < 0.05) return null; val cu = (u0 + u1) / 2; val cv = (v0 + v1) / 2; val o = DoubleArray(3) { cu * ex[it] + cv * ey[it] - p[3] * n[it] }
        val el = poses.indices.map { k -> val g = DoubleArray(3) { poses[k].t[it] - o[it] }; k to dot(g, n) / len(g) }.filter { it.second > 0.45 }.sortedByDescending { it.second }; if (el.size < 8) return null
        val vs = ArrayList<ScanLathe.View>(); val cs = ArrayList<ScanLathe.Cam>()
        for ((k, _) in (if (el.size <= 24) el else (0 until 24).map { el[it * (el.size - 1) / 23] })) { val w = seen(k) ?: continue; vs += w.v; cs += w.c }
        return F(id, n, o, ex, ey, (u1 - u0) / 2, (v1 - v0) / 2, vs, cs) }

    /** 折れ線 x の、写真の輪郭との一致。見えない写真（画面の外）は数えない */
    private fun line(f: F, x: List<DoubleArray>, rad: Int, soft: Double): Double { var s = 0.0; var n = 0; val a = DoubleArray(3); val b = DoubleArray(3)
        for (k in f.vs.indices) { val c = f.cs[k]; for (i in 0 until x.size - 1) { val p = x[i]; val q = x[i + 1]; c.proj(p[0], p[1], p[2], a); c.proj(q[0], q[1], q[2], b); if (a[2] < 0.05 || b[2] < 0.05) continue; val tx = b[0] - a[0]; val ty = b[1] - a[1]; val l = hypot(tx, ty); if (l < 0.3) continue
            val e = ScanLathe.sample(f.vs[k], (a[0] + b[0]) / 2, (a[1] + b[1]) / 2, -ty / l, tx / l, rad, 0.8, soft); if (e >= 0) { s += e; n++ } } }
        return s / max(n, f.vs.size * (x.size - 1) / 3) }
    private fun ring(f: F, u: Double, v: Double, r: Double, h: Double, rad: Int, m: Int = 20) = line(f, (0..m).map { val g = 2 * PI * it / m; f.at(u + r * cos(g), v + r * sin(g), h) }, rad, 0.0)
    /** 1 つずつ動かして score を大きくする。幅は rads の順に狭める */
    private fun climb(p0: DoubleArray, st: DoubleArray, rads: IntArray, score: (DoubleArray, Int) -> Double): Pair<DoubleArray, Double> { val p = p0.copyOf()
        for (rad in rads) { val s = DoubleArray(p.size) { st[it] * (rad + 1) / (rads[0] + 1) }; var b = score(p, rad); repeat(16) { var up = false; for (i in p.indices) for (g in doubleArrayOf(1.0, -1.0)) { val w = p[i]; p[i] = w + g * s[i]; val t = score(p, rad); if (t > b + 1e-5) { b = t; up = true } else p[i] = w }; if (!up) for (i in s.indices) s[i] *= 0.5 } }
        return p to score(p, 1) }

    /** ユニット（枠の外周の円、立ち上がった縁、網の奥のキャップ）。戻り値は (u, v, 半径) と部品 */
    private fun unit(f: F, pool: java.util.concurrent.ExecutorService, log: StringBuilder): Pair<DoubleArray, Part>? {
        val R = min(f.hu, f.hv) - 0.003; val g = max(0.002, R / 28); val few = F(f.id, f.n, f.o, f.ex, f.ey, f.hu, f.hv, f.vs.filterIndexed { i, _ -> i % 2 == 0 }, f.cs.filterIndexed { i, _ -> i % 2 == 0 }); val rs = generateSequence(R * 0.3) { it + 0.0015 }.takeWhile { it < R }.toList(); val all = ArrayList<Double>()
        val nu = (f.hu / g).toInt(); val nv = (f.hv / g).toInt()
        val best = pool.invokeAll((-nv..nv).map { j -> Callable { val l = ArrayList<DoubleArray>(); for (i in -nu..nu) for (r in rs) { val u = i * g; val v = j * g; if (abs(u) + r > f.hu || abs(v) + r > f.hv) continue; l += doubleArrayOf(u, v, r, ring(few, u, v, r, 0.0, 1)) }; l } }).flatMap { it.get() }; if (best.isEmpty()) return null
        for (b in best) all += b[3]; val med = all.sorted()[all.size / 2]
        val top = best.sortedByDescending { it[3] }.take(12).map { b -> climb(doubleArrayOf(b[0], b[1], b[2], 0.0), doubleArrayOf(0.002, 0.002, 0.0015, 0.002), intArrayOf(2, 1, 1)) { p, rad -> if (p[2] < 0.01 || abs(p[3]) > 0.008) -1.0 else ring(f, p[0], p[1], p[2], p[3], rad) } }.filter { it.second > max(MIN_RING, med + 0.15) }.maxByOrNull { it.second }
        log.append("面 ${f.id} 輪の最大 %.2f（中央 %.2f）\n".format(best.maxOf { it[3] }, med)); if (top == null) return null
        val (c, s) = top; val r0 = c[2]; val h0 = c[3]
        // 同じ軸の輪：外周から立ち上がった縁（半径 80〜97%、高さ +3〜12 mm）と、奥の輪（半径 12〜60%、−6〜−40% R）
        var lip = doubleArrayOf(0.0, 0.0, 0.0); var h = 0.003; while (h <= 0.012) { var r = 0.82 * r0; while (r < 0.97 * r0) { val q = ring(f, c[0], c[1], r, h0 + h, 1, 32); if (q > lip[2]) lip = doubleArrayOf(r, h, q); r += 0.0005 }; h += 0.0005 }
        var cap = doubleArrayOf(0.0, 0.0, 0.0); h = 0.006; while (h <= 0.6 * r0) { var r = 0.12 * r0; while (r < 0.6 * r0) { val q = ring(f, c[0], c[1], r, h0 - h, 1, 32); if (q > cap[2]) cap = doubleArrayOf(r, -h, q); r += 0.0005 }; h += 0.001 }
        log.append("ユニット 中心 %.1f,%.1f 半径 %.1f 高さ %.1f 一致 %.2f ／ 縁 r %.1f +%.1f 一致 %.2f ／ 奥のキャップ r %.1f %.1f 一致 %.2f\n".format(c[0] * 1000, c[1] * 1000, r0 * 1000, h0 * 1000, s, lip[0] * 1000, lip[1] * 1000, lip[2], cap[0] * 1000, cap[1] * 1000, cap[2]))
        if (cap[2] < 0.58) return null   // 奥行きの分からない円（端子の皿など）は面の写真のまま
        val up = lip[2] > 0.45; val r1 = if (up) lip[0] else r0 * 0.97; val h1 = if (up) h0 + lip[1] else h0 + 0.001; val pr = ArrayList<DoubleArray>(); pr += doubleArrayOf(r0 + 0.001, 0.0); pr += doubleArrayOf(r0, min(h0, h1) + 0.0); pr += doubleArrayOf((r0 + r1) / 2, h0 + (h1 - h0) * 0.72); pr += doubleArrayOf(r1, h1); pr += doubleArrayOf(r1 - 0.0015, h1); pr += doubleArrayOf(r1 - 0.0025, h1 - 0.0015); pr += doubleArrayOf(r1 - 0.003, h0 - 0.001)
        // コーン（わずかに反る）とキャップの丸み
        val a = pr.last(); for (i in 1..8) { val t = i / 8.0; pr += doubleArrayOf(a[0] + (cap[0] - a[0]) * t, a[1] + (h0 + cap[1] - a[1]) * (0.75 * t + 0.25 * t * t)) }; for (i in 1..6) { val g2 = PI / 2 * i / 6; pr += doubleArrayOf(max(cap[0] * cos(g2), 0.0001), h0 + cap[1] + 0.35 * cap[0] * sin(g2)) }
        fun rev(p: List<DoubleArray>) = ScanBake.Patch(p.size, SEG, DoubleArray(p.size * SEG * 3) { i -> val q = p[i / 3 / SEG]; val w = 2 * PI * (i / 3 % SEG) / SEG; f.at(c[0] + q[0] * cos(w), c[1] + q[0] * sin(w), q[1])[i % 3] }, true)
        // 枠＋縁、コーン＋キャップを別の面に（写真を 1 枚ずつ選ぶため）。網は薄い膜（ふくらみは縁から半径の 5%）
        val film = rev((0..8).map { val t = it / 8.0; doubleArrayOf(max((r1 - 0.002) * (1 - t), 0.0001), h1 - 0.0005 + 0.05 * r1 * (1 - (1 - t) * (1 - t))) })
        return doubleArrayOf(c[0], c[1], r0) to Part((0 until SEG).map { val w = 2 * PI * it / SEG; doubleArrayOf(c[0] + (r0 + 0.001) * cos(w), c[1] + (r0 + 0.001) * sin(w)) }, listOf(rev(pr.subList(0, 7)) to f.n, rev(pr.subList(6, pr.size)) to f.n), film, f.at(c[0], c[1], h1) + f.n + doubleArrayOf((r0 + r1) / 2)) }

    /** ホーン：u0, v0, 半幅 W, 半高 b, 張り出し c, 弧の基準 z ＋ 喉の半幅 t・半高 y・深さ d */
    private fun horn(f: F, unit: DoubleArray?, pool: java.util.concurrent.ExecutorService, log: StringBuilder): Part? {
        fun arc(p: DoubleArray, s: Int) = (-12..12).map { val g = it * 0.1125; f.at(p[0] + s * p[2], p[1] + p[3] * sin(g), p[5] + p[4] * cos(g)) }
        fun edge(p: DoubleArray, s: Int) = (-6..6).map { f.at(p[0] + p[2] * it / 6.0, p[1] + s * p[3], max(0.0, p[5])) }
        fun free(u: Double, v: Double, w: Double, b: Double) = abs(u) + w < f.hu && abs(v) + b < f.hv && (unit == null || hypot(max(0.0, abs(u - unit[0]) - w), max(0.0, abs(v - unit[1]) - b)) > unit[2] - 0.002)
        fun sc(p: DoubleArray, rad: Int): Double { if (p[2] < 0.008 || p[3] < 0.01 || p[4] < 0.003 || p[4] > p[2] * 1.2 || abs(p[5]) > 0.006 || !free(p[0], p[1], p[2], p[3])) return -1.0; val a = line(f, arc(p, -1), rad, 0.5); val b = line(f, arc(p, 1), rad, 0.5); return 0.35 * min(a, b) + 0.15 * (a + b) + 0.075 * (line(f, edge(p, -1), rad, 0.5) + line(f, edge(p, 1), rad, 0.5)) }
        val k = f.hu / 0.06; val ini = ArrayList<DoubleArray>(); var v = -f.hv; while (v < f.hv) { var u = -f.hu; while (u < f.hu) { for (w in doubleArrayOf(0.014, 0.022, 0.032)) for (b in doubleArrayOf(0.018, 0.028, 0.038)) for (c in doubleArrayOf(0.006, 0.013)) if (free(u, v, w * k, b * k)) ini += doubleArrayOf(u, v, w * k, b * k, c * k, 0.0); u += 0.01 * k }; v += 0.01 * k }
        if (ini.isEmpty()) return null
        val s0 = pool.invokeAll(ini.map { p -> Callable { sc(p, 6) } }).map { it.get() }; val top = ini.indices.sortedByDescending { s0[it] }.take(12)
        val (p, s) = pool.invokeAll(top.map { i -> Callable { climb(ini[i], doubleArrayOf(0.004, 0.004, 0.003, 0.004, 0.004, 0.002), intArrayOf(6, 4, 2, 1), ::sc) } }).map { it.get() }.maxByOrNull { it.second }!!
        val a0 = line(f, arc(p, -1), 1, 0.5); val a1 = line(f, arc(p, 1), 1, 0.5); val e0 = line(f, edge(p, -1), 1, 0.5); val e1 = line(f, edge(p, 1), 1, 0.5)
        log.append("ホーンの候補 中心 %.1f,%.1f 幅 %.1f 高さ %.1f 張り出し %.1f 弧 %.2f %.2f 縁 %.2f %.2f\n".format(p[0] * 1000, p[1] * 1000, p[2] * 2000, p[3] * 2000, (p[4] + p[5]) * 1000, a0, a1, e0, e1))
        if (min(a0, a1) < MIN_ARC || min(e0, e1) < MIN_LINE || s < 0) return null
        // v0.113.0：平らな四角（貼った札など）でも、弧をつぶせば縁の直線に合う。面から張り出していること、平らな四角より弧の方がはっきり合うことを確かめる
        val fl = (0..1).map { i -> line(f, (-12..12).map { f.at(p[0] + (if (i == 0) -1 else 1) * p[2], p[1] + p[3] * it / 12.0, 0.0) }, 1, 0.5) }
        if (p[4] + p[5] < MIN_OUT || min(a0, a1) < max(fl[0], fl[1]) + 0.1) { log.append("  ホーンではない（平らな四角の一致 %.2f %.2f）\n".format(fl[0], fl[1])); return null }
        val (u0, v0, W, b, c) = p.toList(); val z = p[5]
        /** 側壁の点：g（0＝弧の縁、1＝喉）と、弧の上の位置 y（−1〜1） */
        fun wall(q: DoubleArray, su: Int, y: Double, g: Double): DoubleArray { val w = g * PI / 2; val lip = z + c * sqrt(max(0.0, 1 - y * y)); return f.at(u0 + su * (W - (W - q[0]) * sin(w)), v0 + y * (b - (b - q[1]) * (1 - cos(w))), lip - (lip + q[2]) * (1 - cos(w))) }
        fun corner(q: DoubleArray, su: Int, sv: Int) = (0..13).map { wall(q, su, sv.toDouble(), it / 13.0) }
        fun st(q: DoubleArray, rad: Int): Double { if (q[0] < 0.002 || q[0] > 0.8 * W || q[1] < 0.003 || q[1] > 0.92 * b || q[2] < 0.001 || q[2] > 0.04) return -1.0; val l = intArrayOf(-1, 1).flatMap { i -> intArrayOf(-1, 1).map { j -> line(f, corner(q, i, j), rad, 0.4) } }; 
            // v0.113.0：4 隅の稜だけでは喉の幅が決まらず、実行のたびに 5〜17 mm と揺れた。喉の左右の縁（面から見て縦の線）も合わせる
            val e = intArrayOf(-1, 1).map { i -> line(f, (-6..6).map { wall(q, i, it / 7.0, 1.0) }, rad, 0.4) }
            return 0.3 * l.min() + 0.075 * l.sum() + 0.2 * e.min() + 0.1 * e.sum() }
        val i2 = ArrayList<DoubleArray>(); for (t in doubleArrayOf(0.2, 0.35, 0.5)) for (y in doubleArrayOf(0.3, 0.55, 0.8)) for (d in doubleArrayOf(0.003, 0.01, 0.02)) i2 += doubleArrayOf(t * W, y * b, d)
        val (q, sq) = pool.invokeAll(i2.map { i -> Callable { climb(i, doubleArrayOf(0.002, 0.003, 0.004), intArrayOf(6, 4, 2, 1), ::st) } }).map { it.get() }.maxByOrNull { it.second }!!
        log.append("ホーンの喉 幅 %.1f 高さ %.1f 深さ %.1f mm 一致 %.2f\n".format(q[0] * 2000, q[1] * 2000, q[2] * 1000, sq)); if (sq < MIN_CORNER) return null
        fun grid(r: Int, m: Int, soft: Boolean = false, at: (Double, Double) -> DoubleArray) = ScanBake.Patch(r + 1, m + 1, DoubleArray((r + 1) * (m + 1) * 3) { i -> at(i / 3 / (m + 1) / r.toDouble(), i / 3 % (m + 1) / m.toDouble())[i % 3] }, false, soft)
        fun side(a: DoubleArray, s: Int): DoubleArray { return DoubleArray(3) { a[it] * s } }
        val ps = ArrayList<Pair<ScanBake.Patch, DoubleArray>>(); val deep = q[2] + 0.7 * W   // 喉の奥は暗くて見えないので、幅の 7 割の深さとみなす
        for (su in intArrayOf(-1, 1)) { ps += grid(14, 20) { r, m -> wall(q, su, sin((2 * m - 1) * PI / 2), r) } to f.n; ps += grid(1, 20) { r, m -> val y = sin((2 * m - 1) * PI / 2); f.at(u0 + su * (W + 0.0008), v0 + y * b, r * max(0.0, z + c * sqrt(1 - y * y))) } to side(f.ex, su)
            ps += grid(4, 6, true) { r, m -> f.at(u0 + su * q[0], v0 + (2 * m - 1) * q[1], -q[2] - r * (deep - q[2])) } to side(f.ex, -su) }
        for (sv in intArrayOf(-1, 1)) { ps += grid(14, 8) { r, m -> val a = wall(q, -1, sv.toDouble(), r); val d = wall(q, 1, sv.toDouble(), r); DoubleArray(3) { a[it] + (d[it] - a[it]) * m } } to f.n; ps += grid(4, 4, true) { r, m -> f.at(u0 + (2 * m - 1) * q[0], v0 + sv * q[1], -q[2] - r * (deep - q[2])) } to side(f.ey, -sv) }
        ps += grid(6, 4, true) { r, m -> f.at(u0 + (2 * m - 1) * q[0], v0 + (2 * r - 1) * q[1], -deep) } to f.n
        return Part(listOf(doubleArrayOf(u0 - W, v0 - b), doubleArrayOf(u0 + W, v0 - b), doubleArrayOf(u0 + W, v0 + b), doubleArrayOf(u0 - W, v0 + b)), ps, null, bake = true) }

    /** 枠より奥まった板（箱の背面など）：照合で測れた高さの 6 割以上が、同じ低い値にそろう */
    private fun inset(f: F, m: ScanRelief.Map, log: StringBuilder): Part? { val raw = m.raw ?: return null; val v = raw.filter { !it.isNaN() }.sorted(); if (v.size < 0.2 * raw.size) return null
        var b = 0; var h = 0f; for (i in v.indices step max(1, v.size / 400)) { var n = i; while (n < v.size && v[n] < v[i] + 2f) n++; if (n - i > b) { b = n - i; h = v[(i + n) / 2] } }
        val share = b.toDouble() / v.size; if (share < 0.6 || h > -2.5f || h < -15f) return null
        // 枠の幅：面の縁から 2〜15 mm の、縁に平行な線がいちばんはっきり見える所
        val w = DoubleArray(4); for (s in 0..3) { var best = 0.0; for (i in 4..30) { val e = i * 0.0005; val p = if (s < 2) (-10..10).map { f.at(it / 10.0 * (f.hu - 0.012), (if (s == 0) -1 else 1) * (f.hv - e), 0.0) } else (-10..10).map { f.at((if (s == 2) -1 else 1) * (f.hu - e), it / 10.0 * (f.hv - 0.012), 0.0) }; val q = line(f, p, 1, 0.0); if (q > best) { best = q; w[s] = e } } }
        log.append("奥まった板 %.1f mm 割合 %.2f 枠の幅 %s mm\n".format(h, share, w.joinToString("/") { "%.1f".format(it * 1000) }))
        val q = listOf(doubleArrayOf(-f.hu + w[2], -f.hv + w[0]), doubleArrayOf(f.hu - w[3], -f.hv + w[0]), doubleArrayOf(f.hu - w[3], f.hv - w[1]), doubleArrayOf(-f.hu + w[2], f.hv - w[1])); val d = h / 1000.0
        fun quad(a: DoubleArray, c: DoubleArray, d0: Double, d1: Double) = ScanBake.Patch(2, 9, DoubleArray(54) { i -> val r = i / 3 / 9; val t = i / 3 % 9 / 8.0; f.at(a[0] + (c[0] - a[0]) * t, a[1] + (c[1] - a[1]) * t, if (r == 0) d0 else d1)[i % 3] }, false)
        val ps = ArrayList((0..3).map { quad(q[it], q[(it + 1) % 4], 0.0, d) to (if (it % 2 == 0) f.ey else f.ex).let { e -> DoubleArray(3) { k -> e[k] * (if (it == 0 || it == 3) 1 else -1) } } }); ps += ScanBake.Patch(13, 9, DoubleArray(13 * 27) { i -> val r = i / 27 / 12.0; val t = i / 3 % 9 / 8.0; f.at(q[0][0] + (q[1][0] - q[0][0]) * t, q[0][1] + (q[3][1] - q[0][1]) * r, d)[i % 3] }, false) to f.n; return Part(q, ps, null) }

    // ---------------------------------------------------------------- 面の切り貼り

    /** 面 id の三角形から、凸な多角形 hole（面の座標）の内側を取り除く */
    private fun cut(m: Mesh, plane: IntArray, id: Int, f: F, hole0: List<DoubleArray>): Pair<Mesh, IntArray> {
        val hole = if (hole0.indices.sumOf { val a = hole0[it]; val b = hole0[(it + 1) % hole0.size]; a[0] * b[1] - a[1] * b[0] } > 0) hole0 else hole0.reversed()
        val pos = FloatList(); for (x in m.positions) pos.add(x); var n = m.vertexCount; val idx = IntList(); val np = IntList(); val src = IntList(); for (i in 0 until n) src.add(i); val x0 = hole.minOf { it[0] }; val x1 = hole.maxOf { it[0] }; val y0 = hole.minOf { it[1] }; val y1 = hole.maxOf { it[1] }
        for (t in 0 until m.triangleCount) { val v = IntArray(3) { m.indices[t * 3 + it] }; val q = v.map { i -> val g = DoubleArray(3) { m.positions[i * 3 + it] - f.o[it] }; doubleArrayOf(dot(g, f.ex), dot(g, f.ey), dot(g, f.n)) }
            if (plane[t] != id || q.any { abs(it[2]) > 0.002 } || q.all { it[0] < x0 } || q.all { it[0] > x1 } || q.all { it[1] < y0 } || q.all { it[1] > y1 }) { idx.add(v[0], v[1], v[2]); np.add(plane[t]); continue }
            var poly: List<DoubleArray> = q; val keep = ArrayList<List<DoubleArray>>()
            for (e in hole.indices) { val a = hole[e]; val b = hole[(e + 1) % hole.size]; val nx = -(b[1] - a[1]); val ny = b[0] - a[0]; fun side(p: DoubleArray): Double { return (p[0] - a[0]) * nx + (p[1] - a[1]) * ny }
                val inn = ArrayList<DoubleArray>(); val out = ArrayList<DoubleArray>(); for (i in poly.indices) { val p = poly[i]; val r = poly[(i + 1) % poly.size]; val s = side(p); val u = side(r); if (s >= 0) inn += p; if (s <= 0) out += p; if (s * u < 0) { val w = s / (s - u); val c = DoubleArray(3) { p[it] + w * (r[it] - p[it]) }; inn += c; out += c } }
                if (out.size >= 3) keep += out; poly = inn; if (poly.size < 3) break }
            for (p in keep) { val b = n; for (c in p) { val w = f.at(c[0], c[1], c[2]); pos.add(w[0].toFloat(), w[1].toFloat(), w[2].toFloat()); src.add(v[0]); n++ }; for (i in 1 until p.size - 1) { idx.add(b, b + i, b + i + 1); np.add(id) } } }
        val s = src.toArray(); val r = Mesh(pos.toArray(), FloatArray(n * 3), IntArray(n) { m.colors[s[it]] }, FloatArray(n) { m.weights[s[it]] }, idx.toArray()); ScanSimplify.vertexNormals(r); return r to np.toArray() }

    /** 格子の面を三角形にして足す。面ごとに新しい平面の番号（写真を 1 枚で貼る単位）。向きは n（外）を向くほう */
    private fun append(m: Mesh, plane: IntArray, ps: List<Pair<ScanBake.Patch, DoubleArray>>, sg: Double): Pair<Mesh, IntArray> {
        val pos = FloatList(); for (x in m.positions) pos.add(x); var n = m.vertexCount; val idx = IntList(); for (x in m.indices) idx.add(x); val np = IntList(); for (x in plane) np.add(x); var id = (plane.maxOrNull() ?: -1) + 1
        for ((g, dir) in ps) { for (x in g.p) pos.add(x.toFloat()); val c = if (g.wrap) g.cols else g.cols - 1
            fun at(i: Int) = DoubleArray(3) { g.p[i * 3 + it] }
            var s = 0.0; for (i in 0 until g.rows - 1) for (j in 0 until c) { val a = at(i * g.cols + j); val b = at((i + 1) * g.cols + (j + 1) % g.cols); val x = at((i + 1) * g.cols + j); val y = at(i * g.cols + (j + 1) % g.cols); s += dot(ScanSurf.crossD(DoubleArray(3) { b[it] - a[it] }, DoubleArray(3) { y[it] - x[it] }), dir) }
            val flip = s * sg < 0
            for (i in 0 until g.rows - 1) for (j in 0 until c) { val a = n + i * g.cols + j; val b = n + i * g.cols + (j + 1) % g.cols; if (flip) { idx.add(a, b, a + g.cols); idx.add(b, b + g.cols, a + g.cols) } else { idx.add(a, a + g.cols, b); idx.add(b, a + g.cols, b + g.cols) }; np.add(id); np.add(id) }; n += g.rows * g.cols; id++ }
        val r = Mesh(pos.toArray(), FloatArray(n * 3), m.colors.copyOf(n), m.weights.copyOf(n), idx.toArray()); ScanSimplify.vertexNormals(r); return r to np.toArray() }

    /** 格子の法線（ScanBake と同じ 行×列）が dir を向くように、列の順をそろえる */
    private fun outward(g: ScanBake.Patch, dir: DoubleArray): ScanBake.Patch { var s = 0.0
        for (i in 0 until g.rows - 1) for (j in 0 until g.cols - 1) s += dot(ScanSurf.crossD(DoubleArray(3) { g.at(i + 1, j, it) - g.at(i, j, it) }, DoubleArray(3) { g.at(i, j + 1, it) - g.at(i, j, it) }), dir)
        return if (s >= 0) g else ScanBake.Patch(g.rows, g.cols, DoubleArray(g.p.size) { val q = it / 3; g.p[(q / g.cols * g.cols + g.cols - 1 - q % g.cols) * 3 + it % 3] }, g.wrap, g.soft) }

    /** 面の三角形の向きが n と同じなら 1、逆なら −1（箱の面の作りに合わせる） */
    private fun facing(m: Mesh, plane: IntArray, id: Int, n: DoubleArray): Double { var s = 0.0; val p = m.positions; for (t in 0 until m.triangleCount) if (plane[t] == id) { val a = m.indices[t * 3] * 3; val b = m.indices[t * 3 + 1] * 3; val c = m.indices[t * 3 + 2] * 3; s += dot(ScanSurf.crossD(DoubleArray(3) { (p[b + it] - p[a + it]).toDouble() }, DoubleArray(3) { (p[c + it] - p[a + it]).toDouble() }), n) }; return if (s >= 0) 1.0 else -1.0 }

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun len(a: DoubleArray) = sqrt(dot(a, a))
    private const val SEG = 72
}
