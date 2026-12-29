package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.108.0：貼り紙・札・板（薄い四角形）を見いだす（Android に依存しない）。
 * 厚みのない板は、輪郭の交わりにも深度の積み上げにも残らず、後ろの面に溶ける（水道の「使用不可」の札）。
 * 写真ごとに明るく一様な四角形を探し、4 隅が多くの写真で同じ 3D の点になるものだけを板とする。文字は写真から貼る
 */
object ScanCard {
    const val TRIS = 32   // attach が板の片面に使う三角形の数
    /** 4 隅（表から見て時計回り）、表の向き、合った写真の数、残り [画素] */
    class Card(val p: Array<DoubleArray>, val n: DoubleArray, val views: Int, val rms: Double)
    /** 1 枚の写真の四角形（8 値、画素、時計回り）と、画素→視線の内部の値 */
    class Quads(val list: List<DoubleArray>, val k: Intrinsics, val pose: Pose)
    const val WIDTH = 960; const val MIN_VIEWS = 6; const val TOL = 5.0

    /** 明るさの下限を変えて探す（白い札は、後ろの骨材・コンクリートの明るい所と、低いしきい値ではつながってしまう） */
    fun detect(im: ScanRefine.Img): Quads { val out = ArrayList<DoubleArray>()
        // 白に近い画素の明るさ（色の付いた画素は 0）
        val v = ByteArray(im.w * im.h) { val c = im.rgb[it]; val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255; val lo = min(r, min(g, b)); (if (max(r, max(g, b)) - lo < 45) lo else 0).toByte() }
        for (t in intArrayOf(150, 175, 195, 215, 232)) for (q in detect(v, im.w, im.h, t)) if (out.none { o -> (0..7).all { abs(o[it] - q[it]) < 4 } }) out += q
        return Quads(out, im.k, im.pose) }
    /** 5×5 の中の数が need 以上の画素（端の 2 画素は false）。列ごとの数を足し引きして数える */
    private fun box(a: BooleanArray, w: Int, h: Int, need: Int): BooleanArray { val o = BooleanArray(w * h); val col = IntArray(w); for (y in 0 until min(4, h)) for (x in 0 until w) if (a[y * w + x]) col[x]++
        for (y in 2 until h - 2) { val add = (y + 2) * w; val del = (y - 3) * w; for (x in 0 until w) { if (a[add + x]) col[x]++; if (y > 2 && a[del + x]) col[x]-- }
            var n = col[0] + col[1] + col[2] + col[3]; for (x in 2 until w - 2) { n += col[x + 2]; if (x > 2) n -= col[x - 3]; o[y * w + x] = n >= need } }
        return o }
    private fun detect(v: ByteArray, w: Int, h: Int, level: Int): List<DoubleArray> {
        // 骨材・葉の明るい粒を外す（開く処理、半径 2）
        val a = box(box(BooleanArray(w * h) { (v[it].toInt() and 255) > level }, w, h, 25), w, h, 1); val lab = IntArray(w * h); val st = IntArray(w * h); var id = 0; val out = ArrayList<DoubleArray>(); val lo = IntArray(h); val hi = IntArray(h)
        for (s in a.indices) { if (!a[s] || lab[s] != 0) continue; id++; var q = 0; st[q++] = s; lab[s] = id; var n = 0; var edge = false; lo.fill(w); hi.fill(-1)
            while (q > 0) { val i = st[--q]; val x = i % w; val y = i / w; n++; if (x < 3 || y < 3 || x > w - 4 || y > h - 4) { edge = true }; if (x < lo[y]) lo[y] = x; if (x > hi[y]) hi[y] = x
                if (x > 0 && a[i - 1] && lab[i - 1] == 0) { lab[i - 1] = id; st[q++] = i - 1 }; if (x < w - 1 && a[i + 1] && lab[i + 1] == 0) { lab[i + 1] = id; st[q++] = i + 1 }; if (y > 0 && a[i - w] && lab[i - w] == 0) { lab[i - w] = id; st[q++] = i - w }; if (y < h - 1 && a[i + w] && lab[i + w] == 0) { lab[i + w] = id; st[q++] = i + w } }
            if (edge || n < 500 || n > w * h / 6) continue
            val hull = ScanFloorHull.of((0 until h).filter { hi[it] >= 0 }.flatMap { y -> listOf(doubleArrayOf(lo[y].toDouble(), y.toDouble()), doubleArrayOf(hi[y].toDouble(), y.toDouble())) }); val ha = area(hull); if (n < 0.62 * ha) continue
            val quad = four(hull) ?: continue; if (ha < 0.86 * area(quad)) continue
            if ((0..3).any { hypot(quad[it][0] - quad[(it + 1) % 4][0], quad[it][1] - quad[(it + 1) % 4][1]) < 14 }) continue
            val cw = if (signed(quad) > 0) quad else quad.reversed(); out += DoubleArray(8) { cw[it / 2][it % 2] } }
        return out
    }

