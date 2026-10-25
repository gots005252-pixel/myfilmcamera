package com.myfilmcamera.tone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class ToneCurveTest {

    @Test
    fun midGreyMapsTo046_forAllPresets() {
        for (p in ToneParams.PRESETS.flatMap { listOf(it, it.nega(), it.mono(), it.nega().mono()) }) {
            val c = ToneCurve(p)
            assertEquals(p.name, ToneCurve.MID_GREY_OUT, c.outputEncoded(0.18f), 1e-4f)
        }
    }

    @Test
    fun curveIsMonotonic_forAllPresets() {
        for (p in ToneParams.PRESETS.flatMap { listOf(it, it.nega(), it.mono(), it.nega().mono()) }) {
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

    /** 指標：モノクロは中間を締め、ネガは端を詰める（README の「ネガ・モノクロの指標」） */
    @Test
    fun negaAndMonoFollowTheTargets() {
        for (p in ToneParams.PRESETS) {
            val base = ToneCurve(p)
            val mono = ToneCurve(p.mono())
            val nega = ToneCurve(p.nega())
            assertTrue(p.name, mono.slopeMid > base.slopeMid)
            assertTrue(p.name, nega.params.outBlack > 0f && nega.params.outWhite < 1f)
            assertTrue(p.name, nega.params.clip >= ToneParams.CLIP_NEGA)
            assertEquals(0f, p.mono().saturation, 0f)
        }
    }

    @Test
    fun outsideWindowIsClippedToOutputBlackAndWhite() {
        val p = ToneParams.STANDARD.nega()
        val c = ToneCurve(p)
        assertEquals(p.outBlack, c.outputEncoded(0.18f * 2f.pow(-p.shadowEv - 1f)), 1e-5f)
        assertEquals(p.outWhite, c.outputEncoded(0.18f * 2f.pow(p.highlightEv + 1f)), 1e-5f)
    }
}

class SceneWindowTest {

    @Test
    fun colourStylesKeepPresetWindow_negaAndMonoAdapt() {
        for (p in ToneParams.PRESETS) {
            assertEquals(p.highlightEv to p.shadowEv, SceneWindow.window(p, -2f, 1f))
            val n = p.nega()
            // ネガ：白点は動かさず、黒側だけ狭める
            assertEquals(n.highlightEv, SceneWindow.window(n, -2f, 1f).first, 0f)
            if (n.shadowEv > SceneWindow.MIN_SHADOW_EV) assertTrue(SceneWindow.window(n, -2f, 1f).second < n.shadowEv)
            val m = p.mono()
            if (m.shadowEv > SceneWindow.MIN_SHADOW_EV) assertTrue(SceneWindow.window(m, -2f, 1f).second < m.shadowEv)
        }
    }

    @Test
    fun windowNeverWiderThanPreset_andCurveStaysValid() {
        for (p in ToneParams.PRESETS) {
            for ((lo, hi) in listOf(-12f to 8f, -1f to 0.2f, -4f to 2f, -20f to -5f)) {
                val (h, s) = SceneWindow.window(p, lo, hi)
                assertTrue(h <= p.highlightEv + 1e-6f && s <= p.shadowEv + 1e-6f)
                assertTrue(h >= minOf(SceneWindow.MIN_HIGHLIGHT_EV, p.highlightEv) - 1e-6f && s >= minOf(SceneWindow.MIN_SHADOW_EV, p.shadowEv) - 1e-6f)
                val c = ToneCurve(SceneWindow.apply(p, h, s))
                assertEquals(ToneCurve.MID_GREY_OUT, c.outputEncoded(0.18f), 1e-4f)
                var prev = -1f
                var ev = -9f
                while (ev <= 6f) {
                    val out = c.outputEncoded(0.18f * 2f.pow(ev))
                    assertTrue("${p.name} lo=$lo hi=$hi ev=$ev", out >= prev - 1e-6f)
                    prev = out
                    ev += 0.01f
                }
            }
        }
    }

    /** ネガは黒側の窓を狭めても、中間のコントラスト（出力/EV）が変わらず、元のスタイルより常に軟らかい */
    @Test
    fun negaMidContrastStaysSoftForAnyWindow() {
        fun midSlopePerEv(p: ToneParams): Float {
            val c = ToneCurve(p)
            return (c.outputEncoded(0.18f * 2f.pow(0.02f)) - c.outputEncoded(0.18f * 2f.pow(-0.02f))) / 0.04f
        }
        for (p in ToneParams.PRESETS) {
            val base = midSlopePerEv(p)
            val n = p.nega()
            val full = midSlopePerEv(n)
            assertTrue(p.name, full < base * 0.85f && full > base * 0.7f)
            for (lo in listOf(-7f, -6f, -5f, -3f)) {
                val (h, s) = SceneWindow.window(n, lo, Float.NaN)
                val w = midSlopePerEv(SceneWindow.apply(n, h, s))
                assertEquals("${p.name} lo=$lo", full, w, full * 0.03f)
            }
        }
    }

    @Test
    fun percentilesClipTheGivenFraction() {
        val evs = FloatArray(1000) { it / 100f - 5f }   // -5.00 〜 +4.99
        val (lo, hi) = SceneWindow.percentiles(evs, 0.05f)
        assertEquals(-4.5f, lo, 0.02f)
        assertEquals(4.49f, hi, 0.02f)
    }
}
