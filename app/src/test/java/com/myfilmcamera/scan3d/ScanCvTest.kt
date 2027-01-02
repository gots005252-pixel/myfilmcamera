package com.myfilmcamera.scan3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanCvTest {
    /** OpenCV が試験でも動くこと（動かないと、仕上げの試験が何も確かめずに通ってしまう） */
    @Test fun openCvRuns() {
        assertTrue(ScanCv.ready)
        val m = ScanCv.mat(FloatArray(64 * 48) { (it % 64).toFloat() }, 64, 48); val o = org.opencv.core.Mat()
        org.opencv.imgproc.Imgproc.GaussianBlur(m, o, org.opencv.core.Size(5.0, 5.0), 1.0)
        assertEquals(30f, ScanCv.floats(o)[20 * 64 + 30], 1e-3f); m.release(); o.release()
    }
}