    fun search(n: Int, hi: (Int) -> ScanRefine.Img?, center: FloatArray, size: Float, floorY: Float, log: StringBuilder): List<Card> =
        find(java.util.stream.IntStream.range(0, n).parallel().mapToObj { i -> hi(i)?.let { quads(it) } }.collect(java.util.stream.Collectors.toList()).filterNotNull(), center, size, floorY, log)
    /** 大きな写真は半分に縮めて探す */
    fun quads(im: ScanRefine.Img): Quads =
        if (im.w <= WIDTH * 5 / 4) detect(im) else { val w = im.w / 2; val h = im.h / 2; val c = IntArray(w * h) { q -> val a = (q / w * 2) * im.w + q % w * 2; val p = im.rgb; var o = 0; for (s in intArrayOf(16, 8, 0)) o = o or ((((p[a] shr s) and 255) + ((p[a + 1] shr s) and 255) + ((p[a + im.w] shr s) and 255) + ((p[a + im.w + 1] shr s) and 255)) / 4 shl s); o }
            detect(ScanRefine.Img(w, h, FloatArray(0), c, im.k.scaled(w, h), im.pose)) }

    /** 凸な多角形の辺を、のばして 1 本ずつ減らし（増える面積の少ない順）、四角形にする */
    private fun four(p0: List<DoubleArray>): List<DoubleArray>? { val p = p0.toMutableList(); if (p.size < 4) return null
        while (p.size > 4) { var b = 1e18; var bi = -1; var bx = doubleArrayOf(0.0, 0.0); val n = p.size
            for (i in 0 until n) { val a = p[(i + n - 1) % n]; val c = p[i]; val d = p[(i + 1) % n]; val e = p[(i + 2) % n]; val ux = c[0] - a[0]; val uy = c[1] - a[1]; val vx = d[0] - e[0]; val vy = d[1] - e[1]; val den = ux * vy - uy * vx; if (abs(den) < 1e-9) continue
                val t = ((d[0] - c[0]) * vy - (d[1] - c[1]) * vx) / den; val s = ((d[0] - c[0]) * uy - (d[1] - c[1]) * ux) / den; if (t < 0 || s < 0) continue; val x = doubleArrayOf(c[0] + t * ux, c[1] + t * uy); val g = abs((c[0] - x[0]) * (d[1] - x[1]) - (c[1] - x[1]) * (d[0] - x[0])); if (g < b) { b = g; bi = i; bx = x } }
            if (bi < 0) return null; val j = (bi + 1) % n; p[bi] = bx; p.removeAt(j) }
        return p }
    private fun signed(p: List<DoubleArray>) = p.indices.sumOf { val q = p[(it + 1) % p.size]; p[it][0] * q[1] - q[0] * p[it][1] } / 2
    private fun area(p: List<DoubleArray>) = abs(signed(p))

