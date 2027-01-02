package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 写真の照合による姿勢・内部パラメータ・歪みの調整（v0.60.0）。Android にも OpenCV にも依らない。
 *
 * ARCore の写真の姿勢（位置 約 6 mm・向き 約 0.9° 狂う）を出発点にし、特徴点の照合（ScanSift と ScanMatch で別に行う）から
 *  1. ARCore の相対姿勢によるエピポーラ線からの距離で照合を絞る
 *  2. 同じ点の観測をまとめる（同じ写真が 2 回入る結合はしない）
 *  3. 三角測量（全観測の DLT）と、姿勢（点を固定、写真ごと）・内部パラメータ（fx・fy・cx・cy・k1・k2）の調整を、
 *     外れとみなす再投影誤差を 16 → 2 px と絞りながら交互に繰り返す
 *  4. 全体を ARCore の位置に相似変換で合わせ直す（大きさ・上下は ARCore のまま）
 * 2026-12-10 に v0.59.0 の実機の写真 38 枚で、同じ手順を作業環境（Python・OpenCV）で確かめた：
 * 再投影誤差 2.84 → 0.57 px（1280 幅）、多視点ステレオの一致 8% → 29%（pycolmap で求めた姿勢と同等）。
 *
 * 画素の約束：ここでは OpenCV と同じ（画素の中心＝整数）。アプリの Intrinsics（中心＝整数＋0.5）とは cx・cy が 0.5 違う。
 */
object ScanBA {
    /** 照合 1 組：写真 a と b、特徴点の番号の組（ia0, ib0, ia1, ib1, …） */
    class Pair(val a: Int, val b: Int, val m: IntArray, val free: Boolean = false)

    class Result(
        /** カメラ→世界の回転（行優先 3×3、CV の約束）とカメラの位置。ARCore の世界（アンカー基準）に合わせ済み */
        val rot: List<FloatArray>, val pos: List<FloatArray>,
        /** 作業の幅での内部パラメータ（OpenCV の約束）と歪み */
        val fx: Double, val fy: Double, val cx: Double, val cy: Double, val k1: Double, val k2: Double,
        val reproj: Double, val points: Int, val log: String,
        /** 調整で残った 3D 点（x, y, z の並び、ARCore の世界に合わせ済み）。床の高さを求めるのに使う（v0.65.0） */
        val xyz: FloatArray = FloatArray(0),
        /** v0.77.0：写真ごとの、3D 点のある特徴点（特徴点の番号, x, y, z の並び、ARCore の世界）。静止画の姿勢の補正に使う */
        val obs3d: List<FloatArray> = emptyList(),
        /** v0.121.0：xyz の点ごとの予測誤差 [m]（[ScanGrade]）。無ければ空 */
        val sigma: FloatArray = FloatArray(0),
    )

    /** 視線の交わる角度の下限（v0.62.0 のクリーニング）。1° 未満は 0.46 m 先で奥行きが数 cm ぶれる */
    const val MIN_ANGLE_DEG = 1.0
    private val COS_MIN_ANGLE = kotlin.math.cos(Math.toRadians(MIN_ANGLE_DEG))

    val COARSE = doubleArrayOf(200.0, 120.0, 80.0, 50.0, 30.0, 20.0)
    val ROUNDS = doubleArrayOf(16.0, 10.0, 6.0, 4.0, 3.0, 2.5, 2.2, 2.0, 2.0, 2.0)

    /**
     * 照合する組：写真ごとに視線の角度 2〜40° で 12° に近い順に 8 枚。
     * v0.115.0 で比べた（222515、箱の輪郭から 3 mm 以上ずれた写真の数）：この方式 0、左右上下の 4 方向から均等 1、撮影順の隣 5、1 つ飛ばし 16、2 つ飛ばし 10
     */
    fun selectPairs(rot: List<FloatArray>): List<kotlin.Pair<Int, Int>> {
        val n = rot.size; val out = LinkedHashSet<kotlin.Pair<Int, Int>>()
        val f = rot.map { floatArrayOf(it[2], it[5], it[8]) }
        for (a in 0 until n) {
            val cand = ArrayList<kotlin.Pair<Float, Int>>()
            for (b in 0 until n) {
                if (b == a) continue
                val c = (f[a][0] * f[b][0] + f[a][1] * f[b][1] + f[a][2] * f[b][2]).coerceIn(-1f, 1f)
                val ang = Math.toDegrees(acos(c.toDouble())).toFloat()
                if (ang > 2f && ang < 40f) cand += abs(ang - 12f) to b
            }
            for ((_, b) in cand.sortedBy { it.first }.take(8)) out += min(a, b) to max(a, b)
        }
        return out.toList()
    }

