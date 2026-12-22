package com.myfilmcamera.scan3d
import kotlin.math.*
/** 模擬：六角の鉛筆（稜の間隔 約 4 mm の平行線）が、本数どおりに正しい位置へ積み上がるか */
fun main() {
    val K = Intrinsics(1400f,1400f,960f,540f,1920,1080,0f); val bot = floatArrayOf(0f,0f,0f); val size = 0.3f
    for (R in listOf(0.004, 0.008)) for (seed in 1..3) {
        val rnd = java.util.Random(seed.toLong()); val m = ScanLiveMap(); var ns = 0L; val o = FloatArray(3)
        // 六角柱（軸は x）の手前側の稜 4 本。中心は高さ 5 cm
        val edges = listOf(90, 30, -30).map { Math.toRadians(it.toDouble()) }.map { doubleArrayOf(0.05 + R*sin(it), R*cos(it)) }
        for (f in 0 until 80) {
            val az = -0.6 + 1.2*f/80; val el = 0.4 + 0.4*sin(f/9.0); val d = 0.3
            val eye = floatArrayOf((d*cos(el)*sin(az)).toFloat(), (0.05+d*sin(el)).toFloat(), (d*cos(el)*cos(az)).toFloat())
            val tru = Pose.lookAt(eye, floatArrayOf(0f,0.05f,0f))
            val est = Pose(tru.r, FloatArray(3) { (tru.t[it] + rnd.nextGaussian()*0.0003).toFloat() })
            val bias = rnd.nextGaussian()*0.025; val dep = FloatArray(160*90) { (d+bias+rnd.nextGaussian()*0.004).toFloat() }
            val L = ArrayList<Float>()
            for (e in edges.shuffled(kotlin.random.Random(f))) {
                if (rnd.nextDouble() < 0.3) continue
                val s = listOf(-0.085 + 0.04*rnd.nextDouble(), 0.085 - 0.04*rnd.nextDouble())
                for (x in s) { tru.toCam(x.toFloat(), e[0].toFloat(), e[1].toFloat(), o); L += (o[0]/o[2]*1400 + 960 + rnd.nextGaussian().toFloat()*0.8f); L += (o[1]/o[2]*1400 + 540 + rnd.nextGaussian().toFloat()*0.8f) }
            }
            ns += 150_000_000L
            val v = ScanLiveMap.View(est, K, dep, 160, 90, floatArrayOf(0f,0f,1f,0f,0f,1f))
            m.add(ScanLiveMap.Result(ns, L.toFloatArray(), FloatArray(0), IntArray(0), 0), v, bot, size)
        }
        val segs = m.segments(bot, size)
        val err = segs.map { s -> edges.minOf { e -> max(hypot(s[1]-e[0], s[2]-e[1]), hypot(s[4]-e[0], s[5]-e[1])) } * 1000 }
        val got = edges.count { e -> segs.any { s -> max(hypot(s[1]-e[0], s[2]-e[1]), hypot(s[4]-e[0], s[5]-e[1])) < 0.0015 } }
        val v = ScanLiveMap.View(Pose.lookAt(floatArrayOf(0f,0.15f,0.28f), floatArrayOf(0f,0.05f,0f)), K, FloatArray(0), 160, 90, floatArrayOf(0f,0f,1f,0f,0f,1f))
        println("R=%.0fmm seed=%d: 稜 %d/3 本, 確定 %d, ずれた線(>1.5mm) %d, 表示 %d".format(R*1000, seed, got, segs.size, err.count { it > 1.5 }, m.shown(v, bot, size).lines.size/6))
    }
}
