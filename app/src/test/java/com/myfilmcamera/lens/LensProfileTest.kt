package com.myfilmcamera.lens

import com.myfilmcamera.process.YuvToneProcessor.YuvFrame
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LensProfileTest {
    private fun prof(k1: Double = 0.0, k2: Double = 0.0, p1: Double = 0.0) = LensProfile(
        device = "Pixel 9a", cam = "2", zoom = 0.6f, ispOff = true, aspect = 0.75,
        fx = 0.6, fy = 0.6, cx = 0.5, cy = 0.375, k1 = k1, k2 = k2, k3 = 0.0, p1 = p1, p2 = 0.0, rms = 0.31,
    )

    @Test fun roundTrip() {
        val p = prof(-0.08, 0.02, 0.001)
        val q = LensProfile.parse(p.encode())
        assertNotNull(q)
        assertEquals(p.device, q!!.device)
        assertEquals(p.cam, q.cam)
        assertEquals(p.k1, q.k1, 1e-9)
        assertEquals(p.p1, q.p1, 1e-9)
        assertEquals(p.zoom, q.zoom, 1e-4f)
        assertTrue(q.ispOff)
    }

    @Test fun rejectsGarbage() {
        assertNull(LensProfile.parse("https://example.com"))
        assertNull(LensProfile.parse("MFCLENS1;dev=x;cam=1"))
        assertNull(LensProfile.parse("MFCLENS1;dev=x;cam=1;z=1;fx=-1;fy=0.6;cx=0.5;cy=0.37"))
    }

    @Test fun noDistortionIsIdentity() {
        val m = LensMapping.of(prof(), 1.0, 0.75)!!
        assertEquals(1.0, m.fill, 1e-3)
        val o = DoubleArray(2)
        for ((x, y) in listOf(0.0 to 0.0, 0.3 to 0.7, 1.0 to 1.0, 0.5 to 0.5)) {
            m.source(x, y, o)
            assertEquals(x, o[0], 1e-3)
            assertEquals(y, o[1], 1e-3)
        }
    }

    @Test fun zoomedCenterStaysPut() {
        val m = LensMapping.of(prof(), 2.0, 0.5625)!!
        val o = DoubleArray(2)
        m.source(0.5, 0.5, o)
        assertEquals(0.5, o[0], 1e-6)
        assertEquals(0.5, o[1], 1e-6)
        m.source(1.0, 0.5, o)
        assertEquals(1.0, o[0], 1e-3)
    }

    @Test fun barrelAndPincushionStayInside() {
        for (k in listOf(-0.15, -0.05, 0.05, 0.15)) {
            val m = LensMapping.of(prof(k), 1.0, 0.75)
            assertNotNull("k1=$k", m)
            val o = DoubleArray(2)
            for (i in 0..20) {
                val t = i / 20.0
                for ((x, y) in listOf(t to 0.0, t to 1.0, 0.0 to t, 1.0 to t)) {
                    m!!.source(x, y, o)
                    assertTrue("k1=$k ($x,$y) → ${o.toList()}", o[0] in -1e-3..1.001 && o[1] in -1e-3..1.001)
                }
            }
            // 糸巻き（k > 0）は拡大して切り落とし、樽（k < 0）は広げて端まで使う
            if (k > 0) assertTrue(m!!.fill > 1.0) else assertTrue(m!!.fill <= 1.0)
        }
    }

    @Test fun barrelStraightensLine() {
        // 樽型の歪みで曲がった直線（理想の像で y = 一定）が、補正後にまっすぐになる
        val p = prof(-0.1)
        val m = LensMapping.of(p, 1.0, 0.75)!!
        // 補正後の画像で y = 0.2 の水平線上の点の元の位置は、歪みの式どおり中心へ寄る（端ほど）
        val o = DoubleArray(2)
        m.source(0.5, 0.2, o)
        val yc = o[1]
        m.source(0.05, 0.2, o)
        assertTrue("端は中心側（y が大きい）から引く", o[1] > yc)
    }

    @Test fun remapIdentityKeepsPixels() = runBlocking {
        val w = 16
        val h = 12
        val y = ByteArray(w * h) { (it * 7 % 256).toByte() }
        val u = ByteArray(w / 2 * h / 2) { (it * 3 % 256).toByte() }
        val v = ByteArray(w / 2 * h / 2) { (255 - it * 5 % 256).toByte() }
        val f = YuvFrame(w, h, y, u, v, w, 1, w / 2, 1)
        val out = LensRemap.apply(f, LensMapping.of(prof(), 1.0, 0.75)!!)
        var maxErr = 0
        for (i in y.indices) maxErr = maxOf(maxErr, abs((out.y[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)))
        assertTrue("err $maxErr", maxErr <= 1)
        for (i in u.indices) assertTrue(abs((out.u[i].toInt() and 0xFF) - (u[i].toInt() and 0xFF)) <= 1)
    }
}
