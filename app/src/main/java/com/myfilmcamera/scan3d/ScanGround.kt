package com.myfilmcamera.scan3d

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.119.0：地面が見えている視線で空間を空ける（Android に依存しない）。
 *
 * 深度の取れない所は「見通せない＝中身」として埋まる（ScanRefine.carve）。手すりと石の間は幅 13 画素ほどで、奥の地面の深度が隣の写真との一致検査で落ち、埋まったままだった。
 * 地面は平面と分かっているので、深さを探さずに確かめられる：
 *  1) 全部の写真を地面へ写し、升ごとの中央値で「地面の見本」を作る（物に隠れた写真は少数なので消える）
 *  2) 写真の画素のまわり 7×7 が、その視線の先の見本と合えば（相関 MIN_NCC 以上）、カメラから地面までは空いている
 *  3) 2 枚以上でそうなった升を空ける。窓が物の縁にかかるので 1 画素内側だけを使う。見つけた円柱（手すりなど）のまわりだけは縁も使い、円柱の写る画素と中は除く
 * 模様のない床では何も起きない
 */
internal object ScanGround {
    const val CELL = 0.004f; const val HALF = 2f; const val MIN_NCC = 0.6; const val R = 3; const val VOTES = 2
    private const val SAMPLES = 30; private const val MIN_SAMPLES = 4; private const val MIN_SLOPE = 0.3f; private const val MIN_VAR = 9.0; private const val CYL_REACH = 0.045

    /** 地面 y = a·x + b·z + c。pts：調整の 3D 点（x, y, z の並び）。近くの点が少なければ水平 */
    fun plane(pts: FloatArray?, center: FloatArray, floorY: Float): DoubleArray {
        val flat = doubleArrayOf(0.0, 0.0, floorY.toDouble()); if (pts == null) return flat
        val id = (0 until pts.size / 3).filter { abs(pts[it * 3 + 1] - floorY) < 0.06f && abs(pts[it * 3] - center[0]) < HALF && abs(pts[it * 3 + 2] - center[2]) < HALF }; if (id.size < 200) return flat
        var p = flat; repeat(20) { val H = DoubleArray(9); val g = DoubleArray(3)
            for (i in id) { val v = doubleArrayOf(pts[i * 3].toDouble(), pts[i * 3 + 2].toDouble(), 1.0); val y = pts[i * 3 + 1].toDouble(); val e = (y - p[0] * v[0] - p[1] * v[1] - p[2]) / 0.006; val w = 1 / (1 + e * e); for (r in 0..2) { g[r] += w * v[r] * y; for (c in 0..2) H[r * 3 + c] += w * v[r] * v[c] } }
            p = ScanBA.solve(H, g, 3) ?: return flat }
        return if (abs(p[0]) < 0.1 && abs(p[1]) < 0.1) p else flat
    }

