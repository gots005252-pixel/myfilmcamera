package com.myfilmcamera.process

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporalWeightTest {
    @Test
    fun adaptsToNoiseAndIso() {
        // 高感度：いちばん強く平均
        assertEquals(TemporalWeight.MIN_A, TemporalWeight.minA(1f, 3200), 1e-6f)
        // NR なし：平均しない
        assertEquals(1f, TemporalWeight.minA(0f, 3200), 0f)
        // 低感度は 3 コマ程度まで
        assertTrue(TemporalWeight.minA(1f, 200) >= TemporalWeight.LOW_ISO_MIN_A)
        // NR が弱いほど平均を減らす
        assertTrue(TemporalWeight.minA(0.5f, 3200) > TemporalWeight.minA(1f, 3200))
        assertEquals(7f, TemporalWeight.frames(0.25f), 1e-5f)
    }
}

class TemporalCapTest {
    @Test
    fun temporalCapKeepsIsoFloor() {
        val p = NoiseReduction.Profile(floatArrayOf(3f / 255f, 1.5f / 255f), floatArrayOf(2f / 255f), floatArrayOf(1f, 1f, 1f, 1f))
        // 2コマの差がとても小さく出ても、感度から見込む値の 0.8 倍より下には縮めない
        val c = NoiseReduction.capByTemporal(p, 0.5f / 255f, 1250)
        assertEquals(NoiseReduction.TEMPORAL_FLOOR * NoiseReduction.isoCapLsb(1250), c.luma[0] * 255f, 1e-3f)
    }
}
