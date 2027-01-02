package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.122.0：岩などの細かい凹凸。できた面の頂点を法線の向きに少しずつ動かし、写真どうしがいちばんよく合う高さを選ぶ。
 * 1) 頂点ごとに、よく見える写真（正面に近い REF と、そこから MIN_DEG〜MAX_DEG 離れた写真）へ、面に沿った小片（N×N 点）を写し、正規化相関を高さごとに求める
 * 2) 山がはっきりした頂点だけを測定値とし、隣との差を小さく保つ重みつきの最小二乗で面全体の動きを決める
 * 写真は 1 画素 1 バイトの明るさだけを持つ（960 幅 90 枚で約 47 MB）
 */
object ScanDetail {
    const val WIDTH = 960
    const val N = 9; const val VIEWS = 7; const val MIN_COS = 0.4f; const val MIN_DEG = 6.0; const val MAX_DEG = 45.0
    const val MIN_SCORE = 0.6f; const val MIN_GAP = 0.04f; const val MIN_TEX = 4f
    /** 1 回ごとの（探す幅 [格子], 小片の幅 [格子], 隣との硬さ）。最後の回の前に三角形を 4 つに分ける。
     *  岩（12-26 の記録 101404、1 級の点 1109）の 15 mm 幅の起伏の再現：なし 0.15、2 回 0.48、3 回・分割 0.6 以上 */
    var ROUNDS = listOf(doubleArrayOf(2.4, 3.0, 0.8), doubleArrayOf(1.2, 2.0, 0.4), doubleArrayOf(0.6, 1.4, 0.4))
    const val MAX_TRIS = 80000   // これより多ければ分けない（スマホのメモリと時間）

    /** v0.132.0：1 回目に測れた頂点がこれより少なければ無地とみなし、測り直しをやめて fair でならす（合成の置物 0 %、実物はリンゴ・岩・水飲み場 55〜74 %） */
    const val PLAIN = 0.05f
    const val FAIR_KEEP = 1e-3; const val FAIR_MAX = 0.6f   // 元の形に留める強さ（小さいほど広くならす）、動かす上限 [格子]

    class View(val g: ByteArray, val w: Int, val h: Int, val k: Intrinsics, val pose: Pose)
    fun view(im: ScanImg) = View(ByteArray(im.gray.size) { im.gray[it].coerceIn(0f, 255f).toInt().toByte() }, im.w, im.h, im.k, im.pose)

    private fun at(v: View, x: Float, y: Float): Float { val i = x.toInt(); val j = y.toInt(); val a = x - i; val b = y - j; val o = j * v.w + i; val g = v.g
        return ((g[o].toInt() and 255) * (1 - a) + (g[o + 1].toInt() and 255) * a) * (1 - b) + ((g[o + v.w].toInt() and 255) * (1 - a) + (g[o + v.w + 1].toInt() and 255) * a) * b }

    // 法線に沿って高さを振る照合（ここと [ScanCap.stereo]）の共通の式
    /** a の from から n 点を平均 0・ばらつき 1 にする。戻り値は元の標準偏差 */
    internal fun normalize(a: FloatArray, from: Int, n: Int): Float { var mean = 0f; for (i in from until from + n) mean += a[i]; mean /= n; var sd = 0f; for (i in from until from + n) { a[i] -= mean; sd += a[i] * a[i] }; sd = sqrt(sd / n); val d = sd + 1e-3f; for (i in from until from + n) a[i] /= d; return sd }
    /** [normalize] した 2 つの小片の相関 */
    internal fun corr(a: FloatArray, b: FloatArray, from: Int, n: Int): Float { var s = 0f; for (i in from until from + n) s += a[i] * b[i]; return s / n }
    /** 相関 col の先頭 n 個のうち、大きい k 個の平均（col は並べ替わる） */
    internal fun topMean(col: FloatArray, n: Int, k: Int): Float { java.util.Arrays.sort(col, 0, n); var s = 0f; for (i in n - k until n) s += col[i]; return s / k }
    /** 2 番目の山：主の山 b の裾（両側の谷まで）の外の一番高い値。なだらかな山の肩を 2 番目と見なさない */
    internal fun second(sc: FloatArray, b: Int): Float { var lo = b; while (lo > 0 && sc[lo - 1] <= sc[lo]) lo--; var hi = b; while (hi < sc.size - 1 && sc[hi + 1] <= sc[hi]) hi++; var sec = -1f; for (i in sc.indices) if ((i < lo || i > hi) && sc[i] > sec) sec = sc[i]; return sec }

    /** 向き（世界）→ カメラの座標 */
    private fun turn(ps: Pose, x: Float, y: Float, z: Float, e: FloatArray) { val m = ps.r; e[0] = m[0] * x + m[3] * y + m[6] * z; e[1] = m[1] * x + m[4] * y + m[7] * z; e[2] = m[2] * x + m[5] * y + m[8] * z }