    private fun ray(q: Quads, x: Double, y: Double): DoubleArray { val a = (x + q.k.centerOffset - q.k.cx) / q.k.fx; val b = (y + q.k.centerOffset - q.k.cy) / q.k.fy; val r = q.pose.r; return ScanSurf.unit(DoubleArray(3) { r[it * 3] * a + r[it * 3 + 1] * b + r[it * 3 + 2] }) }
    private val tmp = FloatArray(3)
    private fun proj(q: Quads, p: DoubleArray): DoubleArray? { q.pose.toCam(p[0].toFloat(), p[1].toFloat(), p[2].toFloat(), tmp); if (tmp[2] < 0.05f) return null; return doubleArrayOf((q.k.fx * tmp[0] / tmp[2] + q.k.cx - q.k.centerOffset).toDouble(), (q.k.fy * tmp[1] / tmp[2] + q.k.cy - q.k.centerOffset).toDouble()) }
    private class Use(val q: Quads, val c: DoubleArray, val s: Int)
    private fun solve(us: List<Use>): Array<DoubleArray>? { val o = Array(4) { DoubleArray(3) }
        for (j in 0..3) { val a = DoubleArray(9); val b = DoubleArray(3); for (u in us) { val i = (j + u.s) % 4; val r = ray(u.q, u.c[i * 2], u.c[i * 2 + 1]); for (x in 0..2) for (y in 0..2) { val m = (if (x == y) 1.0 else 0.0) - r[x] * r[y]; a[x * 3 + y] += m; b[x] += m * u.q.pose.t[y] } }; o[j] = ScanBA.solve(a, b, 3) ?: return null }; return o }
    /** v0.126.0：1 つ目の角だけ先に確かめる。2 本の視線の間がいちばん近づく所の隙間が、許す画素のずれ（TOL を 2 枚分）より大きければ、四隅を解いても必ず外れる */
    private fun meets(a: Quads, c: DoubleArray, s: Int, b: Quads, d: DoubleArray, t: Int): Boolean {
        val i = s % 4; val j = t % 4; val r = ray(a, c[i * 2], c[i * 2 + 1]); val q = ray(b, d[j * 2], d[j * 2 + 1]); val wx = (b.pose.t[0] - a.pose.t[0]).toDouble(); val wy = (b.pose.t[1] - a.pose.t[1]).toDouble(); val wz = (b.pose.t[2] - a.pose.t[2]).toDouble()
        val nx = r[1] * q[2] - r[2] * q[1]; val ny = r[2] * q[0] - r[0] * q[2]; val nz = r[0] * q[1] - r[1] * q[0]; val l = nx * nx + ny * ny + nz * nz; if (l < 1e-6) return true
        val gap = abs(wx * nx + wy * ny + wz * nz) / sqrt(l); val ta = ((wy * q[2] - wz * q[1]) * nx + (wz * q[0] - wx * q[2]) * ny + (wx * q[1] - wy * q[0]) * nz) / l; val tb = ((wy * r[2] - wz * r[1]) * nx + (wz * r[0] - wx * r[2]) * ny + (wx * r[1] - wy * r[0]) * nz) / l
        return ta > 0 && tb > 0 && gap <= 1.5 * TOL * (ta / a.k.fx + tb / b.k.fx) }
    private fun err(q: Quads, c: DoubleArray, s: Int, p: Array<DoubleArray>): Double { var e = 0.0; for (j in 0..3) { val x = proj(q, p[j]) ?: return 99.0; val i = (j + s) % 4; e = max(e, hypot(x[0] - c[i * 2], x[1] - c[i * 2 + 1])) }; return e }

