package com.myfilmcamera.scan3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanShutterTest {
    @Test fun dimRoomRaisesIsoThenSlowsShutter() {
        // 自動露出 20 ms・ISO 195（引継書の室内）→ 1/250 s なら ISO 975、上限 975 に収まる
        val cap = ScanShutter.isoCap(195f, 6400)
        val p = ScanShutter.split(0.020f * 195, 50, 6400, cap)
        assertEquals(1f / 250, p.timeS, 1e-5f)
        assertEquals(975, p.iso)
        // 2 倍暗い：ISO は上限のまま、シャッターが遅くなる
        val q = ScanShutter.split(0.040f * 195, 50, 6400, cap)
        assertEquals(975, q.iso)
        assertEquals(0.008f, q.timeS, 1e-4f)
    }

    @Test fun brightRoomShortensShutter() {
        // 明るい部屋：1.6 ms・ISO 29 → ISO の下限 50 で 0.93 ms
        val p = ScanShutter.split(0.0016f * 29, 50, 6400, ScanShutter.isoCap(29f, 6400))
        assertEquals(50, p.iso)
        assertTrue(p.timeS < 1f / 1000)
    }

    @Test fun veryDarkUsesSlowestThenIso() {
        val cap = ScanShutter.isoCap(800f, 6400) // 3200
        val p = ScanShutter.split(1f / 30 * 6000, 50, 6400, cap)
        assertEquals(ScanShutter.MAX_S, p.timeS, 1e-5f)
        assertEquals(6000, p.iso)
    }

    @Test fun brightnessLoopConverges() {
        // 画像の明るさは露出量の 1/2.2 乗に比例するとして、目標 128 に近づくか
        var e = 1f; val k = 128f / 2f.let { Math.pow(it.toDouble(), 1 / 2.2).toFloat() } // e=2 のとき 128
        repeat(20) { val luma = k * Math.pow(e.toDouble(), 1 / 2.2).toFloat(); e = ScanShutter.next(e, luma, 128f, 0.01f, 100f) }
        assertEquals(2f, e, 0.15f)
    }
}

class ScanTexturePackTest {
    @Test fun skylineNoOverlapAndRotates() {
        val r = java.util.Random(3)
        val sizes = List(300) { (5 + r.nextInt(120)) to (5 + r.nextInt(40)) } + listOf(20 to 500)
        val pl = ScanTexture.skyline(sizes, 1024, 1020)!!
        val occ = BooleanArray(1024 * 1024)
        var area = 0
        for (i in sizes.indices) {
            val (w0, h0) = sizes[i]; val rot = pl[i * 3 + 2] == 1
            val w = if (rot) h0 else w0; val h = if (rot) w0 else h0
            assertTrue(pl[i * 3] + w <= 1024 && pl[i * 3 + 1] + h <= 1020)
            for (y in pl[i * 3 + 1] until pl[i * 3 + 1] + h) for (x in pl[i * 3] until pl[i * 3] + w) {
                assertTrue("overlap", !occ[y * 1024 + x]); occ[y * 1024 + x] = true
            }
            area += w * h
        }
        // 500 の高さの切れ端は 1020 に収まるが、細長いので回してもよい。全体が入ること
        assertTrue(area > 0)
        // 入らないときは null
        assertEquals(null, ScanTexture.skyline(listOf(2000 to 10), 1024, 1024)?.size)
    }
}
