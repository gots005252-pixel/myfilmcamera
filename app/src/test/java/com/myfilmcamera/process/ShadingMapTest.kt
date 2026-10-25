package com.myfilmcamera.process

import org.junit.Assert.assertEquals
import org.junit.Test

class ShadingMapTest {
    // 3×3 の格子：中央 1、四隅 4（R だけ）
    private val g = FloatArray(27) { i -> val p = i / 3; val k = i % 3; if (k == 0 && p != 4) 4f else 1f }

    @Test fun cornersAndCenter() {
        val m = ShadingMap(3, 3, g, 1f)
        val o = FloatArray(3)
        m.at(0.5f, 0.5f, 0.75f, o); assertEquals(1f, o[0], 1e-5f)
        m.at(0f, 0f, 0.75f, o); assertEquals(4f, o[0], 1e-5f)
        assertEquals(1f, o[1], 1e-5f)
    }

    @Test fun zoomCropMovesTowardCenter() {
        val m = ShadingMap(3, 3, g, 2f)
        val o = FloatArray(3)
        // 2倍の切り出しでは映像の隅は全面の 1/4 の位置 → 周りの3点が 4、中央が 1 の真ん中で 3.25
        m.at(0f, 0f, 0.75f, o); assertEquals(3.25f, o[0], 1e-5f)
    }
}
