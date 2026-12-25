package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.111.0：撮影中の位置の追従と確認（ScanDrift・ジャイロの照合・回転体の追従を 1 つにまとめたもの）。
 *
 * ARCore は重力の向き（2 自由度）を見失わない。原理的に確かめられないのは、鉛直まわりの向き ψ と位置 t の 4 自由度だけ。
 * そこで、正しいと確かめた写真の特徴点を 3D の地図にしておき、写真ごとに「ARCore の座標 → 物の座標」の補正 p' = Ry(ψ)p + t を地図から直接解く。
 *  - ψ を決めれば t は線形（光線と点の距離の最小二乗、3×3）。2 点で仮説が立つので RANSAC が短い。仕上げは 4 変数のガウス・ニュートン
 *  - 見つけた解をそのまま信じない。解くのに使わない半分の点で確かめ、今の補正より明らかに多くの点が合い、続く写真でも同じ解になったときだけ動かす
 *  - 動かした後も写真ごとに確かめ、合わなくなれば UNSURE に戻す。確かめられない間の点は元の地図に入れない（間違いを混ぜない）
 *  - 地図と重ならない所（新しい向き・見失った後）では「仮の地図」を別に作る。元の地図とつながった時点で、仮の地図と写真をまとめて同じ補正で直す
 * 物の形は仮定しない（箱を円柱と誤った v0.107〜0.109 の失敗を繰り返さない）。OpenCV・Android に依存しない（手元の TrackTool と同じ物が動く）。
 */
class ScanTrack(private val center: FloatArray, size: Float) {
    /** 特徴点：正規化した画像の座標（x, y）と記述子（256 ビット） */
    class Feat(val xy: FloatArray, val des: LongArray) { val n get() = xy.size / 2 }

    /** ARCore（アンカー基準）→ 物 の補正 */
    class Fix(val yaw: Double, val t: DoubleArray) {
        private val c = cos(yaw); private val s = sin(yaw)
        fun apply(p: Pose): Pose {
            val r = p.r; val o = FloatArray(9)
            for (j in 0..2) { o[j] = (c * r[j] + s * r[6 + j]).toFloat(); o[3 + j] = r[3 + j]; o[6 + j] = (-s * r[j] + c * r[6 + j]).toFloat() }
            return Pose(o, floatArrayOf((c * p.t[0] + s * p.t[2] + t[0]).toFloat(), (p.t[1] + t[1]).toFloat(), (-s * p.t[0] + c * p.t[2] + t[2]).toFloat()))
        }
        /** 2 つの補正が点 q（ARCore の座標）を動かす先の差 [m] */
        fun gap(o: Fix, q: FloatArray): Double {
            val dx = (c - o.c) * q[0] + (s - o.s) * q[2] + t[0] - o.t[0]; val dy = t[1] - o.t[1]; val dz = -(s - o.s) * q[0] + (c - o.c) * q[2] + t[2] - o.t[2]
            return sqrt(dx * dx + dy * dy + dz * dz)
        }
        companion object { val NONE = Fix(0.0, DoubleArray(3)) }
    }

    enum class State { OK, UNSURE }

    /** matches：地図と組になった点、ok：今の補正で合う点、best：いちばん合う解で合う点、gapMm：その解と今の補正の差（解けなければ -1）、moved：この写真で補正を動かした */
    class Report(val state: State, val matches: Int, val ok: Int, val best: Int, val gapMm: Float, val moved: Boolean) {
        override fun toString() = "$state matches $matches ok $ok best $best gap %.1f mm%s".format(java.util.Locale.US, gapMm, if (moved) " MOVED" else "")
    }

    @Volatile var fix = Fix.NONE; private set
    @Volatile var state = State.OK; private set
    /** 位置が違うおそれがある（見失って戻った・食い違いを見つけた）。新しい向きでまだ確かめられないだけなら false */
    @Volatile var trouble = false; private set
    /** 写真の番号 → その写真の補正。UNSURE の間の写真は、補正が決まった時点で 1 枚ずつの解に直す */
    val fixes = java.util.concurrent.ConcurrentHashMap<Int, Fix>()

