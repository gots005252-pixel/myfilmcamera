package com.myfilmcamera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceTrackerTest {
    private fun f(cx: Float, w: Float) = FaceBox(cx, 0.5f, w, w * 1.3f)

    @Test
    fun keepsTheSameFaceAndHoldsThroughGaps() {
        val t = FaceTracker()
        t.update(listOf(f(0.4f, 0.10f), f(0.8f, 0.09f)), 0)
        assertEquals(0.4f, t.main!!.cx, 1e-3f)
        // 隣の顔が少し大きくなっただけでは移らない
        t.update(listOf(f(0.4f, 0.10f), f(0.6f, 0.11f)), 33)
        assertEquals(0.4f, t.main!!.cx, 1e-3f)
        // はっきり大きい顔には移る
        t.update(listOf(f(0.4f, 0.10f), f(0.6f, 0.20f)), 66)
        assertEquals(0.6f, t.main!!.cx, 1e-3f)
        t.update(emptyList(), 300); assertTrue(t.main != null)
        t.update(emptyList(), 66 + FaceTracker.HOLD_MS + 1); assertNull(t.main); assertTrue(t.faces.isEmpty())
    }

    @Test
    fun afRegionIsResentOnlyWhenTheFaceMoves() {
        assertFalse(FaceTracker.moved(f(0.5f, 0.1f), f(0.51f, 0.1f)))
        assertTrue(FaceTracker.moved(f(0.5f, 0.1f), f(0.54f, 0.1f)))
        assertTrue(FaceTracker.moved(null, f(0.5f, 0.1f)))
        assertTrue(FaceTracker.moved(f(0.5f, 0.1f), null))
        assertFalse(FaceTracker.moved(null, null))
    }

    /** focusAt（画面 → センサー）の式で戻したとき、元の点に戻る */
    @Test
    fun sensorToViewIsTheInverseOfTouchFocus() {
        val k = (4f / 3) / (16f / 9)
        for (rel in listOf(0, 90, 180, 270)) {
            val (vx, vy) = FaceTracker.sensorToView(0.3f, 0.4f, rel, k)
            val vyS = 0.5f + (vy - 0.5f) * k
            val (sx, sy) = when (rel) { 90 -> vyS to 1f - vx; 180 -> 1f - vx to 1f - vyS; 270 -> 1f - vyS to vx; else -> vx to vyS }
            assertEquals(0.3f, sx, 1e-5f); assertEquals(0.4f, sy, 1e-5f)
        }
    }
}
