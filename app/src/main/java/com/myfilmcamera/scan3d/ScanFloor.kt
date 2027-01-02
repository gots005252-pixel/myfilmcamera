package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * 床（机）の高さを、姿勢の調整で残った 3D 点から求める（v0.65.0）。
 *
 * ARCore の平面は黒い物のまわりで数 cm 浮くことがある（Scan_20261211_225242：箱の底が床より約 2〜3 cm 上で、
 * 物の下が切れ、モデル全体が浮いて見えた）。床は模様が多く点がたくさん残るので、水平な面として高さだけを求める。
 * ARCore の世界は +Y が重力の逆なので、床の傾きは小さい（1° で 0.3 m 先 5 mm）。
 */
object ScanFloor {
    const val BIN_M = 0.002f        // 高さのヒストグラムの幅
    const val BAND_M = 0.004f       // 床とみなす厚み（±）
    const val SEARCH_BELOW_M = 0.20f // ARCore の平面よりこれだけ下まで探す（v0.122.0：0.08 では、砂利が 105 mm 下の記録で範囲の端の点を床とし、岩の下が 3 cm 切れた）
    const val SEARCH_ABOVE_M = 0.08f // 上はこれだけ
    const val MIN_POINTS = 40

    const val LAYER_MIN_M = 0.006f; const val LAYER_MAX_M = 0.02f; const val LAYER_SHARE = 0.2f   // 敷物の下の床とみなす高さの差と、点の数の割合
    const val WIDE_GAIN = 10; const val WIDE_MIN = 200

    /** layer：床の上に敷かれた物（マットなど）の厚み。無ければ 0 */
    class Result(val y: Float, val count: Int, val log: String, val layer: Float = 0f)

    /**
     * xyz：点（x, y, z の並び）、center・size：範囲の箱、prior：ARCore の平面の高さ。
     * 箱の中心から水平に size×2 以内の点の高さのうち、一番多い帯を床とする。見つからなければ null
     */
    fun estimate(xyz: FloatArray, center: FloatArray, size: Float, prior: Float, sigma: FloatArray? = null): Result? {
        val a = band(xyz, center, size, prior, prior - SEARCH_BELOW_M, prior + SEARCH_ABOVE_M, sigma)
        // v0.139.0：ARCore の平面が一段低い別の床（玄関の土間）だと、上の床は範囲の外だった（生け花 095333：24 cm 上）。箱の中ほどまで探し、点が桁ちがいに多いときだけ替える
        val b = if (prior + SEARCH_ABOVE_M >= center[1]) null else band(xyz, center, size, prior, prior + SEARCH_ABOVE_M, center[1], sigma)
        return if (b != null && b.count >= max(WIDE_MIN, WIDE_GAIN * (a?.count ?: 0))) b else a
    }

