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
        assertEquals(3200, p.iso) // v0.79.1：上限を超えない（暗く写す）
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

class ScanStillTest {
    private fun rotY(deg: Float): FloatArray { val a = Math.toRadians(deg.toDouble()); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
        return floatArrayOf(c, 0f, s, 0f, 1f, 0f, -s, 0f, c) }
    @Test fun transferIdentityAndShift() {
        val arC = Pose(rotY(10f), floatArrayOf(0.1f, 0.2f, 0.3f)); val arS = Pose(rotY(14f), floatArrayOf(0.12f, 0.2f, 0.31f))
        val same = ScanStill.transfer(arC, arC, arS)
        for (i in 0 until 9) assertEquals(arS.r[i], same.r[i], 1e-5f)
        for (i in 0 until 3) assertEquals(arS.t[i], same.t[i], 1e-5f)
        // 調整で世界全体が 1 cm ずれ 2° 回ったら、静止画も同じだけ
        val g = rotY(2f); val gt = floatArrayOf(0.01f, 0f, 0f)
        fun apply(p: Pose): Pose { val r = FloatArray(9); for (i in 0 until 3) for (j in 0 until 3) r[i*3+j] = g[i*3]*p.r[j] + g[i*3+1]*p.r[3+j] + g[i*3+2]*p.r[6+j]
            val t = FloatArray(3) { i -> g[i*3]*p.t[0] + g[i*3+1]*p.t[1] + g[i*3+2]*p.t[2] + gt[i] }; return Pose(r, t) }
        val out = ScanStill.transfer(apply(arC), arC, arS); val want = apply(arS)
        for (i in 0 until 9) assertEquals(want.r[i], out.r[i], 1e-5f)
        for (i in 0 until 3) assertEquals(want.t[i], out.t[i], 1e-5f)
    }
    @Test fun exposureForDarkObject() {
        assertEquals(16f, ScanStill.exposure(1f, 10f), 1e-3f)          // とても暗い → +4 EV で頭打ち
        assertEquals(1f, ScanStill.exposure(1f, 100f), 1e-3f)
        assertEquals(Math.pow(100.0 / 31, 2.2).toFloat(), ScanStill.exposure(1f, 31f), 1e-2f) // 今朝の物の明るさ 31 → 約 13 倍
    }
    /** 測る範囲：箱より小さい物の範囲にすると、まわりの明るい机に引かれない */
    @Test fun metersTheObjectNotTheBox() {
        val w = 200; val h = 120; val y = ByteArray(w * h) { 200.toByte() }; for (v in 50 until 70) for (u in 90 until 110) y[v * w + u] = 30
        val pose = Pose(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), floatArrayOf(0f, 0f, 0f))
        fun m(s: Float) = ScanStill.luma(y, w, h, ScanStill.rect(w, h, pose, 100f, 100f, 100f, 60f, floatArrayOf(-s, -s, .999f), floatArrayOf(s, s, 1f))!!, 0.5f, 0.5f)
        assertEquals(200f, m(0.3f), 0f); assertEquals(30f, m(0.1f), 0f)
        assertEquals(null, ScanStill.rect(w, h, pose, 100f, 100f, 100f, 60f, floatArrayOf(-1f, -1f, -1f), floatArrayOf(1f, 1f, 1f)))
    }
    /** 露出：ふだんのばらつきでは変えず、光が変わればついて行き、大きく外れる 1 枚だけ寄せる。プレビューの見積もりの偏りも直す */
    @Test fun exposureHolds() {
        val x = ScanExposure(); val r = java.util.Random(2); assertEquals(3f, x.next(3f), 0f)
        fun shot(t: Float): Float { val w = t / 4; val e = x.next(w); x.seen(w, t); return e }   // プレビューは 2 段 少なく見積もる
        fun one(m: Float) = shot(m * Math.pow(2.0, r.nextGaussian() * 0.3).toFloat())
        one(8f); repeat(6) { one(8f) }; val a = List(30) { one(8f) }; assertEquals(1, a.toSet().size); assertEquals(8f, a[0], 3f)
        assertEquals(8f * 16 / Math.pow(2.0, 1.5).toFloat(), x.next(8f * 16 / 4), 16f)
        repeat(20) { one(1f) }; assertEquals(1f, one(1f), 0.7f); assertEquals(-1f, x.next(-1f), 0f)
    }
}