    // 地図。物とまわりの机の点だけ（遠い背景は奥行きが不確かで、位置を誤らせる）
    private val reach = REACH * size
    private var nMap = 0
    private val mx = FloatArray(3 * MAX_MAP); private val md = LongArray(4 * MAX_MAP); private val mv = FloatArray(3 * MAX_MAP)
    private val hits = ByteArray(MAX_MAP); private val ma = FloatArray(6 * MAX_MAP) // 点の情報行列（xx xy xz yy yz zz）
    private val prov = BooleanArray(MAX_MAP); private var turn = 0; private var added = 0
    private class Key(val f: Feat, val p: Pose, val used: BooleanArray)
    private val keys = ArrayDeque<Key>()
    private class Wait(val idx: Int, val est: Fix?)
    private val wait = ArrayList<Wait>()
    private var provFix: Fix? = null // 仮の地図を作ったときの補正
    private var cand: Fix? = null; private var bad = 0
    private val rnd = java.util.Random(1)
    val mapSize get() = nMap

    /** まだ確かめられていない写真の番号 */
    @Synchronized fun unsettled(): Set<Int> = wait.mapNotNullTo(HashSet()) { w -> w.idx.takeIf { it >= 0 } }

    /** 追跡が外れて戻ったとき：確かめるまで信用しない */
    @Synchronized fun suspect() { if (nMap < MIN_MAP) { nMap = 0; keys.clear() } else { state = State.UNSURE; trouble = true; cand = null; keys.clear() } }

    /** 写真 1 枚（idx < 0 は、確かめるためだけのコマ）。raw は ARCore の姿勢（アンカー基準）、fx は f の作られた画像の焦点距離 [画素] */
    @Synchronized fun step(idx: Int, f: Feat, raw: Pose, fx: Float): Report {
        val tol = TOL_PX / fx
        val cur = fix.apply(raw)
        val (mi, fi) = match(f, cur)
        val ok = count(mi, fi, f, raw, fix, tol, 0, 1)
        var est: Fix? = null; var best = ok; var gap = -1.0; var moved = false
        if (mi.size >= MIN_MATCH) solve(mi, fi, f, raw, tol)?.let { e ->
            // 解くのに使っていない半分（奇数番）で確かめる
            val h1 = count(mi, fi, f, raw, e, tol, 1, 2); val h0 = count(mi, fi, f, raw, fix, tol, 1, 2)
            best = count(mi, fi, f, raw, e, tol, 0, 1); gap = e.gap(fix, center)
            if (h1 >= MIN_HOLD && h1 >= WIN * h0 && best >= MIN_SHARE * mi.size) est = e
            else if (h1 >= MIN_HOLD && gap < DEAD_M && best >= MIN_SHARE * mi.size) est = e // 今の補正でよい（小さな差だけ）
        }
        val e = est
        when {
            nMap < MIN_MAP -> { fixes[idx] = fix; grow(f, cur, mi, fi) } // 最初の地図ができるまでは判定しない
            e != null && gap < DEAD_M -> { // 確かめられた。ARCore は跳んだ後、20 秒ほどかけて自分で戻る。
                // 補正なしでも（緩めた範囲で）同じくらい合うなら補正なしへ寄せ、自分の誤差を積み重ねない。そうでなければ、目立つ差だけ少しずつ追う
                val wide = LOOSE * tol; val plain = count(mi, fi, f, raw, Fix.NONE, wide, 0, 1) >= PLAIN * count(mi, fi, f, raw, e, wide, 0, 1)
                if (plain) fix = if (fix.gap(Fix.NONE, center) < 0.002) Fix.NONE else mix(fix, Fix.NONE) else if (gap > QUIET_M) fix = mix(fix, e)
                 state = State.OK; bad = 0; cand = null; settle(fix); fixes[idx] = fix; grow(f, fix.apply(raw), mi, fi)
            }
            e != null -> { // 食い違い。続く写真でも同じ解なら動かす
                state = State.UNSURE; trouble = true; wait += Wait(idx, e); fixes[idx] = fix
                val c = cand
                val home = e.gap(Fix.NONE, center) < DEAD_M // 補正なしに戻るだけなら（ARCore が自分で直した）1 枚で従う
                if (home || c != null && c.gap(e, center) < AGREE_M) { fix = if (home) Fix.NONE else e; cand = null; bad = 0; state = State.OK; moved = true; settle(e); keys.clear(); grow(f, fix.apply(raw), mi, fi) }
                else { cand = e; if (c == null) keys.clear() }
            }
            ok >= 2 * MIN_OK && ok >= MIN_SHARE * mi.size -> { // 解き直すまでもなく、今の補正で十分合う
                state = State.OK; bad = 0; cand = null; settle(fix); fixes[idx] = fix; grow(f, cur, mi, fi)
            }
            else -> { // 判定できない（模様が少ない・新しい向き）
                fixes[idx] = fix
                if (state == State.UNSURE) { wait += Wait(idx, null); grow(f, cur, mi, fi) }
                else if (ok >= MIN_OK) { bad = 0; grow(f, cur, mi, fi) }
                else if (++bad >= MAX_BAD) { keys.clear(); state = State.UNSURE; wait += Wait(idx, null) }
            }
        }
        return Report(state, mi.size, ok, best, if (gap < 0) -1f else (gap * 1000).toFloat(), moved)
    }

