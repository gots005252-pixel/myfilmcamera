package com.myfilmcamera.scan3d

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.109.0：形が信頼できない所だけを、拡大した写真で測り直す（Android に依存しない）。
 * 大きな物の仕上げは 6 mm 格子・480 画素幅なので、蛇口のように細く光る物は塊につぶれるか、消える。
 *  1. 面の上の点ごとに「見える写真どうしで模様が合うか」を調べ、合わない所を集めて箱にする（合う所には手を付けない）
 *  2. 箱のまわりを写真ごとに切り出し（およそ 1 mm/画素）、奥行きを 1 画素あまりの刻みで掃引して写真どうしを合わせる
 *  3. 測れた奥行きを 2 mm 格子に積み、測れない所はなめらかさと元の形で補って面を取り出し、箱の中の元の面と入れ替える
 */
object ScanZoom {
    class Box(val lo: DoubleArray, val hi: DoubleArray) { val c get() = DoubleArray(3) { (lo[it] + hi[it]) / 2 }; val r get() = sqrt((0..2).sumOf { (hi[it] - lo[it]) * (hi[it] - lo[it]) }) / 2; fun ext() = (0..2).maxOf { hi[it] - lo[it] }
        fun hits(b: Box, g: Double) = (0..2).all { lo[it] - g < b.hi[it] && b.lo[it] - g < hi[it] } }
    /** 切り出した写真：b は明るさ（255 は写真の外）、f, cx, cy は切り出しの焦点距離と中心 */
    class Crop(val b: ByteArray, val f: Double, val cx: Double, val cy: Double, val r: FloatArray, val t: DoubleArray, val z: Double, val dir: DoubleArray)
    private fun gray(c: Crop) = FloatArray(W * W) { val v = c.b[it].toInt() and 255; if (v == 255) -1f else v.toFloat() }
    class Depth(val c: Crop, val z: FloatArray, val s: FloatArray)
    const val W = 400; const val TAU = 0.7f; const val GOOD = 0.62; const val MAX_BOXES = 3; const val MARGIN_M = 0.045; const val MIN_EXT = 0.05; const val MAX_EXT = 0.3; const val TRIS = 7000; const val MAX_VIEWS = 60

    fun run(m: Mesh, plane: IntArray?, planes: List<DoubleArray>?, cards: List<ScanCard.Card>, imgs: List<ScanRefine.Img>, hi: (Int) -> ScanRefine.Img?, threads: Int, log: StringBuilder): Pair<Mesh, IntArray?>? {
        val pool = Executors.newFixedThreadPool(max(1, threads)); var t0 = System.nanoTime(); fun lap(s: String) { val t = System.nanoTime(); log.append("拡大：$s %.1f 秒\n".format((t - t0) / 1e9)); t0 = t }
        try {
            val trust = ArrayList<FloatArray>(); val bs = regions(m, plane, cards, imgs, trust, pool, log); lap("信頼できない所 ${bs.size} か所"); if (bs.isEmpty()) return null
            val crops = List(bs.size) { ArrayList<Crop>() }
            for (i in imgs.indices) { if (bs.none { frame(imgs[i], it) != null }) continue; val im = hi(i) ?: continue; for ((k, b) in bs.withIndex()) crop(im, b)?.let { crops[k] += it } }; lap("切り出し ${crops.joinToString("/") { it.size.toString() }} 枚")
            var floor = 1e9; for (i in 1 until m.positions.size step 3) floor = min(floor, m.positions[i].toDouble())
            val pl = listOf(doubleArrayOf(0.0, 1.0, 0.0, -floor)) + (planes ?: emptyList()).filter { it[3].isFinite() }.take(5)
            var mesh = m; var ids = plane; var done = 0
            for ((k, b) in bs.withIndex()) { val cs = crops[k]; if (cs.size < 8) continue; val q0 = quality(mesh, b, imgs, pool); val sign = cards.any { c -> c.p.any { p -> (0..2).all { p[it] > b.lo[it] && p[it] < b.hi[it] } } }; if (q0 >= 0.8 && !sign) { log.append("箱 $k は模様の合う割合が %.2f なので、そのまま\n".format(q0)); crops[k].clear(); continue };  val able = cs.indices.filter { near(cs, it).size >= 3 }; val use = min(MAX_VIEWS, able.size)
                val ds = pool.invokeAll((0 until use).map { able[it * able.size / use] }.map { i -> Callable { depth(cs, i, b, pl) } }).mapNotNull { it.get() }; crops[k].clear(); lap("箱 $k 奥行き ${ds.size} 枚"); if (ds.size < 6) continue
                val z = surface(mesh, b, ds, cards, trust, pool, log) ?: continue; val r = swap(mesh, ids, b, z)
                // 測り直して、模様の合う割合がはっきり下がったら元のままにする（光る金属は正しい形でも合いにくいので 0.06 まで許す）
                val q1 = quality(r.first, b, imgs, pool); log.append("箱 $k 模様の合う割合 %.2f → %.2f\n".format(q0, q1)); if (q1 >= q0 - 0.06) { mesh = r.first; ids = r.second; done++ }; lap("箱 $k 面 ${z.triangleCount} 三角形") }
            return if (done == 0) null else mesh to ids
        } finally { pool.shutdownNow() } }

    // ---------------------------------------------------------------- 1. 信頼できない所

