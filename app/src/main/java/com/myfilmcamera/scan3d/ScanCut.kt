package com.myfilmcamera.scan3d

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 写真から物を切り抜く GrabCut（v0.66.0。OpenCV の grabCut と同じ手順を Kotlin に移した）。
 * 色の分布を物・背景それぞれ 5 つの正規分布の混合で表し、隣どうしの色の差を境目の重みにしたグラフを最小カットで分ける。
 * 作業環境の試作（OpenCV、横 960）で、輪郭の交わりの天面のはみ出しが消え、辺がまっすぐになった。
 *
 * mask：0 = 背景、1 = 物、2 = たぶん背景、3 = たぶん物（OpenCV の GC_BGD・GC_FGD・GC_PR_BGD・GC_PR_FGD）。
 * 2・3 の画素だけが書き換わる。計算は 2・3 を囲む四角（＋ROI_MARGIN）の中だけ。
 */
object ScanCut {
    const val BGD = 0; const val FGD = 1; const val PR_BGD = 2; const val PR_FGD = 3
    const val K = 5
    const val GAMMA = 50.0
    const val LAMBDA = 9 * GAMMA
    const val ROI_MARGIN = 24

    class Gmm {
        val coefs = DoubleArray(K); val mean = DoubleArray(3 * K); val cov = DoubleArray(9 * K)
        private val inv = DoubleArray(9 * K); private val det = DoubleArray(K)
        private val sums = DoubleArray(3 * K); private val prods = DoubleArray(9 * K); private val cnt = IntArray(K); private var total = 0

        fun comp(ci: Int, r: Double, g: Double, b: Double): Double {
            if (coefs[ci] <= 0.0) return 0.0
            val d0 = r - mean[ci * 3]; val d1 = g - mean[ci * 3 + 1]; val d2 = b - mean[ci * 3 + 2]
            val o = ci * 9
            val m = d0 * (d0 * inv[o] + d1 * inv[o + 3] + d2 * inv[o + 6]) + d1 * (d0 * inv[o + 1] + d1 * inv[o + 4] + d2 * inv[o + 7]) +
                d2 * (d0 * inv[o + 2] + d1 * inv[o + 5] + d2 * inv[o + 8])
            return 1.0 / sqrt(det[ci]) * exp(-0.5 * m)
        }
        fun prob(r: Double, g: Double, b: Double): Double { var s = 0.0; for (ci in 0 until K) s += coefs[ci] * comp(ci, r, g, b); return s }
        fun best(r: Double, g: Double, b: Double): Int { var bi = 0; var bp = -1.0; for (ci in 0 until K) { val p = comp(ci, r, g, b); if (p > bp) { bp = p; bi = ci } }; return bi }

