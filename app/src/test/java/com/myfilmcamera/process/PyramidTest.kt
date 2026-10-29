package com.myfilmcamera.process

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class PyramidTest {
    @Test fun downHalvesSize() {
        val p = NoiseReduction.Plane(101, 60)
        val d = NoiseReduction.down(p, 4)
        assertEquals(51, d.w)
        assertEquals(30, d.h)
    }

    @Test fun downKeepsConstant() {
        val p = NoiseReduction.Plane(64, 48, FloatArray(64 * 48) { 0.37f })
        val d = NoiseReduction.down(p, 4)
        for (v in d.v) assertEquals(0.37f, v, 1e-5f)
    }

    @Test fun pyramidSizes() {
        val p = NoiseReduction.Plane(1440, 1080)
        val lv = NoiseReduction.pyramid(p, 6)
        assertEquals(1440, lv[NoiseReduction.FULL_LEVELS].w)
        assertEquals(720, lv[NoiseReduction.FULL_LEVELS + 1].w)
        assertEquals(1440 shr (6 - NoiseReduction.FULL_LEVELS), lv[6].w)
    }

    @Test fun zeroThresholdReconstructsInput() {
        // しきい値 0・粒状感なし → 帯域を全部足し戻すので元に戻る（縮めた段も双線形で同じ値を引いて足すので打ち消し合う）
        val w = 700
        val h = 530
        val rnd = Random(3)
        val src = ByteArray(w * h) { (rnd.nextInt(60) + 100 + (it % w) / 10).toByte() }
        val out = ByteArray(w * h)
        NoiseReduction.denoisePlane(w, h, { x, y -> (src[y * w + x].toInt() and 0xFF).toFloat() }, out,
            FloatArray(6), FloatArray(6) { 1f }, 0f, FloatArray(NoiseReduction.BINS) { 1f }, null, 255f, 2)
        var maxErr = 0
        for (i in src.indices) maxErr = maxOf(maxErr, abs((out[i].toInt() and 0xFF) - (src[i].toInt() and 0xFF)))
        assertTrue("max err $maxErr", maxErr <= 1)
    }
}

class DespeckleTest {
    @Test fun removesIsolatedDotKeepsLine() {
        val w = 20
        val h = 20
        val src = ByteArray(w * h) { 100 }
        src[5 * w + 5] = 20                        // 孤立した黒い点
        for (x in 0 until w) src[12 * w + x] = 30  // 横線
        val out = NoiseReduction.despeckle(src, w, h, w, 1, 10f)
        assertEquals(100, out[5 * w + 5].toInt() and 0xFF)
        for (x in 0 until w) assertEquals(30, out[12 * w + x].toInt() and 0xFF)
        assertEquals(100, out[0].toInt() and 0xFF)
    }

    /** ズームで引き伸ばされた点（5×5 画素の黒いかたまり）は、センサーの画素の間隔（step = 2）で見ると消せる */
    @Test fun stretchedDotNeedsSensorStep() {
        val w = 24; val h = 24
        val src = ByteArray(w * h) { 100 }
        for (y in 9..13) for (x in 9..13) src[y * w + x] = 20
        val near = NoiseReduction.despeckle(src, w, h, w, 1, 10f, step = 1)
        val far = NoiseReduction.despeckle(src, w, h, w, 1, 10f, step = 2)
        assertEquals(20, near[11 * w + 11].toInt() and 0xFF)   // 2 画素先もまだかたまりの中なので孤立して見えない
        assertEquals(100, far[11 * w + 11].toInt() and 0xFF)
    }

    @Test
    fun brightPointsAreKept() {
        val w = 16; val h = 16
        val src = ByteArray(w * h) { 100 }
        src[4 * w + 4] = 118.toByte()   // ノイズ程度の明るい点 → 消す
        src[10 * w + 10] = 200.toByte() // 強い光の点 → 残す
        val out = NoiseReduction.despeckle(src, w, h, w, 1, 10f, luma = true)
        assertEquals(100, out[4 * w + 4].toInt() and 0xFF)
        assertEquals(200, out[10 * w + 10].toInt() and 0xFF)
    }
}
