package com.myfilmcamera.process

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tan

class EdgeMtfTest {
    /** 傾けた境目をガウスでぼかした絵（点で標本化）。MTF は exp(−2π²σ²f²) */
    private fun edge(w: Int, h: Int, sigma: Double, deg: Double, dark: Float = 30f, bright: Float = 220f): FloatArray {
        val t = tan(Math.toRadians(deg))
        val c = 1 / sqrt(1 + t * t)
        return FloatArray(w * h) { i ->
            val x = i % w + 0.5; val y = i / w + 0.5
            val d = (x - (w / 2.0 + t * (y - h / 2.0))) * c
            val p = 0.5 * (1 + erf(d / (sigma * sqrt(2.0))))
            (dark + (bright - dark) * p).toFloat()
        }
    }

    private fun erf(x: Double): Double {
        // Abramowitz–Stegun 7.1.26
        val s = if (x < 0) -1 else 1
        val a = kotlin.math.abs(x)
        val t = 1 / (1 + 0.3275911 * a)
        val y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-a * a)
        return s * y
    }

    @Test
    fun measuresGaussianMtf() {
        for (sigma in listOf(0.6, 1.0)) for (deg in listOf(5.0, -7.0)) {
            val r = EdgeMtf.analyze(edge(96, 96, sigma, deg), 96, 96)
            assertTrue("$sigma $deg ${(r as? EdgeMtf.Failure)?.reason}", r is EdgeMtf.Result)
            r as EdgeMtf.Result
            for (f in listOf(0.1f, 0.2f, 0.3f)) {
                val want = exp(-2 * PI * PI * sigma * sigma * f * f).toFloat()
                assertEquals("σ$sigma $deg° f$f", want, r.at(f), 0.06f)
            }
            assertEquals(deg.toFloat(), r.angleDeg, 0.5f)
        }
    }

    @Test
    fun horizontalEdgeAndRejections() {
        // 横の境目（縦横を入れ替えた絵）
        val w = 96; val h = 96
        val v = edge(w, h, 0.8, 6.0)
        val t = FloatArray(w * h) { i -> v[(i % w) * w + i / w] }
        assertTrue(EdgeMtf.analyze(t, w, h) is EdgeMtf.Result)
        // 傾いていない境目・平らな絵は測らない
        assertTrue(EdgeMtf.analyze(edge(w, h, 0.8, 0.0), w, h) is EdgeMtf.Failure)
        assertTrue(EdgeMtf.analyze(FloatArray(w * h) { 100f }, w, h) is EdgeMtf.Failure)
    }

    @Test
    fun blurrierNeedsMoreGainWithinLimits() {
        val soft = EdgeMtf.analyze(edge(96, 96, 1.0, 5.0), 96, 96) as EdgeMtf.Result
        val crisp = EdgeMtf.analyze(edge(96, 96, 0.45, 5.0), 96, 96) as EdgeMtf.Result
        val gs = EdgeMtf.fitGain(soft); val gc = EdgeMtf.fitGain(crisp)
        assertTrue("soft $gs crisp $gc", gs > gc)
        assertTrue(gs <= EdgeMtf.MAX_GAIN && gc >= 0f)
        // 決めた強さで、縁取りは上限内
        val s = EdgeMtf.sharpen1d(soft.esf, gs)
        assertTrue(s.max() - 1f <= EdgeMtf.MAX_OVERSHOOT + 0.02f)
        // 応答は 0 で 1（明るさを変えない）
        assertEquals(1f, EdgeMtf.response(0f, 2f), 1e-5f)
    }
}
