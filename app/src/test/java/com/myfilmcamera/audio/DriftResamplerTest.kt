package com.myfilmcamera.audio

import com.myfilmcamera.audio.dsp.DriftResampler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class DriftResamplerTest {
    /** 速さを変えても、回の継ぎ目で段ができない・長さが割合どおりになる */
    @Test
    fun continuousAcrossBlocks() {
        for (ratio in listOf(1.0, 1.004, 0.996)) {
            val d = DriftResampler(); val b = 480; val blocks = 200
            val out = ArrayList<Float>()
            for (k in 0 until blocks) {
                val buf = FloatArray(b * 2) { sin(2 * PI * 1000 * (k * b + it / 2) / 48000).toFloat() }
                val n = d.process(buf, b, ratio)
                for (i in 0 until n) { out.add(d.out[2 * i]); assertEquals(d.out[2 * i], d.out[2 * i + 1], 0f) }
            }
            assertEquals(b * blocks / ratio, out.size.toDouble(), 3.0)
            // 1 kHz の隣どうしの差の最大は 2π·1000/48000 = 0.131
            for (i in 10 until out.size) assertTrue("$ratio $i", abs(out[i] - out[i - 1]) < 0.135f)
        }
    }

    /** 200 ppm ずれた時計（実機より大きめ）を 30 分：捨てる・無音を足す所まで行かない */
    @Test
    fun absorbsClockDrift() {
        for (ppm in listOf(200.0, -200.0)) {
            val target = 1200.0; var fill = target; var smooth = target; var lo = fill; var hi = fill
            repeat(30 * 60 * 100) {
                smooth += (fill - smooth) * 0.02
                val r = 1.0 + (smooth - target) / target * DriftResampler.MAX
                fill += 480 / r.coerceIn(1 - DriftResampler.MAX, 1 + DriftResampler.MAX) - 480 * (1 + ppm * 1e-6)
                lo = minOf(lo, fill); hi = maxOf(hi, fill)
            }
            assertTrue("$lo $hi", lo > 240 && hi < 3600)
        }
    }
}