    private fun mix(a: Fix, b: Fix) = Fix(a.yaw + GAIN * (b.yaw - a.yaw), DoubleArray(3) { a.t[it] + GAIN * (b.t[it] - a.t[it]) })

    /** 補正が決まった：確かめられない間に撮った写真（自分の解があればそれ）と、仮の地図の点を同じ補正に直して元の地図に入れる */
    private fun settle(e: Fix) {
        for (w in wait) fixes[w.idx] = w.est ?: e
        wait.clear(); trouble = false
        val a = provFix ?: return; provFix = null
        val y = e.yaw - a.yaw; val c = cos(y); val s = sin(y)
        for (i in 0 until nMap) if (prov[i]) { prov[i] = false
            val x = mx[3 * i] - a.t[0]; val h = mx[3 * i + 1] - a.t[1]; val z = mx[3 * i + 2] - a.t[2]
            mx[3 * i] = (c * x + s * z + e.t[0]).toFloat(); mx[3 * i + 1] = (h + e.t[1]).toFloat(); mx[3 * i + 2] = (-s * x + c * z + e.t[2]).toFloat() }
    }

    /** 記述子の照合（往復で一致・2 番目との差）。今の向きから大きく違う所で見た点は除く */
    private fun match(f: Feat, cam: Pose, pv: Boolean = false): Pair<IntArray, IntArray> {
        val fw = cam.forward(); val sel = IntArray(nMap); var ns = 0
        for (i in 0 until nMap) if (prov[i] == pv && mv[3 * i] * fw[0] + mv[3 * i + 1] * fw[1] + mv[3 * i + 2] * fw[2] > VIEW_COS) sel[ns++] = i
        val bd = IntArray(f.n) { 999 }; val bi = IntArray(f.n) { -1 }; val sd = IntArray(f.n) { 999 }
        val md1 = IntArray(ns) { 999 }; val mf = IntArray(ns) { -1 }
        for (a in 0 until ns) { val o = 4 * sel[a]; val d0 = md[o]; val d1 = md[o + 1]; val d2 = md[o + 2]; val d3 = md[o + 3]
            for (j in 0 until f.n) { val q = 4 * j
                val d = java.lang.Long.bitCount(d0 xor f.des[q]) + java.lang.Long.bitCount(d1 xor f.des[q + 1]) + java.lang.Long.bitCount(d2 xor f.des[q + 2]) + java.lang.Long.bitCount(d3 xor f.des[q + 3])
                if (d < bd[j]) { sd[j] = bd[j]; bd[j] = d; bi[j] = a } else if (d < sd[j]) sd[j] = d
                if (d < md1[a]) { md1[a] = d; mf[a] = j }
            } }
        val m = IntArray(f.n); val g = IntArray(f.n); var n = 0
        for (j in 0 until f.n) if (bi[j] >= 0 && bd[j] <= MAX_HAM && mf[bi[j]] == j && bd[j] < RATIO * sd[j]) { m[n] = sel[bi[j]]; g[n++] = j }
        return m.copyOf(n) to g.copyOf(n)
    }