    private fun band(xyz: FloatArray, center: FloatArray, size: Float, prior: Float, lo: Float, hi: Float, sigma: FloatArray?): Result? {
        val nb = ((hi - lo) / BIN_M).toInt() + 1
        val hist = IntArray(nb); val ys = ArrayList<Float>(); val ws = ArrayList<Float>(); val graded = sigma != null && sigma.size * 3 == xyz.size
        val r2 = (size * 2) * (size * 2)
        val rIn2 = (size * 0.5f) * (size * 0.5f)
        var i = 0
        while (i + 2 < xyz.size) {
            val dx = xyz[i] - center[0]; val dz = xyz[i + 2] - center[2]; val y = xyz[i + 1]; i += 3
            val d2 = dx * dx + dz * dz
            // 物の真下・天面（箱の中心から size×0.5 以内）は床の候補にしない（机の上の物の天面を床と取り違えない）
            if (d2 > r2 || d2 < rIn2 || y < lo || y > hi) continue
            hist[((y - lo) / BIN_M).toInt().coerceIn(0, nb - 1)]++; ys += y; ws += if (graded) ScanGrade.weight(sigma!![i / 3 - 1]) else 1f
        }
        // ±BAND の窓の合計が最大の位置
        val w = max(1, round(BAND_M / BIN_M).toInt())
        var best = -1; var bestN = 0
        for (b in 0 until nb) { var s = 0; for (d in -w..w) { val q = b + d; if (q in 0 until nb) s += hist[q] }; if (s > bestN || s == bestN && best >= 0 && hist[b] > hist[best]) { bestN = s; best = b } }   // 同数なら真ん中に点の多い帯（点の高さがそろうと、帯の端に寄って中が空になった）
        if (best < 0 || bestN < MIN_POINTS) return null
        // v0.139.0：敷物の模様は床より点が多く、敷物の上面を床としていた。すぐ下に平行な面の山があれば、そちらが床
        fun sum(b: Int) = (-w..w).sumOf { if (b + it in 0 until nb) hist[b + it] else 0 }
        val under = (best - round(LAYER_MAX_M / BIN_M).toInt()..best - round(LAYER_MIN_M / BIN_M).toInt()).filter { it >= w && sum(it) >= LAYER_SHARE * bestN && sum(it) >= sum(it - 1) && sum(it) > sum(it + 1) && (it + 1 until best).minOf { hist[it] } < 0.6 * sum(it) / (2 * w + 1) }.maxByOrNull { sum(it) }
        val layer = if (under == null) 0f else (best - under) * BIN_M; if (under != null) best = under
        val yc = lo + (best + 0.5f) * BIN_M
        // 帯は全部の点の数で選び（確かな点だけでは、点の少ない床を外す）、帯の中の高さは等級の重みをつけた中央値（v0.121.0：箱の底との差 0.20→0.13 mm）
        val near = ys.indices.filter { abs(ys[it] - yc) <= BAND_M }.sortedBy { ys[it] }
        val half = near.sumOf { ws[it].toDouble() } / 2; var acc = 0.0; val y = ys[near.first { acc += ws[it]; acc > half }]
        return Result(y, near.size, "floor y %.4f (ARCore %.4f, %+.1f mm) points %d of %d\n".format(y, prior, (y - prior) * 1000, near.size, ys.size) + (if (layer > 0) "敷物 厚さ %.0f mm\n".format(layer * 1000) else ""), layer)
    }

    const val SINK_M = 0.08f
    /** 箱の底を床より margin 下まで広げた（中心, 辺）。立方体のまま上は変えない。下げる必要がなければ元のまま */
    fun grownBox(center: FloatArray, size: Float, floorY: Float, margin: Float): Pair<FloatArray, Float> {
        val bottom = center[1] - size / 2; val want = floorY - margin
        // 床が箱の底よりずっと上なら、床の下を切り詰める（格子が細かくなる）
        if (want >= bottom + SINK_M) { val s1 = center[1] + size / 2 - want; return floatArrayOf(center[0], want + s1 / 2, center[2]) to s1 }
        if (want >= bottom) return center to size
        val s2 = size + (bottom - want)
        return floatArrayOf(center[0], want + s2 / 2, center[2]) to s2
    }

    const val FLOAT_M = 0.01f; const val FLOAT_TRIS = 60
    const val CUT_ABOVE_M = 0.004f   // 床の点の散らばり（±2 mm）より上で切る

    /**
     * 床の平面より下（重心が y 未満）の三角形を捨て、残りのうち一番大きなつながりだけを残す（床の切れ端を消す）。
     * 物の底は開いたままになる（v0.65.0）
     */
    fun cut(m: Mesh, y: Float): Mesh {
        val idx = m.indices; val pos = m.positions; val nt = idx.size / 3
        val keepT = BooleanArray(nt) { t -> (pos[idx[t * 3] * 3 + 1] + pos[idx[t * 3 + 1] * 3 + 1] + pos[idx[t * 3 + 2] * 3 + 1]) / 3 >= y }
        // 頂点を共有する三角形のつながり（union-find）
        val nv = m.vertexCount; val parent = IntArray(nv) { it }
        fun root(a0: Int): Int { var a = a0; while (parent[a] != a) { parent[a] = parent[parent[a]]; a = parent[a] }; return a }
        for (t in 0 until nt) if (keepT[t]) { val a = root(idx[t * 3]); for (k in 1..2) { val b = root(idx[t * 3 + k]); if (a != b) parent[b] = a } }
        val cnt = HashMap<Int, Int>()
        for (t in 0 until nt) if (keepT[t]) cnt.merge(root(idx[t * 3]), 1, Int::plus)
        val big = cnt.maxByOrNull { it.value }?.key ?: return m
        // 床の切れ端は床の近くから始まる。床から FLOAT_M より上に浮いた塊は、茎の細い所で切れた花・葉なので残す
        val low = HashMap<Int, Float>(); for (t in 0 until nt) if (keepT[t]) for (k in 0..2) low.merge(root(idx[t * 3]), pos[idx[t * 3 + k] * 3 + 1], ::minOf)
        val keep = cnt.keys.filter { it == big || low[it]!! > y + FLOAT_M && cnt[it]!! >= FLOAT_TRIS }.toHashSet()
        val map = IntArray(nv) { -1 }; var nn = 0
        val outI = ArrayList<Int>()
        for (t in 0 until nt) if (keepT[t] && root(idx[t * 3]) in keep) for (k in 0..2) { val v = idx[t * 3 + k]; if (map[v] < 0) map[v] = nn++; outI += map[v] }
        val p2 = FloatArray(nn * 3); val n2 = FloatArray(nn * 3); val c2 = IntArray(nn); val w2 = FloatArray(nn)
        for (v in 0 until nv) { val q = map[v]; if (q < 0) continue
            for (a in 0..2) { p2[q * 3 + a] = pos[v * 3 + a]; n2[q * 3 + a] = m.normals[v * 3 + a] }; c2[q] = m.colors[v]; w2[q] = m.weights[v] }
        return Mesh(p2, n2, c2, w2, outI.toIntArray())
    }
}

