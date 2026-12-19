package com.myfilmcamera.scan3d

import kotlin.math.sqrt

/**
 * v0.82.0：ChArUco 板（tools/scan3d/charuco.html、DICT_4X4_50・11×7 マス・記号 0.7）を同時の調整の固定点に使う。
 *
 * 実機 Scan_20261219_232507 の解析：板は動かないのに、写真ごとに求めた「世界での板の位置」が
 * ARCore の姿勢で p90 9.9 mm、同時の調整の姿勢でも p90 6.3 mm ばらついた（許容 3 mm）。
 * 板の角は寸法が分かっている点なので、同時の調整に「板の姿勢 6」を足し、角の観測を特徴点と同じ式で入れる。
 * 検出は端末では OpenCV（ScanBoardDetect）、Harness では Python で書き出した board.json を読む。
 */
object ScanBoard {
    const val COLS = 11
    const val ROWS = 7
    /** 1 マスの実寸（m）。ものさしで 10 マス 242.3 mm（2026-12-19） */
    @Volatile var squareM = 0.0242
    /** 1 枚の写真で使う最小の角の数 */
    const val MIN_CORNERS = 6
    /** 角の観測の重み（特徴点 1 つに対して）。板の角は検出の誤差が小さく（PnP の残差 0.3 px）、形が既知 */
    @Volatile var weight = 1.0

    /** 写真 1 枚の検出：角の番号と画素の位置（u, v の並び、全解像度の画素の中心が整数） */
    class Obs(val ids: IntArray, val uv: FloatArray, val width: Int)

    /** 角の番号 → 板の座標（m、板の面 z=0） */
    fun corner(id: Int, out: DoubleArray) {
        val c = id % (COLS - 1); val r = id / (COLS - 1)
        out[0] = (c + 1) * squareM; out[1] = (r + 1) * squareM; out[2] = 0.0
    }

    /**
     * 板の姿勢（板→世界：R は 9、t は 3）の初期値。各角を写真の視線で三角測量し、板の座標との剛体の当てはめ（Umeyama、尺度なし）。
     * rays(i, u, v) は写真 i の画素（作業の幅）から世界の単位ベクトル。2 枚以上に写った角が 4 つ以上なければ null。
     */
    fun initPose(obs: List<Obs?>, centers: List<DoubleArray>, ray: (Int, Double, Double, DoubleArray) -> Unit): DoubleArray? {
        val nC = (COLS - 1) * (ROWS - 1)
        val A = Array(nC) { DoubleArray(9) }; val b = Array(nC) { DoubleArray(3) }; val cnt = IntArray(nC)
        val d = DoubleArray(3)
        for (i in obs.indices) { val o = obs[i] ?: continue
            for (k in o.ids.indices) { val id = o.ids[k]; if (id !in 0 until nC) continue
                ray(i, o.uv[k * 2].toDouble(), o.uv[k * 2 + 1].toDouble(), d)
                for (r in 0..2) for (c in 0..2) { val m = (if (r == c) 1.0 else 0.0) - d[r] * d[c]; A[id][r * 3 + c] += m; b[id][r] += m * centers[i][c] }
                cnt[id]++ } }
        val src = ArrayList<DoubleArray>(); val dst = ArrayList<DoubleArray>()
        for (id in 0 until nC) { if (cnt[id] < 2) continue
            val m = A[id].copyOf(); for (r in 0..2) m[r * 3 + r] += 1e-12
            val x = ScanBA.solve(m, b[id].copyOf(), 3) ?: continue
            src += DoubleArray(3).also { corner(id, it) }; dst += x }
        if (src.size < 4) return null
        return rigid(src, dst)
    }

    /** 剛体の当てはめ dst ≈ R src + t（Kabsch）。返り値は R(9)＋t(3) */
    fun rigid(src: List<DoubleArray>, dst: List<DoubleArray>): DoubleArray {
        val n = src.size; val ms = DoubleArray(3); val md = DoubleArray(3)
        for (k in 0 until n) for (a in 0..2) { ms[a] += src[k][a] / n; md[a] += dst[k][a] / n }
        val H = DoubleArray(9)
        for (k in 0 until n) for (a in 0..2) for (c in 0..2) H[a * 3 + c] += (src[k][a] - ms[a]) * (dst[k][c] - md[c])
        // 極分解で回転：R = V U^T（H = U S V^T）。3×3 の SVD はヤコビ法
        val (U, V) = svd3(H)
        var R = DoubleArray(9) { val r = it / 3; val c = it % 3; (0..2).sumOf { V[r * 3 + it] * U[c * 3 + it] } }
        if (det3(R) < 0) { for (r in 0..2) V[r * 3 + 2] = -V[r * 3 + 2]; R = DoubleArray(9) { val r = it / 3; val c = it % 3; (0..2).sumOf { V[r * 3 + it] * U[c * 3 + it] } } }
        val t = DoubleArray(3) { r -> md[r] - (R[r * 3] * ms[0] + R[r * 3 + 1] * ms[1] + R[r * 3 + 2] * ms[2]) }
        return R + t
    }

    private fun det3(m: DoubleArray) = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])

    /** 3×3 の特異値分解（片側ヤコビ）：H = U S V^T の U・V（列が特異ベクトル） */
    private fun svd3(H: DoubleArray): kotlin.Pair<DoubleArray, DoubleArray> {
        val A = H.copyOf(); val V = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        repeat(30) { for (p in 0..1) for (q in p + 1..2) {
            var al = 0.0; var be = 0.0; var ga = 0.0
            for (r in 0..2) { al += A[r * 3 + p] * A[r * 3 + p]; be += A[r * 3 + q] * A[r * 3 + q]; ga += A[r * 3 + p] * A[r * 3 + q] }
            if (kotlin.math.abs(ga) < 1e-30) continue
            val z = (be - al) / (2 * ga); val t = Math.signum(z).let { if (it == 0.0) 1.0 else it } / (kotlin.math.abs(z) + sqrt(1 + z * z))
            val c = 1 / sqrt(1 + t * t); val s = c * t
            for (r in 0..2) { val x = A[r * 3 + p]; val y = A[r * 3 + q]; A[r * 3 + p] = c * x - s * y; A[r * 3 + q] = s * x + c * y
                val vx = V[r * 3 + p]; val vy = V[r * 3 + q]; V[r * 3 + p] = c * vx - s * vy; V[r * 3 + q] = s * vx + c * vy } } }
        val U = DoubleArray(9)
        for (c in 0..2) { val n = sqrt((0..2).sumOf { A[it * 3 + c] * A[it * 3 + c] })
            for (r in 0..2) U[r * 3 + c] = if (n > 1e-15) A[r * 3 + c] / n else 0.0 }
        // 板の点は平面なので特異値の 1 つが 0：列を大きい順に並べ、3 列目は外積で作る
        val sv = (0..2).map { c -> c to (0..2).sumOf { A[it * 3 + c] * A[it * 3 + c] } }.sortedByDescending { it.second }.map { it.first }
        val U2 = DoubleArray(9); val V2 = DoubleArray(9)
        for (k in 0..2) for (r in 0..2) { U2[r * 3 + k] = U[r * 3 + sv[k]]; V2[r * 3 + k] = V[r * 3 + sv[k]] }
        U2[2] = U2[3] * U2[7] - U2[6] * U2[4]; U2[5] = U2[6] * U2[1] - U2[0] * U2[7]; U2[8] = U2[0] * U2[4] - U2[3] * U2[1]
        return U2 to V2
    }
}
