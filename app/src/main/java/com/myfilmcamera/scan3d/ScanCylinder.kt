package com.myfilmcamera.scan3d

import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.116.0：軸線を先に見いだして、円柱を認識する（Android・OpenCV に依存しない。入力は写真の輪郭＝勾配の画像だけ）。
 *
 * 柱の輪郭・稜・反射の筋・陰影の等しい線は、どれも軸に平行に写る。画像の線とカメラを通る平面（法線 n）は軸の向き d を含む：n·d = 0。
 *  1) 線分を拾い、平行な 2 本の対を作る。対の二等分面は軸を含み、開き角の半分 α は sinα = r / 軸までの距離 → 写真 2 枚で軸と半径の仮説
 *  2) 仮説が多くの写真で集まる所だけ、d ＝ Σ n nᵀ の最小固有ベクトル、位置と半径 ＝ n·(C − x0) = ±r の一次式で決める
 *  3) 「軸から距離 h の線に輪郭があるか」を写真ごとに 1 度だけ表にし、半径を決める。金属の反射の境目は、本物に内接する細い円柱に見えるので、入れ子なら外側
 *  4) 陰影で断面を見分ける：円なら明暗はなめらかに変わり、角柱なら稜で急に変わる。軸に沿ってざらつく写真は、手前の物に隠れているので使わない
 *  5) 平行に何本も並ぶ物（格子・縞）、床や面に埋まっている物は採らない
 * 円柱と言い切れない物（角柱など）は軸だけを記録に残し、形には使わない
 */
internal object ScanCylinder {
    /** 軸の点 o、向き d、半径 r、o からの範囲 lo〜hi [m] */
    class Cyl(val o: DoubleArray, val d: DoubleArray, val r: Double, val lo: Double, val hi: Double, val views: Int, val span: Double, val lift: Double, val beside: Int, val clear: Double, val conc: Double, val agree: Double, val buried: Boolean) {
        /** 合否 2)：1 つでも欠ければ軸だけを記録に残す */
        val ok = views >= MIN_VIEWS && span > SPAN && lift > LIFT && beside < BESIDE && !buried && clear > CLEAR && conc < CONC
        val len get() = hi - lo
        fun at(t: Double) = DoubleArray(3) { o[it] + t * d[it] }
        override fun toString(): String { val m = at((lo + hi) / 2); return "%s 中心 %.0f,%.0f,%.0f 向き %.2f,%.2f,%.2f 半径 %.1f 長さ %.0f mm 写真 %d 範囲 %.0f° 偶然比 %.2f 並び %d 見える %.2f 集まり %.2f 向きの一致 %.2f%s".format(java.util.Locale.US, if (ok) "円柱" else "軸だけ",
            m[0] * 1000, m[1] * 1000, m[2] * 1000, d[0], d[1], d[2], r * 1000, len * 1000, views, span, lift, beside, clear, conc, agree, if (buried) " 面に埋まる" else "") } }

    private const val MIN_LEN = 27.0; private const val MAX_SEG = 160; private const val PARALLEL_DEG = 4.0
    private const val MIN_VOTES = 5; private const val MAX_CAND = 300; private const val NEST = 1.35; private const val MAX_CELL = 60; private const val CROWD = 10; private const val MAX_HYP = 140_000; private const val MAX_KIN = 60
    private const val SIDE = 1.02   // 見る範囲 [rad]：sin = 0.85
    /** 判定：偶然でもこれくらい合うという値との比、陰影の読める写真の割合、いちばん急な 12 % の幅に集まる明暗の変化、向きの範囲、並ぶ軸の数 */
    const val LIFT = 1.5; const val CLEAR = 0.55; const val CONC = 0.30; const val SPAN = 90.0; const val BESIDE = 4; const val MIN_VIEWS = 12

    // ---- 円柱の合否はここにまとめる。1) 見込みなし → 2) 輪郭と陰影（Cyl.ok）→ 3) 地面 → 4) 光り方（面ができてから）の順で、1 つでも落ちれば円柱にしない ----
    /** 1) 床に埋まる・何本も並ぶとはっきり分かる候補は、重い検査（judge）の前に外す（検査で位置が少し動くので、はっきりしたものだけ。v0.126.0） */
    private fun hopeful(q: Cand, beside: Int, floorY: Double) = q.x[1] + (q.lo + q.hi) / 2 * q.d[1] - floorY > 0.4 * q.r && beside < 2 * BESIDE
    /** 3) 中を通して地面が見える物は、机の木目などを棒と見誤ったもの（v0.124.0）。against：点の並び → 地面が見える割合 */
    fun solid(cs: List<Cyl>, max: Double, log: StringBuilder, against: (List<DoubleArray>) -> Double) = cs.filter { c -> val a = against((1..19).map { c.at(c.lo + (c.hi - c.lo) * it / 20) })
        log.append("円柱の検査：地面の見える割合 %.3f%s\n".format(a, if (a > max) " → 除く" else "")); a <= max }
    /** 4) 光り方（ScanGloss.section）が、丸い形より角柱でよく説明できる物は除く。角柱を円柱に置き換えないため。金属だけの面でなければ（誤差が大きければ）判断しない */
    fun round(cs: List<Cyl>, imgs: List<ScanImg>, m: Mesh, log: StringBuilder): List<Cyl> { if (cs.isEmpty()) return cs; val r = ScanGloss.sections(cs, imgs, m)
        return cs.filterIndexed { h, _ -> val s = r[h] ?: return@filterIndexed true; val bad = s.second < s.first - 1.5 && s.second < ScanGloss.MAX_SECTION
            log.append("円柱の光り方：丸い形 %.1f 角柱 %.1f（%d 角）%s\n".format(java.util.Locale.US, s.first, s.second, s.third, if (bad) " → 角柱なので除く" else "")); !bad } }

    private fun minEigen(m: DoubleArray): DoubleArray { val (e, v) = ScanBA.jacobiEigen(m, 3); var k = 0; for (i in 1..2) if (e[i] < e[k]) k = i; return doubleArrayOf(v[k], v[3 + k], v[6 + k]) }

    /** 写真 1 枚の線分：両端の視線（世界、長さ 1）と、平面の法線 */
    private class Segs(val a: Array<DoubleArray>, val b: Array<DoubleArray>, val n: Array<DoubleArray>, val uv: Array<DoubleArray>)