/**
 * v0.79.0：調整（BA）の 3D 点から、物のおおよその形（真上から見た凸の足跡×高さ）を求める。
 * 黒い物は深度が 1 面しか出ないことがあり（実機 201958：奥行 57 mm／実寸 114.5 mm）、深度だけを手がかりにした切り抜きが物の残りを背景にしていた。
 * 調整の点は模様のある縁や裏板にも出るので、物の外形の目安になる。切り抜きの「物かもしれない範囲」と、箱の大きさに使う。
 */
object ScanPrior {
    const val NEAR_M = 0.015f   // 近くの点を数える半径
    const val NEAR_MIN = 3      // 近くにこれ以上の点がある点だけ使う（離れた雑音を除く）
    const val CELL_M = 0.005f   // 足跡の升目
    const val LINK_CELLS = 3    // この升目数までの隙間はつながっているとみなす
    const val ABOVE_M = 0.008f  // 床よりこれだけ上の点を使う
    const val MIN_POINTS = 30
    const val BOX_MARGIN_M = 0.02f

    class Shape(val hull: List<FloatArray>, val top: Float, val floorY: Float, val count: Int, val log: String) {
        /** 足跡（凸多角形、反時計回り）の内側か。pad だけ外まで含める */
        fun inside(x: Float, z: Float, pad: Float = 0f): Boolean {
            val n = hull.size
            for (i in 0 until n) {
                val a = hull[i]; val b = hull[(i + 1) % n]
                val ex = b[0] - a[0]; val ez = b[1] - a[1]; val len = kotlin.math.sqrt(ex * ex + ez * ez)
                if (len < 1e-6f) continue
                // 左側が内側。外向きの距離が pad を超えたら外
                val cross = (ex * (z - a[1]) - ez * (x - a[0])) / len
                if (cross < -pad) return false
            }
            return true
        }
        /** 足跡と高さを含む立方体の箱（元の箱と合わせる） */
        fun grow(center: FloatArray, size: Float): Pair<FloatArray, Float> {
            var x0 = center[0] - size / 2; var x1 = center[0] + size / 2
            var y0 = center[1] - size / 2; var y1 = center[1] + size / 2
            var z0 = center[2] - size / 2; var z1 = center[2] + size / 2
            for (p in hull) { x0 = minOf(x0, p[0] - BOX_MARGIN_M); x1 = maxOf(x1, p[0] + BOX_MARGIN_M); z0 = minOf(z0, p[1] - BOX_MARGIN_M); z1 = maxOf(z1, p[1] + BOX_MARGIN_M) }
            y1 = maxOf(y1, top + BOX_MARGIN_M)
            val s = maxOf(x1 - x0, y1 - y0, z1 - z0)
            // 底はそのまま（床の下の余白）。横は中央に、上に伸ばす
            return floatArrayOf((x0 + x1) / 2, y0 + s / 2, (z0 + z1) / 2) to s
        }
    }

