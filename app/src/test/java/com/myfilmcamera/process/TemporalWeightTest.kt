package com.myfilmcamera.process

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporalWeightTest {
    @Test
    fun adaptsToNoiseIsoMotionShutter() {
        // 高感度・静止：いちばん強く平均
        assertEquals(TemporalWeight.MIN_A, TemporalWeight.minA(1f, 3200, 0f, 1f), 1e-6f)
        // NR なし：平均しない
        assertEquals(1f, TemporalWeight.minA(0f, 3200, 0f, 1f), 0f)
        // 低感度は 3 コマ程度まで
        assertTrue(TemporalWeight.minA(1f, 200, 0f, 1f) >= TemporalWeight.LOW_ISO_MIN_A)
        // 低〜中感度で大きく動くと平均しない
        assertEquals(1f, TemporalWeight.minA(1f, 640, 3f, 0f), 1e-6f)
        // 高感度では揺れていても平均を残す
        assertTrue(TemporalWeight.minA(1f, 3200, 3f, 0f) < 0.7f)
        // 同じ動きでも、遅いシャッターの方が平均を残す
        assertTrue(TemporalWeight.minA(1f, 3200, 1.0f, 1f) < TemporalWeight.minA(1f, 3200, 1.0f, 0.01f))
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
