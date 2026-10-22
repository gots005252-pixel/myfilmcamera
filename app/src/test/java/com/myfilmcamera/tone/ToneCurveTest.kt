package com.myfilmcamera.tone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class ToneCurveTest {

    @Test
    fun midGreyMapsTo046_forAllPresets() {
        for (p in ToneParams.PRESETS) {
            val c = ToneCurve(p)
            assertEquals(p.name, ToneCurve.MID_GREY_OUT, c.outputEncoded(0.18f), 1e-4f)
        }
    }

    @Test
    fun curveIsMonotonic_forAllPresets() {
        for (p in ToneParams.PRESETS) {
            val c = ToneCurve(p)
            var prev = -1f
            var ev = -9f
            while (ev <= 6f) {
                val y = 0.18f * 2f.pow(ev)
                val out = c.outputEncoded(y)
                assertTrue("${p.name} ev=$ev", out >= prev - 1e-6f)
                prev = out
                ev += 0.01f
            }
        }
    }

    @Test
    fun outsideWindowIsClippedToOutputBlackAndWhite() {
        val p = ToneParams.STANDARD_NEGA
        val c = ToneCurve(p)
        assertEquals(p.outBlack, c.outputEncoded(0.18f * 2f.pow(-p.shadowEv - 1f)), 1e-5f)
        assertEquals(p.outWhite, c.outputEncoded(0.18f * 2f.pow(p.highlightEv + 1f)), 1e-5f)
    }
}