    fun fit(xyz: FloatArray, center: FloatArray, size: Float, floorY: Float, above: Float = ABOVE_M): Shape? {
        val reach = size * 0.75f
        val pts = ArrayList<FloatArray>()
        var i = 0
        while (i + 2 < xyz.size) {
            val x = xyz[i]; val y = xyz[i + 1]; val z = xyz[i + 2]; i += 3
            if (abs(x - center[0]) > reach || abs(z - center[2]) > reach) continue
            if (y < floorY + above || y > floorY + size * 1.6f) continue
            pts += floatArrayOf(x, y, z)
        }
        val r2 = NEAR_M * NEAR_M
        val dense = pts.filter { p -> pts.count { q -> val dx = p[0] - q[0]; val dy = p[1] - q[1]; val dz = p[2] - q[2]; dx * dx + dy * dy + dz * dz < r2 } - 1 >= NEAR_MIN }
        if (dense.size < MIN_POINTS) return null
        // 足跡の升目でつながりを調べ、箱の中心に一番近い大きな塊を物とする
        val g0x = center[0] - reach; val g0z = center[2] - reach; val ng = (2 * reach / CELL_M).toInt() + 1
        val lab = IntArray(ng * ng) { -1 }; val cellOf = IntArray(dense.size)
        for ((k, p) in dense.withIndex()) {
            val cx = ((p[0] - g0x) / CELL_M).toInt().coerceIn(0, ng - 1); val cz = ((p[2] - g0z) / CELL_M).toInt().coerceIn(0, ng - 1)
            cellOf[k] = cz * ng + cx; lab[cz * ng + cx] = 0
        }
        val occ = lab.indices.filter { lab[it] == 0 }
        var nl = 0
        for (s in occ) {
            if (lab[s] != 0) continue
            nl++; lab[s] = nl; val q = ArrayDeque<Int>(); q.add(s)
            while (q.isNotEmpty()) {
                val c = q.removeFirst(); val cx = c % ng; val cz = c / ng
                for (dz in -LINK_CELLS..LINK_CELLS) for (dx in -LINK_CELLS..LINK_CELLS) {
                    val xx = cx + dx; val zz = cz + dz
                    if (xx !in 0 until ng || zz !in 0 until ng) continue
                    val j = zz * ng + xx
                    if (lab[j] == 0) { lab[j] = nl; q.add(j) }
                }
            }
        }
        val members = HashMap<Int, ArrayList<FloatArray>>()
        for ((k, p) in dense.withIndex()) members.getOrPut(lab[cellOf[k]]) { ArrayList() } += p
        // 重心が元の箱の中にある塊をすべて物とする（物の面ごとに点が分かれる：前面と裏板が 12 cm 離れる）。
        // 箱の外へはみ出した部分も、塊がつながっていれば含める
        val half = size / 2
        val best = ArrayList<FloatArray>()
        for (m in members.values) {
            val mx = m.map { it[0] }.average().toFloat(); val mz = m.map { it[2] }.average().toFloat()
            if (abs(mx - center[0]) <= half && abs(mz - center[2]) <= half) best += m
        }
        if (best.size < MIN_POINTS) return null
        val ys = best.map { it[1] }.sorted()
        val top = ys[((ys.size - 1) * 0.97f).toInt()]
        val hull = convexHull(best.map { floatArrayOf(it[0], it[2]) })
        if (hull.size < 3) return null
        var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var z0 = Float.MAX_VALUE; var z1 = -Float.MAX_VALUE
        for (p in hull) { x0 = minOf(x0, p[0]); x1 = maxOf(x1, p[0]); z0 = minOf(z0, p[1]); z1 = maxOf(z1, p[1]) }
        val log = "prior points %d of %d (dense %d) footprint %.0fx%.0f mm top %.0f mm above floor\n".format(best.size, pts.size, dense.size, (x1 - x0) * 1000, (z1 - z0) * 1000, (top - floorY) * 1000)
        return Shape(hull, top, floorY, best.size, log)
    }

    /** 2 次元の凸包（反時計回り、Andrew の方法） */
    fun convexHull(p0: List<FloatArray>): List<FloatArray> {
        val p = p0.sortedWith(compareBy<FloatArray>({ it[0] }, { it[1] }))
        if (p.size < 3) return p
        fun cross(o: FloatArray, a: FloatArray, b: FloatArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
        val lower = ArrayList<FloatArray>()
        for (q in p) { while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], q) <= 0) lower.removeAt(lower.size - 1); lower += q }
        val upper = ArrayList<FloatArray>()
        for (q in p.asReversed()) { while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], q) <= 0) upper.removeAt(upper.size - 1); upper += q }
        lower.removeAt(lower.size - 1); upper.removeAt(upper.size - 1)
        return lower + upper
    }
}