    private val q = DoubleArray(3)
    /** 地図の点 i を、補正 e を掛けた姿勢のカメラの座標（q）へ */
    private fun toCam(i: Int, raw: Pose, e: Fix) {
        val c = cos(e.yaw); val s = sin(e.yaw)
        val a = mx[3 * i] - e.t[0]; val b = mx[3 * i + 1] - e.t[1]; val d = mx[3 * i + 2] - e.t[2]
        val x = c * a - s * d - raw.t[0]; val y = b - raw.t[1]; val z = s * a + c * d - raw.t[2]
        for (k in 0..2) q[k] = raw.r[k] * x + raw.r[3 + k] * y + raw.r[6 + k] * z
    }

    private fun err(i: Int, j: Int, f: Feat, raw: Pose, e: Fix): Double {
        toCam(i, raw, e); if (q[2] < 0.03) return 9.0
        val u = q[0] / q[2] - f.xy[2 * j]; val v = q[1] / q[2] - f.xy[2 * j + 1]; return sqrt(u * u + v * v)
    }

    private fun count(mi: IntArray, fi: IntArray, f: Feat, raw: Pose, e: Fix, tol: Float, from: Int, step: Int): Int {
        var n = 0; var k = from; while (k < mi.size) { if (err(mi[k], fi[k], f, raw, e) < tol) n++; k += step }; return n
    }

    /** 偶数番の組だけから補正を解く。合う点が少なければ null */
    private fun solve(mi: IntArray, fi: IntArray, f: Feat, raw: Pose, tol: Float): Fix? {
        val n = (mi.size + 1) / 2
        var best: Fix? = null; var bn = 0; var iters = 0; var need = MAX_ITER
        while (iters < need) {
            // はじめは ψ＝今の値、途中から ±YAW_MAX を振る（見失って戻ったとき向きも違うことがある）
            val yaw = if (iters < 60) fix.yaw else fix.yaw + (rnd.nextDouble() * 2 - 1) * YAW_MAX
            iters++
            val a = 2 * rnd.nextInt(n); val b = 2 * rnd.nextInt(n); if (a == b) continue
            val e = linear(intArrayOf(a, b), mi, fi, f, raw, yaw) ?: continue
            val c = count(mi, fi, f, raw, e, 2 * tol, 0, 2)
            if (c > bn) { bn = c; best = e; val w = c.toDouble() / n; if (iters >= 60 || w > 0.5) need = minOf(MAX_ITER, maxOf(40, (4 * -4.6 / Math.log(1 - w * w + 1e-9)).toInt())) }
        }
        var e = best ?: return null
        if (bn < MIN_HOLD) return null
        for (k in 0 until 6) e = refine(mi, fi, f, raw, e, if (k < 3) 2 * tol else tol) ?: return null
        return e
    }