    private fun ray(c: ScanLathe.Cam, u: Double, v: Double): DoubleArray { val x = (u - c.cx) / c.fx; val y = (v - c.cy) / c.fy; return ScanSurf.unit(DoubleArray(3) { c.p[it * 3] * x + c.p[it * 3 + 1] * y + c.p[it * 3 + 2] }) }

    /** 勾配の向きがそろう画素をつなげて線分にする（LSD の考え方）。roi の中だけ */
    private fun segments(s: ScanRound.Seen, roi: IntArray): Segs {
        val v = s.v; val w = v.w; val used = BooleanArray(w * v.h); var key = LongArray(4096); var nk = 0
        fun m2(i: Int) = v.gx[i] * v.gx[i] + v.gy[i] * v.gy[i]
        fun mag(i: Int) = sqrt(m2(i).toDouble())
        for (y in max(2, roi[1])..min(v.h - 3, roi[3])) for (x in max(2, roi[0])..min(w - 3, roi[2])) { val i = y * w + x; val m = m2(i); if (m > 196) { if (nk == key.size) key = key.copyOf(nk * 2); key[nk++] = (100000L - m shl 32) or i.toLong() } }   // 強い順（同じ強さは画素の順）。v0.126.0：数を 1 つの鍵にまとめて並べる
        java.util.Arrays.sort(key, 0, nk); val q = IntArray(nk + 1); val out = ArrayList<DoubleArray>()
        for (h in 0 until nk) { val i0 = key[h].toInt(); if (used[i0]) continue; var cx = v.gx[i0].toDouble(); var cy = v.gy[i0].toDouble(); q[0] = i0; used[i0] = true; var a = 0; var b = 1
            while (a < b) { val i = q[a++]; for (dy in -1..1) for (dx in -1..1) { val j = i + dy * w + dx; val x = j % w; val y = j / w; if (x < 2 || y < 2 || x > w - 3 || y > v.h - 3 || used[j] || b >= q.size) continue; val m = mag(j); if (m < 14) continue
                val gx = v.gx[j].toDouble(); val gy = v.gy[j].toDouble(); if (gx * cx + gy * cy < 0.96 * m * hypot(cx, cy)) continue; used[j] = true; q[b++] = j; cx += gx; cy += gy } }
            if (b < 10) continue
            var mx = 0.0; var my = 0.0; var t = 0.0; for (k in 0 until b) { val m = mag(q[k]); mx += m * (q[k] % w); my += m * (q[k] / w); t += m }; mx /= t; my /= t; val l = hypot(cx, cy); val ex = -cy / l; val ey = cx / l
            // 向きは画素の散らばりの主軸で決め直す
            var xx = 0.0; var xy = 0.0; var yy = 0.0; for (k in 0 until b) { val m = mag(q[k]); val x = q[k] % w - mx; val y = q[k] / w - my; xx += m * x * x; xy += m * x * y; yy += m * y * y }; val th = 0.5 * atan2(2 * xy, xx - yy); val ux = cos(th); val uy = sin(th); if (abs(ux * ex + uy * ey) < 0.98) continue
            var lo = 1e9; var hi = -1e9; var sd = 0.0; for (k in 0 until b) { val x = q[k] % w - mx; val y = q[k] / w - my; val p = x * ux + y * uy; lo = min(lo, p); hi = max(hi, p); val e = y * ux - x * uy; sd += e * e }
            if (hi - lo < 9 || sqrt(sd / b) > 1.8 || b < 0.8 * (hi - lo)) continue; out += doubleArrayOf(mx + lo * ux, my + lo * uy, mx + hi * ux, my + hi * uy) }
        val o = ScanArcs.lines(out, emptyList(), MIN_LEN).take(MAX_SEG).toTypedArray()   // 途切れをつなぎ、長い順
       ; val a = Array(o.size) { ray(s.c, o[it][0], o[it][1]) }; val b = Array(o.size) { ray(s.c, o[it][2], o[it][3]) }
        return Segs(a, b, Array(o.size) { ScanSurf.unit(ScanSurf.crossD(a[it], b[it])) }, o)
    }

    /** 仮説：写真 i・j、軸の点 x（対の見ている所）、向き d、半径 r */
    private class Hyp(val i: Int, val j: Int, val x: DoubleArray, val d: DoubleArray, val r: Double) { val foot = DoubleArray(3) }
    /** 向き・半径の近い仮説の束。軸が中心にいちばん近づく点（foot）の座標 ax の順 */
    private class Bunch(l: List<Hyp>) { val ax = l[0].d.let { d -> (0..2).minByOrNull { abs(d[it]) }!! }; val h = l.sortedBy { it.foot[ax] }; val k = DoubleArray(h.size) { h[it].foot[ax] }
        inline fun near(x: DoubleArray, b: Double, f: (Hyp) -> Unit) { var i = java.util.Arrays.binarySearch(k, x[ax] - b).let { if (it < 0) -it - 1 else it }; while (i > 0 && k[i - 1] >= x[ax] - b) i--; while (i < k.size && k[i] <= x[ax] + b) f(h[i++]) } }
    private class Cand(var x: DoubleArray, var d: DoubleArray, var r: Double, var lo: Double, var hi: Double)