    /** 面の上の点（およそ 8 mm おき）：位置と外向きの法線。box があればその中の三角形だけ */
    private fun samples(m: Mesh, plane: IntArray?, area: HashMap<Int, Double>, pid: ArrayList<Int>, q: ArrayList<FloatArray>, box: Box?) { val p = m.positions
        var vol = 0.0; for (t in 0 until m.triangleCount) { val a = m.indices[t * 3] * 3; val b = m.indices[t * 3 + 1] * 3; val c = m.indices[t * 3 + 2] * 3; vol += p[a] * (p[b + 1] * p[c + 2] - p[b + 2] * p[c + 1]).toDouble() - p[a + 1] * (p[b] * p[c + 2] - p[b + 2] * p[c]) + p[a + 2] * (p[b] * p[c + 1] - p[b + 1] * p[c]) }; val sg = if (vol > 0) 1.0 else -1.0
        for (t in 0 until m.triangleCount) { val a = m.indices[t * 3] * 3; val b = m.indices[t * 3 + 1] * 3; val c = m.indices[t * 3 + 2] * 3; if (box != null && (0..2).any { k -> val g = (p[a + k] + p[b + k] + p[c + k]) / 3; g < box.lo[k] || g > box.hi[k] }) continue; val u = DoubleArray(3) { (p[b + it] - p[a + it]).toDouble() }; val v = DoubleArray(3) { (p[c + it] - p[a + it]).toDouble() }; val n = ScanSurf.crossD(u, v); val l = sqrt(dot(n, n)); if (l < 1e-9) continue; val id = plane?.get(t) ?: -1; if (id >= 0) area[id] = (area[id] ?: 0.0) + l / 2
            val k = ceil(max(sqrt(dot(u, u)), max(sqrt(dot(v, v)), sqrt((0..2).sumOf { (u[it] - v[it]) * (u[it] - v[it]) }))) / 0.008).toInt().coerceIn(1, 60)
            for (i in 0 until k) for (j in 0 until k - i) { val x = (i + 1 / 3.0) / k; val y = (j + 1 / 3.0) / k; pid += id; q += FloatArray(6) { if (it < 3) (p[a + it] + x * u[it] + y * v[it]).toFloat() else (sg * n[it - 3] / l).toFloat() } } } }

    /** 箱の中の点のうち、見える写真どうしで模様が合う割合 */
    private fun quality(m: Mesh, b: Box, imgs: List<ScanRefine.Img>, pool: ExecutorService): Double { val q = ArrayList<FloatArray>(); samples(m, null, HashMap(), ArrayList(), q, b); val zb = pool.invokeAll(imgs.map { im -> Callable { zbuffer(m, im) } }).map { it.get() }; val st = max(1, q.size / 4000)
        val a = pool.invokeAll((0 until 32).map { c -> Callable { (c * st until q.size step 32 * st).map { agree(q[it], imgs, zb) } } }).flatMap { it.get() }.filter { it >= 0 }; return if (a.size < 20) 0.0 else a.count { it >= GOOD }.toDouble() / a.size }