    /** ψ を決めたときの t：点と光線の距離の最小二乗（線形） */
    private fun linear(ks: IntArray, mi: IntArray, fi: IntArray, f: Feat, raw: Pose, yaw: Double): Fix? {
        val c = cos(yaw); val s = sin(yaw); val A = Array(3) { DoubleArray(4) }
        val cx = c * raw.t[0] + s * raw.t[2]; val cz = -s * raw.t[0] + c * raw.t[2]
        for (k in ks) {
            val u = f.xy[2 * fi[k]]; val v = f.xy[2 * fi[k] + 1]; val i = mi[k]
            val rx = raw.r[0] * u + raw.r[1] * v + raw.r[2]; val ry = raw.r[3] * u + raw.r[4] * v + raw.r[5]; val rz = raw.r[6] * u + raw.r[7] * v + raw.r[8]
            val l = sqrt((rx * rx + ry * ry + rz * rz).toDouble())
            val d = doubleArrayOf((c * rx + s * rz) / l, ry / l, (-s * rx + c * rz) / l)
            val w = doubleArrayOf(mx[3 * i] - cx, mx[3 * i + 1] - raw.t[1].toDouble(), mx[3 * i + 2] - cz)
            for (p in 0..2) for (r in 0..2) { val m = (if (p == r) 1.0 else 0.0) - d[p] * d[r]; A[p][r] += m; A[p][3] += m * w[r] }
        }
        return gauss(A)?.let { Fix(yaw, it) }
    }

    /** 再投影の誤差を最小にするガウス・ニュートン 1 回（ψ と t の 4 変数）。解が決まりきらない（どれかの向きが 5 mm より曖昧）なら null */
    private fun refine(mi: IntArray, fi: IntArray, f: Feat, raw: Pose, e: Fix, tol: Float): Fix? {
        val A = Array(4) { DoubleArray(5) }; val c = cos(e.yaw); val s = sin(e.yaw); var n = 0; val J = Array(2) { DoubleArray(4) }
        var k = 0
        while (k < mi.size) {
            val i = mi[k]; val j = fi[k]; k += 2
            if (err(i, j, f, raw, e) > tol) continue
            n++
            val a = mx[3 * i] - e.t[0]; val d = mx[3 * i + 2] - e.t[2]
            val dw = arrayOf(doubleArrayOf(-s * a - c * d, 0.0, c * a - s * d), doubleArrayOf(-c, 0.0, -s), doubleArrayOf(0.0, -1.0, 0.0), doubleArrayOf(s, 0.0, -c))
            val iz = 1 / q[2]; val u = q[0] * iz; val v = q[1] * iz
            for (p in 0..3) { val g = dw[p]; val r = raw.r
                val gx = r[0] * g[0] + r[3] * g[1] + r[6] * g[2]; val gy = r[1] * g[0] + r[4] * g[1] + r[7] * g[2]; val gz = r[2] * g[0] + r[5] * g[1] + r[8] * g[2]
                J[0][p] = (gx - u * gz) * iz; J[1][p] = (gy - v * gz) * iz }
            val res = doubleArrayOf(f.xy[2 * j] - u, f.xy[2 * j + 1] - v)
            for (z in 0..1) for (p in 0..3) { for (r in 0..3) A[p][r] += J[z][p] * J[z][r]; A[p][4] += J[z][p] * res[z] }
        }
        if (n < MIN_HOLD) return null
        // 向きは ARCore がよく知っているので弱く縛る（±1°）
        val w = (tol / 2) * (tol / 2); A[0][0] += w / (0.0175 * 0.0175)
        // 地図の点の誤差は互いに似ているので、点の数で割らず 20 点分までの情報とみなす
        for (p in 1..3) if (w / (A[p][p] * minOf(1.0, 20.0 / n)) > 0.005 * 0.005) return null
        val x = gauss(A) ?: return null
        return Fix(e.yaw + x[0], doubleArrayOf(e.t[0] + x[1], e.t[1] + x[2], e.t[2] + x[3]))
    }

    private fun gauss(A: Array<DoubleArray>): DoubleArray? {
        val n = A.size
        for (c in 0 until n) {
            var p = c; for (r in c + 1 until n) if (abs(A[r][c]) > abs(A[p][c])) p = r
            if (abs(A[p][c]) < 1e-9) return null
            val t = A[p]; A[p] = A[c]; A[c] = t
            for (r in 0 until n) if (r != c) { val k = A[r][c] / A[c][c]; for (j in c..n) A[r][j] -= k * A[c][j] }
        }
        return DoubleArray(n) { A[it][n] / A[it][it] }
    }