        fun begin() { sums.fill(0.0); prods.fill(0.0); cnt.fill(0); total = 0 }
        fun add(ci: Int, r: Double, g: Double, b: Double) {
            val c = doubleArrayOf(r, g, b)
            for (a in 0..2) { sums[ci * 3 + a] += c[a]; for (q in 0..2) prods[ci * 9 + a * 3 + q] += c[a] * c[q] }
            cnt[ci]++; total++
        }
        fun end() {
            for (ci in 0 until K) {
                val n = cnt[ci]
                if (n == 0) { coefs[ci] = 0.0; continue }
                coefs[ci] = n.toDouble() / total
                for (a in 0..2) mean[ci * 3 + a] = sums[ci * 3 + a] / n
                for (a in 0..2) for (q in 0..2) cov[ci * 9 + a * 3 + q] = prods[ci * 9 + a * 3 + q] / n - mean[ci * 3 + a] * mean[ci * 3 + q]
                val o = ci * 9
                var d = det3(cov, o)
                if (d <= 1e-12) { cov[o] += 0.01; cov[o + 4] += 0.01; cov[o + 8] += 0.01; d = det3(cov, o) }
                det[ci] = d
                val c = cov
                inv[o] = (c[o + 4] * c[o + 8] - c[o + 5] * c[o + 7]) / d
                inv[o + 1] = (c[o + 2] * c[o + 7] - c[o + 1] * c[o + 8]) / d
                inv[o + 2] = (c[o + 1] * c[o + 5] - c[o + 2] * c[o + 4]) / d
                inv[o + 3] = (c[o + 5] * c[o + 6] - c[o + 3] * c[o + 8]) / d
                inv[o + 4] = (c[o] * c[o + 8] - c[o + 2] * c[o + 6]) / d
                inv[o + 5] = (c[o + 2] * c[o + 3] - c[o] * c[o + 5]) / d
                inv[o + 6] = (c[o + 3] * c[o + 7] - c[o + 4] * c[o + 6]) / d
                inv[o + 7] = (c[o + 1] * c[o + 6] - c[o] * c[o + 7]) / d
                inv[o + 8] = (c[o] * c[o + 4] - c[o + 1] * c[o + 3]) / d
            }
        }
        private fun det3(c: DoubleArray, o: Int) =
            c[o] * (c[o + 4] * c[o + 8] - c[o + 5] * c[o + 7]) - c[o + 1] * (c[o + 3] * c[o + 8] - c[o + 5] * c[o + 6]) + c[o + 2] * (c[o + 3] * c[o + 7] - c[o + 4] * c[o + 6])
    }