    private fun regions(m: Mesh, plane: IntArray?, cards: List<ScanCard.Card>, imgs: List<ScanRefine.Img>, trust: ArrayList<FloatArray>, pool: ExecutorService, log: StringBuilder): List<Box> {
        val zb = pool.invokeAll(imgs.map { im -> Callable { zbuffer(m, im) } }).map { it.get() }; val p = m.positions; val q = ArrayList<FloatArray>()   // 位置＋法線
        val area = HashMap<Int, Double>(); val pid = ArrayList<Int>(); samples(m, plane, area, pid, q, null)
        val nt = 64; val sc = pool.invokeAll((0 until nt).map { c -> Callable { (c until q.size step nt).map { it to agree(q[it], imgs, zb) } } }).flatMap { it.get() }
        // 2 cm の升に、合わない点の数を数えてつなぐ
        val cell = HashMap<Triple<Int, Int, Int>, IntArray>(); var bad = 0; var ok = 0
        for ((i, s) in sc) { if (s < 0) continue; if (s >= GOOD) ok++ else bad++; val c = cell.getOrPut(Triple(floor(q[i][0] / 0.02).toInt(), floor(q[i][1] / 0.02).toInt(), floor(q[i][2] / 0.02).toInt())) { IntArray(2) }; c[if (s < GOOD) 0 else 1]++ }
        // 信頼できる面：合う点が多い升が 40 個以上つながっている所（塊の中にたまたま合った小さな所は信じない）
        val good = cell.filter { it.value[1] >= 2 && it.value[1] > it.value[0] }.keys.toHashSet(); val gs = HashSet<Triple<Int, Int, Int>>(); val keepCells = HashSet<Triple<Int, Int, Int>>()
        for (s in good) { if (!gs.add(s)) continue; val l = group(s, good, gs); if (l.size >= 40) keepCells += l }
        // 大きな平面（300 cm² 以上）は、模様が合わない所（蛇口の陰など）も平面が続いているとみる
        for (i in q.indices) if ((area[pid[i]] ?: 0.0) >= 0.03) trust += q[i]
        for ((i, s) in sc) if (s >= GOOD && Triple(floor(q[i][0] / 0.02).toInt(), floor(q[i][1] / 0.02).toInt(), floor(q[i][2] / 0.02).toInt()) in keepCells) trust += q[i]
        val on = cell.filter { it.value[0] >= 3 && it.value[0] > it.value[1] }.keys.toHashSet(); val seen = HashSet<Triple<Int, Int, Int>>(); val out = ArrayList<Pair<Box, Int>>()
        for (s in on) { if (!seen.add(s)) continue; val l = group(s, on, seen)
            val b = Box(doubleArrayOf(l.minOf { it.first } * 0.02, l.minOf { it.second } * 0.02, l.minOf { it.third } * 0.02), doubleArrayOf(l.maxOf { it.first } * 0.02 + 0.02, l.maxOf { it.second } * 0.02 + 0.02, l.maxOf { it.third } * 0.02 + 0.02)); val n = l.sumOf { cell[it]!![0] }; if (n >= 150) out += b to n }
        log.append("模様の合う点 $ok 合わない点 $bad 集まり ${out.sortedByDescending { it.second }.take(12).joinToString { "%d(%.0f×%.0f×%.0f cm)".format(it.second, (it.first.hi[0] - it.first.lo[0]) * 100, (it.first.hi[1] - it.first.lo[1]) * 100, (it.first.hi[2] - it.first.lo[2]) * 100) }}\n")
        var top = 1e-9; for (i in 1 until p.size step 3) top = max(top, p[i].toDouble()); var low = 1e9; for (i in 1 until p.size step 3) low = min(low, p[i].toDouble())
        // 貼り紙・札の支えも形に残らないので、近くの集まりと合わせて測り直す
        val cb = cards.map { c -> Box(DoubleArray(3) { k -> c.p.minOf { it[k] } }, DoubleArray(3) { k -> c.p.maxOf { it[k] } }) to 400 }
        val l = ArrayList((out.filter { it.first.ext() in MIN_EXT..MAX_EXT && it.first.hi[1] > low + 0.05 } + cb).sortedByDescending { it.second }); var i = 0
        while (i < l.size) { var j = i + 1; while (j < l.size) { val a = l[i].first; val b = l[j].first; val u = Box(DoubleArray(3) { min(a.lo[it], b.lo[it]) }, DoubleArray(3) { max(a.hi[it], b.hi[it]) }); if (a.hits(b, 0.03) && u.ext() <= MAX_EXT) { l[i] = u to l[i].second + l[j].second; l.removeAt(j); j = i + 1 } else j++ }; i++ }
        val r = l.sortedByDescending { it.second }.take(MAX_BOXES).map { (b, _) -> Box(DoubleArray(3) { b.lo[it] - MARGIN_M }, DoubleArray(3) { b.hi[it] + MARGIN_M }) }
        // 重なる箱は、重なりのいちばん薄い軸の真ん中で分ける
        for (x in r.indices) for (y in x + 1 until r.size) { val a = r[x]; val b = r[y]; if (!a.hits(b, 0.0)) continue; val k = (0..2).minByOrNull { min(a.hi[it], b.hi[it]) - max(a.lo[it], b.lo[it]) }!!; val c = (min(a.hi[k], b.hi[k]) + max(a.lo[k], b.lo[k])) / 2; if (a.c[k] < b.c[k]) { a.hi[k] = c; b.lo[k] = c } else { a.lo[k] = c; b.hi[k] = c } }
        for (b in r) log.append("測り直す箱 %.2f..%.2f %.2f..%.2f %.2f..%.2f\n".format(b.lo[0], b.hi[0], b.lo[1], b.hi[1], b.lo[2], b.hi[2])); return r }