    fun find(seen: List<ScanRound.Seen>, center: DoubleArray, size: Double, floorY: Double, threads: Int, log: StringBuilder): List<Cyl> {
        val n = seen.size; if (n < 12) return emptyList(); val t0 = System.nanoTime(); val C = Array(n) { i -> DoubleArray(3) { seen[i].c.p[9 + it] } }; val pool = Executors.newFixedThreadPool(max(1, threads))
        fun <T> par(m: Int, f: (Int) -> T): List<T> = (0 until m).map { k -> pool.submit<T> { f(k) } }.map { it.get() }
        try {
            val p = DoubleArray(3)
            val rois = seen.map { s -> val r = doubleArrayOf(1e9, 1e9, -1e9, -1e9); var bad = false; for (k in 0..7) { s.c.proj(center[0] + (if (k and 1 == 0) -.6 else .6) * size, center[1] + (if (k and 2 == 0) -.6 else .6) * size, center[2] + (if (k and 4 == 0) -.6 else .6) * size, p); if (p[2] < 0.05) { bad = true; continue }; r[0] = min(r[0], p[0]); r[1] = min(r[1], p[1]); r[2] = max(r[2], p[0]); r[3] = max(r[3], p[1]) }
                if (bad) intArrayOf(0, 0, s.v.w, s.v.h) else IntArray(4) { r[it].coerceIn(-1.0, 5000.0).toInt() } }
            val sg = par(n) { segments(seen[it], rois[it]) }
            val t1 = System.nanoTime()
            // 1) 対：二等分面の法線 m、sinα、対の真ん中を見る視線
            class Pr(val m: DoubleArray, val sa: Double, val ray: DoubleArray)
            val pairs = par(n) { i -> val s = sg[i]; val o = ArrayList<Pr>(); val cosP = cos(Math.toRadians(PARALLEL_DEG))
                for (a in s.uv.indices) for (b in a + 1 until s.uv.size) { val u = s.uv[a]; val v = s.uv[b]; val lu = hypot(u[2] - u[0], u[3] - u[1]); val lv = hypot(v[2] - v[0], v[3] - v[1]); val ux = (u[2] - u[0]) / lu; val uy = (u[3] - u[1]) / lu
                    if (abs(ux * (v[2] - v[0]) + uy * (v[3] - v[1])) < cosP * lv) continue; val wx = (v[0] + v[2] - u[0] - u[2]) / 2; val wy = (v[1] + v[3] - u[1] - u[3]) / 2; val pe = abs(wx * uy - wy * ux); val al = abs(wx * ux + wy * uy)
                    if (pe < 4 || pe > max(lu, lv) || (lu + lv) / 2 - al < 0.5 * min(lu, lv)) continue
                    val g = if (dot(s.n[a], s.n[b]) < 0) -1 else 1; val m = ScanSurf.unit(DoubleArray(3) { s.n[a][it] + g * s.n[b][it] }); val c2 = g * dot(s.n[a], s.n[b]); o += Pr(m, sqrt(max(0.0, (1 - c2) / 2)), ScanSurf.unit(DoubleArray(3) { s.a[a][it] + s.b[a][it] + s.a[b][it] + s.b[b][it] })) }
                o }
            // 2) 写真 2 枚（視線の角度 12〜70°）の二等分面の交線＝軸
            val dir = Array(n) { i -> ScanSurf.unit(DoubleArray(3) { center[it] - C[i][it] }) }
            val hyps = par(n) { i -> val o = ArrayList<Hyp>(); val js = (i + 1 until n).filter { val c = dot(dir[i], dir[it]); c < cos(Math.toRadians(12.0)) && c > cos(Math.toRadians(70.0)) }; val st = max(1, js.size / 16)
                for (j in js.filterIndexed { k, _ -> k % st == 0 }) for (a in pairs[i]) for (b in pairs[j]) { val d0 = ScanSurf.crossD(a.m, b.m); val l = sqrt(dot(d0, d0)); if (l < 0.2) continue; val d = DoubleArray(3) { d0[it] / l }
                    val pa = dot(a.m, C[i]); val pb = dot(b.m, C[j]); val pd = dot(d, center); val u = ScanSurf.crossD(b.m, d); val v = ScanSurf.crossD(d, a.m); val den = dot(a.m, u); if (abs(den) < 1e-9) continue; val x = DoubleArray(3) { (pa * u[it] + pb * v[it] + pd * d0[it]) / den }
                    fun off(c: DoubleArray): Double { val w = DoubleArray(3) { x[it] - c[it] }; val k = dot(w, d); return sqrt(max(0.0, dot(w, w) - k * k)) }
                    val ra = off(C[i]) * a.sa; val rb = off(C[j]) * b.sa; if (abs(ra - rb) > 0.035 * (ra + rb) + 0.0003 || ra < 0.003 || ra > 0.25 * size) continue
                    fun along(c: DoubleArray, r: DoubleArray): DoubleArray { val w = DoubleArray(3) { x[it] - c[it] }; val b0 = dot(r, d); val e = 1 - b0 * b0; if (e < 1e-6) return doubleArrayOf(1e9, -1.0); return doubleArrayOf((dot(r, w) * b0 - dot(w, d)) / e, (dot(r, w) - dot(w, d) * b0) / e) }
                    val ta = along(C[i], a.ray); val tb = along(C[j], b.ray); if (ta[1] < 0.05 || tb[1] < 0.05 || abs(ta[0] - tb[0]) > 0.28 * size) continue; val y = DoubleArray(3) { x[it] + ta[0] * d[it] }; if ((0..2).any { abs(y[it] - center[it]) > 0.6 * size }) continue
                    val g = d.maxByOrNull { abs(it) }!!; if (g < 0) for (k in 0..2) d[k] = -d[k]; o += Hyp(i, j, y, d, (ra + rb) / 2) }
                o }.flatten().let { l -> if (l.size <= MAX_HYP) l else { val k = l.size / MAX_HYP + 1; l.filterIndexed { i, _ -> i % k == 0 } } }   // 多すぎるときは等間隔に間引く（数えるのは写真の枚数なので、間引いても順位は大きく変わらない）
            if (hyps.isEmpty()) return emptyList()
            for (h in hyps) { val w = DoubleArray(3) { h.x[it] - center[it] }; val t = dot(w, h.d); for (k in 0..2) h.foot[k] = w[k] - t * h.d[k] }
            // 集まる所：粗い升で数えて、上位だけを「支持する写真の組の数」で数え直す
            class Cell(val k: Int) { val im = java.util.BitSet() }   // 数えるのは「支持する写真の枚数」（回数で数えると、1 枚に平行線の多い格子に候補を全部取られる）
            val cells = HashMap<Long, Cell>(); for ((k, h) in hyps.withIndex()) { val f = DoubleArray(3) { h.x[it] - center[it] }; val t = dot(f, h.d); var key = 0L; for (c in 0..2) { key = key * 40 + (h.d[c] * 14 + 15).toLong(); key = key * 400 + ((f[c] - t * h.d[c]) / 0.012 + 200).toLong() }; key = key * 40 + (kotlin.math.ln(h.r / 0.002) * 4).toLong(); val z = cells.getOrPut(key) { Cell(k) }; z.im.set(h.i); z.im.set(h.j) }
            fun near(a: Hyp, b: Hyp): Boolean { if (abs(a.r - b.r) > 0.15 * a.r || abs(dot(a.d, b.d)) < 0.99905) return false; val w = DoubleArray(3) { b.x[it] - a.x[it] }; val t = dot(w, a.d); return abs(t) < 0.45 * size && dot(w, w) - t * t < (0.004 + 0.15 * a.r).let { it * it } }
            // 近い向きの仮説だけを見る（向きの升 0.1、符号の違いは near が見る）
            // v0.126.0：半径の升（対数で 0.17 刻み＝near の ±15 % が必ず隣までに入る）も分ける。比べる数が 1/5 ほどになり、数える結果は同じ
            fun dk(x: Int, y: Int, z: Int, r: Int) = (((x + 20) * 50 + (y + 20)) * 50 + z + 20) * 64 + r
            fun rc(r: Double) = Math.floor(kotlin.math.ln(r / 0.001) / 0.17).toInt() + 2
            fun dc(v: Double) = Math.floor(v / 0.1).toInt()
            val byDir = hyps.groupBy { dk(dc(it.d[0]), dc(it.d[1]), dc(it.d[2]), rc(it.r)) }.mapValues { Bunch(it.value) }
            // 近い仮説（near）の foot は、向きの差 2.5°・長さ 0.45 size・横のずれから、必ずこの幅の中にある（幅の外は比べなくても結果は同じ）
            fun reach(r: Double) = 0.066 * size + 0.004 + 0.15 * r
            fun around(a: Hyp, f: (Hyp) -> Unit) { val d = a.d; val r0 = rc(a.r); val b = reach(a.r); val seenKeys = HashSet<Int>(); for (g in intArrayOf(1, -1)) for (x in -1..1) for (y in -1..1) for (z in -1..1) for (q in -1..1) { val k = dk(dc(g * d[0]) + x, dc(g * d[1]) + y, dc(g * d[2]) + z, r0 + q); if (seenKeys.add(k)) byDir[k]?.near(a.foot, b, f) } }
            // 枠は向き（約 10°）と場所（大きさの 1/5）ごとに分ける（手すりと同じ向きの格子に、枠を全部取られないように）
            val top = cells.values.groupBy { z -> val d = hyps[z.k].d; val x = hyps[z.k].x; (0..2).fold(0L) { a, c -> (a * 20 + (d[c] * 6 + 7).toLong()) * 20 + ((x[c] - center[c]) / size * 5 + 8).toLong() } }.values.flatMap { l -> l.map { it.k to it.im.cardinality() }.sortedByDescending { it.second }.take(MAX_CELL) }; val votes = par(top.size) { k -> val a = hyps[top[k].first]; val s = java.util.BitSet(); around(a) { b -> if (near(a, b)) { s.set(b.i); s.set(b.j) } }; s.cardinality() to a }.sortedByDescending { it.first }
            val first = ArrayList<Hyp>(); val cand0 = ArrayList<Cand>()
            for ((c, a) in votes) { if (c < MIN_VOTES || cand0.size >= MAX_CAND) break; if (first.any { near(it, a) }) continue
                // 平行な候補がもう何本も並んでいる所（格子）は、それ以上取らない
                if (first.count { y -> val w = DoubleArray(3) { a.x[it] - y.x[it] }; val t = dot(w, y.d); abs(dot(a.d, y.d)) > 0.99 && abs(t) < size / 3 && dot(w, w) - t * t < (0.1 * size).let { it * it } } >= CROWD) continue
                first += a; val m = ArrayList<Hyp>(); around(a) { b -> if (near(a, b)) m += b }; fun med(f: (Hyp) -> Double): Double { return m.map(f).sorted()[m.size / 2] }; cand0 += Cand(DoubleArray(3) { k -> med { it.x[k] } }, ScanSurf.unit(DoubleArray(3) { k -> med { it.d[k] * (if (dot(it.d, a.d) < 0) -1 else 1) } }), med { it.r }, -0.4 * size, 0.4 * size) }
            val t2 = System.nanoTime()
            // 3) 式で決め直す → 表で半径 → 陰影
            val rough = cand0.map { Triple(it.x, it.r, it.d) }; val fit = (par(cand0.size) { refine(cand0[it], sg, seen, C, size) }.filterNotNull())
            fun beside(q: Cand) = fit.count { y -> val w = DoubleArray(3) { y.x[it] - q.x[it] }; val t = dot(w, q.d); val o = sqrt(max(0.0, dot(w, w) - t * t)); abs(dot(y.d, q.d)) > 0.99 && o > 0.7 * q.r && o < max(0.07 * size, 4 * q.r) && abs(t) < size / 3 }
            fun cyl(q: Cand, known: Double? = null): Cyl? { val (z, j) = judge(q, seen, C, known) ?: return null; val b = beside(z); val m = (z.lo + z.hi) / 2; val buried = z.x[1] + m * z.d[1] - floorY < 0.75 * z.r
                return Cyl(z.x, z.d, z.r, z.lo, z.hi, j[0].toInt(), j[1], j[2], b, j[3], j[4], j[5], buried) }
            /** 長さは仮の太さの輪郭で測っているので、太さが決まってから測り直す（v0.134.0）。延びた範囲でも円柱と言えるときだけ採る */
            fun longer(c: Cyl): Cyl { if (!c.ok) return c; val e = extent(Cand(c.o, c.d, c.r, c.lo - 0.1 * size, c.hi + 0.1 * size), sg, seen, C, size) ?: return c; return if (e.hi - e.lo > 1.1 * c.len) cyl(e, c.r)?.takeIf { it.ok } ?: c else c }
            fun check(l: List<Cand>, known: List<Double>? = null): List<Cyl> { val hope = l.indices.filter { hopeful(l[it], beside(l[it]), floorY) }; return par(hope.size) { cyl(l[hope[it]], known?.get(hope[it]))?.let(::longer) }.filterNotNull() }
            val found = check(fit)
            // 4) 仲間：確かな円柱が 1 本あれば、同じ太さの物をもう一度探す（v0.134.0）。撮影位置の誤差で票が割れた仮説と、片側の線を取り違えて太さを誤った候補を、その太さで当て直す。合否は同じ
            val more = ArrayList<Pair<Cand, Double>>(); val radii = ArrayList<Double>(); for (c in found) if (c.ok && radii.none { abs(it - c.r) < 0.15 * it }) radii += c.r
            for (r in radii) { val reps = ArrayList<Hyp>(); fun add(h: Hyp, m: Int) { if (reps.size < m && abs(h.r - r) < 0.15 * r && reps.none { near(it, h) }) reps += h }
                for ((_, h) in votes) add(h, MAX_KIN / 2); for (h in hyps) if (abs(h.r - r) < 0.15 * r && found.any { it.ok && abs(dot(h.d, it.d)) > 0.999 }) add(h, MAX_KIN)
                val from = reps.map { it.x to it.d } + cand0.indices.filter { rough[it].second > 0.5 * r && rough[it].second < 2.2 * r }.take(MAX_KIN).map { rough[it].first to rough[it].third }
                // 位置は輪郭の画像から直に探す（太さが分かっていれば、軸の位置の 2 つだけでよい）→ 線分で決め直す
                more += par(from.size) { val (x, d) = from[it]; judge(Cand(x, d, r, -0.1 * size, 0.1 * size), seen, C, r)?.let { (q, _) -> refine(Cand(q.x, q.d, r, -0.4 * size, 0.4 * size), sg, seen, C, size) } }.filterNotNull().map { it to r } }
            // 同じ所に落ち着いた物は 1 つだけ調べる
            val kin = ArrayList<Pair<Cand, Double>>(); for (z in more) if (kin.none { (y, r) -> r == z.second && abs(dot(y.d, z.first.d)) > 0.999 && DoubleArray(3) { k -> z.first.x[k] - y.x[k] }.let { w -> val t = dot(w, y.d); dot(w, w) - t * t < 9e-6 } }) kin += z
            val all = (found + check(kin.map { it.first }, kin.map { it.second }).filter { it.ok }).sortedWith(compareBy<Cyl> { !it.ok }.thenByDescending { it.lift })
            // 金属の反射の境目でできた、内接する細い円柱は捨てる（輪郭は必ずいちばん外）
            fun inside(a: Cyl, b: Cyl): Boolean { if (b.r < 1.15 * a.r || abs(dot(a.d, b.d)) < 0.99) return false; val w = DoubleArray(3) { a.at((a.lo + a.hi) / 2)[it] - b.o[it] }; val t = dot(w, b.d); return t > b.lo && t < b.hi && sqrt(max(0.0, dot(w, w) - t * t)) < b.r - a.r + 0.3 * b.r }
            val keep = ArrayList<Cyl>(); for (z in all.filter { a -> all.none { it.ok && inside(a, it) } }) if (keep.none { y -> val w = DoubleArray(3) { z.at((z.lo + z.hi) / 2)[it] - y.at((y.lo + y.hi) / 2)[it] }; val t = dot(w, y.d); abs(dot(z.d, y.d)) > 0.98 && dot(w, w) - t * t < max(0.006, 0.6 * max(z.r, y.r)).let { it * it } && abs(t) < (z.len + y.len) / 2 }) keep += z
            log.append("軸線：線分 %d/枚 対 %d/枚 仮説 %d 候補 %d → %d 円柱 %d %.1f s（線分 %.1f 仮説 %.1f）\n".format(sg.sumOf { it.uv.size } / n, pairs.sumOf { it.size } / n, hyps.size, cand0.size, keep.size, keep.count { it.ok }, (System.nanoTime() - t0) / 1e9, (t1 - t0) / 1e9, (t2 - t1) / 1e9))
            for (z in keep.filter { it.ok } + keep.filter { !it.ok }.take(SHOW)) log.append("  $z\n")
            return keep
        } finally { pool.shutdownNow() }
    }
    var SHOW = 6