    /** 箱の中の板。size：箱の一辺、floorY：床（床の敷石・タイルは板とみなさない） */
    fun find(qs: List<Quads>, center: FloatArray, size: Float, floorY: Float, log: StringBuilder): List<Card> {
        val all = qs.filter { it.list.isNotEmpty() }; log.append("四角形 写真 ${all.size} 枚 ${all.sumOf { it.list.size }} 個\n"); val out = ArrayList<Card>(); val used = HashSet<DoubleArray>()
        while (out.size < 4) { var best = emptyList<Use>()
            for (i in all.indices) for (j in i + 1 until all.size) for (c in all[i].list) for (d in all[j].list) { if (c in used || d in used) continue
                for (s in 0..3) { if (!meets(all[i], c, 0, all[j], d, s)) continue; val p = solve(listOf(Use(all[i], c, 0), Use(all[j], d, s))) ?: continue; if (!shape(p, center, size, floorY)) continue; if (err(all[i], c, 0, p) > TOL || err(all[j], d, s, p) > TOL) continue
                    val u = all.mapNotNull { q -> q.list.filter { it !in used }.flatMap { e -> (0..3).map { Use(q, e, it) } }.minByOrNull { err(q, it.c, it.s, p) }?.takeIf { err(q, it.c, it.s, p) < 2 * TOL } }; if (u.size > best.size) best = u } }
            if (best.size < MIN_VIEWS) break; var p = solve(best) ?: break; repeat(3) { val k = best.filter { err(it.q, it.c, it.s, p) < 1.6 * TOL }; if (k.size >= MIN_VIEWS) { best = k; p = solve(k) ?: p } }
            used += best.map { it.c }
            // 見る向きの広がり（平行な写真だけでは位置が決まらない）
            val f = best.map { u -> ScanSurf.unit(DoubleArray(3) { u.q.pose.t[it] - p[0][it] }) }; val spread = f.maxOf { a -> f.minOf { b -> (0..2).sumOf { a[it] * b[it] } } .let { Math.toDegrees(kotlin.math.acos(it.coerceIn(-1.0, 1.0))) } }
            val e = best.map { err(it.q, it.c, it.s, p) }.average(); if (!shape(p, center, size, floorY) || spread < 15) continue
            // 札は風で少し動くので、同じ札が少しずれてもう一度見つかる。写真の多い方だけにする
            val mid = DoubleArray(3) { k -> p.sumOf { it[k] } / 4 }; if (out.any { o -> len(DoubleArray(3) { k -> o.p.sumOf { it[k] } / 4 - mid[k] }) < 0.5 * len(sub(p[2], p[0])) }) continue
            // 表の向き：写真で時計回りに見える側
            val n0 = ScanSurf.unit(ScanSurf.crossD(sub(p[2], p[0]), sub(p[3], p[1]))); val n = if ((0..2).sumOf { n0[it] * f[0][it] } > 0) n0 else DoubleArray(3) { -n0[it] }
            out += Card(p, n, best.size, e); log.append("板 %.0f×%.0f mm 写真 %d 枚 残り %.1f px 向きの広がり %.0f° 中心 %s\n".format(java.util.Locale.US, len(sub(p[1], p[0])) * 1000, len(sub(p[2], p[1])) * 1000, best.size, e, spread, (0..2).joinToString(",") { k -> "%.0f".format(java.util.Locale.US, p.sumOf { it[k] } / 4 * 1000) })) }
        return out
    }

    /** 長方形らしく（向かい合う辺・対角線がそろい、平ら）、箱の中で、床に貼り付いていない */
    private fun shape(p: Array<DoubleArray>, c: FloatArray, size: Float, floorY: Float): Boolean {
        val e = DoubleArray(4) { len(sub(p[(it + 1) % 4], p[it])) }; if (e.min() < 0.05 * size || e.max() > 0.7 * size) return false
        fun off(a: Double, b: Double): Double { return abs(a - b) / max(a, b) }
        if (off(e[0], e[2]) > 0.15 || off(e[1], e[3]) > 0.15 || off(len(sub(p[2], p[0])), len(sub(p[3], p[1]))) > 0.12) return false
        if (p.any { q -> (0..2).any { abs(q[it] - c[it]) > 0.6 * size } } || p.maxOf { it[1] } < floorY + 0.06 * size) return false
        val n = ScanSurf.unit(ScanSurf.crossD(sub(p[1], p[0]), sub(p[2], p[0]))); return abs((0..2).sumOf { n[it] * (p[3][it] - p[0][it]) }) < 0.12 * e.min() }