    // ---------------------------------------------------------------- 小さな線形代数

    /** 対称行列の固有値分解（ヤコビ法）。戻り値：固有値と、列が固有ベクトルの行列（行優先） */
    fun jacobiEigen(a0: DoubleArray, n: Int): kotlin.Pair<DoubleArray, DoubleArray> {
        val a = a0.copyOf(); val v = DoubleArray(n * n); for (i in 0 until n) v[i * n + i] = 1.0
        repeat(60) {
            var off = 0.0
            for (p in 0 until n) for (q in p + 1 until n) off += a[p * n + q] * a[p * n + q]
            if (off < 1e-24) return@repeat
            for (p in 0 until n) for (q in p + 1 until n) {
                val apq = a[p * n + q]; if (abs(apq) < 1e-300) continue
                val th = (a[q * n + q] - a[p * n + p]) / (2 * apq)
                val t = (if (th >= 0) 1.0 else -1.0) / (abs(th) + sqrt(th * th + 1))
                val c = 1 / sqrt(t * t + 1); val s = t * c
                for (k in 0 until n) { val akp = a[k * n + p]; val akq = a[k * n + q]; a[k * n + p] = c * akp - s * akq; a[k * n + q] = s * akp + c * akq }
                for (k in 0 until n) { val apk = a[p * n + k]; val aqk = a[q * n + k]; a[p * n + k] = c * apk - s * aqk; a[q * n + k] = s * apk + c * aqk }
                for (k in 0 until n) { val vkp = v[k * n + p]; val vkq = v[k * n + q]; v[k * n + p] = c * vkp - s * vkq; v[k * n + q] = s * vkp + c * vkq }
            }
        }
        return DoubleArray(n) { a[it * n + it] } to v
    }

    /** 3×3 対称行列のいちばん小さい固有値の向き（平面の法線・軸の向き。長さは 1 とは限らない） */
    fun minEigen(m: DoubleArray): DoubleArray { val (e, v) = jacobiEigen(m, 3); var k = 0; for (i in 1..2) if (e[i] < e[k]) k = i; return doubleArrayOf(v[k], v[3 + k], v[6 + k]) }

    /** A x = b をガウスの消去法で（n は小さい）。枢軸が eps より小さければ解けないとして null */
    fun solve(A0: DoubleArray, b0: DoubleArray, n: Int, eps: Double = 1e-18): DoubleArray? {
        val A = A0.copyOf(); val b = b0.copyOf()
        for (c in 0 until n) {
            var p = c; for (r in c + 1 until n) if (abs(A[r * n + c]) > abs(A[p * n + c])) p = r
            if (abs(A[p * n + c]) < eps) return null
            if (p != c) { for (k in 0 until n) { val t = A[c * n + k]; A[c * n + k] = A[p * n + k]; A[p * n + k] = t }; val t = b[c]; b[c] = b[p]; b[p] = t }
            for (r in c + 1 until n) { val f = A[r * n + c] / A[c * n + c]; if (f == 0.0) continue; for (k in c until n) A[r * n + k] -= f * A[c * n + k]; b[r] -= f * b[c] }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) { var s = b[r]; for (k in r + 1 until n) s -= A[r * n + k] * x[k]; x[r] = s / A[r * n + r] }
        return x
    }

    /** 右端の列に右辺を付けた行列 A（壊す）を掃き出し法で解く */
    fun gauss(A: Array<DoubleArray>, eps: Double): DoubleArray? {
        val n = A.size
        for (c in 0 until n) {
            var p = c; for (r in c + 1 until n) if (abs(A[r][c]) > abs(A[p][c])) p = r
            if (abs(A[p][c]) < eps) return null
            val t = A[p]; A[p] = A[c]; A[c] = t
            for (r in 0 until n) if (r != c) { val k = A[r][c] / A[c][c]; for (j in c..n) A[r][j] -= k * A[c][j] }
        }
        return DoubleArray(n) { A[it][n] / A[it][it] }
    }