    /** mask を書き換える。rgb は 0xRRGGBB。物・背景の画素が少なすぎれば何もしない（false） */
    fun run(rgb: IntArray, w: Int, h: Int, mask: ByteArray, iters: Int = 4): Boolean {
        // 計算する四角
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (i in 0 until w * h) if (mask[i] >= PR_BGD) { val x = i % w; val y = i / w; x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
        if (x1 < 0) return false
        x0 = max(0, x0 - ROI_MARGIN); y0 = max(0, y0 - ROI_MARGIN); x1 = min(w - 1, x1 + ROI_MARGIN); y1 = min(h - 1, y1 + ROI_MARGIN)
        val rw = x1 - x0 + 1; val rh = y1 - y0 + 1; val n = rw * rh
        val R = DoubleArray(n); val G = DoubleArray(n); val B = DoubleArray(n); val m = ByteArray(n)
        for (y in 0 until rh) for (x in 0 until rw) {
            val i = y * rw + x; val c = rgb[(y + y0) * w + x + x0]
            R[i] = ((c shr 16) and 255).toDouble(); G[i] = ((c shr 8) and 255).toDouble(); B[i] = (c and 255).toDouble(); m[i] = mask[(y + y0) * w + x + x0]
        }
        val nf = m.count { it.toInt() == FGD || it.toInt() == PR_FGD }; val nb = n - nf
        if (nf < 50 || nb < 50) return false
        // 境目の重み（左・左上・上・右上）
        var sum = 0.0; var cntD = 0
        fun d2(a: Int, b: Int): Double { val dr = R[a] - R[b]; val dg = G[a] - G[b]; val db = B[a] - B[b]; return dr * dr + dg * dg + db * db }
        for (y in 0 until rh) for (x in 0 until rw) {
            val i = y * rw + x
            if (x > 0) { sum += d2(i, i - 1); cntD++ }
            if (y > 0 && x > 0) { sum += d2(i, i - rw - 1); cntD++ }
            if (y > 0) { sum += d2(i, i - rw); cntD++ }
            if (y > 0 && x < rw - 1) { sum += d2(i, i - rw + 1); cntD++ }
        }
        val beta = if (sum <= 1e-12) 0.0 else 1.0 / (2 * sum / cntD)
        val gd = GAMMA / sqrt(2.0)
        val wL = DoubleArray(n); val wUL = DoubleArray(n); val wU = DoubleArray(n); val wUR = DoubleArray(n)
        for (y in 0 until rh) for (x in 0 until rw) {
            val i = y * rw + x
            if (x > 0) wL[i] = GAMMA * exp(-beta * d2(i, i - 1))
            if (y > 0 && x > 0) wUL[i] = gd * exp(-beta * d2(i, i - rw - 1))
            if (y > 0) wU[i] = GAMMA * exp(-beta * d2(i, i - rw))
            if (y > 0 && x < rw - 1) wUR[i] = gd * exp(-beta * d2(i, i - rw + 1))
        }
        // 色の分布の初め：k 平均（k-means++ の種、10 回）
        val fg = Gmm(); val bg = Gmm(); val comp = IntArray(n)
        for (isF in booleanArrayOf(true, false)) {
            val idx = (0 until n).filter { val f = m[it].toInt() == FGD || m[it].toInt() == PR_FGD; f == isF }
            val lab = kmeans(idx, R, G, B)
            val g = if (isF) fg else bg
            g.begin(); for ((q, i) in idx.withIndex()) { comp[i] = lab[q]; g.add(lab[q], R[i], G[i], B[i]) }; g.end()
        }
        repeat(iters) {
            // 成分の割り当てと学び直し
            fg.begin(); bg.begin()
            for (i in 0 until n) {
                val f = m[i].toInt() == FGD || m[i].toInt() == PR_FGD
                val g = if (f) fg else bg
                g.add(g.best(R[i], G[i], B[i]), R[i], G[i], B[i])
            }
            fg.end(); bg.end()
            // グラフ（始点＝物）
            val gr = Graph(n, n * 8)
            for (i in 0 until n) {
                val mi = m[i].toInt()
                val (fromS, toT) = when (mi) {
                    PR_BGD, PR_FGD -> -ln(max(bg.prob(R[i], G[i], B[i]), 1e-300)) to -ln(max(fg.prob(R[i], G[i], B[i]), 1e-300))
                    BGD -> 0.0 to LAMBDA
                    else -> LAMBDA to 0.0
                }
                gr.addTerm(i, fromS, toT)
                val x = i % rw; val y = i / rw
                if (x > 0) gr.addEdges(i, i - 1, wL[i], wL[i])
                if (x > 0 && y > 0) gr.addEdges(i, i - rw - 1, wUL[i], wUL[i])
                if (y > 0) gr.addEdges(i, i - rw, wU[i], wU[i])
                if (x < rw - 1 && y > 0) gr.addEdges(i, i - rw + 1, wUR[i], wUR[i])
            }
            gr.maxFlow()
            for (i in 0 until n) { val mi = m[i].toInt(); if (mi == PR_BGD || mi == PR_FGD) m[i] = (if (gr.inSource(i)) PR_FGD else PR_BGD).toByte() }
        }
        for (y in 0 until rh) for (x in 0 until rw) mask[(y + y0) * w + x + x0] = m[y * rw + x]
        return true
    }

    private fun kmeans(idx: List<Int>, R: DoubleArray, G: DoubleArray, B: DoubleArray): IntArray {
        val lab = IntArray(idx.size)
        if (idx.isEmpty()) return lab
        val rnd = java.util.Random(1)
        val c = DoubleArray(K * 3)
        // k-means++ の種（間引いた点で）
        val step = max(1, idx.size / 4000); val sample = idx.indices.filter { it % step == 0 }
        val first = idx[sample[rnd.nextInt(sample.size)]]
        c[0] = R[first]; c[1] = G[first]; c[2] = B[first]
        val dmin = DoubleArray(sample.size) { Double.MAX_VALUE }
        for (k in 1 until K) {
            var tot = 0.0
            for ((q, s) in sample.withIndex()) { val i = idx[s]; val dr = R[i] - c[(k - 1) * 3]; val dg = G[i] - c[(k - 1) * 3 + 1]; val db = B[i] - c[(k - 1) * 3 + 2]
                dmin[q] = min(dmin[q], dr * dr + dg * dg + db * db); tot += dmin[q] }
            var r = rnd.nextDouble() * tot; var pick = sample.last()
            for ((q, s) in sample.withIndex()) { r -= dmin[q]; if (r <= 0) { pick = s; break } }
            val i = idx[pick]; c[k * 3] = R[i]; c[k * 3 + 1] = G[i]; c[k * 3 + 2] = B[i]
        }
        repeat(10) {
            val s = DoubleArray(K * 3); val nn = IntArray(K)
            for ((q, i) in idx.withIndex()) {
                var bk = 0; var bd = Double.MAX_VALUE
                for (k in 0 until K) { val dr = R[i] - c[k * 3]; val dg = G[i] - c[k * 3 + 1]; val db = B[i] - c[k * 3 + 2]; val d = dr * dr + dg * dg + db * db; if (d < bd) { bd = d; bk = k } }
                lab[q] = bk; s[bk * 3] += R[i]; s[bk * 3 + 1] += G[i]; s[bk * 3 + 2] += B[i]; nn[bk]++
            }
            for (k in 0 until K) if (nn[k] > 0) for (a in 0..2) c[k * 3 + a] = s[k * 3 + a] / nn[k]
        }
        return lab
    }

    /** 最小カット（OpenCV の GCGraph：Boykov–Kolmogorov を簡単にしたもの）。辺の番号 0・1 は「なし」に使う */
    class Graph(private val nv: Int, edgeCap: Int) {
        private val first = IntArray(nv); private val parent = IntArray(nv); private val ts = IntArray(nv); private val dist = IntArray(nv)
        private val weight = DoubleArray(nv); private val tree = ByteArray(nv)
        private val next = IntArray(nv + 1) { NONE } // 活性の列。NONE＝列にない。nv は番兵
        private var eDst = IntArray(max(4, edgeCap + 2)); private var eNext = IntArray(eDst.size); private var eW = DoubleArray(eDst.size)
        private var ne = 2
        var flow = 0.0; private set

        private fun grow() {
            val c = eDst.size * 2
            eDst = eDst.copyOf(c); eNext = eNext.copyOf(c); eW = eW.copyOf(c)
        }
        fun addEdges(i: Int, j: Int, w: Double, rw: Double) {
            if (ne + 2 > eDst.size) grow()
            eDst[ne] = j; eNext[ne] = first[i]; eW[ne] = w; first[i] = ne; ne++
            eDst[ne] = i; eNext[ne] = first[j]; eW[ne] = rw; first[j] = ne; ne++
        }
        fun addTerm(i: Int, source0: Double, sink0: Double) {
            var s = source0; var t = sink0
            val dw = weight[i]; if (dw > 0) s += dw else t -= dw
            flow += min(s, t); weight[i] = s - t
        }
        fun inSource(i: Int) = tree[i].toInt() == 0

        fun maxFlow(): Double {
            val nil = nv
            var firstA = nil; var lastA = nil
            var curTs = 0
            next[nil] = nil
            val orphans = IntArray(nv * 2 + 16); var no = 0
            for (v in 0 until nv) {
                ts[v] = 0
                if (weight[v] != 0.0) {
                    next[lastA] = v; lastA = v
                    dist[v] = 1; parent[v] = TERMINAL; tree[v] = if (weight[v] < 0) 1 else 0
                } else parent[v] = 0
            }
            firstA = next[nil]; next[lastA] = nil; next[nil] = NONE
            if (firstA == nil || lastA == nil) { /* 活性なし */ }
            var orph = orphans
            fun pushOrphan(v: Int) { if (no >= orph.size) orph = orph.copyOf(orph.size * 2); orph[no++] = v }
            while (true) {
                var e0 = -1
                // 育てる
                while (firstA != nil) {
                    val v = firstA
                    if (parent[v] != 0) {
                        val vt = tree[v].toInt()
                        var ei = first[v]
                        while (ei != 0) {
                            if (eW[ei xor vt] != 0.0) {
                                val u = eDst[ei]
                                if (parent[u] == 0) {
                                    tree[u] = vt.toByte(); parent[u] = ei xor 1; ts[u] = ts[v]; dist[u] = dist[v] + 1
                                    if (next[u] == NONE) { next[u] = nil; next[lastA] = u; lastA = u }
                                } else if (tree[u].toInt() != vt) { e0 = ei xor vt; break }
                                else if (dist[u] > dist[v] + 1 && ts[u] <= ts[v]) { parent[u] = ei xor 1; ts[u] = ts[v]; dist[u] = dist[v] + 1 }
                            }
                            ei = eNext[ei]
                        }
                        if (e0 > 0) break
                    }
                    firstA = next[v]; next[v] = NONE
                    if (firstA == nil) lastA = nil
                }
                if (e0 <= 0) break
                // 増やす量
                var minW = eW[e0]
                for (k in 1 downTo 0) {
                    var v = eDst[e0 xor k]
                    while (true) { val ei = parent[v]; if (ei < 0) break; minW = min(minW, eW[ei xor k]); v = eDst[ei] }
                    minW = min(minW, kotlin.math.abs(weight[v]))
                }
                eW[e0] -= minW; eW[e0 xor 1] += minW; flow += minW
                for (k in 1 downTo 0) {
                    var v = eDst[e0 xor k]
                    while (true) {
                        val ei = parent[v]; if (ei < 0) break
                        eW[ei xor (k xor 1)] += minW
                        eW[ei xor k] -= minW
                        if (eW[ei xor k] == 0.0) { pushOrphan(v); parent[v] = ORPHAN }
                        v = eDst[ei]
                    }
                    weight[v] = weight[v] + minW * (1 - k * 2)
                    if (weight[v] == 0.0) { pushOrphan(v); parent[v] = ORPHAN }
                }
                // 孤児の引き取り
                curTs++
                while (no > 0) {
                    val v2 = orph[--no]
                    var minDist = Int.MAX_VALUE; var best = 0; val vt = tree[v2].toInt()
                    var ei = first[v2]
                    while (ei != 0) {
                        if (eW[ei xor (vt xor 1)] != 0.0) {
                            var u = eDst[ei]
                            if (tree[u].toInt() == vt && parent[u] != 0) {
                                var d = 0
                                while (true) {
                                    if (ts[u] == curTs) { d += dist[u]; break }
                                    val ej = parent[u]; d++
                                    if (ej < 0) { if (ej == ORPHAN) d = Int.MAX_VALUE - 1 else { ts[u] = curTs; dist[u] = 1 }; break }
                                    u = eDst[ej]
                                }
                                d++
                                if (d < Int.MAX_VALUE) {
                                    if (d < minDist) { minDist = d; best = ei }
                                    var uu = eDst[ei]
                                    while (ts[uu] != curTs) { ts[uu] = curTs; dist[uu] = --d; uu = eDst[parent[uu]] }
                                }
                            }
                        }
                        ei = eNext[ei]
                    }
                    parent[v2] = best
                    if (best > 0) { ts[v2] = curTs; dist[v2] = minDist; continue }
                    ts[v2] = 0
                    ei = first[v2]
                    while (ei != 0) {
                        val u = eDst[ei]; val ej = parent[u]
                        if (tree[u].toInt() == vt && ej != 0) {
                            if (eW[ei xor (vt xor 1)] != 0.0 && next[u] == NONE) {
                                next[u] = nil
                                if (firstA == nil) { firstA = u; lastA = u } else { next[lastA] = u; lastA = u }
                            }
                            if (ej > 0 && eDst[ej] == v2) { pushOrphan(u); parent[u] = ORPHAN }
                        }
                        ei = eNext[ei]
                    }
                }
            }
            return flow
        }

        companion object { const val TERMINAL = -1; const val ORPHAN = -2; const val NONE = -1 }
    }
}