    /** 三角形を 4 つに分ける（辺の中点を足す） */
    private fun split(m: Mesh): Mesh { val e = HashMap<Long, Int>(); val nv = m.vertexCount; val F = m.indices; val add = ArrayList<Long>()
        fun mid(a: Int, b: Int) = (min(a, b).toLong() shl 32 or max(a, b).toLong()).let { k -> e.getOrPut(k) { add += k; nv + add.size - 1 } }
        val f = IntArray(F.size * 4); for (t in 0 until F.size / 3) { val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]; val x = mid(a, b); val y = mid(b, c); val z = mid(c, a); intArrayOf(a, x, z, x, b, y, z, y, c, x, y, z).copyInto(f, t * 12) }
        val n = nv + add.size; val p = m.positions.copyOf(n * 3); for ((i, k) in add.withIndex()) { val a = (k shr 32).toInt(); val b = (k and 0xFFFFFFFFL).toInt(); for (c in 0..2) p[(nv + i) * 3 + c] = (p[a * 3 + c] + p[b * 3 + c]) / 2 }
        return Mesh(p, FloatArray(n * 3), IntArray(n) { if (it < nv) m.colors[it] else m.colors[(add[it - nv] shr 32).toInt()] }, FloatArray(n) { if (it < nv) m.weights[it] else m.weights[(add[it - nv] shr 32).toInt()] }, f) }

    /** 無地の面の連続面：曲がり方の変化が一番小さい面（薄板）を、元の形から FAIR_MAX 格子以内で当てる。|L x|² + FAIR_KEEP |x − 元|² の最小（共役勾配法） */
    fun fair(m: Mesh, nb: Array<IntArray>, step: Float) {
        val p = m.positions; val nv = m.vertexCount; val deg = DoubleArray(nv) { max(1, nb[it].size).toDouble() }; val y = DoubleArray(nv)
        fun mul(x: DoubleArray, o: DoubleArray) { for (v in 0 until nv) { var s = 0.0; for (q in nb[v]) s += x[q]; y[v] = s / deg[v] - x[v] }   // y = L x、o = Lᵀ y + FAIR_KEEP x
            for (v in 0 until nv) { var s = 0.0; for (q in nb[v]) s += y[q] / deg[q]; o[v] = s - y[v] + FAIR_KEEP * x[v] } }
        val d = Array(3) { DoubleArray(nv) }; val r = DoubleArray(nv); val z = DoubleArray(nv); val a = DoubleArray(nv)
        for (c in 0..2) { val x = d[c]   // 動きを未知数にする：A d = −LᵀL 元
            for (v in 0 until nv) z[v] = p[v * 3 + c].toDouble(); mul(z, r); for (v in 0 until nv) { r[v] = FAIR_KEEP * z[v] - r[v]; z[v] = r[v] }
            var rr = r.sumOf { it * it }; val end = rr * 1e-8; var it = 0
            while (rr > end && it++ < 500) { mul(z, a); var za = 0.0; for (v in 0 until nv) za += z[v] * a[v]; val al = rr / za; var r2 = 0.0; for (v in 0 until nv) { x[v] += al * z[v]; r[v] -= al * a[v]; r2 += r[v] * r[v] }; val be = r2 / rr; rr = r2; for (v in 0 until nv) z[v] = r[v] + be * z[v] } }
        for (v in 0 until nv) { val l = sqrt(d[0][v] * d[0][v] + d[1][v] * d[1][v] + d[2][v] * d[2][v]); val s = min(1.0, FAIR_MAX * step / max(l, 1e-12)); for (c in 0..2) p[v * 3 + c] += (d[c][v] * s).toFloat() }
    }

    /** m の頂点を動かした面を返す（m 自身も動く）。step は格子の大きさ [m]、low は隠れの判定に使う小さな写真（views と同じ順） */
    fun run(m0: Mesh, views: List<View>, low: List<ScanImg>, step: Float, threads: Int, log: StringBuilder, progress: (Int, Int) -> Unit = { _, _ -> }): Mesh {
        if (m0.vertexCount == 0 || views.size < 3) return m0; var m = m0
        val pool = java.util.concurrent.Executors.newFixedThreadPool(max(1, threads))
        try { for ((ri, rd) in ROUNDS.withIndex()) {
            if (ri == ROUNDS.size - 1 && m.triangleCount <= MAX_TRIS) m = split(m); val nv = m.vertexCount; val p = m.positions; val F = m.indices
            val nb = run { val adj = Array(nv) { LinkedHashSet<Int>(8) }; for (t in 0 until F.size / 3) for (e in 0..2) { val a = F[t * 3 + e]; val b = F[t * 3 + (e + 1) % 3]; adj[a] += b; adj[b] += a }; Array(nv) { adj[it].toIntArray() } }
            ScanSimplify.vertexNormals(m); var nr = m.normals.copyOf()   // 小片の向きは、2 つ隣までならした法線
            repeat(3) { val q = nr.copyOf(); for (v in 0 until nv) { for (o in nb[v]) for (c in 0..2) q[v * 3 + c] += nr[o * 3 + c]; var l = 0f; for (c in 0..2) l += q[v * 3 + c] * q[v * 3 + c]; l = sqrt(l) + 1e-9f; for (c in 0..2) q[v * 3 + c] /= l }; nr = q }
            val cs = Array(views.size) { FloatArray(0) }
            views.indices.map { j -> pool.submit { val zb = ScanCap.zbuffer(m, low[j]); val o = FloatArray(nv); cs[j] = o; if (zb == null) return@submit; val c = FloatArray(3); val im = low[j]; val vw = views[j]; val t = im.pose.t; val mg = 14f
                for (v in 0 until nv) { val dx = t[0] - p[v * 3]; val dy = t[1] - p[v * 3 + 1]; val dz = t[2] - p[v * 3 + 2]; val l = sqrt(dx * dx + dy * dy + dz * dz); val co = (dx * nr[v * 3] + dy * nr[v * 3 + 1] + dz * nr[v * 3 + 2]) / l; if (co < MIN_COS) continue
                    im.pose.toCam(p[v * 3], p[v * 3 + 1], p[v * 3 + 2], c); if (c[2] < 0.05f) continue
                    val u = vw.k.fx * c[0] / c[2] + vw.k.cx - vw.k.centerOffset; val w = vw.k.fy * c[1] / c[2] + vw.k.cy - vw.k.centerOffset; if (u < mg || w < mg || u > vw.w - 1 - mg || w > vw.h - 1 - mg) continue
                    val x = (u * im.w / vw.w).toInt().coerceIn(0, im.w - 1); val y = (w * im.h / vw.h).toInt().coerceIn(0, im.h - 1); if (c[2] > zb[y * im.w + x] + 2.5f * step) continue
                    o[v] = co / max(0.3f, c[2]) } } }.forEach { it.get() }   // 正面に近く、近い写真ほど細かい
            val half = (rd[0] * step).toFloat(); val nO = 25; val ds = 2 * half / (nO - 1); val sp = (rd[1] * step / (N - 1)).toFloat()
            val meas = FloatArray(nv); val wt = FloatArray(nv); val done = java.util.concurrent.atomic.AtomicInteger(0); val cMin = Math.cos(Math.toRadians(MIN_DEG)); val cMax = Math.cos(Math.toRadians(MAX_DEG)); val ch = 512
            (0..(nv - 1) / ch).map { ci -> pool.submit { val pat = Array(VIEWS) { FloatArray(nO * N * N) }; val ok = Array(VIEWS) { BooleanArray(nO) }; val c = FloatArray(3); val dir = Array(VIEWS) { FloatArray(3) }; val sc = FloatArray(nO); val col = FloatArray(VIEWS); val left = FloatArray(views.size); val cn = FloatArray(3); val ca = FloatArray(3); val cb = FloatArray(3)
                for (v in ci * ch until min(nv, (ci + 1) * ch)) {
                    val pick = IntArray(VIEWS); var np = 0
                    // よく見える順（値の大きい順に取り出す。v0.126.0：写真の番号の並べ替えの一時的な入れ物を作らない）
                    for (j in views.indices) left[j] = cs[j][v]
                    while (np < VIEWS) { var j = -1; var bv = 0f; for (q in left.indices) if (left[q] > bv) { bv = left[q]; j = q }; if (j < 0) break; left[j] = 0f; val t = views[j].pose.t; val d = dir[np]; var l = 0f; for (k in 0..2) { d[k] = t[k] - p[v * 3 + k]; l += d[k] * d[k] }; l = sqrt(l); for (k in 0..2) d[k] /= l
                        if (np > 0) { val a = d[0] * dir[0][0] + d[1] * dir[0][1] + d[2] * dir[0][2]; if (a > cMin || a < cMax) continue }
                        pick[np++] = j }
                    if (np < 3) continue
                    val nx = nr[v * 3]; val ny = nr[v * 3 + 1]; val nz = nr[v * 3 + 2]; var ax = if (abs(ny) < 0.9f) -nz else 0f; var ay = if (abs(ny) < 0.9f) 0f else nz; var az = if (abs(ny) < 0.9f) nx else -ny
                    val l = sqrt(ax * ax + ay * ay + az * az); ax /= l; ay /= l; az /= l; val bx = ny * az - nz * ay; val by = nz * ax - nx * az; val bz = nx * ay - ny * ax; var tex = 0f
                    for (q in 0 until np) { val vw = views[pick[q]]; val o = pat[q]
                        // カメラの座標は、高さと小片の縦横について一次式（v0.126.0：1 点ごとの回転の計算を省く）
                        turn(vw.pose, p[v * 3] - vw.pose.t[0], p[v * 3 + 1] - vw.pose.t[1], p[v * 3 + 2] - vw.pose.t[2], c); turn(vw.pose, nx, ny, nz, cn); turn(vw.pose, ax, ay, az, ca); turn(vw.pose, bx, by, bz, cb); val fx = vw.k.fx; val fy = vw.k.fy; val ox = vw.k.cx - vw.k.centerOffset; val oy = vw.k.cy - vw.k.centerOffset
                        for (h in 0 until nO) { val off = -half + h * ds; var i = h * N * N; var good = true
                            loop@ for (r in 0 until N) for (s in 0 until N) { val a = (r - (N - 1) / 2f) * sp; val b = (s - (N - 1) / 2f) * sp
                                val c2 = c[2] + off * cn[2] + a * ca[2] + b * cb[2]; val iz = 1 / c2
                                val u = fx * (c[0] + off * cn[0] + a * ca[0] + b * cb[0]) * iz + ox; val w = fy * (c[1] + off * cn[1] + a * ca[1] + b * cb[1]) * iz + oy; if (c2 < 0.05f || !(u >= 0f && w >= 0f && u < vw.w - 1.01f && w < vw.h - 1.01f)) { good = false; break@loop }
                                o[i++] = at(vw, u, w) }
                            ok[q][h] = good; if (!good) continue; val sd = normalize(o, h * N * N, N * N); if (q == 0) tex += sd / nO } }
                    if (tex < MIN_TEX) continue
                    for (h in 0 until nO) { var n = 0; if (ok[0][h]) for (q in 1 until np) if (ok[q][h]) col[n++] = corr(pat[0], pat[q], h * N * N, N * N)
                        sc[h] = if (n < 2) -1f else topMean(col, n, max(2, (n + 1) / 2 + 1).coerceAtMost(n)) }   // 隠れた写真を除くため、よく合う方の半分強の平均
                    var b = 0; for (h in 1 until nO) if (sc[h] > sc[b]) b = h; if (b == 0 || b == nO - 1 || sc[b] < MIN_SCORE) continue
                    if (sc[b] - second(sc, b) < MIN_GAP) continue
                    val den = sc[b - 1] - 2 * sc[b] + sc[b + 1]; meas[v] = -half + (b + if (den < -1e-6f) (0.5f * (sc[b - 1] - sc[b + 1]) / den).coerceIn(-0.5f, 0.5f) else 0f) * ds
                    wt[v] = (sc[b] - 0.5f) * 2 }
                progress(ri * 100 + min(99, done.addAndGet(ch) * 100 / nv), ROUNDS.size * 100) } }.forEach { it.get() }
            if (ri == 0) { val n = wt.count { it > 0 }; if (n < PLAIN * nv) { fair(m, nb, step); log.append("無地：測れた頂点 %.1f%% → 測り直さず連続面でならす\n".format(100.0 * n / nv)); break } }
            // まわりの測定値の中央から大きく外れた値を捨てる
            val w2 = wt.copyOf(); for (v in 0 until nv) { if (wt[v] <= 0f) continue; val o = nb[v].filter { wt[it] > 0f }.map { meas[it] }.sorted(); if (o.size < 3 || abs(meas[v] - o[o.size / 2]) > 0.35f * half) w2[v] = 0f }
            val d = FloatArray(nv); val lam = rd[2].toFloat()
            repeat(200) { for (v in 0 until nv) { var s = 0f; for (o in nb[v]) s += d[o]; val n = nb[v].size; if (n > 0) d[v] = (w2[v] * meas[v] + lam * s / n) / (w2[v] + lam + 0.002f) } }
            for (v in 0 until nv) for (k in 0..2) p[v * 3 + k] += d[v] * nr[v * 3 + k]
            log.append("細部 %d 回目：測れた頂点 %.0f%% 採用 %.0f%% 動き 平均 %.2f mm 最大 %.1f mm\n".format(ri + 1, 100.0 * wt.count { it > 0 } / nv, 100.0 * w2.count { it > 0 } / nv, d.sumOf { abs(it).toDouble() } / nv * 1000, d.maxOf { abs(it) } * 1000))
        } } finally { pool.shutdownNow() }
        ScanSimplify.vertexNormals(m); return m
    }
}
