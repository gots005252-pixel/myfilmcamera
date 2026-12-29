package com.myfilmcamera.scan3d

import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.129.0：余分な膜を外す。
 *
 * 輪郭の交わり・穴埋めで足した面のうち、写真どうしの照合で測れていない所は、葉のすき間・枝の間をふさぐ膜のことがある。
 * 膜の上の点は、写真ごとに違う奥の物が写るので色がそろわない。無地の側面など本物の面は、測れていなくても色がそろう。
 * そろわない所だけを 1 升ずつ内側へ削り、見えた面をまた調べる（空間彫刻）。面は閉じたままなので穴は増えない。
 * まわりの物（看板など）に隠れた写真は数えない（岩の本物の面まで削ったため）。
 * 「そろう」の基準は、同じ記録の測れた面での色のばらつきから決める。
 */
object ScanPeel {
    const val MAX_ROUNDS = 24
    /** 調べるのに要る写真の枚数 */
    const val MIN_VIEWS = 5
    /** 基準：測れた面のばらつきの分位 */
    const val REF_Q = 0.85f
    /** 基準の下限（0〜255）。無地に近い物で雑音まで削らないため */
    const val MIN_SPREAD = 10f
    @Volatile var lastLog = ""

    /** f（mm、+ が中）を書き換える。solid(id)＝測れた面かその裏（削らない）。戻り値は削った升の数 */
    fun run(f: FloatArray, lo: IntArray, n: IntArray, voxel: Float, floorY: Float, imgs: List<ScanRefine.Img>, threads: Int, sure: (Int) -> Boolean, others: Mesh? = null, mesh: () -> Mesh): Int {
        val nx = n[0]; val ny = n[1]; val nz = n[2]; val out = -0.7f * voxel * 1000f; var total = 0; var first = 0; val sb = StringBuilder("peel"); var thr = 0f
        val pool = Executors.newFixedThreadPool(max(1, threads))
        try { val front = others?.let { o -> imgs.map { im -> pool.submit<FloatArray?> { ScanCap.zbuffer(o, im, true) } }.map { it.get() } }
          for (round in 0 until MAX_ROUNDS) {
            val m = mesh(); val nv = m.vertexCount; if (nv == 0) break
            val id = IntArray(nv) { v -> val x = Math.round(m.positions[v * 3] / voxel) - lo[0]; val y = Math.round(m.positions[v * 3 + 1] / voxel) - lo[1]; val z = Math.round(m.positions[v * 3 + 2] / voxel) - lo[2]
                if (x < 1 || y < 1 || z < 1 || x >= nx - 1 || y >= ny - 1 || z >= nz - 1) -1 else (z * ny + y) * nx + x }
            val ok = BooleanArray(nv) { id[it] >= 0 && near(id[it], nx, ny, sure) }
            val s = spread(m, imgs, front, pool, threads)
            if (round == 0) {
                val r = (0 until nv).filter { ok[it] && s[it] >= 0f && m.positions[it * 3 + 1] > floorY + 0.01f }.map { s[it] }.sorted(); if (r.size < 500) { sb.append(" 測れた面が少ない ${r.size}"); break }
                thr = max(MIN_SPREAD, r[(r.size * REF_Q).toInt()]); val u = (0 until nv).filter { !ok[it] && s[it] >= 0f }.map { s[it] }.sorted()
                sb.append(" 基準 %.1f（測れた面の中央 %.1f）測れていない頂点 %.2f そのばらつきの中央 %.1f".format(thr, r[r.size / 2], ok.count { !it } / nv.toFloat(), if (u.isEmpty()) 0f else u[u.size / 2]))
            }
            // 1 点の雑音で削らない：つながる頂点の平均で決める
            val a = FloatArray(nv); val c = IntArray(nv)
            for (t in m.indices.indices step 3) for (i in 0..2) { val p = m.indices[t + i]; val q = m.indices[t + (i + 1) % 3]; if (s[q] >= 0f) { a[p] += s[q]; c[p]++ }; if (s[p] >= 0f) { a[q] += s[p]; c[q]++ } }
            var cut = 0
            for (v in 0 until nv) { if (id[v] < 0 || ok[v] || s[v] < 0f || c[v] == 0 || (s[v] + a[v]) / (1 + c[v]) <= thr) continue
                for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) { val q = id[v] + dx + nx * (dy + ny * dz); if (f[q] > 0f && !sure(q)) { f[q] = out; cut++ } } }
            if (round == 0) first = cut; total += cut; sb.append(" $cut"); if (cut < max(30, first / 30)) break
        } } finally { pool.shutdownNow() }
        lastLog = sb.toString(); return total
    }

    private inline fun near(q: Int, nx: Int, ny: Int, sure: (Int) -> Boolean): Boolean { for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) if (sure(q + dx + nx * (dy + ny * dz))) return true; return false }

    /** まわりの物（看板など）が手前にある画素か。粗い面なので 3 画素の余裕を見る */
    private fun hidden(zb: FloatArray?, im: ScanRefine.Img, u: Int, w: Int, z: Float): Boolean { if (zb == null) return false
        for (y in max(0, w - 3)..min(im.h - 1, w + 3)) for (x in max(0, u - 3)..min(im.w - 1, u + 3)) if (zb[y * im.w + x] < 0.985f * z) return true; return false }

    /** 頂点ごとの、見えている写真どうしの色のばらつき（中央値からのずれの中央値、RGB の和）。見える写真が足りなければ −1 */
    private fun spread(m: Mesh, imgs: List<ScanRefine.Img>, front: List<FloatArray?>?, pool: java.util.concurrent.ExecutorService, threads: Int): FloatArray {
        val nv = m.vertexCount; val p = m.positions; val no = m.normals; val K = imgs.size; val col = Array(K) { IntArray(0) }
        imgs.indices.map { k -> pool.submit { val im = imgs[k]; val o = IntArray(nv) { -1 }; val zb = ScanCap.zbuffer(m, im); val c = FloatArray(3)
            if (zb != null) for (v in 0 until nv) {
                val vx = im.pose.t[0] - p[v * 3]; val vy = im.pose.t[1] - p[v * 3 + 1]; val vz = im.pose.t[2] - p[v * 3 + 2]; val l = sqrt(vx * vx + vy * vy + vz * vz)
                if (vx * no[v * 3] + vy * no[v * 3 + 1] + vz * no[v * 3 + 2] < 0.2f * l) continue
                im.pose.toCam(p[v * 3], p[v * 3 + 1], p[v * 3 + 2], c); if (c[2] <= 0.05f) continue
                val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val w = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                if (u < 1 || w < 1 || u >= im.w - 1 || w >= im.h - 1) continue
                val i = w * im.w + u; if (abs(zb[i] - c[2]) > 0.012f * c[2] || im.spec[i] || hidden(front?.get(k), im, u, w, c[2])) continue
                var r = 0; var g = 0; var b = 0; for (dy in -1..1) for (dx in -1..1) { val q = im.rgb[i + dy * im.w + dx]; r += (q shr 16) and 255; g += (q shr 8) and 255; b += q and 255 }
                o[v] = ((r / 9) shl 16) or ((g / 9) shl 8) or (b / 9)
            }; col[k] = o } }.forEach { it.get() }
        val res = FloatArray(nv) { -1f }; val ch = (nv + threads * 8 - 1) / (threads * 8)
        (0 until threads * 8).map { ci -> pool.submit { val q = IntArray(K); val e = IntArray(K)
            for (v in ci * ch until min(nv, (ci + 1) * ch)) { var cnt = 0; var sum = 0f
                for (sh in intArrayOf(16, 8, 0)) { cnt = 0; for (k in 0 until K) { val x = col[k][v]; if (x >= 0) q[cnt++] = (x shr sh) and 255 }; if (cnt < MIN_VIEWS) break
                    java.util.Arrays.sort(q, 0, cnt); val med = q[cnt / 2]; for (j in 0 until cnt) e[j] = abs(q[j] - med); java.util.Arrays.sort(e, 0, cnt); sum += e[cnt / 2] }
                if (cnt >= MIN_VIEWS) res[v] = sum } } }.forEach { it.get() }
        return res
    }
}