    /** 予想した左右の輪郭線の近くの線分から、軸（最小固有ベクトル）・位置と半径（一次式）・軸の上の範囲を決める */
    private fun refine(q: Cand, sg: List<Segs>, seen: List<ScanRound.Seen>, C: Array<DoubleArray>, size: Double): Cand? {
        for (tol in doubleArrayOf(6.0, 4.0, 2.5, 2.5)) { val h = gather(q, sg, seen, C, tol); if (h.size < 8) return null
            val m = DoubleArray(9); for (z in h) { val w = z.hi - z.lo; for (a in 0..2) for (b in 0..2) m[a * 3 + b] += w * z.n[a] * z.n[b] }; var d = minEigen(m); if (dot(d, q.d) < 0) d = DoubleArray(3) { -d[it] }; if (dot(d, q.d) < 0.99) return null
            // n·(C − x) = s r（n は d に垂直にそろえる）：未知は x の d に垂直な 2 成分と r
            val u = ScanSurf.unit(ScanSurf.crossD(d, if (abs(d[1]) < 0.8) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0))); val v = ScanSurf.crossD(d, u); val H = DoubleArray(9); val g = DoubleArray(3)
            for (z in h) { val k = dot(z.n, d); val nn = ScanSurf.unit(DoubleArray(3) { z.n[it] - k * d[it] }); val e = dot(nn, DoubleArray(3) { C[z.i][it] - q.x[it] }); val J = doubleArrayOf(dot(nn, u), dot(nn, v), z.s.toDouble()); val r0 = (e - z.s * q.r) / z.z * seen[z.i].c.fx; val w = (z.hi - z.lo) / (z.z * z.z) / (1 + r0 * r0)
                for (a in 0..2) { g[a] += w * J[a] * e; for (b in 0..2) H[a * 3 + b] += w * J[a] * J[b] } }
            for (a in 0..2) H[a * 4] *= 1 + 1e-9; val s = ScanBA.solve(H, g, 3) ?: return null; if (s[2] < 0.002 || s[2] > 0.3 * size || hypot(s[0], s[1]) > max(0.02, 2 * q.r)) return null
            q.x = DoubleArray(3) { q.x[it] + s[0] * u[it] + s[1] * v[it] }; q.d = d; q.r = s[2] }
        return extent(q, sg, seen, C, size)
    }

    private class Hit(val i: Int, val n: DoubleArray, val lo: Double, val hi: Double, val s: Int, val z: Double)
    /** 予想した左右の輪郭線から tol 画素以内の線分 */
    private fun gather(q: Cand, sg: List<Segs>, seen: List<ScanRound.Seen>, C: Array<DoubleArray>, tol: Double): List<Hit> { val o = ArrayList<Hit>()
        for (i in sg.indices) { val f = seen[i].c.fx; var w = DoubleArray(3) { q.x[it] - C[i][it] }; val k = dot(w, q.d); val w0 = w; w = DoubleArray(3) { w0[it] - k * q.d[it] }; val D = sqrt(dot(w, w)); if (D < 1.3 * q.r) continue; val e = DoubleArray(3) { w[it] / D }; val t = ScanSurf.crossD(q.d, e); val sa = q.r / D; val ca = sqrt(1 - sa * sa)
            for (s in intArrayOf(1, -1)) { val nn = DoubleArray(3) { ca * t[it] - s * sa * e[it] }   // 接平面の法線（t の側が +）
                for (g in sg[i].n.indices) { val ra = sg[i].a[g]; val rb = sg[i].b[g]; if (max(abs(dot(ra, nn)), abs(dot(rb, nn))) * f > tol) continue
                    fun along(r: DoubleArray): Double { val b0 = dot(r, q.d); return (dot(r, w0) * b0 - k) / (1 - b0 * b0) }; val a = along(ra); val b = along(rb); val lo = min(a, b); val hi = max(a, b); if (hi - lo < 0.01 || hi < q.lo || lo > q.hi) continue
                    val m = sg[i].n[g]; val sn = if (dot(m, nn) < 0) -1 else 1; o += Hit(i, DoubleArray(3) { sn * m[it] }, lo, hi, s, D) } } }
        return o }

    /** 範囲：両側の線がそろう写真が重なる所。短すぎれば null */
    private fun extent(q: Cand, sg: List<Segs>, seen: List<ScanRound.Seen>, C: Array<DoubleArray>, size: Double): Cand? {
        val N = 240; val step = 1.6 * size / N; val both = IntArray(N); for ((_, l) in gather(q, sg, seen, C, 2.5).groupBy { it.i }) { val a = BooleanArray(N); val b = BooleanArray(N); for (z in l) for (k in max(0, ((z.lo + 0.8 * size) / step).toInt())..min(N - 1, ((z.hi + 0.8 * size) / step).toInt())) if (z.s > 0) a[k] = true else b[k] = true; for (k in 0 until N) if (a[k] && b[k]) both[k]++ }
        val mx = both.max(); if (mx < 4) return null; val k0 = both.indexOfFirst { it == mx }; var a = k0; var b = k0; val need = max(3.0, 0.3 * mx); val gap = N / 16   // 影・汚れで途切れた所（大きさの 1 割まで）はつなぐ
        while (true) { val k = (1..gap).firstOrNull { a - it >= 0 && both[a - it] >= need } ?: break; a -= k }; while (true) { val k = (1..gap).firstOrNull { b + it < N && both[b + it] >= need } ?: break; b += k }
        while (a > 0 && both[a - 1] >= 2) a--; while (b < N - 1 && both[b + 1] >= 2) b++   // 端は手前の物に隠れて見える写真が減る。途切れずに続くなら 2 枚でも延ばす
        q.lo = a * step - 0.8 * size; q.hi = (b + 1) * step - 0.8 * size; return if (q.hi - q.lo < max(0.03, 1.2 * q.r)) null else q
    }

    /** 半径・位置を表で決め直し、(写真の数, 向きの範囲, 偶然比, 陰影の読める割合, 変化の集まり, 陰影の向きの一致) を返す */
    private fun judge(q: Cand, seen: List<ScanRound.Seen>, C: Array<DoubleArray>, known: Double?): Pair<Cand, DoubleArray>? {
        val r0 = q.r; val hs = r0 / 24; val nh = 2 * (4.4 * r0 / hs).toInt() + 1; val mid = nh / 2; val NB = 4; val NT = 20; val L = q.hi - q.lo; val p = DoubleArray(3)
        val E = ArrayList<FloatArray>(); val nx = ArrayList<DoubleArray>(); val id = ArrayList<Int>(); val u0 = ScanSurf.unit(ScanSurf.crossD(q.d, if (abs(q.d[1]) < 0.8) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0))); val v0 = ScanSurf.crossD(q.d, u0)
        /** 写真 i で、軸 x から距離 h の接平面の線の上の点（長さ方向 t） */
        class Fr(val e: DoubleArray, val t: DoubleArray, val D: Double)
        fun frame(i: Int, x: DoubleArray): Fr? { val w = DoubleArray(3) { x[it] - C[i][it] }; val k = dot(w, q.d); val e = DoubleArray(3) { w[it] - k * q.d[it] }; val D = sqrt(dot(e, e)); for (j in 0..2) e[j] /= D; return Fr(e, ScanSurf.crossD(q.d, e), D) }
        fun pt(f: Fr, x: DoubleArray, h: Double, t: Double): DoubleArray { val sa = h / f.D; val ca = sqrt(max(0.0, 1 - sa * sa)); return DoubleArray(3) { x[it] - f.e[it] * f.D + f.D * ca * (ca * f.e[it] + sa * f.t[it]) + t * q.d[it] } }
        for (i in seen.indices) { val f = frame(i, q.x) ?: continue; if (f.D < 4.6 * r0) continue; val c = seen[i].c; val v = seen[i].v; fun pj(h: Double, t: Double): DoubleArray { val a = pt(f, q.x, h, t); c.proj(a[0], a[1], a[2], p); return p.copyOf() }
            val a = pj(0.0, q.lo); val b = pj(0.0, q.hi); if (a[2] < 0.05 || b[2] < 0.05 || listOf(a, b).any { it[0] < 3 || it[1] < 3 || it[0] > v.w - 4 || it[1] > v.h - 4 }) continue; val ln = hypot(b[0] - a[0], b[1] - a[1]); if (ln < MIN_LEN) continue
            val nu = -(b[1] - a[1]) / ln; val nv = (b[0] - a[0]) / ln; val o = pj(r0, (q.lo + q.hi) / 2); val z = pj(-r0, (q.lo + q.hi) / 2); val pp = abs((o[0] - z[0]) * nu + (o[1] - z[1]) * nv) / 48; if (pp < 0.12) continue
            val e = FloatArray(nh); for (h in 0 until nh) { var s = 0.0; for (bl in 0 until NB) { var g = 0.0; var ab = 0.0; for (k in 0 until NT) { val y = pj((h - mid) * hs, q.lo + L * (0.06 + 0.88 * (bl * NT + k + 0.5) / (NB * NT))); val x1 = (y[0] + .5).toInt(); val y1 = (y[1] + .5).toInt(); if (x1 < 1 || y1 < 1 || x1 >= v.w - 1 || y1 >= v.h - 1) continue; val m = y1 * v.w + x1; val gg = (v.gx[m] * nu + v.gy[m] * nv) / 2; g += gg; ab += abs(gg) }
                g = abs(g) / NT; ab /= NT; s += g / (ab + 5) * min(1.0, g / 20) }; e[h] = (s / NB).toFloat() }
            // その場の山だけを残し、±1 画素の幅を持たせる
            val w1 = max(2, (2.2 / pp + .5).toInt()); val w2 = max(1, (0.8 / pp + .5).toInt()); val pk = FloatArray(nh) { h -> var m = true; for (k in max(0, h - w1)..min(nh - 1, h + w1)) if (e[k] > e[h]) { m = false; break }; if (m) e[h] else 0f }
            E += FloatArray(nh) { h -> var m = 0f; for (k in max(0, h - w2)..min(nh - 1, h + w2)) m = max(m, pk[k]); m }; nx += doubleArrayOf(dot(f.t, u0), dot(f.t, v0)); id += i }
        val m = E.size; if (m < 10) return null
        fun score(x: Double, y: Double, r: Double): Double { var s = 0.0; for (i in 0 until m) { val c = nx[i][0] * x + nx[i][1] * y; val a = ((c + r) / hs + mid + .5).toInt(); val b = ((c - r) / hs + mid + .5).toInt(); if (a in 0 until nh && b in 0 until nh) s += sqrt(E[i][a] * E[i][b]) }; return s / m }
        val pk = ArrayList<DoubleArray>(); var r = 0.4 * r0; while (r < 2.6 * r0) { var b = doubleArrayOf(-1.0, 0.0, 0.0, r); for (iy in -20..20) for (ix in -20..20) { val x = ix * 0.09 * r0; val y = iy * 0.09 * r0; val s = score(x, y, r); if (s > b[0]) b = doubleArrayOf(s, x, y, r) }; pk += b; r += 0.05 * r0 }
        val chance = pk.map { it[0] }.sorted()[pk.size / 2]; var best = pk.filter { known == null || abs(it[3] - known) < 0.15 * known }.maxByOrNull { it[0] } ?: return null
        if (known == null) for (z in pk.reversed()) if (z[3] > 1.15 * best[3] && hypot(z[1] - best[1], z[2] - best[2]) <= z[3] - best[3] + 0.18 * r0 && z[0] > 0.65 * best[0] && z[0] > NEST * chance && pk.none { abs(it[3] - z[3]) < 0.2 * r0 && it[0] > z[0] }) { best = z; break }
        for (st in doubleArrayOf(0.045 * r0, 0.02 * r0)) { var b = best; for (a in -3..3) for (c in -3..3) for (d in -3..3) { val s = score(best[1] + a * st, best[2] + c * st, best[3] + d * st); if (s > b[0]) b = doubleArrayOf(s, best[1] + a * st, best[2] + c * st, best[3] + d * st) }; best = b }
        val x = DoubleArray(3) { q.x[it] + best[1] * u0[it] + best[2] * v0[it] }; val R = best[3]; val az = ArrayList<Double>(); var hit = 0
        for (i in 0 until m) { val c = nx[i][0] * best[1] + nx[i][1] * best[2]; val a = ((c + R) / hs + mid + .5).toInt(); val b = ((c - R) / hs + mid + .5).toInt(); if (a in 0 until nh && b in 0 until nh && sqrt(E[i][a] * E[i][b]) > 0.3) { hit++; az += atan2(nx[i][1], nx[i][0]) } }
        az.sort(); val span = if (az.size < 2) 0.0 else 360 - Math.toDegrees((az.zipWithNext { a, b -> b - a } + (az[0] + 2 * Math.PI - az.last())).max())
        // 陰影：内側（|h| < 0.85 r）の勾配を、軸に垂直な成分（明暗の断面）と、軸に沿う成分（ざらつき）に分ける
        var nn = 0; val conc = ArrayList<Double>(); var agree = 0
        for (i in seen.indices) { val f = frame(i, x) ?: continue; if (f.D < 1.5 * R) continue; val c = seen[i].c; val v = seen[i].v; fun pj(h: Double, t: Double): DoubleArray { val a = pt(f, x, h, t); c.proj(a[0], a[1], a[2], p); return p.copyOf() }
            val a = pj(0.0, q.lo + .12 * L); val b = pj(0.0, q.hi - .12 * L); if (a[2] < 0.05 || b[2] < 0.05 || listOf(a, b).any { it[0] < 3 || it[1] < 3 || it[0] > v.w - 4 || it[1] > v.h - 4 }) continue; val ln = hypot(b[0] - a[0], b[1] - a[1]); val ex = (b[0] - a[0]) / ln; val ey = (b[1] - a[1]) / ln
            val o = pj(R, (q.lo + q.hi) / 2); val z = pj(-R, (q.lo + q.hi) / 2); val wd = abs(-(o[0] - z[0]) * ey + (o[1] - z[1]) * ex); if (wd < 9) continue; nn++; val nk = 41; val pr = DoubleArray(nk); var al = 0.0; var ac = 0.0; var xx = 0.0; var xy = 0.0; var yy = 0.0
            // 表面の角度 φ で等間隔に見る（画像の上で等間隔だと、端ほど面が急に傾くので、円柱でも端に変化が集まって見える）。角柱の稜だけが鋭く残る
            for (k in 0 until nk) { val phi = SIDE * (2.0 * k / (nk - 1) - 1); val h = sin(phi) * R; val col = DoubleArray(40); for (j in 0 until 40) { val y = pj(h, q.lo + L * (0.12 + 0.76 * j / 39)); val x1 = (y[0] + .5).toInt(); val y1 = (y[1] + .5).toInt(); if (x1 < 1 || y1 < 1 || x1 >= v.w - 1 || y1 >= v.h - 1) continue; val g = y1 * v.w + x1; val gx = v.gx[g].toDouble(); val gy = v.gy[g].toDouble(); col[j] = -gx * ey + gy * ex; ac += abs(col[j]); al += abs(gx * ex + gy * ey); xx += gx * gx; xy += gx * gy; yy += gy * gy }; col.sort(); pr[k] = cos(phi) * (col[19] + col[20]) / 2 }
            val tv = pr.sumOf { abs(it) }; val levels = tv / 4 * wd * SIDE / nk   // 明暗の全変化 [階調]
            if (al > 0.45 * ac || levels < 10) continue; val wn = 5; conc += (0..nk - wn).maxOf { k -> (k until k + wn).sumOf { abs(pr[it]) } } / tv
            val th = 0.5 * atan2(2 * xy, xx - yy); if (abs(cos(th) * ex + sin(th) * ey) < sin(Math.toRadians(2.0))) agree++ }
        q.x = x; q.r = R; return q to doubleArrayOf(hit.toDouble(), span, best[0] / max(1e-6, chance), if (nn < 12) 0.0 else conc.size.toDouble() / nn, if (conc.size < 6) 1.0 else conc.sorted()[conc.size / 2], if (conc.isEmpty()) 0.0 else agree.toDouble() / conc.size)
    }

    /**
     * v0.119.0：円柱に置き換える所の、元のいびつな面を取り除く（三角形を減らす前に。減らした後では面が大きく、縁にまたがって残る）。
     * 軸から STRIP の範囲で、軸と反対を向いた面（＝棒の表面）だけ。後ろの壁は軸の方を向くので残る
     */
    fun strip(m: Mesh, cyls: List<Cyl>): Mesh {
        val pos = m.positions; val idx = m.indices; val f = IntArray(idx.size); var n = 0; val e = DoubleArray(9)
        for (t in 0 until idx.size / 3) { for (k in 0..2) for (a in 0..2) e[k * 3 + a] = pos[idx[t * 3 + k] * 3 + a].toDouble()
            val c = DoubleArray(3) { (e[it] + e[3 + it] + e[6 + it]) / 3 }; val nn = ScanSurf.crossD(DoubleArray(3) { e[3 + it] - e[it] }, DoubleArray(3) { e[6 + it] - e[it] })
            val gone = cyls.any { z -> val w = DoubleArray(3) { c[it] - z.o[it] }; val h = dot(w, z.d); h > z.lo && h < z.hi && dot(w, w) - h * h < (z.r + STRIP) * (z.r + STRIP) && dot(nn, DoubleArray(3) { w[it] - h * z.d[it] }) > 0 }
            if (!gone) for (k in 0..2) f[n++] = idx[t * 3 + k] }
        return Mesh(pos, m.normals, m.colors, m.weights, f.copyOf(n))
    }
    const val STRIP = 0.015

    /**
     * 円柱と認めた所の面を、式どおりの管に替える：軸から r＋余裕の内側にある三角形を除き、管を足す。両端は 0.3 r だけ延ばし、つながる相手の中へ差し込む。
     * 向き（外向きか内向きか）は元の面に合わせる
     */
    fun put(m: Mesh, plane: IntArray?, cyls: List<Cyl>, log: StringBuilder): Pair<Mesh, IntArray?> {
        val pos = m.positions; val idx = m.indices; var vol = 0.0; for (t in 0 until idx.size / 3) { val a = idx[t * 3] * 3; val b = idx[t * 3 + 1] * 3; val c = idx[t * 3 + 2] * 3; vol += pos[a] * (pos[b + 1] * pos[c + 2] - pos[b + 2] * pos[c + 1]).toDouble() - pos[a + 1] * (pos[b] * pos[c + 2] - pos[b + 2] * pos[c]).toDouble() + pos[a + 2] * (pos[b] * pos[c + 1] - pos[b + 1] * pos[c]).toDouble() }
        val outward = vol > 0; val near = BooleanArray(m.vertexCount) { i -> cyls.any { z -> val w = DoubleArray(3) { pos[i * 3 + it] - z.o[it] }; val t = dot(w, z.d); t > z.lo + 0.2 * z.r && t < z.hi - 0.2 * z.r && sqrt(max(0.0, dot(w, w) - t * t)) < z.r + max(0.004, 0.35 * z.r) } }
        val f = ArrayList<Int>(); val pl = ArrayList<Int>(); for (t in 0 until idx.size / 3) if (!(near[idx[t * 3]] && near[idx[t * 3 + 1]] && near[idx[t * 3 + 2]])) { for (k in 0..2) f += idx[t * 3 + k]; pl += plane?.get(t) ?: -1 }; val cut = idx.size / 3 - pl.size
        val add = ArrayList<Float>(); var next = m.vertexCount; val N = 28
        for (z in cyls) { val u = ScanSurf.unit(ScanSurf.crossD(z.d, if (abs(z.d[1]) < 0.8) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0))); val v = ScanSurf.crossD(z.d, u); val a = z.lo - 0.3 * z.r; val b = z.hi + 0.3 * z.r; val K = max(2, ceil((b - a) / (1.5 * z.r)).toInt())
            for (k in 0..K) for (j in 0 until N) { val th = 2 * Math.PI * j / N; val c = z.at(a + (b - a) * k / K); for (q in 0..2) add += (c[q] + z.r * (cos(th) * u[q] + sin(th) * v[q])).toFloat() }
            // u × v = d なので、(j, k) → (j+1, k) → (j, k+1) は外向き
            for (k in 0 until K) for (j in 0 until N) { val p = next + k * N + j; val q = next + k * N + (j + 1) % N; for (g in arrayOf(intArrayOf(p, q, p + N), intArrayOf(q, q + N, p + N))) { f += g[0]; if (outward) { f += g[1]; f += g[2] } else { f += g[2]; f += g[1] }; pl += -1 } }
            next += (K + 1) * N }
        val nv = m.vertexCount + add.size / 3; val r = Mesh(pos + add.toFloatArray(), FloatArray(nv * 3), m.colors.copyOf(nv), m.weights.copyOf(nv), f.toIntArray()); ScanSimplify.vertexNormals(r)
        log.append("円柱を式の形に ${cyls.size} 本（替えた三角形 $cut）\n"); return r to (if (plane == null) null else pl.toIntArray())
    }
}