    /** 対称正定値の S をその場でコレスキー分解する（下三角）。正定値でなければ false */
    fun chol(S: DoubleArray, n: Int): Boolean {
        for (j in 0 until n) { val rj = j * n
            var d = S[rj + j]; for (k in 0 until j) d -= S[rj + k] * S[rj + k]
            if (d <= 1e-300) return false
            d = sqrt(d); S[rj + j] = d
            for (i in j + 1 until n) { val ri = i * n; var t = S[ri + j]; for (k in 0 until j) t -= S[ri + k] * S[rj + k]; S[ri + j] = t / d }
        }
        return true
    }
    /** [chol] の結果 L で L Lᵀ x = b を解く */
    fun cholBack(L: DoubleArray, b: DoubleArray, n: Int): DoubleArray { val x = b.copyOf()
        for (i in 0 until n) { var t = x[i]; for (k in 0 until i) t -= L[i * n + k] * x[k]; x[i] = t / L[i * n + i] }
        for (i in n - 1 downTo 0) { var t = x[i]; for (k in i + 1 until n) t -= L[k * n + i] * x[k]; x[i] = t / L[i * n + i] }
        return x }

    /** 回転ベクトル → 回転行列（行優先） */
    fun rodrigues(w0: Double, w1: Double, w2: Double): DoubleArray {
        val th = sqrt(w0 * w0 + w1 * w1 + w2 * w2)
        if (th < 1e-12) return doubleArrayOf(1.0, -w2, w1, w2, 1.0, -w0, -w1, w0, 1.0)
        val x = w0 / th; val y = w1 / th; val z = w2 / th; val c = cos(th); val s = sin(th); val C = 1 - c
        return doubleArrayOf(c + x * x * C, x * y * C - z * s, x * z * C + y * s,
            y * x * C + z * s, c + y * y * C, y * z * C - x * s,
            z * x * C - y * s, z * y * C + x * s, c + z * z * C)
    }

    fun mul3(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { val i = it / 3; val j = it % 3; a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j] }

    // ---------------------------------------------------------------- 本体

    private class Intr(var fx: Double, var fy: Double, var cx: Double, var cy: Double, var k1: Double = 0.0, var k2: Double = 0.0) {
        fun arr() = doubleArrayOf(fx, fy, cx, cy, k1, k2)
        fun set(p: DoubleArray) { fx = p[0]; fy = p[1]; cx = p[2]; cy = p[3]; k1 = p[4]; k2 = p[5] }
    }

    /** 投影（OpenCV の約束、放射方向の歪み k1・k2）。後ろなら false */
    internal fun project(R: DoubleArray, t: DoubleArray, X: Double, Y: Double, Z: Double, k: DoubleArray, out: DoubleArray): Boolean {
        val x = R[0] * X + R[1] * Y + R[2] * Z + t[0]; val y = R[3] * X + R[4] * Y + R[5] * Z + t[1]; val z = R[6] * X + R[7] * Y + R[8] * Z + t[2]
        if (z <= 1e-6) return false
        val a = x / z; val b = y / z; val r2 = a * a + b * b; val d = 1 + k[4] * r2 + k[5] * r2 * r2
        out[0] = k[0] * a * d + k[2]; out[1] = k[1] * b * d + k[3]; return true
    }

    /**
     * 投影と、その微分（v0.113.0：1 点ずつ 6 回ずらして投影し直す数値微分をやめ、合成関数の微分の式で）。
     * 姿勢は左からの小さな回転 w と並進 t（step と同じ）：x' = x + w × x + t。J は (u の 6 つ, v の 6 つ)
     */
    internal fun projectJ(R: DoubleArray, t: DoubleArray, X: Double, Y: Double, Z: Double, k: DoubleArray, out: DoubleArray, J: DoubleArray): Boolean {
        val x = R[0] * X + R[1] * Y + R[2] * Z + t[0]; val y = R[3] * X + R[4] * Y + R[5] * Z + t[1]; val z = R[6] * X + R[7] * Y + R[8] * Z + t[2]
        if (z <= 1e-6) return false
        val a = x / z; val b = y / z; val r2 = a * a + b * b; val d = 1 + k[4] * r2 + k[5] * r2 * r2; val d1 = 2 * (k[4] + 2 * k[5] * r2)
        out[0] = k[0] * a * d + k[2]; out[1] = k[1] * b * d + k[3]
        for (r in 0..1) { val da = if (r == 0) k[0] * (d + a * a * d1) else k[1] * a * b * d1; val db = if (r == 0) k[0] * a * b * d1 else k[1] * (d + b * b * d1)
            val tx = da / z; val ty = db / z; val tz = -(da * a + db * b) / z; val o = r * 6
            J[o] = y * tz - z * ty; J[o + 1] = z * tx - x * tz; J[o + 2] = x * ty - y * tx; J[o + 3] = tx; J[o + 4] = ty; J[o + 5] = tz }
        return true
    }

