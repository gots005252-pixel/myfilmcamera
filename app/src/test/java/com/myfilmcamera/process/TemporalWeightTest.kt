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
        // 大きく動くと平均しない
        assertEquals(1f, TemporalWeight.minA(1f, 3200, 3f, 0f), 1e-6f)
        // 同じ動きでも、遅いシャッターの方が平均を残す
        assertTrue(TemporalWeight.minA(1f, 3200, 1.0f, 1f) < TemporalWeight.minA(1f, 3200, 1.0f, 0.01f))
        assertEquals(7f, TemporalWeight.frames(0.25f), 1e-5f)
    }
}
