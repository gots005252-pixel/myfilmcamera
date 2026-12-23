package com.myfilmcamera.scan3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.106.0：直線・円だけでは表せない形を、数十コマの輪郭そのものから見いだす（Android に依存しない。深度は使わない）。
 *  1) 平面の上の曲線：確定した直線が載る平面に、各コマの輪郭を写して重ねる（投票）。本当にその面にある縁だけがくっきり重なるので、
 *     キーの 4 辺・角の丸み・側面の曲線が、閉じた輪・開いた曲線として取れる
 *  2) 回転面：軸をそろえた 2 つの円（底と縁など）を母線でつなぎ、予想される側面の輪郭が実際の輪郭に重なるものを採る
 *  3) 曲がった棒（取っ手）：回転面から出て戻る管を仮定し、両側の輪郭が重なるように、面の向き・曲がり・太さを合わせる
 * 数十コマの重ね合わせには ARCore の姿勢では粗いので、代表コマの特徴点を照合して姿勢を調整し（ScanBA）、直線・円もその姿勢で積み直してから使う。
 * add は検出のスレッド、run は専用のスレッドから呼ぶ
 */
class ScanForms {
    /** 面の上の曲線。pts：折れ線（アンカー基準）、closed：閉じた輪（pts の最後と最初がつながる）、bent：区間ごとに曲がっているか */
    class Curve(val pts: List<DoubleArray>, val closed: Boolean, val bent: BooleanArray, val score: Double) {
        private val lo = DoubleArray(3) { k -> pts.minOf { it[k] } }; private val hi = DoubleArray(3) { k -> pts.maxOf { it[k] } }
        fun box(x: DoubleArray, m: Double) = (0..2).all { x[it] > lo[it] - m && x[it] < hi[it] + m }
        fun near(x: DoubleArray): Double { var b = 9.0; for (i in 0 until (if (closed) pts.size else pts.size - 1)) b = min(b, toSeg(x, pts[i], pts[(i + 1) % pts.size])); return b }
    }
    /** 回転面。軸の上の位置 h0〜h1、半径 r0→r1、ふくらみ q（真ん中で q [m]） */
    class Body(val o: DoubleArray, val d: DoubleArray, val h0: Double, val h1: Double, val r0: Double, val r1: Double, val q: Double, val score: Double) {
        val ex = ScanSurf.unit(ScanSurf.crossD(if (abs(d[1]) < 0.7) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0), d)); val ey = ScanSurf.crossD(d, ex)
        fun r(h: Double): Double { val u = (h - h0) / (h1 - h0); return r0 + (r1 - r0) * u + 4 * q * u * (1 - u) }
        fun slope(h: Double) = (r(h + 1e-4) - r(h - 1e-4)) / 2e-4
        fun at(h: Double, a: Double, rad: Double = r(h)) = DoubleArray(3) { o[it] + h * d[it] + rad * (cos(a) * ex[it] + sin(a) * ey[it]) }
        override fun toString() = "回転面 高さ %.0f mm 半径 %.1f→%.1f ふくらみ %.1f 一致 %.2f".format(java.util.Locale.US, (h1 - h0) * 1000, r0 * 1000, r1 * 1000, q * 1000, score)
    }
    /** 曲がった棒。path：芯、a：芯の面の中の半幅、b：それに垂直な半幅、n：芯の面の向き */
    class Bar(val path: List<DoubleArray>, val n: DoubleArray, val a: Double, val b: Double, val score: Double) {
        /** i 番目の断面の、角 g の点 */
        fun at(i: Int, g: Double): DoubleArray { val t = ScanSurf.unit(sub(path[min(i + 1, path.size - 1)], path[max(i - 1, 0)])); val m = ScanSurf.crossD(n, t); return DoubleArray(3) { path[i][it] + a * cos(g) * m[it] + b * sin(g) * n[it] } }
        override fun toString() = "曲がった棒 長さ %.0f mm 太さ %.1f×%.1f 一致 %.2f 芯 %s".format(java.util.Locale.US, (1 until path.size).sumOf { len(sub(path[it], path[it - 1])) } * 1000, a * 2000, b * 2000, score,
            path.filterIndexed { i, _ -> i % 4 == 0 }.joinToString(" / ") { p -> p.joinToString(",") { "%.0f".format(it * 1000) } })
    }
    class Forms(val curves: List<Curve>, val bodies: List<Body>, val bars: List<Bar>) {
        /** 線分がどれかの曲線に重なっているか（同じ縁を 2 重に描かない） */
        fun covers(p: DoubleArray, q: DoubleArray, tol: Double) = curves.any { c -> c.box(p, tol) && c.box(q, tol) && (0..2).all { k -> c.near(DoubleArray(3) { p[it] + (q[it] - p[it]) * k / 2 }) < tol } }
    }

    /** 代表コマの記録：検出の結果・輪郭・特徴点（ORB。xy は元の画像の画素、des は 1 点 4 個の Long） */
    class Shot(val res: ScanLiveMap.Result, val view: ScanLiveMap.View, val edges: List<FloatArray>, val kp: FloatArray, val des: LongArray)
    /** 調整した姿勢での 1 コマの輪郭：xy は元の画像の画素、dir は接線の向き（180° を DIRS 等分） */
    private class Key(val pose: Pose, val k: Intrinsics, val xy: FloatArray, val dir: ByteArray) {
        val flat = BooleanArray(dir.size)   // 平面の上の曲線で説明できた点（取っ手の証拠にしない）
        val o = DoubleArray(3) { pose.t[it].toDouble() }
        var dx = 0.0; var dy = 0.0   // 回転面の輪に合わせた、画像の上のずれ [画素]
        /** 向きごとの、いちばん近い輪郭までの距離 [GRID 画素の 1/8] */
        val dt: Array<ByteArray> get() = dts ?: distances(this).also { dts = it }
        var dts: Array<ByteArray>? = null
        val gw = k.width / GRID; val gh = k.height / GRID
        var shade: List<DoubleArray> = emptyList()   // 本体の像の外形
        fun proj(x: Double, y: Double, z: Double, out: DoubleArray, clip: Boolean = true): Boolean {
            val r = pose.r; val a = x - o[0]; val b = y - o[1]; val c = z - o[2]
            val w = r[2] * a + r[5] * b + r[8] * c; if (w < 0.05) return false
            out[0] = (r[0] * a + r[3] * b + r[6] * c) / w * k.fx + k.cx; out[1] = (r[1] * a + r[4] * b + r[7] * c) / w * k.fy + k.cy; return !clip || out[0] >= 0 && out[1] >= 0 && out[0] < k.width && out[1] < k.height
        }
    }
    private val shots = ArrayList<Shot>()
    private val pairs = HashMap<Pair<Shot, Shot>, IntArray>()   // 照合の結果（特徴点の番号の組）。run のスレッドだけが使う
    private var fixed = HashMap<Shot, Pose>()                    // 前回の調整後の姿勢

    private val rest = ArrayList<Pair<ScanLiveMap.Result, ScanLiveMap.View>>()   // 代表コマ以外の円の検出（直線・深度は持たない）

    @Synchronized fun reset() { shots.clear(); rest.clear() }
    /** 代表コマ以外：円は見えるコマが少ないので、全コマの検出を使う。姿勢のずれは、時刻のいちばん近い代表コマと同じとみなす */
    @Synchronized fun addRest(r: ScanLiveMap.Result, v: ScanLiveMap.View) { if (r.ellipses.isEmpty()) return; rest += ScanLiveMap.Result(r.ts, FloatArray(0), r.ellipses, r.arcs, 0) to ScanLiveMap.View(v.pose, v.k, FloatArray(0), 0, 0, v.uv)
        if (rest.size > MAX_REST) { var i = 0; rest.removeAll { i++ % 2 == 0 } } }
    val count: Int @Synchronized get() = shots.size

    /** このコマを代表コマにするか（前の代表コマから 1.5 cm か 4° 動いた） */
    @Synchronized fun wants(p: Pose): Boolean { val l = shots.lastOrNull()?.view?.pose ?: return true
        return sqrt((0..2).sumOf { (p.t[it] - l.t[it]).toDouble().pow(2) }) > STEP_M || p.r[2] * l.r[2] + p.r[5] * l.r[5] + p.r[8] * l.r[8] < cos(Math.toRadians(4.0)) }

    /** 代表コマをためる。溜まりすぎたら、隣と視点がいちばん近いコマを捨てる（見る向きの幅を残す） */
    @Synchronized fun add(s: Shot) {
        shots += s; if (shots.size > MAX_KEYS) shots.removeAt((1 until shots.size - 1).minByOrNull { k -> (0..2).sumOf { (shots[k].view.pose.t[it] - shots[k - 1].view.pose.t[it]).toDouble().pow(2) } }!!)
    }

    private fun key(s: Shot, p: Pose): Key {
        val n = s.edges.sumOf { it.size / 2 }; val xy = FloatArray(n * 2); val dir = ByteArray(n); var m = 0
        for (e in s.edges) { val c = e.size / 2; for (i in 0 until c) {
            val a = max(0, i - 3); val b = min(c - 1, i + 3); val t = atan2((e[b * 2 + 1] - e[a * 2 + 1]).toDouble(), (e[b * 2] - e[a * 2]).toDouble())
            xy[m * 2] = e[i * 2]; xy[m * 2 + 1] = e[i * 2 + 1]; dir[m++] = Math.floorMod((t / PI * DIRS).roundToInt(), DIRS).toByte() } }
        return Key(p, s.view.k, xy, dir)
    }

    /** 互いにいちばん似た特徴点の組（似た模様が並ぶときに取り違えないよう、2 番目との差・ARCore の姿勢からのずれ 60 画素以内も見る） */
    private fun match(a: Shot, b: Shot): IntArray {
        val na = a.kp.size / 2; val nb = b.kp.size / 2; val ba = IntArray(na) { -1 }; val bb = IntArray(nb) { -1 }; val da = IntArray(na) { 999 }; val sa = IntArray(na) { 999 }; val db = IntArray(nb) { 999 }
        for (i in 0 until na) for (j in 0 until nb) {
            val d = java.lang.Long.bitCount(a.des[i * 4] xor b.des[j * 4]) + java.lang.Long.bitCount(a.des[i * 4 + 1] xor b.des[j * 4 + 1]); if (d > 48) continue
            val e = d + java.lang.Long.bitCount(a.des[i * 4 + 2] xor b.des[j * 4 + 2]) + java.lang.Long.bitCount(a.des[i * 4 + 3] xor b.des[j * 4 + 3])
            if (e < da[i]) { sa[i] = da[i]; da[i] = e; ba[i] = j } else if (e < sa[i]) sa[i] = e
            if (e < db[j]) { db[j] = e; bb[j] = i }
        }
        val o = ArrayList<Int>(); for (i in 0 until na) if (ba[i] >= 0 && da[i] < 64 && da[i] < 0.85 * sa[i] && bb[ba[i]] == i) { o += i; o += ba[i] }; return o.toIntArray()
    }

    /** 代表コマの姿勢を、特徴点の照合で調整する（ARCore の姿勢は数 mm・1° 近く狂う）。照合が足りなければそのまま */
    private fun adjust(ss: List<Shot>): List<Pose> {
        val p0 = ss.map { fixed[it] ?: it.view.pose }; val live = ss.toHashSet(); pairs.keys.removeAll { it.first !in live || it.second !in live }
        fun fwd(p: Pose, q: Pose) = p.r[2] * q.r[2] + p.r[5] * q.r[5] + p.r[8] * q.r[8]
        val list = ArrayList<ScanBA.Pair>()
        for (i in ss.indices) { val c = ((i - 3 until i).filter { it >= 0 } + (0 until i - 3).filter { fwd(p0[i], p0[it]) > 0.8 }.sortedBy { k -> (0..2).sumOf { (p0[i].t[it] - p0[k].t[it]).toDouble().pow(2) } }.take(3))
            for (k in c) { val m = pairs.getOrPut(Pair(ss[k], ss[i])) { match(ss[k], ss[i]) }; if (m.size >= 40) list += ScanBA.Pair(k, i, m) } }
        if (list.size < ss.size - 1) { note = "照合不足 ${list.size}"; return ss.map { it.view.pose } }
        // 交互の調整で大きなずれと取り違えを除いてから、カメラと点を同時に解く（交互だけでは全体のゆるやかなずれが残る）
        val k = ss[0].view.k; val sc = 1280.0 / k.width; val f = ss.map { s -> FloatArray(s.kp.size) { (s.kp[it] * sc).toFloat() } }
        val a = ScanBA.run(f, list, p0.map { it.r }, p0.map { it.t }, doubleArrayOf(k.fx * sc, k.fy * sc, k.cx * sc - 0.5, k.cy * sc - 0.5), 30.0, true, if (fixed.size < ss.size / 2) doubleArrayOf(40.0, 25.0, 15.0, 8.0, 5.0) else doubleArrayOf(15.0, 6.0))
        if (a.points < 100) { note = "点の不足 ${a.points}"; return ss.map { it.view.pose } }
        val b = ScanJointBA.run(f.map { ScanMatch.Features(it, FloatArray(0), 1280, 1280 * k.height / k.width) }, a, 1, given = list, iters = 8, fixK = true)
        if (System.getProperty("s3d.log") != null) println(b.log)
        note = "コマ ${ss.size} 組 ${list.size} 点 ${b.points} 残り %.2f px".format(java.util.Locale.US, b.reproj)
        if (b.reproj < 0 || b.reproj > 2) return ss.map { it.view.pose }
        val out = settleWorld(ss.map { it.view.pose }, ss.indices.map { Pose(b.rot[it], b.pos[it]) }); fixed = HashMap<Shot, Pose>().also { m -> ss.forEachIndexed { i, s -> m[s] = out[i] } }
        return out
    }
    private var note = ""

    /** 調整後の世界を ARCore の世界に合わせ直す。カメラの位置だけで合わせると、動きが小さいとき物の所で数 mm ずれるので、各カメラの前の点（四隅と中央、35 cm 先）が重なるようにする（Horn の方法、大きさは変えない） */
    private fun settleWorld(ar: List<Pose>, ba: List<Pose>): List<Pose> {
        val p = ArrayList<DoubleArray>(); val q = ArrayList<DoubleArray>(); val o = FloatArray(3)
        for (i in ar.indices) for (e in arrayOf(floatArrayOf(-0.12f, -0.08f, 0.35f), floatArrayOf(0.12f, -0.08f, 0.35f), floatArrayOf(-0.12f, 0.08f, 0.35f), floatArrayOf(0.12f, 0.08f, 0.35f), floatArrayOf(0f, 0f, 0.25f))) {
            ba[i].toWorld(e[0], e[1], e[2], o); p += DoubleArray(3) { o[it].toDouble() }; ar[i].toWorld(e[0], e[1], e[2], o); q += DoubleArray(3) { o[it].toDouble() } }
        val a = DoubleArray(3) { k -> p.sumOf { it[k] } / p.size }; val b = DoubleArray(3) { k -> q.sumOf { it[k] } / q.size }; val s = DoubleArray(9)
        for (i in p.indices) for (x in 0..2) for (y in 0..2) s[x * 3 + y] += (p[i][x] - a[x]) * (q[i][y] - b[y])
        val (e, v) = ScanBA.jacobiEigen(doubleArrayOf(s[0] + s[4] + s[8], s[5] - s[7], s[6] - s[2], s[1] - s[3], s[5] - s[7], s[0] - s[4] - s[8], s[1] + s[3], s[6] + s[2],
            s[6] - s[2], s[1] + s[3], -s[0] + s[4] - s[8], s[5] + s[7], s[1] - s[3], s[6] + s[2], s[5] + s[7], -s[0] - s[4] + s[8]), 4)
        val m = (0..3).maxByOrNull { e[it] }!!; val w = v[m]; val x = v[4 + m]; val y = v[8 + m]; val z = v[12 + m]
        val r = doubleArrayOf(1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w), 2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w), 2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y))
        return ba.map { c -> val g = ScanBA.mul3(r, DoubleArray(9) { c.r[it].toDouble() }); Pose(FloatArray(9) { g[it].toFloat() }, FloatArray(3) { k -> (b[k] + (0..2).sumOf { r[k * 3 + it] * (c.t[it] - a[it]) }).toFloat() }) }
    }

    /** 代表コマの姿勢が a から b に直ったとき、近くのコマの姿勢 p を同じだけ直す（カメラどうしの相対の動きは保つ） */
    private fun follow(p: Pose, a: Pose, b: Pose): Pose {
        val m = FloatArray(9) { i -> var s = 0f; for (k in 0..2) s += b.r[i / 3 * 3 + k] * a.r[i % 3 * 3 + k]; s }   // 世界の回転：b aᵀ
        return Pose(FloatArray(9) { i -> var s = 0f; for (k in 0..2) s += m[i / 3 * 3 + k] * p.r[k * 3 + i % 3]; s }, FloatArray(3) { i -> b.t[i] + (0..2).sumOf { m[i * 3 + it].toDouble() * (p.t[it] - a.t[it]) }.toFloat() })
    }

    /** 姿勢を調整した代表コマで直線・円を積み直し、それを手がかりに形を探す */
    fun run(bottom: FloatArray, boxSize: Float): Forms {
        val ss = synchronized(this) { shots.toList() }; if (ss.size < 6) return Forms(emptyList(), emptyList(), emptyList())
        val t0 = System.nanoTime(); val ps = adjust(ss); val t1 = System.nanoTime()
        val map = ScanLiveMap(); var v = ss[0].view
        class In(val ts: Long, val r: ScanLiveMap.Result, val v: ScanLiveMap.View)
        val all = ArrayList<In>(); for ((i, s) in ss.withIndex()) for (r in 0..1) all += In(s.res.ts + r, ScanLiveMap.Result(s.res.ts + r, s.res.lines, s.res.ellipses, s.res.arcs, 0), ScanLiveMap.View(ps[i], s.view.k, s.view.depth, s.view.dw, s.view.dh, s.view.uv))
        for ((r, w) in synchronized(this) { rest.toList() }) { val i = ss.indices.minByOrNull { abs(ss[it].res.ts - r.ts) }!!; if (abs(ss[i].res.ts - r.ts) < 1_500_000_000L) all += In(r.ts, r, ScanLiveMap.View(follow(w.pose, ss[i].view.pose, ps[i]), w.k, w.depth, 0, 0, w.uv)) }
        for (e in all.sortedBy { it.ts }) { v = e.v; map.add(e.r, v, bottom, boxSize) }
        val sh = map.shown(v, bottom, boxSize); val ks = ss.indices.map { key(ss[it], ps[it]) }; val t2 = System.nanoTime()
        if (System.getProperty("s3d.log") != null) { println(map.debug(bottom, boxSize)); println("動き mm " + ss.indices.joinToString(" ") { i -> "%.1f".format((0..2).sumOf { (ps[i].t[it] - ss[i].view.pose.t[it]).toDouble().pow(2) }.let { sqrt(it) * 1000 }) }) }
        val curves = planes(map.offFloor(bottom, boxSize)).flatMap { trace(it, ks) }; val t3 = System.nanoTime()
        val bodies = ArrayList<Body>(); val bars = ArrayList<Bar>()
        for (x in sh.axes) if (x.rings.size >= 2) { val near = ks.filter { settle(it, x) }.let { u -> u.filterIndexed { i, _ -> i % (u.size / 20 + 1) == 0 } }; val b = body(x, near) ?: continue; bodies += b; bar(b, near)?.let { bars += it } }
        times = "調整 ${(t1 - t0) / 1000000}（$note） 積み直し ${(t2 - t1) / 1000000} 曲線 ${(t3 - t2) / 1000000} 立体 ${(System.nanoTime() - t3) / 1000000} ms"
        return Forms(curves, bodies, bars)
    }

    // ---------------------------------------------------------------- 1) 平面の上の曲線

    private class Plane(val o: DoubleArray, val ex: DoubleArray, val ey: DoubleArray, val n: DoubleArray, val w: Double, val h: Double)

    /** 直線がいちばん多く載る平面（3 つまで） */
    private fun planes(segs: List<ScanFace.Seg>): List<Plane> {
        val left = segs.filter { len(sub(it.q, it.p)) > 0.004 }.sortedByDescending { len(sub(it.q, it.p)) }.take(100).toMutableList(); val out = ArrayList<Plane>()
        fun off(s: ScanFace.Seg, o: DoubleArray, n: DoubleArray) = max(abs(dot(sub(s.p, o), n)), abs(dot(sub(s.q, o), n)))
        while (out.size < 3 && left.size >= 4) {
            var best = 0.0; var bo = left[0].p; var bn = doubleArrayOf(0.0, 1.0, 0.0); val m = min(40, left.size)
            for (i in 0 until m) for (j in i + 1 until m) {
                val u = ScanSurf.unit(sub(left[i].q, left[i].p)); val v = ScanSurf.unit(sub(left[j].q, left[j].p)); if (abs(dot(u, v)) > 0.8) continue
                val n = ScanSurf.unit(ScanSurf.crossD(u, v)); if (off(left[j], left[i].p, n) > FLAT) continue
                val s = left.sumOf { if (off(it, left[i].p, n) < FLAT) len(sub(it.q, it.p)) else 0.0 }; if (s > best) { best = s; bo = left[i].p; bn = n }
            }
            var g = left.filter { off(it, bo, bn) < FLAT }; if (best < 0.08 || g.size < 4) break
            repeat(2) {
                val p = g.flatMap { listOf(it.p, it.q) }; val o = DoubleArray(3) { k -> p.sumOf { it[k] } / p.size }; val c = DoubleArray(9)
                for (x in p) { val d = sub(x, o); for (a in 0..2) for (b in 0..2) c[a * 3 + b] += d[a] * d[b] }
                val (e, v) = ScanBA.jacobiEigen(c, 3); val k = (0..2).minByOrNull { e[it] }!!; bo = o; bn = ScanSurf.unit(DoubleArray(3) { v[it * 3 + k] })
                g = left.filter { off(it, bo, bn) < FLAT }
            }
            left.removeAll(g.toSet()); if (g.size < 4) continue
            val l = g.maxByOrNull { len(sub(it.q, it.p)) }!!; val ex = ScanSurf.unit(sub(l.q, l.p).let { d -> val k = dot(d, bn); DoubleArray(3) { d[it] - k * bn[it] } }); val ey = ScanSurf.crossD(bn, ex)
            val u = g.flatMap { listOf(dot(sub(it.p, bo), ex), dot(sub(it.q, bo), ex)) }; val v = g.flatMap { listOf(dot(sub(it.p, bo), ey), dot(sub(it.q, bo), ey)) }
            val m0 = 0.006; val w = u.max() - u.min() + 2 * m0; val h = v.max() - v.min() + 2 * m0; if (max(w, h) > 0.35) continue
            out += Plane(DoubleArray(3) { bo[it] + (u.min() - m0) * ex[it] + (v.min() - m0) * ey[it] }, ex, ey, bn, w, h)
        }
        return out
    }

    private fun face(k: Key, m: DoubleArray, n: DoubleArray) = abs(dot(ScanSurf.unit(sub(m, k.o)), n))

    /** 面から lift だけ浮いた格子に輪郭を写して、見えたコマのうち何割で縁があったか */
    private class Vote(val w: Int, val h: Int, val r: FloatArray)

    private fun trace(p: Plane, all: List<Key>): List<Curve> {
        val c = max(CELL, max(p.w, p.h) / 700); val w = (p.w / c).toInt() + 1; val h = (p.h / c).toInt() + 1
        val mid = DoubleArray(3) { p.o[it] + p.w / 2 * p.ex[it] + p.h / 2 * p.ey[it] }
        // 正面に近い、面の真ん中が写っているコマを、時間の順に
        val pj = DoubleArray(2); val ks = all.filter { it.proj(mid[0], mid[1], mid[2], pj) && face(it, mid, p.n) > 0.4 }.sortedByDescending { face(it, mid, p.n) }.take(MAX_USE).let { u -> all.filter { it in u } }; if (ks.size < 5) return emptyList()
        // 輪郭を面へ写した位置（格子の単位）。lift を変えると、視線の傾きに応じてずれるだけ
        class Hit(val k: Key, val u: FloatArray, val v: FloatArray, val su: FloatArray, val sv: FloatArray)
        for (k in ks) k.dts = null
        val hits = ks.map { k ->
            val n = k.xy.size / 2; val u = FloatArray(n); val v = FloatArray(n); val su = FloatArray(n); val sv = FloatArray(n); var m = 0; val r = k.pose.r
            val g = sub(k.o, p.o); val gu = dot(g, p.ex); val gv = dot(g, p.ey); val gn = dot(g, p.n)
            for (i in 0 until n) {
                val x = ((k.xy[i * 2] - k.k.cx) / k.k.fx).toDouble(); val y = ((k.xy[i * 2 + 1] - k.k.cy) / k.k.fy).toDouble()
                val q0 = r[0] * x + r[1] * y + r[2]; val q1 = r[3] * x + r[4] * y + r[5]; val q2 = r[6] * x + r[7] * y + r[8]
                val dn = q0 * p.n[0] + q1 * p.n[1] + q2 * p.n[2]; if (abs(dn) < 0.1) continue; val s = -gn / dn; if (s < 0.05) continue
                val du = q0 * p.ex[0] + q1 * p.ex[1] + q2 * p.ex[2]; val dv = q0 * p.ey[0] + q1 * p.ey[1] + q2 * p.ey[2]
                val a = (gu + s * du) / c; val b = (gv + s * dv) / c; if (a < -20 || b < -20 || a > w + 20 || b > h + 20) continue
                if (a > 0 && b > 0 && a < w && b < h) k.flat[i] = true
                u[m] = a.toFloat(); v[m] = b.toFloat(); su[m] = (du / dn / c).toFloat(); sv[m++] = (dv / dn / c).toFloat()
            }
            Hit(k, u.copyOf(m), v.copyOf(m), su.copyOf(m), sv.copyOf(m))
        }
        val bw = w / 8 + 1; val bh = h / 8 + 1
        val seen = Array(hits.size) { i -> val o = DoubleArray(2); BooleanArray(bw * bh) { b -> val x = (b % bw * 8 + 4) * c; val y = (b / bw * 8 + 4) * c; hits[i].k.proj(p.o[0] + x * p.ex[0] + y * p.ey[0], p.o[1] + x * p.ex[1] + y * p.ey[1], p.o[2] + x * p.ex[2] + y * p.ey[2], o) } }
        val cnt = IntArray(bw * bh) { b -> seen.count { it[b] } }
        val stamp = IntArray(w * h)
        fun vote(lift: Double, skip: Int = -1): Vote {
            val r = FloatArray(w * h); stamp.fill(-1)
            for ((i, t) in hits.withIndex()) if (i != skip) for (j in t.u.indices) {
                val a = floor(t.u[j] + t.su[j] * lift.toFloat()).toInt(); val b = floor(t.v[j] + t.sv[j] * lift.toFloat()).toInt()
                // 1 コマは 1 マスに 1 票。写りの細かさの差でとぎれないよう 2×2 に入れる
                for (y in b..b + 1) for (x in a..a + 1) if (x in 0 until w && y in 0 until h && stamp[y * w + x] != i) { stamp[y * w + x] = i; r[y * w + x] += 1f }
            }
            for (y in 0 until h) for (x in 0 until w) r[y * w + x] /= max(4, cnt[y / 8 * bw + x / 8])
            return Vote(w, h, r)
        }
        // 調整で残ったコマごとのわずかなずれを、重ねた縁に合う平行移動で直す
        val v0 = blur(vote(0.0)); val rg = 3
        for (t in hits) { val st = max(1, t.u.size / 1500); var b = -1f; var bx = 0; var by = 0
            for (dy in -rg..rg) for (dx in -rg..rg) { var e = 0f; for (j in t.u.indices step st) { val x = t.u[j].toInt() + dx; val y = t.v[j].toInt() + dy; if (x in 0 until w && y in 0 until h) { val q = v0.r[y * w + x]; e += q * q } }
                e *= 1 - 0.01f * (dx * dx + dy * dy); if (e > b) { b = e; bx = dx; by = dy } }
            for (j in t.u.indices) { t.u[j] += bx.toFloat(); t.v[j] += by.toFloat() } }
        // 高さの違う縁（キーの上面と本体の面）ごとに、いちばんくっきり重なる高さで取る
        class Loop(val xy: List<DoubleArray>, val lift: Double, val s: Double, val area: Double, val closed: Boolean)
        val loops = ArrayList<Loop>(); val votes = (-2..3).map { it * 0.001 }.map { it to vote(it) }
        for ((lift, v) in votes) for (wall in WALLS) for (l in loopsOf(v, c, wall)) { val (s, xy) = l; val a = area(xy); loops += Loop(xy, lift, s, a, true) }
        val keep = ArrayList<Loop>()
        for (l in loops.sortedByDescending { it.s }) { val m = mean(l.xy)
            if (keep.none { k -> val o = mean(k.xy); hypot(m[0] - o[0], m[1] - o[1]) * c < 0.003 && min(k.area, l.area) > 0.6 * max(k.area, l.area) || overlap(k.xy, l.xy) }) keep += l }
        // ほかの輪の中にある小さい輪（文字）は外す
        val top = keep.filterNot { l -> keep.any { it !== l && it.area > 2 * l.area && it.area * c * c < 0.0012 && insidePoly(it.xy, mean(l.xy)) } }
        val used = BooleanArray(w * h); val rad = (0.0018 / c).toInt() + 1
        for (l in top) {
            for (q in l.xy) for (y in q[1].toInt() - rad..q[1].toInt() + rad) for (x in q[0].toInt() - rad..q[0].toInt() + rad) if (x in 0 until w && y in 0 until h) used[y * w + x] = true
            if (l.area * c * c < 0.0012) { val x0 = l.xy.minOf { it[0] }.toInt(); val x1 = l.xy.maxOf { it[0] }.toInt(); val y0 = l.xy.minOf { it[1] }.toInt(); val y1 = l.xy.maxOf { it[1] }.toInt(); for (y in max(0, y0)..min(h - 1, y1)) for (x in max(0, x0)..min(w - 1, x1)) used[y * w + x] = true }
        }
        val open = votes.flatMap { (lift, v) -> ridges(v, used, (0.012 / c).toInt()).map { (s, xy) -> Loop(xy, lift, s, 0.0, false) } }.sortedByDescending { it.s * it.xy.size }
        val lines = ArrayList<Loop>()
        for (l in open) if (lines.none { k -> l.xy.count { q -> k.xy.any { hypot(it[0] - q[0], it[1] - q[1]) * c < 0.0025 } } > 0.4 * l.xy.size }) lines += l
        return (top + lines).map { l ->
            val pts = l.xy.map { q -> DoubleArray(3) { p.o[it] + (q[0] + 0.5) * c * p.ex[it] + (q[1] + 0.5) * c * p.ey[it] + l.lift * p.n[it] } }
            Curve(pts, l.closed, bends(l.xy, l.closed, c), l.s)
        }.take(MAX_CURVES)
    }

    private fun blur(v: Vote): Vote { val o = FloatArray(v.r.size); val w = v.w
        for (y in 1 until v.h - 1) for (x in 1 until w - 1) { val i = y * w + x; o[i] = (4 * v.r[i] + 2 * (v.r[i - 1] + v.r[i + 1] + v.r[i - w] + v.r[i + w]) + v.r[i - w - 1] + v.r[i - w + 1] + v.r[i + w - 1] + v.r[i + w + 1]) / 16 }
        return Vote(w, v.h, o) }

    /** 縁に囲まれた島の外周（縁の山の上にそろえ、なめらかにする）と、周に縁がある割合×濃さ */
    private fun loopsOf(v0: Vote, c: Double, wall: Float): List<Pair<Double, List<DoubleArray>>> {
        val v = blur(v0); val w = v.w; val h = v.h; val lab = IntArray(w * h); val out = ArrayList<Pair<Double, List<DoubleArray>>>(); val st = IntArray(w * h); var id = 0
        for (s in lab.indices) {
            if (lab[s] != 0 || v.r[s] >= wall) continue
            id++; var m = 0; st[m++] = s; lab[s] = id; var x0 = w; var x1 = 0; var y0 = h; var y1 = 0; var n = 0; var first = s
            while (m > 0) { val i = st[--m]; val x = i % w; val y = i / w; n++; x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y); if (i < first) first = i
                if (x > 0 && lab[i - 1] == 0 && v.r[i - 1] < wall) { lab[i - 1] = id; st[m++] = i - 1 }; if (x < w - 1 && lab[i + 1] == 0 && v.r[i + 1] < wall) { lab[i + 1] = id; st[m++] = i + 1 }
                if (y > 0 && lab[i - w] == 0 && v.r[i - w] < wall) { lab[i - w] = id; st[m++] = i - w }; if (y < h - 1 && lab[i + w] == 0 && v.r[i + w] < wall) { lab[i + w] = id; st[m++] = i + w } }
            if (x0 == 0 || y0 == 0 || x1 == w - 1 || y1 == h - 1 || min(x1 - x0, y1 - y0) * c < 0.0035 || max(x1 - x0, y1 - y0) * c < 0.005) continue
            val b = border(lab, id, first, w, h); if (b.size < 16) continue
            val a = area(b); val per = b.indices.sumOf { val q = b[(it + 1) % b.size]; hypot(q[0] - b[it][0], q[1] - b[it][1]) }
            val sol = a / area(hull(b)); if (sol < 0.88 || a / (per * per) < 0.02) continue   // へこんだ形（文字で割れたキー、キーの間のすき間）は採らない
            var q = resample(b, max(24, (per * c / 0.0008).toInt()), true); q = smooth(q, 2, true)
            // 外向きに、縁の山まで動かす
            q = q.indices.map { i -> val e = q[(i + 2) % q.size]; val f = q[(i - 2 + q.size) % q.size]; val l = hypot(e[0] - f[0], e[1] - f[1]) + 1e-9; var nx = (e[1] - f[1]) / l; var ny = -(e[0] - f[0]) / l
                if (signed(b) < 0) { nx = -nx; ny = -ny }; var bs = -1f; var bt = 0.0; var t = -1.0; while (t <= 0.0016 / c) { val s2 = at(v, q[i][0] + t * nx, q[i][1] + t * ny); if (s2 > bs) { bs = s2; bt = t }; t += 0.5 }; doubleArrayOf(q[i][0] + bt * nx, q[i][1] + bt * ny) }
            q = smooth(q, 1, true)
            val r = q.map { at(v, it[0], it[1]) }; val good = r.count { it > wall } / r.size.toDouble(); if (good < 0.85) continue
            out += good * min(0.7, r.average()) * sol.pow(6) * sqrt(sqrt(a * c * c / 1e-4)) to q
        }
        return out
    }

    /** 島 id の外周を右手で一周する */
    private fun border(lab: IntArray, id: Int, s: Int, w: Int, h: Int): List<DoubleArray> {
        val dx = intArrayOf(1, 1, 0, -1, -1, -1, 0, 1); val dy = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1); val out = ArrayList<DoubleArray>(); var x = s % w; var y = s / w; val sx = x; val sy = y; var d = 0
        for (g in 0 until 8 * (w + h)) {
            out += doubleArrayOf(x.toDouble(), y.toDouble()); var ok = false
            for (k in 0..7) { val e = (d + 6 + k) % 8; val a = x + dx[e]; val b = y + dy[e]; if (a in 0 until w && b in 0 until h && lab[b * w + a] == id) { x = a; y = b; d = e; ok = true; break } }
            if (!ok || x == sx && y == sy) break
        }
        return out
    }

    /** 投票の尾根をたどった、長さ min 以上の開いた曲線 */
    private fun ridges(v0: Vote, used: BooleanArray, min: Int): List<Pair<Double, List<DoubleArray>>> {
        val v = blur(v0); val w = v.w; val h = v.h; val on = BooleanArray(w * h)
        for (y in 2 until h - 2) for (x in 2 until w - 2) { val i = y * w + x; val r = v.r[i]; if (r < RIDGE || used[i]) continue
            // いちばん落ち込む向きに対して山になっている
            on[i] = intArrayOf(1, w, w + 1, w - 1).any { d -> r >= v.r[i - d] && r > v.r[i + d] && r > 1.25f * min(v.r[i - 2 * d], v.r[i + 2 * d]) && v.r[i - 2 * d] < 0.8f * r && v.r[i + 2 * d] < 0.8f * r } }
        val out = ArrayList<Pair<Double, List<DoubleArray>>>()
        for (s in (0 until w * h).filter { on[it] }.sortedByDescending { v.r[it] }) {
            if (!on[s]) continue
            fun walk(d0x: Double, d0y: Double): List<DoubleArray> { var x = s % w; var y = s / w; var ax = d0x; var ay = d0y; val p = ArrayList<DoubleArray>()
                while (true) { var bs = 0.0; var bx = 0; var by = 0
                    for (dy in -2..2) for (dx in -2..2) { if (dx == 0 && dy == 0 || x + dx !in 0 until w || y + dy !in 0 until h) continue; val i = (y + dy) * w + x + dx; if (!on[i]) continue; val l = hypot(dx.toDouble(), dy.toDouble()); val co = (dx * ax + dy * ay) / l; if (co < 0.5) continue; val sc = co * v.r[i] / l; if (sc > bs) { bs = sc; bx = dx; by = dy } }
                    if (bs == 0.0) break; val l = hypot(bx.toDouble(), by.toDouble()); ax = 0.7 * ax + 0.3 * bx / l; ay = 0.7 * ay + 0.3 * by / l; val n = hypot(ax, ay); ax /= n; ay /= n
                    x += bx; y += by; on[y * w + x] = false; p += doubleArrayOf(x.toDouble(), y.toDouble()) }
                return p }
            on[s] = false; val x = s % w; val y = s / w
            // 出発点の向き：まわりの尾根の並び
            var xx = 0.0; var xy = 0.0; var yy = 0.0; for (dy in -4..4) for (dx in -4..4) if (x + dx in 0 until w && y + dy in 0 until h && on[(y + dy) * w + x + dx]) { xx += dx * dx; xy += dx * dy; yy += dy * dy }
            val t = atan2(2 * xy, xx - yy) / 2; val a = walk(cos(t), sin(t)); val b = walk(-cos(t), -sin(t)); val p = b.reversed() + listOf(doubleArrayOf(x.toDouble(), y.toDouble())) + a
            for (q in p) for (dy in -2..2) for (dx in -2..2) { val i = (q[1].toInt() + dy) * w + q[0].toInt() + dx; if (i in on.indices) on[i] = false }
            if (p.size < min / 2) continue; val l = (1 until p.size).sumOf { hypot(p[it][0] - p[it - 1][0], p[it][1] - p[it - 1][1]) }; if (l < min) continue
            val q = smooth(resample(p, max(6, (l / 2).toInt()), false), 2, false); out += q.map { at(v, it[0], it[1]) }.average() to q
        }
        return out
    }

    /** 前後 3 mm の弦からのずれが 0.25 mm（半径 18 mm 相当）を超える所を、曲がっているとみなす。短い切り替わりはならす */
    private fun bends(xy0: List<DoubleArray>, closed: Boolean, c: Double): BooleanArray { val xy = smooth(xy0, 2, closed); val n = xy.size; val step = (0 until n - 1).sumOf { hypot(xy[it + 1][0] - xy[it][0], xy[it + 1][1] - xy[it][1]) } / max(1, n - 1) * c; val k = max(1, (0.003 / step).roundToInt())
        fun ix(i: Int) = if (closed) Math.floorMod(i, n) else i.coerceIn(0, n - 1)
        val b = BooleanArray(n) { i -> val a = xy[ix(i - k)]; val e = xy[ix(i + k)]; val dx = e[0] - a[0]; val dy = e[1] - a[1]; abs((xy[i][0] - a[0]) * dy - (xy[i][1] - a[1]) * dx) / (hypot(dx, dy) + 1e-9) * c > 0.00025 }
        return BooleanArray(n) { i -> (-k..k).count { b[ix(i + it)] } > k } }

    private fun at(v: Vote, x: Double, y: Double): Float { val a = floor(x).toInt(); val b = floor(y).toInt(); if (a < 0 || b < 0 || a >= v.w - 1 || b >= v.h - 1) return 0f; val f = (x - a).toFloat(); val g = (y - b).toFloat(); val i = b * v.w + a
        return (v.r[i] * (1 - f) + v.r[i + 1] * f) * (1 - g) + (v.r[i + v.w] * (1 - f) + v.r[i + v.w + 1] * f) * g }
    private fun mean(p: List<DoubleArray>) = doubleArrayOf(p.sumOf { it[0] } / p.size, p.sumOf { it[1] } / p.size)
    private fun signed(p: List<DoubleArray>) = p.indices.sumOf { val q = p[(it + 1) % p.size]; p[it][0] * q[1] - q[0] * p[it][1] } / 2
    private fun area(p: List<DoubleArray>) = abs(signed(p))
    private fun insidePoly(p: List<DoubleArray>, x: DoubleArray): Boolean { var c = false; var j = p.size - 1; for (i in p.indices) { if ((p[i][1] > x[1]) != (p[j][1] > x[1]) && x[0] < (p[j][0] - p[i][0]) * (x[1] - p[i][1]) / (p[j][1] - p[i][1]) + p[i][0]) c = !c; j = i }; return c }
    private fun hull(p: List<DoubleArray>): List<DoubleArray> { val q = p.sortedWith(compareBy({ it[0] }, { it[1] })); val o = ArrayList<DoubleArray>()
        for (pass in 0..1) { val b = o.size; for (x in (if (pass == 0) q else q.reversed())) { while (o.size >= b + 2 && (o[o.size - 1][0] - o[o.size - 2][0]) * (x[1] - o[o.size - 2][1]) - (o[o.size - 1][1] - o[o.size - 2][1]) * (x[0] - o[o.size - 2][0]) <= 0) o.removeAt(o.size - 1); o += x }; o.removeAt(o.size - 1) }; return o }
    /** 一部だけ重なる（入れ子でも離れてもいない）輪 */
    private fun overlap(a: List<DoubleArray>, b: List<DoubleArray>): Boolean { val m = b.count { insidePoly(a, it) } / b.size.toDouble(); val n = a.count { insidePoly(b, it) } / a.size.toDouble(); return m in 0.15..0.85 || n in 0.15..0.85 }
    private fun smooth(p: List<DoubleArray>, k: Int, closed: Boolean) = p.indices.map { i -> var x = 0.0; var y = 0.0; var s = 0.0; for (d in -k..k) { val j = if (closed) (i + d + p.size) % p.size else (i + d).coerceIn(0, p.size - 1); val w = (k + 1 - abs(d)).toDouble(); x += w * p[j][0]; y += w * p[j][1]; s += w }; doubleArrayOf(x / s, y / s) }
    private fun resample(p: List<DoubleArray>, n: Int, closed: Boolean): List<DoubleArray> {
        val m = if (closed) p.size else p.size - 1; val c = DoubleArray(m + 1); for (i in 0 until m) { val q = p[(i + 1) % p.size]; c[i + 1] = c[i] + hypot(q[0] - p[i][0], q[1] - p[i][1]) }; var j = 0
        return List(n) { i -> val t = c[m] * i / (if (closed) n else n - 1); while (j < m - 1 && c[j + 1] < t) j++; val f = (t - c[j]) / (c[j + 1] - c[j] + 1e-9); val q = p[(j + 1) % p.size]; doubleArrayOf(p[j][0] + f * (q[0] - p[j][0]), p[j][1] + f * (q[1] - p[j][1])) }
    }

    // ---------------------------------------------------------------- 2) 回転面

    /** 予想した輪郭の線分 a→b の真ん中が、実際の輪郭（向きも合うもの）から何画素か。画角の外なら −1 */
    private fun miss(k: Key, a: DoubleArray, b: DoubleArray, t0: DoubleArray, t1: DoubleArray): Double {
        if (!k.proj(a[0], a[1], a[2], t0) || !k.proj(b[0], b[1], b[2], t1)) return -1.0
        val g = Math.floorMod((atan2(t1[1] - t0[1], t1[0] - t0[0]) / PI * DIRS).roundToInt(), DIRS); val x = (((t0[0] + t1[0]) / 2 + k.dx) / GRID).toInt(); val y = (((t0[1] + t1[1]) / 2 + k.dy) / GRID).toInt(); if (x !in 0 until k.gw || y !in 0 until k.gh) return -1.0
        return (k.dt[g][y * k.gw + x].toInt() and 255) / 8.0 * GRID
    }

    /** 側面の輪郭（左右の母線）。c はカメラの位置 */
    private fun sides(b: Body, c: DoubleArray, n: Int): List<Pair<DoubleArray, DoubleArray>> {
        val g = sub(c, b.o); val cd = dot(g, b.d); val cx = dot(g, b.ex); val cy = dot(g, b.ey); val cr = hypot(cx, cy); val a0 = atan2(cy, cx); val out = ArrayList<Pair<DoubleArray, DoubleArray>>()
        for (s in intArrayOf(-1, 1)) { var last: DoubleArray? = null
            for (i in 0..n) { val h = b.h0 + (b.h1 - b.h0) * i / n; val m = (b.r(h) + b.slope(h) * (cd - h)) / cr; val p = if (abs(m) < 1) b.at(h, a0 + s * acos(m)) else null; if (p != null && last != null) out += last to p; last = p } }
        return out
    }

    /** 姿勢のずれを、輪の像が実際の輪郭に重なるような画像の平行移動で直す。輪がほとんど見えないコマは false（使わない） */
    private fun settle(k: Key, x: ScanAxis.Axis): Boolean {
        val b = Body(x.o, x.d, 0.0, 1.0, 1.0, 1.0, 0.0, 0.0); val t0 = DoubleArray(2); val t1 = DoubleArray(2); k.dx = 0.0; k.dy = 0.0
        val sg = x.rings.filter { g -> g.size < 3 || g[2] > 0.25 * x.rings.maxOf { it[2] } }.flatMap { g -> (0 until 32).map { b.at(g[0], it * PI / 16, g[1]) to b.at(g[0], (it + 1) * PI / 16, g[1]) } }
        fun score(sig: Double): Double { var s = 0.0; var n = 0; for ((p, q) in sg) { val e = miss(k, p, q, t0, t1); if (e >= 0) { s += exp(-(e / sig) * (e / sig)); n++ } }; return if (n < sg.size / 3) 0.0 else s / n }
        for ((st, sig) in listOf(8.0 to 16.0, 3.0 to 10.0, 1.5 to 7.0)) { val cx = k.dx; val cy = k.dy; var bs = -1.0; var bx = cx; var by = cy; val m = if (st == 8.0) 4 else 2
            for (i in -m..m) for (j in -m..m) { k.dx = cx + i * st; k.dy = cy + j * st; val s = score(sig) - 0.0002 * hypot(k.dx, k.dy); if (s > bs) { bs = s; bx = k.dx; by = k.dy } }; k.dx = bx; k.dy = by }
        return score(12.0) > 0.3
    }

    private fun body(x: ScanAxis.Axis, ks: List<Key>): Body? {
        val ok = ArrayList<Body>(); val t0 = DoubleArray(2); val t1 = DoubleArray(2)
        for (i in x.rings.indices) for (j in i + 1 until x.rings.size) {
            val a = x.rings[i]; val b = x.rings[j]; if (b[0] - a[0] < max(0.012, 0.3 * max(a[1], b[1]))) continue
            for (q in -4..6) {
                val m = Body(x.o, x.d, a[0], b[0], a[1], b[1], q * 0.02 * max(a[1], b[1]), 0.0); var s = 0.0; var n = 0; var f = 0
                for (k in ks) { var g = 0.0; var c = 0; for ((u, v) in sides(m, k.o, 12)) { val e = miss(k, u, v, t0, t1); if (e >= 0) { g += exp(-(e / 8) * (e / 8)); c++ } }; if (c >= 5) { s += g; n += c; f++ } }
                if (f < 4) continue
                val r = s / n; if (r > MIN_BODY) ok += Body(m.o, m.d, m.h0, m.h1, m.r0, m.r1, m.q, r)
            }
        }
        // 当てはまりが大きく劣らない限り、いちばん長い区間を説明する面（底から縁までの外側。液面から縁までの内側より外）を採る。取っ手・注ぎ口の側は合わなくてよい
        if (System.getProperty("s3d.log") != null) println("輪 ${x} 候補 " + ok.groupBy { it.h0 to it.h1 }.map { (k, v) -> "%.0f..%.0f:%.2f".format(k.first * 1000, k.second * 1000, v.maxOf { it.score }) } + " コマ ${ks.size}")
        val top = ok.maxOfOrNull { it.score } ?: return null; val long = ok.filter { it.score > 0.7 * top }.maxOf { it.h1 - it.h0 }
        return ok.filter { it.h1 - it.h0 > long - 1e-6 }.maxByOrNull { it.score }
    }

    // ---------------------------------------------------------------- 3) 取っ手

    /** v：面の向き [rad]、下と上の付け根の高さ（0〜1）、制御点 2 つ（面からの張り出し [m]・高さ 0〜1）、半幅 a・b [m] */
    private fun barOf(b: Body, v: DoubleArray, n: Int, score: Double = 0.0): Bar {
        val hh = b.h1 - b.h0; fun p(h: Double, e: Double) = doubleArrayOf(b.r(b.h0 + h.coerceIn(0.0, 1.0) * hh) + e, b.h0 + h * hh)
        val c = arrayOf(p(v[1], 0.0), p(v[4], v[3]), p(v[6], v[5]), p(v[2], 0.0)); val path = (0..n).map { i -> val t = i / n.toDouble(); val s = 1 - t; val w = doubleArrayOf(s * s * s, 3 * s * s * t, 3 * s * t * t, t * t * t)
            b.at((0..3).sumOf { w[it] * c[it][1] }, v[0], (0..3).sumOf { w[it] * c[it][0] }) }
        return Bar(path, DoubleArray(3) { -sin(v[0]) * b.ex[it] + cos(v[0]) * b.ey[it] }, v[7], v[8], score)
    }

    /** 管の両側の輪郭と、実際の輪郭の一致（0〜1）。片側だけ合うものは低くする */
    private fun fitBar(b: Body, v: DoubleArray, ks: List<Key>, sig: Double, n: Int): Double {
        val m = barOf(b, v, n); val side = DoubleArray(2); var c = 0; val t0 = DoubleArray(2); val t1 = DoubleArray(2); val ed = Array(2) { Array(n + 1) { DoubleArray(3) } }; var fr = 0
        for (k in ks) {
            for (i in 0..n) { val p = m.path[i]; val t = sub(m.path[min(i + 1, n)], m.path[max(i - 1, 0)]); val nn = ScanSurf.unit(ScanSurf.crossD(m.n, t)); val e = sub(p, k.o); val vn = dot(e, nn); val vb = dot(e, m.n); val l = hypot(vn, vb) + 1e-9
                val wn = -vb / l; val wb = vn / l; val d = sqrt(m.a * m.a * wn * wn + m.b * m.b * wb * wb) + 1e-9; val g = if (-dot(e, m.n) < 0) 1 else -1
                for (s in 0..1) { val f = if (s == 0) 1 else -1; for (x in 0..2) ed[s][i][x] = p[x] + f * g * (m.a * m.a * wn * nn[x] + m.b * m.b * wb * m.n[x]) / d } }
            var got = 0
            for (i in 1..n) { if (!k.proj(m.path[i][0], m.path[i][1], m.path[i][2], t0) || within(k.shade, t0[0] + k.dx, t0[1] + k.dy, 0.0)) continue; val e = miss(k, ed[0][i - 1], ed[0][i], t0, t1); val f = miss(k, ed[1][i - 1], ed[1][i], t0, t1); if (e < 0 || f < 0) continue
                // 付け根の近くは本体に埋もれるので数えない
                val g = sub(m.path[i], b.o); val h = dot(g, b.d); val r = sqrt(max(0.0, dot(g, g) - h * h)); if (r < b.r(h.coerceIn(b.h0, b.h1)) + m.a) continue
                side[0] += exp(-(e / sig) * (e / sig)); side[1] += exp(-(f / sig) * (f / sig)); c++; got++ }
            if (got > n / 2) fr++
        }
        if (fr < 4 || c < 20) return 0.0
        val a = side[0] / c; val z = side[1] / c; return 0.5 * min(a, z) + 0.25 * (a + z)
    }

    /** 凸な外形の内側（m 画素だけ広げる）か */
    private fun within(h: List<DoubleArray>, x: Double, y: Double, m: Double): Boolean { if (h.isEmpty()) return false
        for (i in h.indices) { val a = h[i]; val b = h[(i + 1) % h.size]; val l = hypot(b[0] - a[0], b[1] - a[1]) + 1e-9; if (((b[0] - a[0]) * (y - a[1]) - (b[1] - a[1]) * (x - a[0])) / l < -m) return false }; return true }

    /** 本体の像の外形（凸包、画素） */
    private fun shade(b: Body, k: Key): List<DoubleArray> { val o = DoubleArray(2); val p = ArrayList<DoubleArray>()
        for (h in 0..4) for (a in 0 until 24) { val x = b.at(b.h0 + (b.h1 - b.h0) * h / 4, a * PI / 12); if (k.proj(x[0], x[1], x[2], o, false)) p += doubleArrayOf(o[0] + k.dx, o[1] + k.dy) }
        return if (p.size < 10) emptyList() else hull(p) }

    private fun bar(b: Body, ks: List<Key>): Bar? {
        // 本体の像の内側の輪郭（縁・液面・映り込み・模様）は、取っ手の証拠にしない。取っ手も、像の外へ出ている部分だけで確かめる
        for (k in ks) { val sh = shade(b, k); k.shade = sh; k.dts = null; if (sh.isEmpty()) continue
            for (i in k.dir.indices) if (!k.flat[i] && within(sh, k.xy[i * 2].toDouble(), k.xy[i * 2 + 1].toDouble(), 6.0)) k.flat[i] = true }
        val hh = b.h1 - b.h0; val rm = max(b.r0, b.r1); if (hh < 0.03) return null
        val lo = doubleArrayOf(-99.0, -0.1, 0.4, 0.012, -0.3, 0.012, 0.3, 0.002, 0.002); val hi = doubleArrayOf(99.0, 0.6, 1.05, 2 * rm, 0.8, 2 * rm, 1.4, 0.014, 0.014)
        val cand = ArrayList<Pair<Double, DoubleArray>>()
        for (f in 0 until 36) if (System.getProperty("s3d.nobar") == null || f !in 25..36) for (e in doubleArrayOf(0.6, 0.9, 1.3)) for (h in arrayOf(doubleArrayOf(0.15, 0.85), doubleArrayOf(0.35, 0.9), doubleArrayOf(0.1, 0.65))) {
            val v = doubleArrayOf(f * PI / 18, h[0], h[1], e * rm, h[0], e * rm, h[1], 0.005, 0.005); cand += fitBar(b, v, ks, 24.0, 12) to v }
        var best = 0.0; var bv: DoubleArray? = null; val step0 = doubleArrayOf(0.08, 0.08, 0.08, 0.008, 0.12, 0.008, 0.12, 0.0015, 0.0015)
        for ((_, v0) in cand.sortedByDescending { it.first }.take(8)) {
            val v = v0.copyOf()
            for (sig in doubleArrayOf(24.0, 12.0, 7.0)) { val st = step0.map { it * sig / 24 }.toDoubleArray(); var s = fitBar(b, v, ks, sig, 14)
                repeat(14) { var up = false; for (i in v.indices) for (g in doubleArrayOf(1.0, -1.0)) { val w = v.copyOf(); w[i] = (w[i] + g * st[i]).coerceIn(lo[i], hi[i]); val t = fitBar(b, w, ks, sig, 14); if (t > s) { s = t; w.copyInto(v); up = true } }; if (!up) for (i in st.indices) st[i] *= 0.6 } }
            val s = fitBar(b, v, ks, 8.0, 20); if (s > best) { best = s; bv = v }
        }
        last = best; if (System.getProperty("s3d.bar") != null) for (f in 0 until 36) println("%d %.2f".format(f * 10, cand.filter { it.second[0] == f * PI / 18 }.maxOf { it.first }))
        return if (best > MIN_BAR && bv!![2] - bv[1] > 0.25) barOf(b, bv, 20, best) else null
    }
    /** 記録用：直近の所要 */
    var times = ""; private set
    /** 記録用：直近の取っ手の一致 */
    var last = 0.0; private set

    companion object {
        const val DIRS = 6; const val GRID = 4       // 距離の画像の、向きの数と縮め方
        const val STEP_M = 0.012; const val MAX_REST = 500; const val MAX_KEYS = 64; const val MAX_USE = 28
        const val MAX_CURVES = 90
        const val CELL = 0.0004                      // 投票の格子 [m]
        const val FLAT = 0.002                       // 同じ平面とみなす直線のずれ [m]
        val WALLS = floatArrayOf(0.2f, 0.3f, 0.4f, 0.5f, 0.6f); const val RIDGE = 0.32f
        const val MIN_BODY = 0.3; const val MIN_BAR = 0.34

        /** 撮影中の直線・円弧から、形として見いだした曲線に重なるものを除く */
        fun tidy(s: ScanLiveMap.Shown, f: Forms): ScanLiveMap.Shown {
            fun keep(a: FloatArray): FloatArray { val o = FloatList(); for (i in 0 until a.size step 6) if (!f.covers(DoubleArray(3) { a[i + it].toDouble() }, DoubleArray(3) { a[i + 3 + it].toDouble() }, 0.003)) for (k in 0..5) o.add(a[i + k]); return o.toArray() }
            return ScanLiveMap.Shown(keep(s.lines), keep(s.arcs), s.faces, s.circles, s.axes, s.bends) }

        /** 描くための網目 */
        fun wire(b: Body): List<Pair<DoubleArray, DoubleArray>> { val nh = max(2, ((b.h1 - b.h0) / 0.012).roundToInt()); val out = ArrayList<Pair<DoubleArray, DoubleArray>>()
            fun p(i: Int, j: Int) = b.at(b.h0 + (b.h1 - b.h0) * i / nh, j * PI / 16)
            for (i in 0..nh) for (j in 0 until 32) { out += p(i, j) to p(i, j + 1); if (i < nh && j % 2 == 0) out += p(i, j) to p(i + 1, j) }; return out }
        fun wire(b: Bar): List<Pair<DoubleArray, DoubleArray>> { val out = ArrayList<Pair<DoubleArray, DoubleArray>>(); val n = b.path.size
            for (i in 0 until n) for (j in 0 until 12) { if (i % 2 == 0) out += b.at(i, j * PI / 6) to b.at(i, (j + 1) * PI / 6); if (i < n - 1 && j % 2 == 0) out += b.at(i, j * PI / 6) to b.at(i + 1, j * PI / 6) }; return out }

        private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
        private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        private fun len(a: DoubleArray) = sqrt(dot(a, a))
        private fun toSeg(x: DoubleArray, a: DoubleArray, b: DoubleArray): Double { val d = sub(b, a); val t = (dot(sub(x, a), d) / (dot(d, d) + 1e-12)).coerceIn(0.0, 1.0); return len(DoubleArray(3) { x[it] - a[it] - t * d[it] }) }

        /** 向きごと（隣の向きも含む）の距離の画像。3-4 の近似 */
        private fun distances(k: Key): Array<ByteArray> = Array(DIRS) { g ->
            val w = k.gw; val h = k.gh; val d = IntArray(w * h) { 9999 }
            for (i in k.dir.indices) { if (k.flat[i]) continue; val a = Math.floorMod(k.dir[i] - g, DIRS); if (a <= 1 || a == DIRS - 1) { val x = (k.xy[i * 2] / GRID).toInt(); val y = (k.xy[i * 2 + 1] / GRID).toInt(); if (x in 0 until w && y in 0 until h) d[y * w + x] = 0 } }
            for (y in 1 until h) for (x in 1 until w - 1) { val i = y * w + x; d[i] = min(d[i], min(min(d[i - 1], d[i - w]) + 8, min(d[i - w - 1], d[i - w + 1]) + 11)) }
            for (y in h - 2 downTo 0) for (x in w - 2 downTo 1) { val i = y * w + x; d[i] = min(d[i], min(min(d[i + 1], d[i + w]) + 8, min(d[i + w - 1], d[i + w + 1]) + 11)) }
            ByteArray(w * h) { min(255, d[it]).toByte() }
        }
    }
}
