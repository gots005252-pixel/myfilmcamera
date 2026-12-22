package com.myfilmcamera.scan3d

import kotlin.math.*

/** 撮影中の裏の計算の所要（積み上げ・面の取り出し・曲面の当てはめ）と、取り出した面の指紋（書き直しで結果が変わらないことの確かめ） */
fun main() {
    val rnd = java.util.Random(1); val size = 0.4f
    val t = Tsdf(ScanParams.OBJECT, floatArrayOf(0f, size / 2, 0f), size)
    val W = 160; val H = 90; val K = Intrinsics(117f, 117f, 80f, 45f, W, H); val sf = ScanSurf()
    fun ms(t0: Long) = (System.nanoTime() - t0) / 1e6
    for (f in 0 until 120) {
        val az = f * 2 * PI / 60; val el = Math.toRadians(if (f < 60) 15.0 else 45.0); val r = 0.45
        val pose = Pose.lookAt(floatArrayOf((r * cos(el) * sin(az)).toFloat(), (0.08 + r * sin(el)).toFloat(), (r * cos(el) * cos(az)).toFloat()), floatArrayOf(0f, 0.08f, 0f))
        val dep = FloatArray(W * H); val w = FloatArray(3)
        for (v in 0 until H) for (u in 0 until W) {
            val x = (u + 0.5 - 80) / 117; val y = (v + 0.5 - 45) / 117; val l = sqrt(1 + x * x + y * y); var z = 0.1
            for (k in 0 until 90) {
                pose.toWorld((x * z).toFloat(), (y * z).toFloat(), z.toFloat(), w)
                val bx = abs(w[0]) - 0.068; val by = abs(w[1] - 0.095) - 0.095; val bz = abs(w[2]) - 0.057
                val d = min(w[1].toDouble(), sqrt(max(bx, 0.0).pow(2) + max(by, 0.0).pow(2) + max(bz, 0.0).pow(2)) + min(0.0, max(bx, max(by, bz))))
                if (d < 0.0004) { dep[v * W + u] = (z + rnd.nextGaussian() * 0.004).toFloat(); break }
                z += d / l; if (z > 1.5) break
            }
        }
        val a = System.nanoTime(); t.integrate(dep, null, K, pose); val ti = ms(a)
        if (f % 12 == 11) {
            val b = System.nanoTime(); val m = SurfaceNets.extract(t, false, 1.5f); val te = ms(b)
            val c = System.nanoTime(); sf.update(m, 0f, t.voxel); val ts = ms(c)
            println("f$f 積み上げ %.0f 取り出し %.0f 曲面 %.0f ms 頂点 ${m.vertexCount} ボクセル ${t.voxelCount} 指紋 %08x %08x".format(ti, te, ts, m.positions.contentHashCode() * 31 + m.normals.contentHashCode(), m.indices.contentHashCode()))
        }
    }
}