    /** 確かめられた写真から地図を増やす：直近の写真と照合し、2 本の光線が GROW_DEG 以上開いて交わる点だけ */
    private fun grow(f: Feat, p: Pose, mi: IntArray, fi: IntArray) {
        val used = BooleanArray(f.n)
        // 地図の点と組になり、実際に合った点は使用済み。合わなかった組の特徴点は新しい点になれる
        for (k in mi.indices) if (err(mi[k], fi[k], f, p, Fix.NONE) < EPI * 3) { used[fi[k]] = true; if (hits[mi[k]] < 100) hits[mi[k]]++; sharpen(mi[k], f, fi[k], p) }
        // 仮の地図とも照合し、同じ点を重ねて足さない
        if (state == State.UNSURE && provFix != null) { val (pm, pf) = match(f, p, true); for (k in pm.indices) if (err(pm[k], pf[k], f, p, Fix.NONE) < EPI * 3) { used[pf[k]] = true; sharpen(pm[k], f, pf[k], p) } }
        added = 0
        for (k in keys) {
            if (k.p.forward().let { a -> val b = p.forward(); a[0] * b[0] + a[1] * b[1] + a[2] * b[2] } < 0.85f) continue
            val dx = k.p.t[0] - p.t[0]; val dy = k.p.t[1] - p.t[1]; val dz = k.p.t[2] - p.t[2]
            if (dx * dx + dy * dy + dz * dz < 0.03f * 0.03f) continue
            pairUp(k, f, p, used)
        }
        keys.addLast(Key(f, p, used)); while (keys.size > KEYS) keys.removeFirst()
    }

    /** 点 i を、確かめられた写真 p の光線（特徴点 j）で精密にする（逐次の最小二乗。光線に直交する向きの情報だけが増える） */
    private fun sharpen(i: Int, f: Feat, j: Int, p: Pose) {
        val u = f.xy[2 * j]; val v = f.xy[2 * j + 1]; val l = sqrt((u * u + v * v + 1).toDouble())
        val d = DoubleArray(3) { (p.r[3 * it] * u + p.r[3 * it + 1] * v + p.r[3 * it + 2]) / l }
        val x = DoubleArray(3) { (mx[3 * i + it] - p.t[it]).toDouble() }; val z = d[0] * x[0] + d[1] * x[1] + d[2] * x[2]; val w = 1 / (z * z)
        val A = Array(3) { DoubleArray(4) }; var k = 0
        for (a in 0..2) { for (b in a..2) { ma[6 * i + k] += (w * ((if (a == b) 1.0 else 0.0) - d[a] * d[b])).toFloat(); A[a][b] = ma[6 * i + k].toDouble(); A[b][a] = A[a][b]; k++ }; A[a][3] = w * (z * d[a] - x[a]) }
        val e = gauss(A) ?: return; for (a in 0..2) mx[3 * i + a] += e[a].toFloat()
    }

