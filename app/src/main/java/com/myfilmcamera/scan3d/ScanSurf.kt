package com.myfilmcamera.scan3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.96.0：撮影中の曲面の当てはめ。入力は積み上がった 3D の面（TSDF から取り出した頂点と向き）なので、画角を外れても消えない。
 * 閉じた形でなくてよい（面の一部だけで当てはめ、見えた範囲だけを持つ）。関数は次の 7 種：
 *   平面／球／円柱／円錐／曲がった回転体（半径が軸の高さの 2 次式）／放物面／鞍面（高さが 2 次式）
 * 種から広げて当てはめ直し、「外れた量＋関数の複雑さ」がいちばん小さい関数を選ぶ（単純な関数で足りるなら単純な方）。
 * 前の回の曲面は、今の頂点で支えられている限り引き継ぐ。呼ぶのは 1 つのスレッドから。
 * v0.98.0：毎回、引き継ぎ・追加のあとに整理する。同じ面を指す組は、1 つの式で両方を説明できれば当てはめ直して統合し、
 * できなければ弱い方（支えを失った古い像が先）を捨てる。関数の種類は、はっきり良くなるときだけ替える。
 * v0.101.0：
 *  - 深度の偏り（映り込み・黒い面）で波打った平面を曲面としない：平面からの外れが小さく、面の向きもそろっていれば平面にする
 *  - 直線で囲まれた面（ScanFace）があれば、先に平面として取る。その中の近い点から別の曲面を作らない
 *  - 引き継ぐときに形を疑う：前の式に合う点だけでなく、まわりの点も入れて、前の式の続きと白紙の当てはめを同じ物差しで比べる
 */
class ScanSurf {
    enum class Type { PLANE, SPHERE, CYLINDER, CONE, REVOLVED, PARABOLOID, SADDLE }

    /** o：原点、ex・ey・ez：軸（高さの式は ez が高さ、回転体は ez が軸）、c：係数 */
    class Surf(var type: Type, val o: DoubleArray, val ex: DoubleArray, val ey: DoubleArray, val ez: DoubleArray, val c: DoubleArray) {
        var face = false                    // 直線の輪郭から決めた平面
        var hits = 1; var misses = 0; var n = 0; var rms = 0.0
        var id = IntArray(0)                // 支えた点の番号（その回の中だけ有効）
        var grid = FloatArray(0)            // 表示の線分（1 本 9 値：始点・終点・面の向き）
        var pts = FloatArray(0)             // 支えた点の間引き（位置と向き 6 値ずつ、最大 PTS 個）。重なりの判定に使う
        val revolved get() = type == Type.SPHERE || type == Type.CYLINDER || type == Type.CONE || type == Type.REVOLVED
    }

    /** 曲がった軸（ScanSpine）。update のたびに作り直す */
    @Volatile var spines: List<ScanSpine.Spine> = emptyList(); private set
    val surfs = ArrayList<Surf>()
    private val rnd = java.util.Random(1)
    private var p = FloatArray(0); private var q = FloatArray(0); private var n = 0
    private var faces: List<ScanFace.Face> = emptyList(); private var axes: List<ScanAxis.Axis> = emptyList()
    private var tol = 0.004; private var cell = 0.012

    fun reset() { spines = emptyList(); surfs.clear(); faces = emptyList(); axes = emptyList() }

    private val tmp = DoubleArray(2)

    /** 点 i の曲面までの距離（符号つき、tmp[0]）と、向きの一致（|cos|、tmp[1]） */
    private fun eval(s: Surf, i: Int) {
        val x = p[i * 3] - s.o[0]; val y = p[i * 3 + 1] - s.o[1]; val z = p[i * 3 + 2] - s.o[2]
        val u = x * s.ex[0] + y * s.ex[1] + z * s.ex[2]; val v = x * s.ey[0] + y * s.ey[1] + z * s.ey[2]; val w = x * s.ez[0] + y * s.ez[1] + z * s.ez[2]
        val gu: Double; val gv: Double; val gw: Double; val f: Double; val c = s.c
        when {
            s.type == Type.SPHERE -> { val r = sqrt(u * u + v * v + w * w) + 1e-9; f = r - c[0]; gu = u / r; gv = v / r; gw = w / r }
            s.revolved -> { val r = sqrt(u * u + v * v) + 1e-9; f = r - (c[0] + w * (c[1] + w * c[2])); gu = u / r; gv = v / r; gw = -(c[1] + 2 * w * c[2]) }
            else -> { f = w - (c[0] * u * u + c[1] * u * v + c[2] * v * v + c[3] * u + c[4] * v + c[5])
                gu = -(2 * c[0] * u + c[1] * v + c[3]); gv = -(c[1] * u + 2 * c[2] * v + c[4]); gw = 1.0 }
        }
        val g = sqrt(gu * gu + gv * gv + gw * gw)
        tmp[0] = f / g
        tmp[1] = abs(q[i * 3] * (gu * s.ex[0] + gv * s.ey[0] + gw * s.ez[0]) + q[i * 3 + 1] * (gu * s.ex[1] + gv * s.ey[1] + gw * s.ez[1]) +
            q[i * 3 + 2] * (gu * s.ex[2] + gv * s.ey[2] + gw * s.ez[2])) / g
    }