    /**
     * 面 m に板を足す（厚み 2 mm、表・裏）。板の手前に出ている面（板の像が溶け込んだ凸凹）は、板の 4 mm 後ろへ押し込む。
     * もともと面の上にぴったり貼られているもの（ラベル）は、面の写真で足りるので足さない
     */
    fun attach(m: Mesh, plane: IntArray?, cards: List<Card>, log: StringBuilder): Pair<Mesh, IntArray?> {
        var pos = m.positions; var idx = m.indices; var pl = plane; val add = ArrayList<FloatArray>(); val f = ArrayList<Int>(); var next = pos.size / 3
        // 三角形の向き（外向きか内向きか）は元の面に合わせる（写真を貼るとき、面全体で多い方を外とみなすため）
        var vol = 0.0; for (t in 0 until idx.size / 3) { val a = idx[t * 3] * 3; val b = idx[t * 3 + 1] * 3; val c = idx[t * 3 + 2] * 3; vol += pos[a] * (pos[b + 1] * pos[c + 2] - pos[b + 2] * pos[c + 1]).toDouble() - pos[a + 1] * (pos[b] * pos[c + 2] - pos[b + 2] * pos[c]) + pos[a + 2] * (pos[b] * pos[c + 1] - pos[b + 1] * pos[c]) }
        val outward = vol > 0
        for (c in cards) { val u = sub(c.p[1], c.p[0]); val v = sub(c.p[3], c.p[0]); val lu = len(u); val lv = len(v); val mg = 0.03
            fun uv(i: Int): DoubleArray { val d = DoubleArray(3) { pos[i * 3 + it] - c.p[0][it] }; return doubleArrayOf(dot(d, u) / (lu * lu), dot(d, v) / (lv * lv), dot(d, c.n)) }
            pos = if (pos === m.positions) pos.copyOf() else pos; var push = 0
            for (i in 0 until pos.size / 3) { val q = uv(i); if (q[0] < -mg || q[1] < -mg || q[0] > 1 + mg || q[1] > 1 + mg || q[2] < -0.004 || q[2] > 0.25 * min(lu, lv)) continue; for (k in 0..2) pos[i * 3 + k] -= ((q[2] + 0.004) * c.n[k]).toFloat(); push++ }
            // 2 分割ずつの格子（写真を貼る三角形が大きくなりすぎないように）
            val g = 4; for (side in 0..1) { val b = next; for (y in 0..g) for (x in 0..g) { val s = x / g.toDouble(); val t = y / g.toDouble()
                add += FloatArray(3) { k -> ((1 - t) * ((1 - s) * c.p[0][k] + s * c.p[1][k]) + t * ((1 - s) * c.p[3][k] + s * c.p[2][k]) + (if (side == 0) 0.001 else -0.001) * c.n[k]).toFloat() }; next++ }
                val flip = ((dot(ScanSurf.crossD(u, v), c.n) > 0) != (side == 0)) == outward
                for (y in 0 until g) for (x in 0 until g) { val a = b + y * (g + 1) + x; val q = intArrayOf(a, a + 1, a + g + 2, a, a + g + 2, a + g + 1); if (flip) for (t in 0..1) { val z = q[t * 3 + 1]; q[t * 3 + 1] = q[t * 3 + 2]; q[t * 3 + 2] = z }; f += q.toList() } }
            log.append("板を足した（押し込んだ頂点 $push）\n") }
        val np = pos.copyOf(next * 3); add.forEachIndexed { i, a -> a.copyInto(np, m.positions.size + i * 3) }; val ni = idx + f.toIntArray(); val nv = np.size / 3
        val r = Mesh(np, FloatArray(np.size), m.colors.copyOf(nv), m.weights.copyOf(nv), ni); ScanSimplify.vertexNormals(r)
        // 板の表・裏は、それぞれ 1 つの平面として 1 枚の写真で貼る
        pl?.let { o -> val mx = (o.maxOrNull() ?: -1) + 1; val per = f.size / 3 / (cards.size * 2); pl = o + IntArray(f.size / 3) { mx + it / per } }
        return r to pl
    }
    private fun len(a: DoubleArray) = sqrt(dot(a, a))
}