    private fun pairUp(k: Key, f: Feat, p: Pose, used: BooleanArray) {
        // 相対の姿勢（f ← k）から、線（エピポーラ線）の近くにある記述子の近い点だけを見る
        val R = DoubleArray(9); val t = DoubleArray(3)
        for (i in 0..2) { for (j in 0..2) for (m in 0..2) R[3 * i + j] += (p.r[3 * m + i] * k.p.r[3 * m + j]).toDouble(); for (m in 0..2) t[i] += (p.r[3 * m + i] * (k.p.t[m] - p.t[m])).toDouble() }
        for (a in 0 until k.f.n) {
            if (k.used[a]) continue; if (added >= MAX_ADD) return
            val x = k.f.xy[2 * a]; val y = k.f.xy[2 * a + 1]
            val d = DoubleArray(3) { R[3 * it] * x + R[3 * it + 1] * y + R[3 * it + 2] }
            val l0 = t[1] * d[2] - t[2] * d[1]; val l1 = t[2] * d[0] - t[0] * d[2]; val l2 = t[0] * d[1] - t[1] * d[0]; val ln = sqrt(l0 * l0 + l1 * l1)
            var b = 999; var s = 999; var bj = -1
            for (j in 0 until f.n) {
                if (abs(l0 * f.xy[2 * j] + l1 * f.xy[2 * j + 1] + l2) > EPI * ln) continue
                var h = 0; for (z in 0..3) h += java.lang.Long.bitCount(k.f.des[4 * a + z] xor f.des[4 * j + z])
                if (h < b) { s = b; b = h; bj = j } else if (h < s) s = h
            }
            if (bj < 0 || b > MAX_HAM || b > RATIO * s || used[bj]) continue
            // 光線の交点（深さ λ：k から）
            val e = doubleArrayOf(f.xy[2 * bj].toDouble(), f.xy[2 * bj + 1].toDouble(), 1.0)
            val dd = d[0] * d[0] + d[1] * d[1] + d[2] * d[2]; val ee = e[0] * e[0] + e[1] * e[1] + 1; val de = d[0] * e[0] + d[1] * e[1] + d[2] * e[2]
            val sin2 = 1 - de * de / (dd * ee); if (sin2 < GROW_SIN * GROW_SIN) continue
            val dt = d[0] * t[0] + d[1] * t[1] + d[2] * t[2]; val et = e[0] * t[0] + e[1] * t[1] + e[2] * t[2]
            val la = (de * et - ee * dt) / (dd * ee - de * de); val lb = (dd * et - de * dt) / (dd * ee - de * de)
            if (la < 0.05 || lb < 0.05 || la > 3) continue
            val X = FloatArray(3); k.p.toWorld((x * la).toFloat(), (y * la).toFloat(), la.toFloat(), X)
            if (sqrt((X[0] - center[0]) * (X[0] - center[0]) + (X[1] - center[1]) * (X[1] - center[1]) + (X[2] - center[2]) * (X[2] - center[2])) > reach) continue
            // 満杯なら、一度も見直されていない古い点から入れ替える
            val at = if (nMap < MAX_MAP) nMap++ else { var g = 0; while (hits[turn] > 1 && g++ < MAX_MAP) turn = (turn + 1) % MAX_MAP; turn.also { turn = (turn + 1) % MAX_MAP } }
            hits[at] = 0; added++; prov[at] = state == State.UNSURE; if (prov[at] && provFix == null) provFix = fix
            val o = 3 * at; X.copyInto(mx, o)
            f.des.copyInto(md, 4 * at, 4 * bj, 4 * bj + 4); p.forward().copyInto(mv, o)
            ma.fill(0f, 6 * at, 6 * at + 6); sharpen(at, k.f, a, k.p); sharpen(at, f, bj, p)
            used[bj] = true; k.used[a] = true
        }
    }

    companion object {
        const val WIDTH = 960
        private const val MAX_MAP = 20000
        private const val REACH = 1.6f
        private const val MIN_MAP = 300
        private const val MAX_ADD = 150          // 写真 1 枚で増やす点
        private const val GAIN = 0.4
        private const val KEYS = 4
        private const val VIEW_COS = 0.64f       // 50°
        private const val MAX_HAM = 64
        private const val RATIO = 0.85f
        private const val EPI = 0.003f           // 正規化した座標（幅 960 で約 2 画素）
        private const val GROW_SIN = 0.09        // 約 5°
        private const val TOL_PX = 4f
        private const val MIN_MATCH = 24
        private const val MIN_HOLD = 10          // 確かめる半分で合うべき点
        private const val MIN_OK = 12
        private const val MIN_SHARE = 0.25f
        private const val WIN = 3                // 今の補正の何倍合えば食い違いとみるか
        private const val MAX_BAD = 3
        private const val DEAD_M = 0.015         // これ以下の差は仕上げの調整に任せる
        private const val QUIET_M = 0.005
        private const val LOOSE = 3f
        private const val PLAIN = 0.8
        private const val AGREE_M = 0.010
        private const val MAX_ITER = 400
        private val YAW_MAX = Math.toRadians(8.0)
    }
}
