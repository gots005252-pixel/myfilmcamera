package com.myfilmcamera.scan3d

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 面を少ない三角形に減らす（v0.67.0、Garland–Heckbert の二次誤差による辺の縮約）。
 * 1990 年代の CG 程度（数千の三角形）に減らし、色は写真から貼る（ScanTexture）。
 * 平らな所ほど誤差が小さいので先に縮み、角や辺は残る。面が裏返る縮約、縁の辺の縮約はしない。
 */
object ScanSimplify {
    const val TARGET_TRIS = 3000

    /**
     * tol：面からの平均のずれ [m]。これを超える縮約はしない（v0.116.0。most 枚に減るまでは超えてもよい）。
     * 数だけで止めると、縁の切れ端（動かせない）が多い物では目標に届かず、縮められる辺が尽きるまで形をつぶしていた（水飲み場の流し・蛇口）
     */
    fun run(m: Mesh, target: Int = TARGET_TRIS, tol: Double = Double.MAX_VALUE, most: Int = Int.MAX_VALUE): Mesh {
        val nv = m.vertexCount; val nt = m.triangleCount
        if (nt <= target) return m
        val P = DoubleArray(nv * 3) { m.positions[it].toDouble() }
        val F = m.indices.copyOf()
        val alive = BooleanArray(nt) { true }
        val vAlive = BooleanArray(nv) { true }
        val vf = Array(nv) { ArrayList<Int>(8) }
        for (t in 0 until nt) for (k in 0..2) vf[F[t * 3 + k]] += t
        // 二次誤差（対称 4×4 の 10 成分）
        val Q = DoubleArray(nv * 10)
        val area3 = DoubleArray(nv)   // 二次誤差に積んだ面積（誤差を平均の距離に直す）
        val n = DoubleArray(3)
        fun faceNormal(t: Int, out: DoubleArray): Double {
            val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
            val ux = P[b * 3] - P[a * 3]; val uy = P[b * 3 + 1] - P[a * 3 + 1]; val uz = P[b * 3 + 2] - P[a * 3 + 2]
            val vx = P[c * 3] - P[a * 3]; val vy = P[c * 3 + 1] - P[a * 3 + 1]; val vz = P[c * 3 + 2] - P[a * 3 + 2]
            out[0] = uy * vz - uz * vy; out[1] = uz * vx - ux * vz; out[2] = ux * vy - uy * vx
            val l = sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2])
            if (l > 0) { out[0] /= l; out[1] /= l; out[2] /= l }
            return l / 2
        }
        for (t in 0 until nt) {
            val area = faceNormal(t, n)
            val a = F[t * 3]
            val d = -(n[0] * P[a * 3] + n[1] * P[a * 3 + 1] + n[2] * P[a * 3 + 2])
            val q = doubleArrayOf(n[0] * n[0], n[0] * n[1], n[0] * n[2], n[0] * d, n[1] * n[1], n[1] * n[2], n[1] * d, n[2] * n[2], n[2] * d, d * d)
            for (k in 0..2) { val v = F[t * 3 + k]; area3[v] += area; for (i in 0 until 10) Q[v * 10 + i] += q[i] * area }
        }
        // 縁の辺（1 枚の面にしか属さない）の頂点は動かさない
        val edgeCount = HashMap<Long, Int>()
        fun key(a: Int, b: Int) = if (a < b) (a.toLong() shl 32) or b.toLong() else (b.toLong() shl 32) or a.toLong()
        for (t in 0 until nt) for (k in 0..2) edgeCount.merge(key(F[t * 3 + k], F[t * 3 + (k + 1) % 3]), 1, Int::plus)
        val locked = BooleanArray(nv)
        for ((e, c) in edgeCount) if (c == 1) { locked[(e shr 32).toInt()] = true; locked[(e and 0xffffffffL).toInt()] = true }

        val stamp = IntArray(nv)
        class Cand(val a: Int, val b: Int, val cost: Double, val x: Double, val y: Double, val z: Double, val sa: Int, val sb: Int)
        val pq = PriorityQueue<Cand>(edgeCount.size) { p, q -> p.cost.compareTo(q.cost) }
        fun evalErr(q: DoubleArray, x: Double, y: Double, z: Double) =
            q[0] * x * x + 2 * q[1] * x * y + 2 * q[2] * x * z + 2 * q[3] * x + q[4] * y * y + 2 * q[5] * y * z + 2 * q[6] * y + q[7] * z * z + 2 * q[8] * z + q[9]
        val q = DoubleArray(10)
        fun push(a: Int, b: Int) {
            if (locked[a] || locked[b]) return
            for (i in 0 until 10) q[i] = Q[a * 10 + i] + Q[b * 10 + i]
            // 最適な位置：3×3 を解く。解けなければ両端と中点のうち小さい方
            val A = doubleArrayOf(q[0], q[1], q[2], q[1], q[4], q[5], q[2], q[5], q[7])
            val det = A[0] * (A[4] * A[8] - A[5] * A[7]) - A[1] * (A[3] * A[8] - A[5] * A[6]) + A[2] * (A[3] * A[7] - A[4] * A[6])
            var bx: Double; var by: Double; var bz: Double; var best: Double
            val mx = (P[a * 3] + P[b * 3]) / 2; val my = (P[a * 3 + 1] + P[b * 3 + 1]) / 2; val mz = (P[a * 3 + 2] + P[b * 3 + 2]) / 2
            val elen = sqrt((P[a * 3] - P[b * 3]).let { it * it } + (P[a * 3 + 1] - P[b * 3 + 1]).let { it * it } + (P[a * 3 + 2] - P[b * 3 + 2]).let { it * it })
            if (abs(det) > 1e-18) {
                val r0 = -q[3]; val r1 = -q[6]; val r2 = -q[8]
                bx = (r0 * (A[4] * A[8] - A[5] * A[7]) - A[1] * (r1 * A[8] - A[5] * r2) + A[2] * (r1 * A[7] - A[4] * r2)) / det
                by = (A[0] * (r1 * A[8] - A[5] * r2) - r0 * (A[3] * A[8] - A[5] * A[6]) + A[2] * (A[3] * r2 - r1 * A[6])) / det
                bz = (A[0] * (A[4] * r2 - r1 * A[7]) - A[1] * (A[3] * r2 - r1 * A[6]) + r0 * (A[3] * A[7] - A[4] * A[6])) / det
                // 離れすぎた解（ほぼ平らで不安定）は使わない
                val dd = sqrt((bx - mx) * (bx - mx) + (by - my) * (by - my) + (bz - mz) * (bz - mz))
                if (dd > 2 * elen + 1e-6) { bx = mx; by = my; bz = mz }
                best = evalErr(q, bx, by, bz)
            } else { bx = mx; by = my; bz = mz; best = evalErr(q, bx, by, bz) }
            for (v in intArrayOf(a, b)) {
                val e = evalErr(q, P[v * 3], P[v * 3 + 1], P[v * 3 + 2]); if (e < best) { best = e; bx = P[v * 3]; by = P[v * 3 + 1]; bz = P[v * 3 + 2] }
            }
            pq += Cand(a, b, best, bx, by, bz, stamp[a], stamp[b])
        }
        for (e in edgeCount.keys) push((e shr 32).toInt(), (e and 0xffffffffL).toInt())

        var live = nt
        val n0 = DoubleArray(3); val n1 = DoubleArray(3)
        // v0.70.0：縮めたあとに入れ直すのは、縮めた頂点の辺と、近くで断った辺だけ（ほかの辺の誤差と位置は変わらない）。
        // v0.69.0 までは 2 つ先の頂点の辺まで全部入れ直していて、実機で 34 s かかった
        val rej = arrayOfNulls<IntArrayList>(nv)
        fun reject(a: Int, b: Int) { (rej[a] ?: IntArrayList().also { rej[a] = it }).add(b) }
        val mark = IntArray(nv); var gen = 0
        val nbs = IntArrayList()
        while (live > target && pq.isNotEmpty()) {
            val c = pq.poll()
            val a = c.a; val b = c.b
            if (!vAlive[a] || !vAlive[b] || stamp[a] != c.sa || stamp[b] != c.sb) continue
            if (live <= most && c.cost > tol * tol * (area3[a] + area3[b])) continue
            // 共有する隣の頂点が 2 つでなければ（つながりが壊れる）縮めない
            gen++
            for (t in vf[a]) if (alive[t]) for (k in 0..2) mark[F[t * 3 + k]] = gen
            gen++
            var shared = 0
            for (t in vf[b]) if (alive[t]) for (k in 0..2) { val v = F[t * 3 + k]
                if (mark[v] == gen - 1 && v != a && v != b) shared++
                if (mark[v] == gen - 1 || mark[v] == gen) mark[v] = gen + 1 }
            gen++
            if (shared != 2) { reject(a, b); continue }
            // 裏返りの検査（a または b の面で、両方を含まないもの）
            var flip = false
            for (v in intArrayOf(a, b)) for (t in vf[v]) {
                if (!alive[t]) continue
                val ia = F[t * 3] == a || F[t * 3 + 1] == a || F[t * 3 + 2] == a
                val ib = F[t * 3] == b || F[t * 3 + 1] == b || F[t * 3 + 2] == b
                if (ia && ib) continue
                faceNormal(t, n0)
                val ox = P[v * 3]; val oy = P[v * 3 + 1]; val oz = P[v * 3 + 2]
                P[v * 3] = c.x; P[v * 3 + 1] = c.y; P[v * 3 + 2] = c.z
                val ar = faceNormal(t, n1)
                P[v * 3] = ox; P[v * 3 + 1] = oy; P[v * 3 + 2] = oz
                if (n0[0] * n1[0] + n0[1] * n1[1] + n0[2] * n1[2] < 0.2 || ar < 1e-12) { flip = true; break }
            }
            if (flip) { reject(a, b); continue }
            // b を a に縮める
            P[a * 3] = c.x; P[a * 3 + 1] = c.y; P[a * 3 + 2] = c.z
            for (i in 0 until 10) Q[a * 10 + i] += Q[b * 10 + i]
            area3[a] += area3[b]
            for (t in vf[b]) {
                if (!alive[t]) continue
                val hasA = F[t * 3] == a || F[t * 3 + 1] == a || F[t * 3 + 2] == a
                if (hasA) { alive[t] = false; live--; continue }
                for (k in 0..2) if (F[t * 3 + k] == b) F[t * 3 + k] = a
                vf[a] += t
            }
            vAlive[b] = false; vf[b].clear()
            vf[a].removeAll { !alive[it] }
            rej[b]?.let { r -> (rej[a] ?: IntArrayList().also { rej[a] = it }).addAll(r) }; rej[b] = null
            stamp[a]++
            gen++; nbs.clear()
            for (t in vf[a]) for (k in 0..2) { val v = F[t * 3 + k]; if (v != a && mark[v] != gen) { mark[v] = gen; nbs.add(v); push(a, v) } }
            // 近くで断った辺（つながりや裏返りの条件が変わったかもしれない）をもう一度
            for (j in -1 until nbs.size) {
                val v = if (j < 0) a else nbs[j]
                val r = rej[v] ?: continue; rej[v] = null
                for (i in 0 until r.size) { val w = r[i]; if (vAlive[w] && w != v && !(v == a && mark[w] == gen)) push(v, w) }
            }
        }
        // 詰め直し
        val map = IntArray(nv) { -1 }; var cnt = 0
        val idx = ArrayList<Int>(live * 3)
        for (t in 0 until nt) if (alive[t]) for (k in 0..2) { val v = F[t * 3 + k]; if (map[v] < 0) map[v] = cnt++; idx += map[v] }
        val pos = FloatArray(cnt * 3); val col = IntArray(cnt); val w = FloatArray(cnt)
        for (v in 0 until nv) if (map[v] >= 0) { for (k in 0..2) pos[map[v] * 3 + k] = P[v * 3 + k].toFloat(); col[map[v]] = m.colors[v]; w[map[v]] = m.weights[v] }
        val out = Mesh(pos, FloatArray(cnt * 3), col, w, idx.toIntArray())
        vertexNormals(out)
        return out
    }

    /** 面積で重み付けした頂点の法線 */
    fun vertexNormals(m: Mesh) {
        val p = m.positions; val nn = m.normals; nn.fill(0f)
        for (t in 0 until m.triangleCount) {
            val a = m.indices[t * 3]; val b = m.indices[t * 3 + 1]; val c = m.indices[t * 3 + 2]
            val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
            val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            for (v in intArrayOf(a, b, c)) { nn[v * 3] += nx; nn[v * 3 + 1] += ny; nn[v * 3 + 2] += nz }
        }
        for (v in 0 until m.vertexCount) {
            val l = sqrt(nn[v * 3] * nn[v * 3] + nn[v * 3 + 1] * nn[v * 3 + 1] + nn[v * 3 + 2] * nn[v * 3 + 2])
            if (l > 0) { nn[v * 3] /= l; nn[v * 3 + 1] /= l; nn[v * 3 + 2] /= l }
        }
    }
}

/** 箱に入れない Int の可変長配列 */
class IntArrayList {
    var a = IntArray(8); var size = 0
    fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
    fun addAll(o: IntArrayList) { for (i in 0 until o.size) add(o.a[i]) }
    fun clear() { size = 0 }
    operator fun get(i: Int) = a[i]
}
