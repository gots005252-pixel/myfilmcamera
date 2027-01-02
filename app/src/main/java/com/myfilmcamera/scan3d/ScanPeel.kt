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
    fun run(f: FloatArray, lo: IntArray, n: IntArray, voxel: Float, floorY: Float, imgs: List<ScanImg>, threads: Int, sure: (Int) -> Boolean, others: Mesh? = null, /** 奥と手前の見分け（[Through]）。無ければ色のばらつきだけ */ thru: Through? = null, mesh: () -> Mesh): Int {
        val nx = n[0]; val ny = n[1]; val nz = n[2]; val out = -0.7f * voxel * 1000f; var total = 0; var first = 0; val sb = StringBuilder("peel"); var thr = 0f
        val pool = Executors.newFixedThreadPool(max(1, threads))
        try { val front = others?.let { o -> imgs.map { im -> pool.submit<FloatArray?> { ScanCap.zbuffer(o, im, true) } }.map { it.get() } }
          for (round in 0 until MAX_ROUNDS) {
            val m = mesh(); val nv = m.vertexCount; if (nv == 0) break
            val id = IntArray(nv) { v -> val x = Math.round(m.positions[v * 3] / voxel) - lo[0]; val y = Math.round(m.positions[v * 3 + 1] / voxel) - lo[1]; val z = Math.round(m.positions[v * 3 + 2] / voxel) - lo[2]
                if (x < 1 || y < 1 || z < 1 || x >= nx - 1 || y >= ny - 1 || z >= nz - 1) -1 else (z * ny + y) * nx + x }
            val ok = BooleanArray(nv) { id[it] >= 0 && near(id[it], nx, ny, sure) }
            val s = spread(m, imgs, front, pool, threads); val tv = thru?.votes(m, pool)
            if (round == 0) {
                val r = (0 until nv).filter { ok[it] && s[it] >= 0f && m.positions[it * 3 + 1] > floorY + 0.01f }.map { s[it] }.sorted(); if (r.size < 500) { sb.append(" 測れた面が少ない ${r.size}"); break }
                thr = max(MIN_SPREAD, r[(r.size * REF_Q).toInt()]); val u = (0 until nv).filter { !ok[it] && s[it] >= 0f }.map { s[it] }.sorted()
                sb.append(" 基準 %.1f（測れた面の中央 %.1f）測れていない頂点 %.2f そのばらつきの中央 %.1f".format(thr, r[r.size / 2], ok.count { !it } / nv.toFloat(), if (u.isEmpty()) 0f else u[u.size / 2]))
            }
            // 1 点の雑音で削らない：つながる頂点の平均で決める
            val a = FloatArray(nv); val c = IntArray(nv)
            for (t in m.indices.indices step 3) for (i in 0..2) { val p = m.indices[t + i]; val q = m.indices[t + (i + 1) % 3]; if (s[q] >= 0f) { a[p] += s[q]; c[p]++ }; if (s[p] >= 0f) { a[q] += s[p]; c[q]++ } }
            var cut = 0; var open = 0
            for (v in 0 until nv) { if (id[v] < 0 || ok[v] || s[v] < 0f || c[v] == 0 || (s[v] + a[v]) / (1 + c[v]) <= thr) continue
                for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) { val q = id[v] + dx + nx * (dy + ny * dz); if (f[q] > 0f && !sure(q)) { f[q] = out; cut++ } } }
            // 視線の先が奥の背景だと分かった所（すき間の膜）：測れた面でも、票がはっきり偏っていれば外す
            val keep = if (tv == null) null else java.util.BitSet(f.size).also { k -> for (v in 0 until nv) if (id[v] >= 0 && tv[1][v] >= 2 && tv[1][v] > tv[0][v]) for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) k.set(id[v] + dx + nx * (dy + ny * dz)) }   // 面の色が見えた頂点のまわり（葉・枝）は残す
            if (tv != null) for (v in 0 until nv) { val a1 = tv[0][v].toInt(); val b1 = tv[1][v].toInt(); if (id[v] < 0 || a1 < OPEN_VOTES || a1 < (if (ok[v]) OPEN_SURE else OPEN_RATIO) * b1) continue
                for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) { val q = id[v] + dx + nx * (dy + ny * dz); if (f[q] > 0f && !keep!![q]) { f[q] = out; cut++; open++ } } }
            if (round == 0) first = cut; total += cut; sb.append(" $cut" + if (tv != null) "($open)" else ""); if (cut < max(30, first / 30)) break
        } } finally { pool.shutdownNow() }
        lastLog = sb.toString(); return total
    }

    const val OPEN_VOTES = 3; const val OPEN_RATIO = 1.5f; const val OPEN_SURE = 3f

    /**
     * v0.138.0：画素ごとに「いまの面の色か、奥（床・背景）の色か」を、ほかの写真との合い方で決める。
     * 窓の中は、中央の画素に色の近い画素ほど重く見る（葉の縁とすき間を混ぜない）。面の位置と奥の位置の、どちらで写真どうしの色がそろうかを比べる
     * imgs：物の上の 1 画素をそろえた写真（ScanDepth.crop）、depths：その奥行き（奥の背景を含む）
     */
    class Through(private val imgs: List<ScanImg>, private val depths: List<FloatArray>, private val floorY: Float, center: FloatArray) {
        private val nbs: List<IntArray>
        /** 前の回の見分けと、そのときの面の奥行き [0.5 mm]。面が動いていない画素は使い回す */
        private val labs = arrayOfNulls<ByteArray>(imgs.size); private val at = arrayOfNulls<ShortArray>(imgs.size)
        init { val d = imgs.map { q -> if (q.w <= 1) null else { val v = FloatArray(3) { q.pose.t[it] - center[it] }; val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); floatArrayOf(v[0] / l, v[1] / l, v[2] / l) } }
            nbs = imgs.indices.map { k -> val a = d[k]; if (a == null) IntArray(0) else imgs.indices.filter { it != k && d[it] != null }.map { i -> val b = d[i]!!; i to Math.toDegrees(Math.acos((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).toDouble().coerceIn(-1.0, 1.0))) }.filter { it.second > 8 && it.second < 50 }.sortedBy { abs(it.second - 18) }.take(NB).map { it.first }.toIntArray() } }

        /** 画素 (x, y) を奥行き z（flat なら床）とみたときの、合う写真 BEST 枚の色の差の平均。決められなければ −1 */
        private fun cost(k: Int, x: Int, y: Int, z: Float, flat: Boolean, w: FloatArray, tmp: FloatArray): Float { val a = imgs[k]; val o = a.k.centerOffset; var n = 0
            for (j in nbs[k]) { val b = imgs[j]; var s = 0f; var q = 0; var ok = true
                loop@ for (dy in -WR..WR) for (dx in -WR..WR) { val wt = w[q++]; if (wt < 0.05f) continue; val cx = (x + dx + o - a.k.cx) / a.k.fx; val cy = (y + dy + o - a.k.cy) / a.k.fy
                    val zz = if (!flat) z else { val r = a.pose.r; val g = r[3] * cx + r[4] * cy + r[5]; if (g > -1e-3f) { ok = false; break@loop }; (floorY - a.pose.t[1]) / g }
                    a.pose.toWorld(cx * zz, cy * zz, zz, tmp); val X = tmp[0]; val Y = tmp[1]; val Z = tmp[2]; b.pose.toCam(X, Y, Z, tmp); if (tmp[2] < 0.05f) { ok = false; break@loop }
                    val u = b.k.fx * tmp[0] / tmp[2] + b.k.cx - b.k.centerOffset; val v = b.k.fy * tmp[1] / tmp[2] + b.k.cy - b.k.centerOffset; if (u < 0 || v < 0 || u >= b.w - 1 || v >= b.h - 1) { ok = false; break@loop }
                    val i = v.toInt() * b.w + u.toInt(); val fu = u - u.toInt(); val fv = v - v.toInt(); val c = a.rgb[(y + dy) * a.w + x + dx]; var e = 0f
                    for (sh in 0..16 step 8) { fun p(ii: Int): Float { return ((b.rgb[ii] shr sh) and 255).toFloat() }; e += abs((p(i) * (1 - fu) + p(i + 1) * fu) * (1 - fv) + (p(i + b.w) * (1 - fu) + p(i + b.w + 1) * fu) * fv - ((c shr sh) and 255)) }
                    s += wt * e }
                if (ok) tmp[3 + n++] = s / w[w.size - 1] }
            if (n < BEST) return -1f; java.util.Arrays.sort(tmp, 3, 3 + n); var s = 0f; for (i in 0 until BEST) s += tmp[3 + i]; return s / BEST }

        /** 頂点ごとの票：[0] 奥の背景が見えた写真の数、[1] 面の色が見えた写真の数 */
        fun votes(m: Mesh, pool: java.util.concurrent.ExecutorService): Array<ByteArray> { val nv = m.vertexCount; val out = Array(2) { ByteArray(nv) }; val p = m.positions; val no = m.normals
            imgs.indices.map { k -> pool.submit { val im = imgs[k]; if (im.w <= 1 || nbs[k].size < BEST) return@submit; val zb = ScanCap.zbuffer(m, im) ?: return@submit; val lab = labs[k] ?: ByteArray(im.w * im.h).also { labs[k] = it }; val zq = at[k] ?: ShortArray(im.w * im.h).also { at[k] = it }; val c = FloatArray(3); val got = ByteArray(nv)
                val w = FloatArray((2 * WR + 1) * (2 * WR + 1) + 1); val tmp = FloatArray(3 + NB)
                for (v in 0 until nv) { val vx = im.pose.t[0] - p[v * 3]; val vy = im.pose.t[1] - p[v * 3 + 1]; val vz = im.pose.t[2] - p[v * 3 + 2]; val l = sqrt(vx * vx + vy * vy + vz * vz); if (vx * no[v * 3] + vy * no[v * 3 + 1] + vz * no[v * 3 + 2] < 0.2f * l) continue
                    im.pose.toCam(p[v * 3], p[v * 3 + 1], p[v * 3 + 2], c); if (c[2] < 0.05f) continue; val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val y = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                    if (u < WR || y < WR || u >= im.w - WR || y >= im.h - WR) continue; val i = y * im.w + u; if (abs(zb[i] - c[2]) > 0.012f * c[2]) continue
                    val z2 = min(32000f, zb[i] * 2000f).toInt(); if (lab[i].toInt() == 0 || abs(z2 - zq[i]) > 4) { lab[i] = label(k, u, y, zb[i], w, tmp); zq[i] = z2.toShort() }
                    got[v] = lab[i] }
                synchronized(out) { for (v in 0 until nv) if (got[v] == BACK || got[v] == FACE) { val o = out[got[v] - 1]; if (o[v] < 100) o[v]++ } } } }.forEach { it.get() }
            return out }

        private fun label(k: Int, x: Int, y: Int, zs: Float, w: FloatArray, tmp: FloatArray): Byte { val im = imgs[k]; val c0 = im.rgb[y * im.w + x]; var q = 0; var sum = 0f
            for (dy in -WR..WR) for (dx in -WR..WR) { val c = im.rgb[(y + dy) * im.w + x + dx]; val e = abs(((c shr 16) and 255) - ((c0 shr 16) and 255)) + abs(((c shr 8) and 255) - ((c0 shr 8) and 255)) + abs((c and 255) - (c0 and 255)); w[q] = kotlin.math.exp(-e / TONE); if (w[q] >= 0.05f) sum += w[q]; q++ }
            w[q] = sum; val a = cost(k, x, y, zs, false, w, tmp); if (a < 0) return NONE; var b = Float.MAX_VALUE
            // 奥：床と、近くの画素で分かっている背景の奥行き
            val cx = (x + im.k.centerOffset - im.k.cx) / im.k.fx; val cy = (y + im.k.centerOffset - im.k.cy) / im.k.fy; val g = im.pose.r[3] * cx + im.pose.r[4] * cy + im.pose.r[5]
            if (g < -1e-3f && (floorY - im.pose.t[1]) / g > zs + GAP) cost(k, x, y, 0f, true, w, tmp).let { if (it >= 0) b = min(b, it) }
            val d = depths[k]; var far = 0f; var bd = Int.MAX_VALUE; for (dy in -REACH..REACH step 2) for (dx in -REACH..REACH step 2) { val xx = x + dx; val yy = y + dy; if (xx < 0 || yy < 0 || xx >= im.w || yy >= im.h) continue; val z = d[yy * im.w + xx]; if (z > zs + GAP && dx * dx + dy * dy < bd) { bd = dx * dx + dy * dy; far = z } }
            if (far > 0f) cost(k, x, y, far, false, w, tmp).let { if (it >= 0) b = min(b, it) }
            return if (b == Float.MAX_VALUE) NONE else if (b < WIN * a) BACK else if (a < WIN * b) FACE else NONE }
        private companion object { const val NB = 6; const val BEST = 3; const val WR = 3; const val TONE = 30f; const val GAP = 0.02f; const val REACH = 12; const val WIN = 0.75f; const val BACK: Byte = 1; const val FACE: Byte = 2; const val NONE: Byte = 3 }
    }

    private inline fun near(q: Int, nx: Int, ny: Int, sure: (Int) -> Boolean): Boolean { for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) if (sure(q + dx + nx * (dy + ny * dz))) return true; return false }

    /** まわりの物（看板など）が手前にある画素か。粗い面なので 3 画素の余裕を見る */
    private fun hidden(zb: FloatArray?, im: ScanImg, u: Int, w: Int, z: Float): Boolean { if (zb == null) return false
        for (y in max(0, w - 3)..min(im.h - 1, w + 3)) for (x in max(0, u - 3)..min(im.w - 1, u + 3)) if (zb[y * im.w + x] < 0.985f * z) return true; return false }

    /** 頂点ごとの、見えている写真どうしの色のばらつき（中央値からのずれの中央値、RGB の和）。見える写真が足りなければ −1 */
    private fun spread(m: Mesh, imgs: List<ScanImg>, front: List<FloatArray?>?, pool: java.util.concurrent.ExecutorService, threads: Int): FloatArray {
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
