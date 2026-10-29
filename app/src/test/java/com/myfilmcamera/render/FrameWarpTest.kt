package com.myfilmcamera.render

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameWarpTest {
    @Test
    fun breathingScalesAboutCenter() {
        val p = FloatArray(2)
        FrameWarp.apply(FrameWarp.scale(1f), 0.3f, 0.6f, p)
        assertEquals(0.3f, p[0], 1e-6f); assertEquals(0.6f, p[1], 1e-6f)
        // 前のコマの像が 1% 大きい → 中央はそのまま、端は外へ 1%
        val hs = FrameWarp.scale(1.01f)
        FrameWarp.apply(hs, 0.5f, 0.5f, p); assertEquals(0.5f, p[0], 1e-6f)
        FrameWarp.apply(hs, 1.0f, 0.5f, p); assertEquals(1.005f, p[0], 1e-5f)
    }
}