    private fun group(s: Triple<Int, Int, Int>, on: Set<Triple<Int, Int, Int>>, seen: HashSet<Triple<Int, Int, Int>>): ArrayList<Triple<Int, Int, Int>> { val l = arrayListOf(s); var h = 0; while (h < l.size) { val c = l[h++]; for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) { val e = Triple(c.first + dx, c.second + dy, c.third + dz); if (e in on && seen.add(e)) l += e } }; return l }

    internal fun zbuffer(m: Mesh, im: ScanRefine.Img): FloatArray { val z = FloatArray(im.w * im.h) { 1e9f }; val n = m.vertexCount; val u = FloatArray(n); val v = FloatArray(n); val d = FloatArray(n); val o = FloatArray(3)
        for (i in 0 until n) { im.pose.toCam(m.positions[i * 3], m.positions[i * 3 + 1], m.positions[i * 3 + 2], o); d[i] = o[2]; u[i] = im.k.fx * o[0] / o[2] + im.k.cx - im.k.centerOffset; v[i] = im.k.fy * o[1] / o[2] + im.k.cy - im.k.centerOffset }
        for (t in 0 until m.triangleCount) { val a = m.indices[t * 3]; val b = m.indices[t * 3 + 1]; val c = m.indices[t * 3 + 2]; if (d[a] < 0.05f || d[b] < 0.05f || d[c] < 0.05f) continue; val det = (u[b] - u[a]) * (v[c] - v[a]) - (u[c] - u[a]) * (v[b] - v[a]); if (abs(det) < 1e-6f) continue
            val x0 = max(0, min(u[a], min(u[b], u[c])).toInt()); val x1 = min(im.w - 1, max(u[a], max(u[b], u[c])).toInt() + 1); val y0 = max(0, min(v[a], min(v[b], v[c])).toInt()); val y1 = min(im.h - 1, max(v[a], max(v[b], v[c])).toInt() + 1)
            for (y in y0..y1) for (x in x0..x1) { val p = ((x - u[a]) * (v[c] - v[a]) - (u[c] - u[a]) * (y - v[a])) / det; val q = ((u[b] - u[a]) * (y - v[a]) - (x - u[a]) * (v[b] - v[a])) / det; if (p < -0.01f || q < -0.01f || p + q > 1.01f) continue
                val w = 1 / ((1 - p - q) / d[a] + p / d[b] + q / d[c]); val i = y * im.w + x; if (w < z[i]) z[i] = w } }
        return z }

    /** 点のまわり ±12 mm の模様が、見える写真どうしで合う度合い（各写真の 2 番目に合う相手との相関の中央値）。見える写真が足りなければ −1 */
    private fun agree(q: FloatArray, imgs: List<ScanRefine.Img>, zb: List<FloatArray>): Double {
        val n = DoubleArray(3) { q[3 + it].toDouble() }; val e1 = ScanSurf.unit(ScanSurf.crossD(if (abs(n[1]) < 0.9) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0), n)); val e2 = ScanSurf.crossD(n, e1); val o = FloatArray(3); val ps = ArrayList<FloatArray>()
        for ((k, im) in imgs.withIndex()) { val t = im.pose.t; val dx = t[0] - q[0]; val dy = t[1] - q[1]; val dz = t[2] - q[2]; val l = sqrt(dx * dx + dy * dy + dz * dz); if ((dx * n[0] + dy * n[1] + dz * n[2]) / l < 0.35) continue
            im.pose.toCam(q[0], q[1], q[2], o); if (o[2] < 0.05f) continue; val u = im.k.fx * o[0] / o[2] + im.k.cx - im.k.centerOffset; val v = im.k.fy * o[1] / o[2] + im.k.cy - im.k.centerOffset; if (u < 8 || v < 8 || u > im.w - 9 || v > im.h - 9 || zb[k][(v + 0.5f).toInt() * im.w + (u + 0.5f).toInt()] < o[2] - 0.012f) continue
            val a = FloatArray(49); var s = 0f; var out = false
            for (j in 0..48) { val x = (j % 7 - 3) * 0.004; val y = (j / 7 - 3) * 0.004; im.pose.toCam((q[0] + x * e1[0] + y * e2[0]).toFloat(), (q[1] + x * e1[1] + y * e2[1]).toFloat(), (q[2] + x * e1[2] + y * e2[2]).toFloat(), o); val g = bil(im.gray, im.w, im.h, im.k.fx * o[0] / o[2] + im.k.cx - im.k.centerOffset, im.k.fy * o[1] / o[2] + im.k.cy - im.k.centerOffset); if (g < 0) { out = true; break }; a[j] = g; s += g }
            if (out) continue; s /= 49; var e = 0f; for (j in 0..48) { a[j] -= s; e += a[j] * a[j] }; e = sqrt(e); if (e < 14f) continue; for (j in 0..48) a[j] /= e; ps += a }
        if (ps.size < 5) return -1.0; val b = DoubleArray(ps.size)
        for (i in ps.indices) { var m1 = -1f; var m2 = -1f; for (j in ps.indices) { if (i == j) continue; var c = 0f; for (k in 0..48) c += ps[i][k] * ps[j][k]; if (c > m1) { m2 = m1; m1 = c } else if (c > m2) m2 = c }; b[i] = m2.toDouble() }
        b.sort(); return b[b.size / 2] }

    private fun bil(g: FloatArray, w: Int, h: Int, u: Float, v: Float): Float { if (!(u >= 0f && v >= 0f) || u >= w - 1 || v >= h - 1) return -1f; val x = u.toInt(); val y = v.toInt(); val a = u - x; val b = v - y; val i = y * w + x; return (g[i] * (1 - a) + g[i + 1] * a) * (1 - b) + (g[i + w] * (1 - a) + g[i + w + 1] * a) * b }

    // ---------------------------------------------------------------- 2. 切り出しと奥行き

    /** 箱が写っていれば (u, v, 奥行き, 半径[画素]) */
    private fun frame(im: ScanRefine.Img, b: Box): DoubleArray? { val o = FloatArray(3); val c = b.c; im.pose.toCam(c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), o); if (o[2] < 0.15f) return null; val u = (im.k.fx * o[0] / o[2] + im.k.cx - im.k.centerOffset).toDouble(); val v = (im.k.fy * o[1] / o[2] + im.k.cy - im.k.centerOffset).toDouble(); val r = im.k.fx * b.r / o[2]
        return if (u + r * 0.2 < 0 || v + r * 0.2 < 0 || u - r * 0.2 > im.w || v - r * 0.2 > im.h) null else doubleArrayOf(u, v, o[2].toDouble(), r) }
    private fun crop(im: ScanRefine.Img, b: Box): Crop? { val q = frame(im, b) ?: return null; val s = 2 * q[3] / W; val g = FloatArray(W * W); val k = max(1, s.toInt()); val x0 = q[0] - q[3]; val y0 = q[1] - q[3]
        // 縮めるときは k×k 点の平均。写真の外は −1
        for (y in 0 until W) for (x in 0 until W) { var a = 0f; for (j in 0 until k) for (i in 0 until k) { val e = bil(im.gray, im.w, im.h, (x0 + (x + (i + 0.5) / k) * s - 0.5).toFloat(), (y0 + (y + (j + 0.5) / k) * s - 0.5).toFloat()); if (e < 0) { a = -1e9f; break }; a += e }; g[y * W + x] = if (a < 0) -1f else a / (k * k) }
        val t = DoubleArray(3) { im.pose.t[it].toDouble() }; val c = b.c; val d = DoubleArray(3) { c[it] - t[it] }; val l = sqrt(dot(d, d))
        return Crop(ByteArray(W * W) { if (g[it] < 0f) -1 else min(254, (g[it] + 0.5f).toInt()).toByte() }, im.k.fx / s, (im.k.cx - im.k.centerOffset - x0 + 0.5) / s - 0.5, (im.k.cy - im.k.centerOffset - y0 + 0.5) / s - 0.5, im.pose.r, t, q[2], DoubleArray(3) { d[it] / l }) }

    /** 写真 i と照合する相手：見る向きの差が 2.5〜20°（7° に近い順に 6 枚）、距離が 1.6 倍以内 */
    private fun near(cs: List<Crop>, i: Int): List<Int> { val a = cs[i]; return cs.indices.mapNotNull { j -> val g = Math.toDegrees(kotlin.math.acos(dot(a.dir, cs[j].dir).coerceIn(-1.0, 1.0))); if (j != i && g in 2.5..20.0 && cs[j].z / a.z in 0.62..1.6) j to abs(g - 7) else null }.sortedBy { it.second }.take(6).map { it.first } }

    private fun depth(cs: List<Crop>, i: Int, b: Box, planes: List<DoubleArray>): Depth? { val a = cs[i]; val R = b.r
        val nb = near(cs, i).map { cs[it] }; if (nb.size < 3) return null; val ng = nb.map { gray(it) }
        // 逆数の奥行きを、7° の視差で 1.2 画素ずつ。箱の向こう（背景）は粗く：背景が合えば、手前に何も無いと分かる
        val st = 1.2 / (a.f * 2 * 0.122 * a.z); val z0 = max(0.12, a.z - R * 0.75); val z1 = a.z + R * 0.75; val ks = ArrayList<Double>(); var k = 1 / z0; while (k > 1 / z1) { ks += k; k -= st }; while (k > 1 / (z1 * 5)) { ks += k; k -= st * 1.5 }
        val n = W * W; val best = FloatArray(n); val zz = FloatArray(n); val le = FloatArray(n); val ri = FloatArray(n); val bk = IntArray(n) { -9 }; var prev = FloatArray(n); var cur = FloatArray(n); val s1 = FloatArray(n); val wp = FloatArray(n); val zn = Zncc(gray(a))
        fun plane(nx: Double, ny: Double, nz: Double, d: Double) { s1.fill(0f); cur.fill(0f); for ((ci, c) in nb.withIndex()) { warp(a, c, ng[ci], nx, ny, nz, d, wp); zn.run(wp) { p, s -> if (s > s1[p]) { cur[p] = s1[p]; s1[p] = s } else if (s > cur[p]) cur[p] = s } }; for (p in 0 until n) cur[p] = (s1[p] + cur[p]) / 2 }
        for ((j, q) in ks.withIndex()) { plane(0.0, 0.0, 1.0, -1 / q); for (p in 0 until n) { if (bk[p] == j - 1) ri[p] = cur[p]; if (cur[p] > best[p]) { best[p] = cur[p]; bk[p] = j; le[p] = prev[p]; ri[p] = cur[p] } }; val t = prev; prev = cur; cur = t }
        for (p in 0 until n) if (bk[p] >= 0) { val e = le[p] - 2 * best[p] + ri[p]; val o = if (e < -1e-4f && bk[p] in 1 until ks.size - 1) (0.5f * (le[p] - ri[p]) / e).coerceIn(-0.5f, 0.5f) else 0f; val q = ks[bk[p]]; val s = if (bk[p] + 1 < ks.size) q - ks[bk[p] + 1] else st; zz[p] = (1 / (q - o * s)).toFloat() }
        // 地面・大きな平面は傾いて写るので、その平面そのものでも合わせる
        for ((wi, w) in planes.withIndex()) { val bonus = if (wi == 0) 0.03f else 0f; val v = DoubleArray(3) { a.r[it] * w[0] + a.r[3 + it] * w[1] + a.r[6 + it] * w[2] }; val d = w[0] * a.t[0] + w[1] * a.t[1] + w[2] * a.t[2] + w[3]; if (abs(d) < 0.03) continue; plane(v[0], v[1], v[2], d)
            for (y in 0 until W) for (x in 0 until W) { val p = y * W + x; if (cur[p] > best[p] - bonus) { val z = -d / (v[0] * (x - a.cx) / a.f + v[1] * (y - a.cy) / a.f + v[2]); if (z > 0.1 && z < 30) { zz[p] = z.toFloat(); best[p] = max(best[p], cur[p]) } } } }
        for (p in 0 until n) if (best[p] < TAU) zz[p] = 0f; ScanRefine.cleanDepth(zz, W, W, 40); return Depth(a, zz, best) }

    /** 平面 n·x+d=0（a のカメラ座標）を通して、c の写真を a の画素に写す。外は −1 */
    private fun warp(a: Crop, c: Crop, g: FloatArray, nx: Double, ny: Double, nz: Double, d: Double, out: FloatArray) { val R = DoubleArray(9); for (i in 0..2) for (j in 0..2) R[i * 3 + j] = (0..2).sumOf { c.r[it * 3 + i].toDouble() * a.r[it * 3 + j] }; val t = DoubleArray(3) { i -> (0..2).sumOf { c.r[it * 3 + i] * (a.t[it] - c.t[it]) } }; val nn = doubleArrayOf(nx, ny, nz)
        val h = DoubleArray(9) { R[it] - t[it / 3] * nn[it % 3] / d }
        for (y in 0 until W) { val yy = (y - a.cy) / a.f; var x0 = h[0] * (-a.cx / a.f) + h[1] * yy + h[2]; var y0 = h[3] * (-a.cx / a.f) + h[4] * yy + h[5]; var z0 = h[6] * (-a.cx / a.f) + h[7] * yy + h[8]; val dx = h[0] / a.f; val dy = h[3] / a.f; val dz = h[6] / a.f; var p = y * W
            for (x in 0 until W) { val q = c.f / z0; val u = (x0 * q + c.cx).toFloat(); val v = (y0 * q + c.cy).toFloat(); x0 += dx; y0 += dy; z0 += dz
                if (z0 <= 0.0 || !(u >= 0f && v >= 0f && u < W - 1 && v < W - 1)) { out[p++] = -1f; continue }; val iu = u.toInt(); val iv = v.toInt(); val i = iv * W + iu; val g0 = g[i]; val g1 = g[i + 1]; val g2 = g[i + W]; val g3 = g[i + W + 1]; if (g0 < 0f || g1 < 0f || g2 < 0f || g3 < 0f) { out[p++] = -1f; continue }; val e = u - iu; val f = v - iv; out[p++] = (g0 + (g1 - g0) * e) * (1 - f) + (g2 + (g3 - g2) * e) * f } } }

    /** 9×9 の正規化相関。a の側の和は 1 度だけ作る */
    private class Zncc(val a: FloatArray) { val R = 4; val N = 81f; val ma = FloatArray(W * W); val va = FloatArray(W * W); val cb = FloatArray(W); val cbb = FloatArray(W); val cab = FloatArray(W); val cn = IntArray(W)
        init { for (y in R until W - R) for (x in R until W - R) { var s = 0f; var q = 0f; var o = false; for (j in -R..R) for (i in -R..R) { val v = a[(y + j) * W + x + i]; if (v < 0f) o = true; s += v; q += v * v }; val p = y * W + x; ma[p] = s / N; va[p] = if (o) 0f else q / N - ma[p] * ma[p] } }
        inline fun run(b: FloatArray, put: (Int, Float) -> Unit) { cb.fill(0f); cbb.fill(0f); cab.fill(0f); cn.fill(0)
            for (y in 0 until W) { val r = y * W; for (x in 0 until W) { val v = b[r + x]; if (v < 0f) cn[x]++ else { cb[x] += v; cbb[x] += v * v; cab[x] += v * a[r + x] } }
                if (y > 2 * R) { val o = r - (2 * R + 1) * W; for (x in 0 until W) { val v = b[o + x]; if (v < 0f) cn[x]-- else { cb[x] -= v; cbb[x] -= v * v; cab[x] -= v * a[o + x] } } }; if (y < 2 * R) continue
                var sb = 0f; var sbb = 0f; var sab = 0f; var c = 0; val m = r - R * W
                for (x in 0 until W) { sb += cb[x]; sbb += cbb[x]; sab += cab[x]; c += cn[x]; if (x > 2 * R) { val o = x - 2 * R - 1; sb -= cb[o]; sbb -= cbb[o]; sab -= cab[o]; c -= cn[o] }; if (x < 2 * R || c > 0) continue
                    val p = m + x - R; if (va[p] < 15f) continue; val mb = sb / N; val vb = max(1f, sbb / N - mb * mb); val s = (sab / N - ma[p] * mb) / sqrt(va[p] * vb); if (s > 0f) put(p, s) } } } }

    // ---------------------------------------------------------------- 3. 格子に積んで面にする

    private fun surface(m: Mesh, b: Box, ds: List<Depth>, cards: List<ScanCard.Card>, trust: List<FloatArray>, pool: ExecutorService, log: StringBuilder): Mesh? {
        val vox = max(0.002, b.ext() / 150); val lo = IntArray(3) { floor(b.lo[it] / vox).toInt() }; val n = IntArray(3) { ceil(b.hi[it] / vox).toInt() - lo[it] + 1 }; val nx = n[0]; val ny = n[1]; val nz = n[2]; val sz = nx * ny * nz; val f = FloatArray(sz); val w = FloatArray(sz); val hit = ByteArray(sz); val tr = 3 * vox
        fun par(k: Int, g: (Int) -> Unit) { pool.invokeAll((0 until k).map { Callable { g(it) } }).forEach { it.get() } }
        par(nz) { z -> for (y in 0 until ny) for (x in 0 until nx) { val X = (x + lo[0] + 0.5) * vox; val Y = (y + lo[1] + 0.5) * vox; val Z = (z + lo[2] + 0.5) * vox; var s = 0f; var q = 0f; var h = 0
            for (d in ds) { val c = d.c; val r = c.r; val dx = X - c.t[0]; val dy = Y - c.t[1]; val dz = Z - c.t[2]; val zc = dx * r[2] + dy * r[5] + dz * r[8]; if (zc < 0.05) continue; val u = ((dx * r[0] + dy * r[3] + dz * r[6]) / zc * c.f + c.cx + 0.5).toInt(); val v = ((dx * r[1] + dy * r[4] + dz * r[7]) / zc * c.f + c.cy + 0.5).toInt(); if (u < 4 || v < 4 || u >= W - 4 || v >= W - 4) continue
                val p = v * W + u; val zd = d.z[p]; if (zd <= 0f) continue; val e = ((zd - zc) / tr).toFloat(); if (e < -1f) continue; if (abs(e) < 0.6f) h++; val g = (d.s[p] - TAU + 0.05f) * (if (e < 0f) 1 + 0.8f * e else if (e < 1.5f) 1f else 0.5f); s += g * min(1f, e); q += g }
            val i = (z * ny + y) * nx + x; hit[i] = min(h, 100).toByte(); w[i] = min(1f, q / 0.6f); f[i] = if (q > 1e-6f) s / q else 0f } }
        // 貼り紙・札そのものは別に四隅から作るので、その面の前後 8 mm は空にする
        for (c in cards) { val u = DoubleArray(3) { c.p[1][it] - c.p[0][it] }; val v = DoubleArray(3) { c.p[3][it] - c.p[0][it] }; val uu = dot(u, u); val vv = dot(v, v)
            par(nz) { z -> for (y in 0 until ny) for (x in 0 until nx) { val d = doubleArrayOf((x + lo[0] + 0.5) * vox - c.p[0][0], (y + lo[1] + 0.5) * vox - c.p[0][1], (z + lo[2] + 0.5) * vox - c.p[0][2]); val a = dot(d, u) / uu; val e = dot(d, v) / vv; if (abs(dot(d, c.n)) < 0.008 && a > -0.05 && a < 1.05 && e > -0.05 && e < 1.05) { val i = (z * ny + y) * nx + x; f[i] = 1f; w[i] = 1f } } } }
        val pr = occupancy(m, lo, n, vox); val pf = ScanRefine.smoothField(FloatArray(sz) { if (pr[it]) -1f else 1f }, n, 1.2f); 
        // 細い管は映り込みで途切れ途切れにしか測れないので、測れた点から骨組みと太さを求め、その中は中身があるとする
        val tr1 = BooleanArray(sz); for (q in trust) { val x = floor(q[0] / vox).toInt() - lo[0]; val y = floor(q[1] / vox).toInt() - lo[1]; val z = floor(q[2] / vox).toInt() - lo[2]; if (x in 0 until nx && y in 0 until ny && z in 0 until nz) tr1[(z * ny + y) * nx + x] = true }; val dt = if (tr1.any { it }) ScanTube.edt(tr1, n) else FloatArray(sz) { 1e6f }
        for (b1 in ScanTube.bones(f, w, hit, n, lo, vox, dt, log)) par(nz) { z -> for (y in 0 until ny) for (x in 0 until nx) { val X = (x + lo[0] + 0.5) * vox; val Y = (y + lo[1] + 0.5) * vox; val Z = (z + lo[2] + 0.5) * vox; val d = b1.dist(X, Y, Z); if (d < 0) { val i = (z * ny + y) * nx + x; val k = min(1.5f, (-d / 0.002).toFloat()); f[i] = (f[i] * w[i] - k) / (w[i] + k); w[i] += k } } }
        val g = FloatArray(sz) { if (w[it] > 0.1f) f[it] else pf[it] }
        // Σ w(F−f)² ＋ λ|∇F|² ＋ μ(F−元の形)²：箱のふちでは μ を強くして、元の面につなぐ
        for (it in 0 until 80) for (c in 0..1) par(nz) { z -> for (y in 0 until ny) for (x in (y + z + c) % 2 until nx step 2) { val i = (z * ny + y) * nx + x; val e = min(min(min(x, nx - 1 - x), min(y, ny - 1 - y)), min(z, nz - 1 - z)); if (e == 0) { g[i] = pf[i]; continue }; val mu = if (e < 5) (5 - e) * 0.4f else if (dt[i] < 0.006 / vox) 0.6f else MU
            g[i] = (w[i] * f[i] + LAMBDA * (g[i - 1] + g[i + 1] + g[i - nx] + g[i + nx] + g[i - nx * ny] + g[i + nx * ny]) + mu * pf[i]) / (w[i] + 6 * LAMBDA + mu) } }
        val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = vox.toFloat(), voxelMaxM = vox.toFloat(), depthMaxM = 3f, maxVoxels = 12_000_000), FloatArray(3) { b.c[it].toFloat() }, b.ext().toFloat())
        val mm = (tr * 1000).toFloat(); ScanRefine.writeField(t, FloatArray(sz) { -g[it] * mm }, lo, n, 0.7f); val s = parts(SurfaceNets.extract(t, false, ScanParams.EXTRACT_MIN_WEIGHT), 400); if (s.triangleCount < 200) return null; ScanRefine.smoothMesh(s, 6); return ScanSimplify.run(s, TRIS) }
    const val LAMBDA = 0.12f; const val MU = 0.004f

    /** 元の面の内側か：3 方向の光線の偶奇の多数決（小さな継ぎ目があっても破れない） */
    private fun occupancy(m: Mesh, lo: IntArray, n: IntArray, vox: Double): BooleanArray { val v = ByteArray(n[0] * n[1] * n[2]); val st = intArrayOf(1, n[0], n[0] * n[1]); val p = m.positions
        for (ax in 0..2) { val a = (ax + 1) % 3; val b = (ax + 2) % 3; val hit = HashMap<Int, FloatList>()
            for (t in 0 until m.triangleCount) { val q = Array(3) { j -> val i = m.indices[t * 3 + j] * 3; doubleArrayOf(p[i + a] / vox - lo[a] - 0.5003, p[i + b] / vox - lo[b] - 0.5007, p[i + ax] / vox - lo[ax] - 0.5) }; val det = (q[1][0] - q[0][0]) * (q[2][1] - q[0][1]) - (q[2][0] - q[0][0]) * (q[1][1] - q[0][1]); if (abs(det) < 1e-12) continue
                for (y in max(0, ceil(q.minOf { it[1] }).toInt())..min(n[b] - 1, floor(q.maxOf { it[1] }).toInt())) for (x in max(0, ceil(q.minOf { it[0] }).toInt())..min(n[a] - 1, floor(q.maxOf { it[0] }).toInt())) { val s = ((x - q[0][0]) * (q[2][1] - q[0][1]) - (q[2][0] - q[0][0]) * (y - q[0][1])) / det; val r = ((q[1][0] - q[0][0]) * (y - q[0][1]) - (x - q[0][0]) * (q[1][1] - q[0][1])) / det; if (s < 0 || r < 0 || s + r > 1) continue; hit.getOrPut(y * n[a] + x) { FloatList() }.add((q[0][2] + s * (q[1][2] - q[0][2]) + r * (q[2][2] - q[0][2])).toFloat()) } }
            for ((k, l) in hit) { val h = l.toArray(); h.sort(); val base = (k % n[a]) * st[a] + (k / n[a]) * st[b]; var j = 0; for (z in 0 until n[ax]) { while (j < h.size && h[j] < z) j++; if (j % 2 == 1) v[base + z * st[ax]]++ } } }
        return BooleanArray(v.size) { v[it] >= 2 } }

    /** つながった塊のうち、三角形が min より少ないものを捨てる */
    private fun parts(m: Mesh, min: Int): Mesh { val r = IntArray(m.vertexCount) { it }; fun find(a: Int): Int { var x = a; while (r[x] != x) { r[x] = r[r[x]]; x = r[x] }; return x }
        for (t in 0 until m.triangleCount) { val a = find(m.indices[t * 3]); r[find(m.indices[t * 3 + 1])] = a; r[find(m.indices[t * 3 + 2])] = a }; val c = IntArray(r.size); for (t in 0 until m.triangleCount) c[find(m.indices[t * 3])]++
        val o = IntList(); for (t in 0 until m.triangleCount) if (c[find(m.indices[t * 3])] >= min) o.add(m.indices[t * 3], m.indices[t * 3 + 1], m.indices[t * 3 + 2]); return Mesh(m.positions, m.normals, m.colors, m.weights, o.toArray()) }

    /** 箱の中の元の面を切り取り（ふちは 1.5 格子ぶん重ねる）、測り直した面 z を足す */
    private fun swap(m: Mesh, plane: IntArray?, b: Box, z: Mesh): Pair<Mesh, IntArray?> { val g = 1.5 * max(0.002, b.ext() / 150); val l = DoubleArray(3) { b.lo[it] + g }; val h = DoubleArray(3) { b.hi[it] - g }; val p = m.positions; val pos = FloatList(); for (x in p) pos.add(x); val col = IntList(); for (c in m.colors) col.add(c); val idx = IntList(); val ids = IntList(); var n = m.vertexCount
        for (t in 0 until m.triangleCount) { val v = IntArray(3) { m.indices[t * 3 + it] }; val id = plane?.get(t) ?: -1; if ((0..2).any { k -> v.all { p[it * 3 + k] <= l[k] } || v.all { p[it * 3 + k] >= h[k] } }) { idx.add(v[0], v[1], v[2]); ids.add(id); continue }
            var poly = v.map { i -> DoubleArray(3) { p[i * 3 + it].toDouble() } }; val keep = ArrayList<List<DoubleArray>>()
            for (e in 0..5) { val k = e / 2; fun side(q: DoubleArray): Double { return if (e % 2 == 0) q[k] - l[k] else h[k] - q[k] }; val i0 = ArrayList<DoubleArray>(); val o0 = ArrayList<DoubleArray>()
                for (i in poly.indices) { val a = poly[i]; val c = poly[(i + 1) % poly.size]; val s = side(a); val u = side(c); if (s >= 0) i0 += a; if (s <= 0) o0 += a; if (s * u < 0) { val w = s / (s - u); val x = DoubleArray(3) { a[it] + w * (c[it] - a[it]) }; i0 += x; o0 += x } }; if (o0.size >= 3) keep += o0; poly = i0; if (poly.size < 3) break }
            if (poly.size < 3) { idx.add(v[0], v[1], v[2]); ids.add(id); continue }
            for (q in keep) { for (c in q) { pos.add(c[0].toFloat(), c[1].toFloat(), c[2].toFloat()); col.add(m.colors[v[0]]) }; for (i in 1 until q.size - 1) { idx.add(n, n + i, n + i + 1); ids.add(id) }; n += q.size } }
        // SurfaceNets の向きは元の面も同じ（ScanPlanes・ScanBox は向きを変えない）ので、そのまま足す
        for (x in z.positions) pos.add(x); for (c in z.colors) col.add(c); for (x in z.indices) idx.add(x + n); repeat(z.triangleCount) { ids.add(-1) }; n += z.vertexCount
        val r = Mesh(pos.toArray(), FloatArray(n * 3), col.toArray(), FloatArray(n) { 1f }, idx.toArray()); ScanSimplify.vertexNormals(r); return r to plane?.let { ids.toArray() } }

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