    /** occ（0 以外＝中身）の升のうち、空いていると分かったものを 0 にする。load：歪みを除いた写真（960 幅前後）。戻り値は空けた数 */
    fun clear(occ: ByteArray, lo: IntArray, n: IntArray, voxel: Float, count: Int, load: (Int) -> ScanRefine.Img?, pl: DoubleArray, center: FloatArray, cyls: List<ScanCylinder.Cyl>, threads: Int, log: StringBuilder): Int {
        val pool = Executors.newFixedThreadPool(max(1, threads)); fun <T> par(l: List<Int>, f: (Int) -> T) = l.map { i -> pool.submit(Callable { f(i) }) }.map { it.get() }
        try {
            val g = (2 * HALF / CELL).toInt(); val x0 = center[0] - HALF; val z0 = center[2] - HALF
            // 1) 見本
            val pick = (0 until min(count, SAMPLES)).map { it * count / min(count, SAMPLES) }
            val lay = par(pick) { i -> val o = ByteArray(g * g); load(i)?.let { im -> val c = FloatArray(3); val t = im.pose.t
                for (v in 0 until g) for (u in 0 until g) { val x = x0 + (u + 0.5f) * CELL; val z = z0 + (v + 0.5f) * CELL; val y = (pl[0] * x + pl[1] * z + pl[2]).toFloat(); val dx = t[0] - x; val dy = t[1] - y; val dz = t[2] - z; if (dy < MIN_SLOPE * sqrt(dx * dx + dy * dy + dz * dz)) continue
                    im.pose.toCam(x, y, z, c); if (c[2] < 0.1f) continue; val a = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; val b = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset; if (a < 1 || b < 1 || a > im.w - 2 || b > im.h - 2) continue
                    o[v * g + u] = bi(im.gray, im.w, a, b).toInt().coerceIn(1, 255).toByte() } }; o }
            val ref = FloatArray(g * g); val h = IntArray(lay.size); for (q in ref.indices) { var m = 0; for (l in lay) { val v = l[q].toInt() and 255; if (v > 0) h[m++] = v }; if (m >= MIN_SAMPLES) { java.util.Arrays.sort(h, 0, m); ref[q] = h[m / 2].toFloat() } }
            // 2)・3) 写真ごとに地面の画素を決め、升に票を入れる
            val nx = n[0]; val ny = n[1]; val ids = IntArray(occ.count { it.toInt() != 0 }); var m = 0; for (q in occ.indices) if (occ[q].toInt() != 0) ids[m++] = q
            // 升と円柱：1＝まわり、2＝中
            val zone = ByteArray(ids.size); if (cyls.isNotEmpty()) for (q in ids.indices) { val p = at(ids[q], nx, ny, lo, voxel); for (cy in cyls) { val w = DoubleArray(3) { p[it] - cy.o[it] }; val t = (0..2).sumOf { w[it] * cy.d[it] }; if (t < cy.lo || t > cy.hi) continue; val r = sqrt(max(0.0, w.sumOf { it * it } - t * t)); if (r < cy.r + 0.3 * voxel) zone[q] = 2 else if (r < cy.r + CYL_REACH && zone[q].toInt() == 0) zone[q] = 1 } }
            val votes = ByteArray(ids.size); var seen = 0L
            par((0 until count).toList()) { i -> val im = load(i); if (im != null) { val mk = mask(im, ref, g, x0, z0, pl, cyls); val c = FloatArray(3); val hit = IntArrayList()
                for (q in ids.indices) { val id = ids[q]; if (zone[q].toInt() == 2) continue; im.pose.toCam((id % nx + lo[0]) * voxel, (id / nx % ny + lo[1]) * voxel, (id / (nx * ny) + lo[2]) * voxel, c); if (c[2] < 0.05f) continue
                    val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val v = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset); if (u < 0 || v < 0 || u >= im.w || v >= im.h) continue
                    if (mk[v * im.w + u] >= if (zone[q].toInt() == 1) 1 else 2) hit.add(q) }
                synchronized(votes) { seen += mk.count { it > 0 }; for (k in 0 until hit.size) if (votes[hit[k]] < 100) votes[hit[k]]++ } } }
            var cut = 0; var near = 0; for (q in ids.indices) if (votes[q] >= VOTES) { occ[ids[q]] = 0; cut++; if (zone[q].toInt() == 1) near++ }
            log.append("地面の見える視線：見本 %.2f 地面の画素 %.0f/枚 空けた升 %d（円柱のまわり %d）/ %d\n".format(ref.count { it > 0 }.toFloat() / ref.size, seen.toDouble() / max(1, count), cut, near, ids.size)); return cut
        } finally { pool.shutdownNow() }
    }

    /** 画素ごとに 0＝不明、1＝地面、2＝地面でまわり 8 画素も地面 */
    private fun mask(im: ScanRefine.Img, ref: FloatArray, g: Int, x0: Float, z0: Float, pl: DoubleArray, cyls: List<ScanCylinder.Cyl>): ByteArray {
        val w = im.w; val h = im.h; val N = w * h; val s = FloatArray(N); val ok = FloatArray(N); val r = im.pose.r; val t = im.pose.t; val hh = t[1] - pl[0] * t[0] - pl[1] * t[2] - pl[2]
        for (y in 0 until h) for (x in 0 until w) { val a = (x + im.k.centerOffset - im.k.cx) / im.k.fx; val b = (y + im.k.centerOffset - im.k.cy) / im.k.fy; val dx = r[0] * a + r[1] * b + r[2]; val dy = r[3] * a + r[4] * b + r[5]; val dz = r[6] * a + r[7] * b + r[8]
            val den = dy - pl[0] * dx - pl[1] * dz; if (den > -1e-3) continue; val k = (-hh / den).toFloat(); if (k < 0) continue
            val u = (t[0] + k * dx - x0) / CELL - 0.5f; val v = (t[2] + k * dz - z0) / CELL - 0.5f; if (u < 0 || v < 0 || u >= g - 1 || v >= g - 1) continue; val q = v.toInt() * g + u.toInt(); if (ref[q] == 0f || ref[q + 1] == 0f || ref[q + g] == 0f || ref[q + g + 1] == 0f) continue
            s[y * w + x] = bi(ref, g, u, v); ok[y * w + x] = 1f }
        val W1 = w + 1; val sz = W1 * (h + 1); fun sum(f: (Int) -> Float) = DoubleArray(sz).also { ScanRefine.integral(FloatArray(N) { f(it) }, w, h, it) }
        val A = ((2 * R + 1) * (2 * R + 1)).toDouble(); val i1 = sum { im.gray[it] }; val i2 = sum { im.gray[it] * im.gray[it] }; val s1 = sum { s[it] }; val s2 = sum { s[it] * s[it] }; val c1 = sum { s[it] * im.gray[it] }; val o1 = sum { ok[it] }; val g0 = ByteArray(N)
        for (y in R until h - R) for (x in R until w - R) { if (ScanRefine.box(o1, W1, x, y, R) < A - 0.5) continue; val a = ScanRefine.box(i1, W1, x, y, R); val b = ScanRefine.box(s1, W1, x, y, R); val va = ScanRefine.box(i2, W1, x, y, R) - a * a / A; val vb = ScanRefine.box(s2, W1, x, y, R) - b * b / A; if (va < MIN_VAR * A || vb < MIN_VAR * A) continue
            if ((ScanRefine.box(c1, W1, x, y, R) - a * b / A) / sqrt(va * vb) >= MIN_NCC) g0[y * w + x] = 1 }
        // 円柱の写る所は地面ではない（縁 1 画素も）
        val q = FloatArray(3); for (cy in cyls) { val o = DoubleArray(3) { t[it] - cy.o[it] }; val nn = ScanSurf.unit(ScanSurf.crossD(cy.d, o)); val p = FloatArray(8); var front = true
            for ((k, e) in arrayOf(cy.lo to -1, cy.hi to -1, cy.hi to 1, cy.lo to 1).withIndex()) { val m = cy.at(e.first); im.pose.toCam((m[0] + e.second * cy.r * nn[0]).toFloat(), (m[1] + e.second * cy.r * nn[1]).toFloat(), (m[2] + e.second * cy.r * nn[2]).toFloat(), q); if (q[2] < 0.1f) { front = false; break }; p[k * 2] = im.k.fx * q[0] / q[2] + im.k.cx - im.k.centerOffset; p[k * 2 + 1] = im.k.fy * q[1] / q[2] + im.k.cy - im.k.centerOffset }
            if (!front) continue; val f = ScanEdgeHull.fillPoly(p, w, h); for (y in 1 until h - 1) for (x in 1 until w - 1) if (f[y * w + x].toInt() != 0) for (dy in -1..1) for (dx in -1..1) g0[(y + dy) * w + x + dx] = 0 }
        val out = g0.copyOf(); for (y in 1 until h - 1) for (x in 1 until w - 1) { val i = y * w + x; if (g0[i].toInt() == 1 && g0[i - 1] + g0[i + 1] + g0[i - w] + g0[i + w] + g0[i - w - 1] + g0[i - w + 1] + g0[i + w - 1] + g0[i + w + 1] == 8) out[i] = 2 }
        return out
    }
    private fun at(id: Int, nx: Int, ny: Int, lo: IntArray, v: Float) = doubleArrayOf((id % nx + lo[0]) * v.toDouble(), (id / nx % ny + lo[1]) * v.toDouble(), (id / (nx * ny) + lo[2]) * v.toDouble())
    private fun bi(a: FloatArray, w: Int, x: Float, y: Float): Float { val i = x.toInt(); val j = y.toInt(); val u = x - i; val v = y - j; val q = j * w + i; return (a[q] * (1 - u) + a[q + 1] * u) * (1 - v) + (a[q + w] * (1 - u) + a[q + w + 1] * u) * v }
}
