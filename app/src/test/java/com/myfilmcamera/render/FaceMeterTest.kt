package com.myfilmcamera.render

import com.myfilmcamera.camera.FaceBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceMeterTest {
    /** 顔は上寄り左にある。行は下から上 */
    @Test
    fun readsTheFaceNotTheBackground() {
        val w = 64; val h = 48
        val f = FaceBox(0.25f, 0.25f, 0.2f, 0.3f)
        val evs = FloatArray(w * h) { i ->
            val x = (i % w + 0.5f) / w; val y = 1f - (i / w + 0.5f) / h
            if (kotlin.math.abs(x - f.cx) < f.w / 2 && kotlin.math.abs(y - f.cy) < f.h / 2) -3f else 1f
        }
        assertEquals(-3f, FaceMeter.faceEv(evs, w, h, f), 1e-4f)
        // とても小さい顔でも 1 画素は読む。画面の外は NaN
        assertEquals(-3f, FaceMeter.faceEv(evs, w, h, f.copy(w = 0.005f, h = 0.005f)), 1e-4f)
        assertTrue(FaceMeter.faceEv(evs, w, h, f.copy(cx = -0.5f)).isNaN())
    }

    @Test
    fun darkFaceLowersTheMeterWithinTheLimit() {
        assertEquals(-1f, FaceMeter.blend(-1f, -1f + FaceMeter.TARGET_EV, 0.9f), 1e-5f)   // ちょうどよい顔では変えない
        assertEquals(-1f - 0.9f * FaceMeter.MAX_UP_EV, FaceMeter.blend(-1f, -6f, 0.9f), 1e-5f)
        assertEquals(-1f + 0.5f * FaceMeter.MAX_DOWN_EV, FaceMeter.blend(-1f, 3f, 0.5f), 1e-5f)
    }
}