    // ---------------------------------------------------------------- 当てはめ

    private fun frame(o: DoubleArray, ez: DoubleArray): Array<DoubleArray> {
        val t = if (abs(ez[1]) < 0.9) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0)
        val ex = unit(crossD(t, ez)); return arrayOf(o, ex, crossD(ez, ex), ez)
    }

    private fun mean(id: IntArray): DoubleArray {
        val m = DoubleArray(3); for (i in id) for (k in 0..2) m[k] += p[i * 3 + k]; for (k in 0..2) m[k] /= id.size.toDouble(); return m
    }

    private fun plane(id: IntArray): Surf? {
        val m = mean(id); val a = DoubleArray(9)
        for (i in id) for (r in 0..2) for (c in 0..2) a[r * 3 + c] += (p[i * 3 + r] - m[r]) * (p[i * 3 + c] - m[c])
        val f = frame(m, smallest(a) ?: return null)
        return Surf(Type.PLANE, f[0], f[1], f[2], f[3], DoubleArray(6))
    }

    /** 最小二乗：行 row(i, out) の線形結合で y(i) を表す */
    private inline fun lsq(id: IntArray, k: Int, row: (Int, DoubleArray) -> Double): DoubleArray? {
        val a = DoubleArray(k * k); val b = DoubleArray(k); val r = DoubleArray(k)
        for (i in id) { val y = row(i, r); for (s in 0 until k) { b[s] += r[s] * y; for (t in 0 until k) a[s * k + t] += r[s] * r[t] } }
        for (s in 0 until k) a[s * k + s] += 1e-12 * id.size
        return ScanBA.solve(a, b, k)?.takeIf { x -> x.all { it.isFinite() } }
    }

    private fun quadric(id: IntArray): Surf? {
        val s = plane(id) ?: return null
        val x = lsq(id, 6) { i, r ->
            val a = p[i * 3] - s.o[0]; val b = p[i * 3 + 1] - s.o[1]; val c = p[i * 3 + 2] - s.o[2]
            // 長さは 5 cm を 1 として桁をそろえる
            val u = 20 * (a * s.ex[0] + b * s.ex[1] + c * s.ex[2]); val v = 20 * (a * s.ey[0] + b * s.ey[1] + c * s.ey[2])
            r[0] = u * u; r[1] = u * v; r[2] = v * v; r[3] = u; r[4] = v; r[5] = 1.0
            20 * (a * s.ez[0] + b * s.ez[1] + c * s.ez[2])
        } ?: return null
        val c = doubleArrayOf(x[0] * 20, x[1] * 20, x[2] * 20, x[3], x[4], x[5] / 20)
        return Surf(if (4 * c[0] * c[2] - c[1] * c[1] < 0) Type.SADDLE else Type.PARABOLOID, s.o, s.ex, s.ey, s.ez, c)
    }

    private fun sphere(id: IntArray): Surf? {
        val m = mean(id)
        val x = lsq(id, 4) { i, r ->
            val a = 20 * (p[i * 3] - m[0]); val b = 20 * (p[i * 3 + 1] - m[1]); val c = 20 * (p[i * 3 + 2] - m[2])
            r[0] = 2 * a; r[1] = 2 * b; r[2] = 2 * c; r[3] = 1.0; a * a + b * b + c * c
        } ?: return null
        val r2 = x[3] + x[0] * x[0] + x[1] * x[1] + x[2] * x[2]
        if (r2 <= 0) return null
        val r = sqrt(r2) / 20
        if (r > MAX_R) return null
        val f = frame(doubleArrayOf(m[0] + x[0] / 20, m[1] + x[1] / 20, m[2] + x[2] / 20), doubleArrayOf(0.0, 1.0, 0.0))
        return Surf(Type.SPHERE, f[0], f[1], f[2], f[3], doubleArrayOf(r))
    }

    /** 回転体の軸：面の向きの直線はどれも軸と交わる（直線複体、線形）→ 半径の外れが減るように軸だけ少し動かす */
    private fun axis(id: IntArray): Array<DoubleArray>? {
        val m = mean(id); val mm = DoubleArray(9); val ma = DoubleArray(9); val aa = DoubleArray(9)
        for (i in id) {
            val x = doubleArrayOf(20 * (p[i * 3] - m[0]), 20 * (p[i * 3 + 1] - m[1]), 20 * (p[i * 3 + 2] - m[2]))
            val nn = doubleArrayOf(q[i * 3].toDouble(), q[i * 3 + 1].toDouble(), q[i * 3 + 2].toDouble()); val t = crossD(x, nn)
            for (r in 0..2) for (c in 0..2) { mm[r * 3 + c] += nn[r] * nn[c]; ma[r * 3 + c] += nn[r] * t[c]; aa[r * 3 + c] += t[r] * t[c] }
        }
        for (k in 0..2) mm[k * 4] += 1e-3 * id.size
        // m を消去：S = aa − maᵀ mm⁻¹ ma
        val inv = DoubleArray(9)
        for (c in 0..2) { val e = DoubleArray(3); e[c] = 1.0; val s = ScanBA.solve(mm.copyOf(), e, 3) ?: return null; for (r in 0..2) inv[r * 3 + c] = s[r] }
        val g = DoubleArray(9); val s = DoubleArray(9)
        for (r in 0..2) for (c in 0..2) for (k in 0..2) g[r * 3 + c] += inv[r * 3 + k] * ma[k * 3 + c]
        for (r in 0..2) for (c in 0..2) { s[r * 3 + c] = aa[r * 3 + c]; for (k in 0..2) s[r * 3 + c] -= ma[k * 3 + r] * g[k * 3 + c] }
        val a = smallest(s) ?: return null
        val mo = DoubleArray(3); for (r in 0..2) for (c in 0..2) mo[r] -= g[r * 3 + c] * a[c]
        val c = crossD(a, mo)
        return frame(doubleArrayOf(m[0] + c[0] / 20, m[1] + c[1] / 20, m[2] + c[2] / 20), a)
    }

    private fun profile(id: IntArray, f: Array<DoubleArray>, deg: Int): Surf? {
        val x = lsq(id, deg + 1) { i, r ->
            val a = p[i * 3] - f[0][0]; val b = p[i * 3 + 1] - f[0][1]; val c = p[i * 3 + 2] - f[0][2]
            val u = a * f[1][0] + b * f[1][1] + c * f[1][2]; val v = a * f[2][0] + b * f[2][1] + c * f[2][2]; val w = 20 * (a * f[3][0] + b * f[3][1] + c * f[3][2])
            r[0] = 1.0; if (deg > 0) r[1] = w; if (deg > 1) r[2] = w * w
            sqrt(u * u + v * v)
        } ?: return null
        if (x[0] > MAX_R) return null
        return Surf(when (deg) { 0 -> Type.CYLINDER; 1 -> Type.CONE; else -> Type.REVOLVED }, f[0], f[1], f[2], f[3],
            doubleArrayOf(x[0], if (deg > 0) x[1] * 20 else 0.0, if (deg > 1) x[2] * 400 else 0.0))
    }

    private fun revolve(id: IntArray, deg: Int, start: Surf?): Surf? {
        var f = if (start != null && start.revolved && start.type != Type.SPHERE) arrayOf(start.o, start.ex, start.ey, start.ez) else axis(id) ?: return null
        var best = profile(id, f, deg) ?: return null
        val sub = if (id.size > 300) IntArray(300) { id[it * id.size / 300] } else id
        fun res(s: Surf) = DoubleArray(sub.size) { eval(s, sub[it]); tmp[0].coerceIn(-3 * tol, 3 * tol) }
        fun move(d: DoubleArray): Array<DoubleArray> {
            val o = DoubleArray(3) { f[0][it] + d[0] * f[1][it] + d[1] * f[2][it] }
            return frame(o, unit(DoubleArray(3) { f[3][it] + 20 * (d[2] * f[1][it] + d[3] * f[2][it]) }))
        }
        var r0 = res(best); var e0 = r0.sumOf { it * it }
        for (iter in 0 until 4) {
            val h = 1e-4; val J = Array(4) { k -> val s = profile(sub, move(DoubleArray(4) { if (it == k) h else 0.0 }), deg) ?: return best; val r = res(s); DoubleArray(r.size) { (r[it] - r0[it]) / h } }
            val a = DoubleArray(16); val b = DoubleArray(4)
            for (r in 0..3) { for (c in 0..3) a[r * 4 + c] = J[r].indices.sumOf { J[r][it] * J[c][it] }; b[r] = -J[r].indices.sumOf { J[r][it] * r0[it] }; a[r * 5] = a[r * 5] * 1.01 + 1e-9 }
            val d = ScanBA.solve(a, b, 4) ?: break
            if (d.any { !it.isFinite() || abs(it) > 0.03 }) break
            val nf = move(d); val s = profile(sub, nf, deg) ?: break; val r = res(s); val e = r.sumOf { it * it }
            if (e >= e0) break
            val done = e > 0.98 * e0
            f = nf; best = s; r0 = r; e0 = e
            if (done) break
        }
        return profile(id, f, deg) ?: best
    }

    private fun fit(t: Int, id: IntArray, start: Surf?): Surf? = when (t) {
        0 -> plane(id); 1 -> sphere(id); 2 -> revolve(id, 0, start); 3 -> revolve(id, 1, start); 4 -> revolve(id, 2, start); else -> quadric(id)
    }

    // ---------------------------------------------------------------- 種から広げて、関数を選ぶ

    private val grid = HashMap<Long, IntArray>()
    private fun key(i: Int, dx: Int = 0, dy: Int = 0, dz: Int = 0) = Tsdf.blockKey(
        Math.floor(p[i * 3] / cell).toInt() + dx, Math.floor(p[i * 3 + 1] / cell).toInt() + dy, Math.floor(p[i * 3 + 2] / cell).toInt() + dz)

    /** seed とつながっていて、曲面に合う点（距離 tol・向き 32° 以内） */
    private fun grow(s: Surf, seeds: IntArray, free: BooleanArray): IntArray {
        val state = ByteArray(n); val out = IntArray(n); var m = 0
        fun ok(i: Int): Boolean { if (state[i] != 0.toByte()) return false; state[i] = 1; if (!free[i]) return false; eval(s, i); return abs(tmp[0]) < tol && tmp[1] > 0.85 }
        for (i in seeds) if (ok(i)) out[m++] = i
        var h = 0
        while (h < m) {
            val i = out[h++]
            for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) grid[key(i, dx, dy, dz)]?.let { for (j in it) if (ok(j)) out[m++] = j }
        }
        return out.copyOf(m)
    }

    /** 平面で足りるか：平面からの外れ（90%）が小さく、向きのばらつき（90%）も FLAT_COS 以内 */
    private fun flat(id: IntArray): Surf? {
        val s = plane(id) ?: return null; val r = DoubleArray(id.size); val c = DoubleArray(id.size); val w = DoubleArray(id.size)
        for ((k, i) in id.withIndex()) { eval(s, i); r[k] = abs(tmp[0]); c[k] = tmp[1]
            w[k] = sqrt((0..2).sumOf { val d = p[i * 3 + it] - s.o[it]; d * d }) }
        r.sort(); c.sort(); w.sort(); val at = id.size * 9 / 10
        return s.takeIf { r[at] < max(1.5 * tol, FLAT_RATIO * 2 * w[at]) && c[id.size / 10] > FLAT_COS }
    }

    /** starts：軸などの出発点（null は白紙から）。どれも同じ点の集まりで比べて、いちばん良い式を返す */
    private fun best(seeds: IntArray, free: BooleanArray, vararg starts: Surf?): Pair<Surf, IntArray>? {
        val cand = ArrayList<Pair<Surf, IntArray>>(); val old = starts.firstOrNull()
        for (start in starts) for (t in 0..5) {
            if (start == null && starts.size > 1 && t !in 2..4) continue // 出発点を使うのは回転体だけ
            var id = seeds; var s = fit(t, id, start) ?: continue
            for (it in 0 until 5) {
                val g = grow(s, seeds, free)
                if (g.size < MIN_POINTS) { id = g; break }
                val same = abs(g.size - id.size) < 0.02 * g.size
                id = g; s = fit(t, id, s) ?: break
                if (same) break
            }
            if (id.size < MIN_POINTS) continue
            id = grow(s, seeds, free)
            if (id.size >= MIN_POINTS) cand += (if (s.type == Type.PLANE) s else flat(id) ?: s) to id
        }
        if (cand.isEmpty()) return null
        // どれかの関数で説明できた点の全部で比べる。となり同士の誤差は似るので点の数は 1/4 とみなす
        val inAny = BooleanArray(n); for (c in cand) for (i in c.second) inAny[i] = true
        val sg = tol / 2.5
        return cand.minByOrNull { (s, id) ->
            val mine = BooleanArray(n); for (i in id) mine[i] = true
            var e = 0.0
            for (i in 0 until n) if (inAny[i]) e += if (mine[i]) { eval(s, i); (tmp[0] / sg) * (tmp[0] / sg) } else 6.25
            val k = when (s.type) { Type.PLANE -> 3; Type.SPHERE -> 4; Type.CYLINDER -> 5; Type.CONE -> 6; Type.REVOLVED -> 7; else -> 8 }
            e / 4 + 2 * k * ln(max(8.0, inAny.count { it } / 4.0)) - if (s.type == old?.type) KEEP else 0.0
        }
    }

    /** m：積み上がった面、bottom：机の高さの下端、voxel：ボクセル [m] */
    fun update(m: Mesh, bottomY: Float, voxel: Float, faces: List<ScanFace.Face> = emptyList(), axes: List<ScanAxis.Axis> = emptyList()) {
        this.faces = faces; this.axes = axes
        val use = ArrayList<Int>(); val step = 1
        for (i in 0 until m.vertexCount step step) if (m.weights[i] >= MIN_WEIGHT && m.positions[i * 3 + 1] > bottomY + 3 * voxel) use += i
        n = min(use.size, MAX_POINTS); tol = 1.0 * voxel; cell = 2.5 * voxel
        p = FloatArray(n * 3); q = FloatArray(n * 3); grid.clear()
        for (i in 0 until n) { val j = use[(i.toLong() * use.size / n).toInt()]; for (k in 0..2) { p[i * 3 + k] = m.positions[j * 3 + k]; q[i * 3 + k] = m.normals[j * 3 + k] } }
        if (use.size > n && n > 0) cell *= sqrt(use.size.toDouble() / n)
        val lists = HashMap<Long, ArrayList<Int>>()
        for (i in 0 until n) lists.getOrPut(key(i)) { ArrayList() } += i
        for ((k, v) in lists) grid[k] = v.toIntArray()
        val free = BooleanArray(n) { true }
        // v0.104.0：直線で囲まれた面の近くは箱の表面なので除く。まっすぐな軸（ScanAxis）と重なるものは出さない
        spines = ScanSpine.find(p, q, voxel.toDouble()) { i -> val x = p[i * 3].toDouble(); val y = p[i * 3 + 1].toDouble(); val z = p[i * 3 + 2].toDouble(); faces.none { abs(it.dist(x, y, z)) < 0.008 && it.covers(x, y, z) } }
            .filterNot { s -> s.kind == ScanSpine.Kind.LINE && axes.any { a -> a.off(s.path[0]) < 0.01 && a.off(s.path[1]) < 0.01 } }

        fun take(s: Surf, id: IntArray) {
            var e = 0.0
            for (i in id) { eval(s, i); e += tmp[0] * tmp[0]; free[i] = false }
            s.id = id; s.n = id.size; s.rms = sqrt(e / id.size); s.grid = lines(s, id)
            val m = min(id.size, PTS)
            s.pts = FloatArray(m * 6) { val i = id[it / 6 * id.size / m]; if (it % 6 < 3) p[i * 3 + it % 6] else q[i * 3 + it % 6 - 3] }
        }
        surfs.forEach { it.id = IntArray(0) }
        // 前の曲面を大きい順に確かめて引き継ぐ
        val old = surfs.sortedByDescending { it.n * min(it.hits, 5) }.toMutableList(); surfs.clear()
        // 直線で囲まれた平面を先に取る。面から離れた点・輪郭の中の円の内側（凹み・出っ張り）は残す
        val round = axes.filter { it.rings.isNotEmpty() }
        for (f in faces) {
            val hit = ArrayList<Int>()
            for (i in 0 until n) {
                val x = p[i * 3].toDouble(); val y = p[i * 3 + 1].toDouble(); val z = p[i * 3 + 2].toDouble(); val d = abs(f.dist(x, y, z))
                if (d > FACE_FAR || !f.covers(x, y, z)) continue
                // 軸の分かった回転体（ユニット・穴）の中は、凹み・出っ張りとして残す
                if (d > tol && round.any { a -> abs(a.d[0] * f.n[0] + a.d[1] * f.n[1] + a.d[2] * f.n[2]) > 0.94 && a.off(doubleArrayOf(x, y, z)) < 1.1 * a.rings.maxOf { it[1] } + tol }) continue
                // v0.102.0：深度が面から外れていても、輪郭の方を信じて曲面の種にしない（黒い面の深度は丸くふくらみ、箱が円柱・円錐になっていた）
                free[i] = false
                if (d > FACE_TOL || abs(q[i * 3] * f.n[0] + q[i * 3 + 1] * f.n[1] + q[i * 3 + 2] * f.n[2]) < 0.7) continue
                hit += i
            }
            if (hit.size < MIN_POINTS) continue
            val fr = frame(f.o.copyOf(), f.n); val s = Surf(Type.PLANE, fr[0], fr[1], fr[2], fr[3], DoubleArray(6)); s.face = true
            // v0.114.0：同じ面の前の回の像は、回数だけ引き継いで消す（残していたので、1 つの面が 2〜3 枚に重複していた：222515）
            val prev = old.filter { it.type == Type.PLANE && abs(it.ez[0] * f.n[0] + it.ez[1] * f.n[1] + it.ez[2] * f.n[2]) > 0.95 && abs(f.dist(it.o[0], it.o[1], it.o[2])) < 0.01 }
            prev.maxOfOrNull { it.hits }?.let { s.hits = it + 1 }; old.removeAll { it in prev && f.covers(it.o[0], it.o[1], it.o[2]) }
            s.hits = max(s.hits, CONFIRM); take(s, hit.toIntArray()); surfs += s
        }
        for (s in old) {
            val near = (0 until n).filter { free[it] && nearGrid(s, it) && run { eval(s, it); abs(tmp[0]) < WIDE * tol && tmp[1] > 0.5 } }.toIntArray()
            val fits = near.count { eval(s, it); abs(tmp[0]) < tol && tmp[1] > 0.85 }
            // 前の式に合う点が減っていても、まわりの点で別の式が立つなら作り直す（合う点が足りなければ消える）
            val b = if (near.size >= MIN_POINTS && near.size > 0.4 * s.n) best(near, free, s, null)?.takeIf { it.second.size > 0.4 * min(s.n, max(fits, near.size / 2)) } else null
            if (b == null) { if (++s.misses < 4) surfs += s; continue }
            b.first.hits = s.hits + 1; take(b.first, b.second); surfs += b.first
        }
        // 残りの点から新しい曲面を探す
        var fail = 0
        while (surfs.size < MAX_SURFS && fail < 14) {
            val left = (0 until n).filter { free[it] }
            if (left.size < MIN_POINTS) break
            val i0 = left[rnd.nextInt(left.size)]
            val r = if (fail % 2 == 0) 6 * voxel else 3.5f * voxel
            val seed = left.filter { d2(it, i0) < r * r && q[it * 3] * q[i0 * 3] + q[it * 3 + 1] * q[i0 * 3 + 1] + q[it * 3 + 2] * q[i0 * 3 + 2] > 0.5f }.toIntArray()
            val b = if (seed.size >= 10) best(seed, free, null) else null
            if (b == null) { fail++; continue }
            take(b.first, b.second); surfs += b.first; fail = 0
        }
        consolidate(::take)
    }

    /** 整理：強い順（今回も支えられた → 点数×回数）に見て、同じ面を指すものを 1 つにまとめる */
    private fun consolidate(take: (Surf, IntArray) -> Unit) {
        val order = surfs.sortedWith(compareBy<Surf> { it.misses > 0 }.thenByDescending { it.n * min(it.hits, 5) })
        surfs.clear()
        for (b in order) {
            val at = surfs.indexOfFirst { same(it, b) }
            if (at < 0) { surfs += b; continue }
            var a = surfs[at]
            if (a.face) continue // 輪郭から決めた面は動かさない
            // 1 つの式で両方の点を説明できるなら、合わせて当てはめ直す（分かれて見つかった面のつなぎ合わせ）
            if (a.id.isNotEmpty() && b.id.isNotEmpty()) {
                val all = a.id + b.id; val free = BooleanArray(n); for (i in all) free[i] = true
                val m = best(all, free, a)
                if (m != null && m.second.size >= MERGE * all.size) { m.first.hits = a.hits; take(m.first, m.second); a = m.first }
            }
            a.hits = max(a.hits, b.hits) // 像が入れ替わっても表示が途切れないように
            surfs[at] = a
        }
    }

    /** どちらかの支えの大半が、もう一方の面の上（3×tol 以内）にあり、実際に近くで向きも同じ */
    private fun same(a: Surf, b: Surf): Boolean {
        fun hit(x: Surf, y: Surf) = overlap(x, y, 3 * tol).let { it.first > 0.6 && it.second > 0.05 }
        return hit(a, b) || hit(b, a)
    }

    private fun d2(i: Int, j: Int): Float { val x = p[i * 3] - p[j * 3]; val y = p[i * 3 + 1] - p[j * 3 + 1]; val z = p[i * 3 + 2] - p[j * 3 + 2]; return x * x + y * y + z * z }

    /** 前に見つけた範囲（表示の線の外接の箱＋3 cm）の中か：同じ式の延長にある別の面を取り込まない */
    private fun nearGrid(s: Surf, i: Int): Boolean {
        val b = s.box
        for (k in 0..2) if (p[i * 3 + k] < b[k] - 0.03f || p[i * 3 + k] > b[3 + k] + 0.03f) return false
        return true
    }
    private val Surf.box: FloatArray get() {
        val b = floatArrayOf(9f, 9f, 9f, -9f, -9f, -9f)
        for (l in 0 until grid.size / 9) for (e in 0..1) for (k in 0..2) { val v = grid[l * 9 + e * 3 + k]; b[k] = min(b[k], v); b[3 + k] = max(b[3 + k], v) }
        return b
    }

    // ---------------------------------------------------------------- 表示の線（点のある升の縁だけ＝開いた形のまま）

    private fun lines(s: Surf, id: IntArray): FloatArray {
        val rev = s.revolved; val a = DoubleArray(id.size); val b = DoubleArray(id.size)
        for ((k, i) in id.withIndex()) {
            val x = p[i * 3] - s.o[0]; val y = p[i * 3 + 1] - s.o[1]; val z = p[i * 3 + 2] - s.o[2]
            val u = x * s.ex[0] + y * s.ex[1] + z * s.ex[2]; val v = x * s.ey[0] + y * s.ey[1] + z * s.ey[2]
            if (rev) { a[k] = atan2(v, u); b[k] = x * s.ez[0] + y * s.ez[1] + z * s.ez[2] } else { a[k] = u; b[k] = v }
        }
        var a0 = a.min(); var a1 = a.max(); val b0 = b.min(); val b1 = b.max()
        if (rev) { a0 = -PI; a1 = PI }
        val na = if (rev) 24 else NG; val nb = if (rev) 5 else NG
        val da = max((a1 - a0) / na, 1e-6); val db = max((b1 - b0) / nb, 1e-6)
        val cnt = IntArray(na * nb)
        for (k in id.indices) cnt[min(nb - 1, ((b[k] - b0) / db).toInt()) * na + min(na - 1, ((a[k] - a0) / da).toInt())]++
        val need = max(1, id.size / (na * nb) / 6)
        fun on(i: Int, j: Int) = j in 0 until nb && (if (rev) cnt[j * na + Math.floorMod(i, na)] >= need else i in 0 until na && cnt[j * na + i] >= need)
        val out = FloatList()
        fun at(i: Double, j: Double): DoubleArray {
            val x = a0 + i * da; val y = b0 + j * db; val u: Double; val v: Double; val w: Double
            if (rev) {
                val r = if (s.type == Type.SPHERE) sqrt(max(0.0, s.c[0] * s.c[0] - y * y)) else max(0.0, s.c[0] + y * (s.c[1] + y * s.c[2]))
                u = r * cos(x); v = r * sin(x); w = y
            } else { u = x; v = y; val c = s.c; w = c[0] * u * u + c[1] * u * v + c[2] * v * v + c[3] * u + c[4] * v + c[5] }
            return DoubleArray(3) { s.o[it] + u * s.ex[it] + v * s.ey[it] + w * s.ez[it] }
        }
        // 面の向き（裏を向いた線を描かないため）：点の向きの平均と同じ側にそろえる
        var side = 0.0
        fun normal(i: Double, j: Double): DoubleArray { val c = at(i, j); val e = at(i + 0.05, j); val g = at(i, j + 0.05)
            return unit(crossD(DoubleArray(3) { e[it] - c[it] }, DoubleArray(3) { g[it] - c[it] })) }
        for (k in id.indices step max(1, id.size / 60)) { val m = normal((a[k] - a0) / da, (b[k] - b0) / db); val i = id[k]; side += m[0] * q[i * 3] + m[1] * q[i * 3 + 1] + m[2] * q[i * 3 + 2] }
        val sg = if (side < 0) -1f else 1f
        fun seg(i0: Int, j0: Int, i1: Int, j1: Int) {
            val x = at(i0.toDouble(), j0.toDouble()); val y = at(i1.toDouble(), j1.toDouble()); val m = normal((i0 + i1) / 2.0, (j0 + j1) / 2.0)
            out.add(x[0].toFloat(), x[1].toFloat(), x[2].toFloat()); out.add(y[0].toFloat(), y[1].toFloat(), y[2].toFloat())
            out.add(sg * m[0].toFloat(), sg * m[1].toFloat(), sg * m[2].toFloat())
        }
        // 縁の線はすべて、中の線は平面では出さず、曲面では 1 本おき（画面を混ませない）
        val curved = s.type != Type.PLANE
        for (j in 0..nb) for (i in 0 until na) { val x = on(i, j - 1); val y = on(i, j); if (x != y || (x && curved && j % 2 == 0)) seg(i, j, i + 1, j) }
        for (j in 0 until nb) for (i in 0..(if (rev) na - 1 else na)) { val x = on(i - 1, j); val y = on(i, j); if (x != y || (x && curved && i % (if (rev) 4 else 2) == 0)) seg(i, j, i, j + 1) }
        return out.toArray()
    }

    /** b の支えのうち、a の面の上（距離 d 以内・向きが合う）にある割合と、そのうち a の支えの点が近く（NEAR）にある割合 */
    internal fun overlap(a: Surf, b: Surf, d: Double): Pair<Double, Double> {
        val m = b.pts.size / 6; if (m == 0 || a.pts.isEmpty()) return 0.0 to 0.0
        val keepP = p; val keepQ = q
        p = FloatArray(m * 3) { b.pts[it / 3 * 6 + it % 3] }; q = FloatArray(m * 3) { b.pts[it / 3 * 6 + 3 + it % 3] }
        var on = 0; var near = 0
        for (i in 0 until m) {
            eval(a, i); if (abs(tmp[0]) >= d || tmp[1] <= 0.85) continue
            on++
            for (j in 0 until a.pts.size / 6) {
                val x = a.pts[j * 6] - p[i * 3]; val y = a.pts[j * 6 + 1] - p[i * 3 + 1]; val z = a.pts[j * 6 + 2] - p[i * 3 + 2]
                var dot = 0f; for (k in 0..2) dot += a.pts[j * 6 + 3 + k] * q[i * 3 + k]   // 薄い板の表裏は別の面
                if (dot > 0.7f && x * x + y * y + z * z < NEAR * NEAR) { near++; break }
            }
        }
        p = keepP; q = keepQ
        return on.toDouble() / m to near.toDouble() / m
    }

    /** 表示する曲面：CONFIRM 回以上続けて支えられたもの */
    fun confirmed() = surfs.filter { !blob(it) && (it.supported()) }

    /**
     * v0.102.0：直線から箱・角柱と分かっているのに、その表面の近くに当たった曲面（深度の丸まり）。
     * 本物の回転体なら縁の円から同じ軸が見つかるので、軸の裏づけがあるものだけ残す
     */
    private fun blob(s: Surf): Boolean {
        if (s.type == Type.PLANE || s.pts.isEmpty() || axes.none { it.kind == ScanAxis.Kind.PRISM }) return false
        if (s.revolved && axes.any { a -> a.rings.isNotEmpty() && (s.type == Type.SPHERE || abs(a.d[0] * s.ez[0] + a.d[1] * s.ez[1] + a.d[2] * s.ez[2]) > 0.95) && a.off(s.o) < 0.015 }) return false
        val m = s.pts.size / 6
        val near = (0 until m).count { i -> val x = DoubleArray(3) { s.pts[i * 6 + it].toDouble() }
            faces.any { abs(it.dist(x[0], x[1], x[2])) < 0.02 } && axes.any { a -> a.kind == ScanAxis.Kind.PRISM && (0..2).sumOf { (x[it] - a.o[it]) * a.d[it] } in a.lo - 0.02..a.hi + 0.02 } }
        return near > 0.6 * m
    }

    private fun Surf.supported() = let { it.hits >= CONFIRM && (it.rms < 0.6 * tol || it.type == Type.PLANE && it.rms < 1.2 * tol) || it.face && it.misses == 0 }

    companion object {
        const val CONFIRM = 3
        const val MIN_POINTS = 40
        const val MAX_POINTS = 3000
        const val MAX_SURFS = 24
        const val MIN_WEIGHT = 3f
        const val MAX_R = 0.5
        const val PTS = 80
        const val FLAT_RATIO = 0.05   // 広がりのこの割合より小さい反りは、深度の偏りとみなす
        const val FLAT_COS = 0.82     // 向きのばらつき 約 35°
        const val FACE_TOL = 0.010    // 輪郭から決めた面に属するとみなす深度の外れ [m]
        const val FACE_FAR = 0.030
        const val WIDE = 3.0          // 見直しのとき、前の式からこの倍まで離れた点も入れる
        const val NEAR = 0.015f
        const val KEEP = 10.0       // 今の種類を続けるときの下駄（評価値）
        const val MERGE = 0.85      // 当てはめ直しがこの割合の点を説明できれば統合
        private const val NG = 8

        internal fun crossD(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
        internal fun unit(a: DoubleArray): DoubleArray { val l = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]); return if (l > 0) DoubleArray(3) { a[it] / l } else a }
        /** 3×3 対称行列のいちばん小さい固有値の向き */
        internal fun smallest(a: DoubleArray): DoubleArray? {
            val (w, v) = ScanBA.jacobiEigen(a, 3); val k = (0..2).minByOrNull { w[it] } ?: return null
            return DoubleArray(3) { v[it * 3 + k] }.takeIf { x -> x.all { it.isFinite() } }?.let { unit(it) }
        }
    }
}