    /** 画素 → 歪みのない正規化座標 */
    private fun undistort(u: Double, v: Double, k: DoubleArray, out: DoubleArray) {
        val xd = (u - k[2]) / k[0]; val yd = (v - k[3]) / k[1]
        var x = xd; var y = yd
        repeat(8) { val r2 = x * x + y * y; val d = 1 + k[4] * r2 + k[5] * r2 * r2; x = xd / d; y = yd / d }
        out[0] = x; out[1] = y
    }

    /**
     * kp：写真ごとの特徴点（x0, y0, x1, y1, …、作業の幅の画素）。pairs：比率検査済みの照合。
     * rot0・pos0：ARCore のカメラ→世界の回転と位置。k0：fx, fy, cx, cy（OpenCV の約束、作業の幅）
     */
    fun run(kp: List<FloatArray>, pairs: List<Pair>, rot0: List<FloatArray>, pos0: List<FloatArray>, k0: DoubleArray,
            epiPx: Double = 12.0, fixK: Boolean = false, rounds0: DoubleArray? = null, progress: (Int, Int) -> Unit = { _, _ -> }): Result {
        val n = kp.size; val log = StringBuilder()
        // cam_from_world
        val R = Array(n) { i -> DoubleArray(9) { val r = it / 3; val c = it % 3; rot0[i][c * 3 + r].toDouble() } }
        val T = Array(n) { i -> DoubleArray(3) { r -> -(R[i][r * 3] * pos0[i][0] + R[i][r * 3 + 1] * pos0[i][1] + R[i][r * 3 + 2] * pos0[i][2]) } }
        val K = Intr(k0[0], k0[1], k0[2], k0[3])

        // 1) エピポーラ線で絞る
        val kept = ArrayList<Pair>()
        for (p in pairs) {
            // v0.72.0：記述子だけで照合して基礎行列で確かめた組は、ARCore の姿勢では絞らない（姿勢がずれた写真をつなぐため）
            if (p.free) { kept += p; continue }
            val a = p.a; val b = p.b
            val Rr = mul3(R[b], DoubleArray(9) { val r = it / 3; val c = it % 3; R[a][c * 3 + r] })
            val tr = DoubleArray(3) { r -> T[b][r] - (Rr[r * 3] * T[a][0] + Rr[r * 3 + 1] * T[a][1] + Rr[r * 3 + 2] * T[a][2]) }
            val tx = doubleArrayOf(0.0, -tr[2], tr[1], tr[2], 0.0, -tr[0], -tr[1], tr[0], 0.0)
            val E = mul3(tx, Rr)
            val Ki = doubleArrayOf(1 / K.fx, 0.0, -K.cx / K.fx, 0.0, 1 / K.fy, -K.cy / K.fy, 0.0, 0.0, 1.0)
            val KiT = DoubleArray(9) { val r = it / 3; val c = it % 3; Ki[c * 3 + r] }
            val F = mul3(mul3(KiT, E), Ki)
            val ok = ArrayList<Int>()
            var i = 0
            while (i < p.m.size) {
                val ia = p.m[i]; val ib = p.m[i + 1]
                val x1 = kp[a][ia * 2].toDouble(); val y1 = kp[a][ia * 2 + 1].toDouble()
                val x2 = kp[b][ib * 2].toDouble(); val y2 = kp[b][ib * 2 + 1].toDouble()
                val l0 = F[0] * x1 + F[1] * y1 + F[2]; val l1 = F[3] * x1 + F[4] * y1 + F[5]; val l2 = F[6] * x1 + F[7] * y1 + F[8]
                val d = abs(l0 * x2 + l1 * y2 + l2) / sqrt(l0 * l0 + l1 * l1)
                if (d < epiPx) { ok += ia; ok += ib }
                i += 2
            }
            if (ok.size >= 30) kept += Pair(a, b, ok.toIntArray())
        }
        log.append("pairs ${pairs.size} kept ${kept.size} matches ${kept.sumOf { it.m.size / 2 }} (free ${kept.count { it.free }} pairs ${kept.filter { it.free }.sumOf { it.m.size / 2 }})\n")

        // 2) 同じ点の観測のまとまり
        val base = IntArray(n + 1); for (i in 0 until n) base[i + 1] = base[i] + kp[i].size / 2
        val parent = IntArray(base[n]) { it }
        val imgs = arrayOfNulls<HashSet<Int>>(base[n])
        fun root(x0: Int): Int { var x = x0; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        fun imgOf(id: Int): Int { var lo = 0; var hi = n; while (hi - lo > 1) { val m = (lo + hi) / 2; if (base[m] <= id) lo = m else hi = m }; return lo }
        for (p in kept.sortedByDescending { it.m.size }) {
            var i = 0
            while (i < p.m.size) {
                val na = base[p.a] + p.m[i]; val nb = base[p.b] + p.m[i + 1]; i += 2
                val ra = root(na); val rb = root(nb); if (ra == rb) continue
                val sa = imgs[ra] ?: hashSetOf(p.a).also { imgs[ra] = it }
                val sb = imgs[rb] ?: hashSetOf(p.b).also { imgs[rb] = it }
                if (sa.any { it in sb }) continue
                parent[rb] = ra; sa.addAll(sb); imgs[rb] = null
            }
        }
        val groups = HashMap<Int, ArrayList<Int>>()
        for (id in 0 until base[n]) { if (imgs[id] == null && parent[id] == id) continue; groups.getOrPut(root(id)) { ArrayList() } += id }
        // 観測：写真の番号と特徴点の番号
        val tracks = groups.values.filter { it.size >= 2 }.map { ids -> IntArray(ids.size * 2) { q -> val id = ids[q / 2]; val im = imgOf(id); if (q % 2 == 0) im else id - base[im] } }
        log.append("tracks ${tracks.size}\n")

        // 3) 交互の調整
        val nt = tracks.size
        val P = DoubleArray(nt * 3); val good = arrayOfNulls<BooleanArray>(nt)
        val pr = DoubleArray(2); val un = DoubleArray(2)
        val kArr = { K.arr() }
        var lowAngle = 0
        fun triangulate(thr: Double): Int {
            var cnt = 0; lowAngle = 0; val k = kArr()
            for (ti in 0 until nt) {
                val t = tracks[ti]; val m = t.size / 2
                val A = DoubleArray(16)
                for (q in 0 until m) {
                    val im = t[q * 2]; val f = t[q * 2 + 1]
                    undistort(kp[im][f * 2].toDouble(), kp[im][f * 2 + 1].toDouble(), k, un)
                    val Rm = R[im]; val tm = T[im]
                    val r1 = doubleArrayOf(un[0] * Rm[6] - Rm[0], un[0] * Rm[7] - Rm[1], un[0] * Rm[8] - Rm[2], un[0] * tm[2] - tm[0])
                    val r2 = doubleArrayOf(un[1] * Rm[6] - Rm[3], un[1] * Rm[7] - Rm[4], un[1] * Rm[8] - Rm[5], un[1] * tm[2] - tm[1])
                    for (i in 0 until 4) for (j in 0 until 4) A[i * 4 + j] += r1[i] * r1[j] + r2[i] * r2[j]
                }
                val (ev, V) = jacobiEigen(A, 4)
                var mi = 0; for (i in 1 until 4) if (ev[i] < ev[mi]) mi = i
                val w = V[12 + mi]; if (abs(w) < 1e-12) { good[ti] = null; continue }
                val X = V[mi] / w; val Y = V[4 + mi] / w; val Z = V[8 + mi] / w
                val g = BooleanArray(m); var ng = 0
                for (q in 0 until m) {
                    val im = t[q * 2]; val f = t[q * 2 + 1]
                    if (!project(R[im], T[im], X, Y, Z, k, pr)) continue
                    val zc = R[im][6] * X + R[im][7] * Y + R[im][8] * Z + T[im][2]
                    if (zc < 0.05) continue
                    val du = pr[0] - kp[im][f * 2]; val dv = pr[1] - kp[im][f * 2 + 1]
                    if (sqrt(du * du + dv * dv) < thr) { g[q] = true; ng++ }
                }
                // v0.62.0 クリーニング：視線の交わる角度が MIN_ANGLE_DEG 未満の点は奥行きが定まらないので捨てる
                var maxCos = 1.0
                if (ng >= 2) {
                    val dirs = ArrayList<DoubleArray>()
                    for (q in 0 until m) if (g[q]) {
                        val Rm = R[t[q * 2]]; val tm = T[t[q * 2]]
                        val cx = -(Rm[0] * tm[0] + Rm[3] * tm[1] + Rm[6] * tm[2]); val cy = -(Rm[1] * tm[0] + Rm[4] * tm[1] + Rm[7] * tm[2]); val cz = -(Rm[2] * tm[0] + Rm[5] * tm[1] + Rm[8] * tm[2])
                        val dx = X - cx; val dy = Y - cy; val dz = Z - cz; val l = sqrt(dx * dx + dy * dy + dz * dz)
                        dirs += doubleArrayOf(dx / l, dy / l, dz / l)
                    }
                    for (a in dirs.indices) for (b in a + 1 until dirs.size) maxCos = min(maxCos, dirs[a][0] * dirs[b][0] + dirs[a][1] * dirs[b][1] + dirs[a][2] * dirs[b][2])
                }
                if (ng >= 2 && maxCos > COS_MIN_ANGLE) { good[ti] = null; lowAngle++; continue }
                if (ng >= 2) { P[ti * 3] = X; P[ti * 3 + 1] = Y; P[ti * 3 + 2] = Z; good[ti] = g; cnt++ } else good[ti] = null
            }
            return cnt
        }
        // 写真ごとの観測（点の番号、特徴点の番号）
        fun obsOf(): Array<ArrayList<Int>> {
            val o = Array(n) { ArrayList<Int>() }
            for (ti in 0 until nt) { val g = good[ti] ?: continue; val t = tracks[ti]; for (q in g.indices) if (g[q]) { o[t[q * 2]] += ti; o[t[q * 2]] += t[q * 2 + 1] } }
            return o
        }
        fun camCost(i: Int, Rm: DoubleArray, tm: DoubleArray, o: ArrayList<Int>, k: DoubleArray, res: DoubleArray?): Double {
            var c = 0.0; var j = 0; var q = 0
            while (j < o.size) {
                val ti = o[j]; val f = o[j + 1]; j += 2
                var du = 50.0; var dv = 50.0
                if (project(Rm, tm, P[ti * 3], P[ti * 3 + 1], P[ti * 3 + 2], k, pr)) { du = pr[0] - kp[i][f * 2]; dv = pr[1] - kp[i][f * 2 + 1] }
                if (res != null) { res[q++] = du; res[q++] = dv }
                val e = sqrt(du * du + dv * dv); c += if (e < 1.0) e * e else 2 * e - 1   // Huber（1 px）
            }
            return c
        }
        fun refinePose(i: Int, o: ArrayList<Int>) {
            if (o.size < 20) return
            val k = kArr(); val m = o.size
            var lambda = 1e-3
            var cost = camCost(i, R[i], T[i], o, k, null)
            repeat(6) {
                val H = DoubleArray(36); val g = DoubleArray(6); val J = DoubleArray(12); val e2 = DoubleArray(2)
                for (q in 0 until m step 2) { val ti = o[q]; val f = o[q + 1]
                    if (!projectJ(R[i], T[i], P[ti * 3], P[ti * 3 + 1], P[ti * 3 + 2], k, e2, J)) continue
                    val du = e2[0] - kp[i][f * 2]; val dv = e2[1] - kp[i][f * 2 + 1]; val e = sqrt(du * du + dv * dv); val w = if (e < 1.0) 1.0 else 1.0 / e
                    for (a in 0 until 6) { val ja = w * J[a]; val jb = w * J[6 + a]; g[a] -= ja * du + jb * dv; for (b in a until 6) H[a * 6 + b] += ja * J[b] + jb * J[6 + b] }
                }
                for (a in 0 until 6) for (b in 0 until a) H[a * 6 + b] = H[b * 6 + a]
                var improved = false
                repeat(5) {
                    if (improved) return@repeat
                    val Hd = H.copyOf(); for (a in 0 until 6) Hd[a * 6 + a] *= (1 + lambda)
                    val d = solve(Hd, g, 6) ?: return@repeat
                    val (Rn, tn) = step(R[i], T[i], d)
                    val c2 = camCost(i, Rn, tn, o, k, null)
                    if (c2 < cost) { R[i] = Rn; T[i] = tn; cost = c2; lambda *= 0.3; improved = true } else lambda *= 10
                }
                if (!improved) return
            }
        }
        fun allCost(k: DoubleArray, o: Array<ArrayList<Int>>, res: DoubleArray?): Double {
            var c = 0.0; var off = 0
            for (i in 0 until n) {
                if (res == null) c += camCost(i, R[i], T[i], o[i], k, null)
                else { val r = DoubleArray(o[i].size); c += camCost(i, R[i], T[i], o[i], k, r); System.arraycopy(r, 0, res, off, r.size); off += r.size }
            }
            return c
        }
        fun refineIntrinsics(o: Array<ArrayList<Int>>) {
            val m = o.sumOf { it.size }; if (m < 200) return
            var k = kArr(); var cost = allCost(k, o, null); var lambda = 1e-3
            repeat(6) {
                // 焦点距離・主点・歪みは投影の式に一次で入るので、微分は a·d、1、a·r²、a·r⁴ そのもの
                val H = DoubleArray(36); val g = DoubleArray(6); val J = DoubleArray(12)
                for (i in 0 until n) { val Rm = R[i]; val tm = T[i]; val l = o[i]; for (q in 0 until l.size step 2) { val ti = l[q]; val f = l[q + 1]; val X = P[ti * 3]; val Y = P[ti * 3 + 1]; val Z = P[ti * 3 + 2]
                    val z = Rm[6] * X + Rm[7] * Y + Rm[8] * Z + tm[2]; if (z <= 1e-6) continue
                    val a0 = (Rm[0] * X + Rm[1] * Y + Rm[2] * Z + tm[0]) / z; val b0 = (Rm[3] * X + Rm[4] * Y + Rm[5] * Z + tm[1]) / z; val r2 = a0 * a0 + b0 * b0; val d = 1 + k[4] * r2 + k[5] * r2 * r2
                    J[0] = a0 * d; J[2] = 1.0; J[4] = k[0] * a0 * r2; J[5] = J[4] * r2; J[7] = b0 * d; J[9] = 1.0; J[10] = k[1] * b0 * r2; J[11] = J[10] * r2
                    val du = k[0] * J[0] + k[2] - kp[i][f * 2]; val dv = k[1] * J[7] + k[3] - kp[i][f * 2 + 1]; val e = sqrt(du * du + dv * dv); val w = if (e < 1.0) 1.0 else 1.0 / e
                    for (a in 0 until 6) { val ja = w * J[a]; val jb = w * J[6 + a]; g[a] -= ja * du + jb * dv; for (b in a until 6) H[a * 6 + b] += ja * J[b] + jb * J[6 + b] } } }
                for (a in 0 until 6) for (b in 0 until a) H[a * 6 + b] = H[b * 6 + a]
                var improved = false
                repeat(5) {
                    if (improved) return@repeat
                    val Hd = H.copyOf(); for (a in 0 until 6) Hd[a * 6 + a] *= (1 + lambda)
                    val d = solve(Hd, g, 6) ?: return@repeat
                    val kn = DoubleArray(6) { k[it] + d[it] }
                    val c2 = allCost(kn, o, null)
                    if (c2 < cost) { k = kn; cost = c2; lambda *= 0.3; improved = true } else lambda *= 10
                }
                if (!improved) return@repeat
            }
            K.set(k)
        }
        fun meanReproj(o: Array<ArrayList<Int>>): Double {
            val k = kArr(); var s = 0.0; var c = 0
            for (i in 0 until n) { val r = DoubleArray(o[i].size); camCost(i, R[i], T[i], o[i], k, r); var q = 0; while (q < r.size) { s += sqrt(r[q] * r[q] + r[q + 1] * r[q + 1]); c++; q += 2 } }
            return if (c == 0) -1.0 else s / c
        }
        var npts = 0; var rep = -1.0
        // v0.72.0：ARCore の姿勢に頼らない組があれば、粗いしきい値から始めて、ずれた写真のまとまりを引き寄せる
        val rounds = rounds0 ?: if (pairs.any { it.free }) COARSE + ROUNDS else ROUNDS
        for ((rnd, thr) in rounds.withIndex()) {
            progress(rnd + 1, rounds.size)
            npts = triangulate(thr)
            var o = obsOf()
            for (i in 0 until n) refinePose(i, o[i])
            if (!fixK && thr <= ROUNDS[2]) { refineIntrinsics(o) }
            o = obsOf(); rep = meanReproj(o)
            log.append("round $rnd thr $thr points $npts lowAngle $lowAngle reproj %.2f fx %.1f fy %.1f cx %.1f cy %.1f k1 %.4f k2 %.4f\n".format(rep, K.fx, K.fy, K.cx, K.cy, K.k1, K.k2))
        }

        // 4) ARCore の位置に相似変換で合わせる（Horn の方法）
        val Cn = Array(n) { i -> DoubleArray(3) { r -> -(R[i][r] * T[i][0] + R[i][3 + r] * T[i][1] + R[i][6 + r] * T[i][2]) } }
        val mx = DoubleArray(3); val my = DoubleArray(3)
        for (i in 0 until n) for (r in 0 until 3) { mx[r] += Cn[i][r] / n; my[r] += pos0[i][r] / n }
        val S = DoubleArray(9); var sxx = 0.0
        for (i in 0 until n) for (a in 0 until 3) { val xa = Cn[i][a] - mx[a]; sxx += xa * xa; for (b in 0 until 3) S[a * 3 + b] += xa * (pos0[i][b] - my[b]) }
        val N = doubleArrayOf(
            S[0] + S[4] + S[8], S[5] - S[7], S[6] - S[2], S[1] - S[3],
            S[5] - S[7], S[0] - S[4] - S[8], S[1] + S[3], S[6] + S[2],
            S[6] - S[2], S[1] + S[3], -S[0] + S[4] - S[8], S[5] + S[7],
            S[1] - S[3], S[6] + S[2], S[5] + S[7], -S[0] - S[4] + S[8])
        val (ev, V) = jacobiEigen(N, 4)
        var mi = 0; for (i in 1 until 4) if (ev[i] > ev[mi]) mi = i
        val qw = V[mi]; val qx = V[4 + mi]; val qy = V[8 + mi]; val qz = V[12 + mi]
        val Rs = doubleArrayOf(
            1 - 2 * (qy * qy + qz * qz), 2 * (qx * qy - qz * qw), 2 * (qx * qz + qy * qw),
            2 * (qx * qy + qz * qw), 1 - 2 * (qx * qx + qz * qz), 2 * (qy * qz - qx * qw),
            2 * (qx * qz - qy * qw), 2 * (qy * qz + qx * qw), 1 - 2 * (qx * qx + qy * qy))
        var num = 0.0
        for (i in 0 until n) for (a in 0 until 3) { var rx = 0.0; for (b in 0 until 3) rx += Rs[a * 3 + b] * (Cn[i][b] - mx[b]); num += rx * (pos0[i][a] - my[a]) }
        val s = num / sxx
        val Tt = DoubleArray(3) { a -> my[a] - s * (Rs[a * 3] * mx[0] + Rs[a * 3 + 1] * mx[1] + Rs[a * 3 + 2] * mx[2]) }
        val rot = ArrayList<FloatArray>(); val pos = ArrayList<FloatArray>()
        var resid = 0.0
        for (i in 0 until n) {
            val Rt = DoubleArray(9) { val r = it / 3; val c = it % 3; R[i][c * 3 + r] }   // カメラ→世界（調整の世界）
            val Rw = mul3(Rs, Rt)
            rot += FloatArray(9) { Rw[it].toFloat() }
            val c = FloatArray(3) { a -> (s * (Rs[a * 3] * Cn[i][0] + Rs[a * 3 + 1] * Cn[i][1] + Rs[a * 3 + 2] * Cn[i][2]) + Tt[a]).toFloat() }
            pos += c
            resid += sqrt(((c[0] - pos0[i][0]) * (c[0] - pos0[i][0]) + (c[1] - pos0[i][1]) * (c[1] - pos0[i][1]) + (c[2] - pos0[i][2]) * (c[2] - pos0[i][2])).toDouble())
        }
        log.append("align scale %.4f mean move from ARCore %.1f mm\n".format(s, resid / n * 1000))
        val xyz = FloatArray(npts * 3); var q = 0
        for (ti in 0 until nt) {
            if (good[ti] == null || q + 3 > xyz.size) continue
            for (a in 0 until 3) xyz[q + a] = (s * (Rs[a * 3] * P[ti * 3] + Rs[a * 3 + 1] * P[ti * 3 + 1] + Rs[a * 3 + 2] * P[ti * 3 + 2]) + Tt[a]).toFloat()
            q += 3
        }
        val oFin = obsOf()
        val obs3d = (0 until n).map { i ->
            val o = oFin[i]; val a = FloatArray(o.size / 2 * 4); var j = 0; var w = 0
            while (j < o.size) {
                val ti = o[j]; val f = o[j + 1]; j += 2
                a[w++] = f.toFloat()
                for (c in 0 until 3) a[w++] = (s * (Rs[c * 3] * P[ti * 3] + Rs[c * 3 + 1] * P[ti * 3 + 1] + Rs[c * 3 + 2] * P[ti * 3 + 2]) + Tt[c]).toFloat()
            }
            a
        }
        return Result(rot, pos, K.fx, K.fy, K.cx, K.cy, K.k1, K.k2, rep, npts, log.toString(), xyz.copyOf(q), obs3d)
    }

    /** 姿勢の 1 成分だけ eps 動かす（0〜2：回転、3〜5：並進） */
    /** 左から小さな回転を掛け、並進を足す */
    private fun step(R: DoubleArray, t: DoubleArray, d: DoubleArray): kotlin.Pair<DoubleArray, DoubleArray> {
        val dR = rodrigues(d[0], d[1], d[2])
        val Rn = mul3(dR, R)
        val tn = DoubleArray(3) { r -> dR[r * 3] * t[0] + dR[r * 3 + 1] * t[1] + dR[r * 3 + 2] * t[2] + d[3 + r] }
        return Rn to tn
    }
}
