package com.myfilmcamera.render

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin

class GyroWarpTest {
    @Test
    fun homographyIdentityAndPan() {
        val p = FloatArray(2)
        GyroWarp.apply(GyroWarp.homography(floatArrayOf(0f, 0f, 0f), 0.7f, 4f / 3), 0.3f, 0.6f, p)
        assertEquals(0.3f, p[0], 1e-6f); assertEquals(0.6f, p[1], 1e-6f)
        // 左右の振り（光軸に直交する Y 軸まわり）0.01 rad → 中央は横に fu·0.01 ずれる
        GyroWarp.apply(GyroWarp.homography(floatArrayOf(0f, 0.01f, 0f), 0.7f, 4f / 3), 0.5f, 0.5f, p)
        assertEquals(0.5f + 0.7f * 0.01f, p[0], 2e-4f); assertEquals(0.5f, p[1], 1e-5f)
        // ブリージング：前のコマの像が 1% 大きい → 中央はそのまま、端は外へ 1%
        val hs = GyroWarp.homography(floatArrayOf(0f, 0f, 0f), 0.7f, 4f / 3, 1.01f)
        GyroWarp.apply(hs, 0.5f, 0.5f, p); assertEquals(0.5f, p[0], 1e-6f)
        GyroWarp.apply(hs, 1.0f, 0.5f, p); assertEquals(0.505f, p[0], 1e-5f)
    }

    /** 既知の対応で動かした画像の組から、その対応を選ぶ */
    @Test
    fun solverFindsTheMapping() {
        val w = 64; val h = 48; val fu = 0.7f; val aspect = 4f / 3
        fun scene(u: Float, v: Float) = (sin(u * 23f) * sin(v * 17f + 1f) + 0.5f * sin((u + v) * 41f)).toFloat()
        for (truth in listOf(0, 5, 10, 15)) {
            val s = GyroWarp.AxisSolver(w, h)
            var t = 0L
            val rnd = java.util.Random(truth.toLong())
            // 世界の向き（端末の軸での累積回転）
            var acc = floatArrayOf(0f, 0f, 0f)
            fun render(r: FloatArray): FloatArray {
                // 今の向き r の画像：点 (u,v) は、向き 0 の画像の H(r) の位置にある
                val hm = GyroWarp.homography(GyroWarp.toCamera(r, truth), fu, aspect)
                val p = FloatArray(2)
                return FloatArray(w * h) { i -> GyroWarp.apply(hm, (i % w + 0.5f) / w, (i / w + 0.5f) / h, p); scene(p[0], p[1]) }
            }
            var prevAcc = acc
            var solved = false
            s.feed(render(acc), t, { _, _ -> floatArrayOf(0f, 0f, 0f) }, fu, aspect)
            repeat(40) {
                val d = floatArrayOf((rnd.nextFloat() - 0.5f) * 0.06f, (rnd.nextFloat() - 0.5f) * 0.06f, (rnd.nextFloat() - 0.5f) * 0.06f)
                acc = floatArrayOf(acc[0] + d[0], acc[1] + d[1], acc[2] + d[2])
                t += 200_000_000L
                val delta = floatArrayOf(acc[0] - prevAcc[0], acc[1] - prevAcc[1], acc[2] - prevAcc[2])
                // 前のコマを基準にした画像：基準を毎回そろえるため、前のコマの向きからの差だけ回した画像を比べる
                val cur = render(delta)
                val base = render(floatArrayOf(0f, 0f, 0f))
                if (!solved) {
                    s.feed(base, t - 1, { _, _ -> floatArrayOf(0f, 0f, 0f) }, fu, aspect)
                    solved = s.feed(cur, t, { _, _ -> delta }, fu, aspect)
                }
                prevAcc = acc
            }
            assertEquals("truth $truth", truth and 7, s.map and 7)
        }
    }
}
