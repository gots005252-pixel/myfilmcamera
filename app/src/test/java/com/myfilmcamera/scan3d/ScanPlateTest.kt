package com.myfilmcamera.scan3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.sin
import kotlin.math.sqrt

class ScanPlateTest {
    private val w = 320; private val h = 240; private val k = Intrinsics(320f, 320f, 160f, 120f, w, h, 0f)
    private fun paint(x: Float, y: Float) = 60f + 5f * sin(x * 180f) * sin(y * 150f)
    /** z=1 の面を、横に動くカメラ 12 台で見る。paper=false なら写真ごとに別の模様（面に無い物） */
    private fun shots(paper: Boolean) = List(12) { i -> val cx = (i % 4 - 1.5f) * 0.06f; val cy = (i / 4 - 1f) * 0.06f; val rnd = Random(i.toLong()); val gx = 60 + i * 17
        val rgb = IntArray(w * h) { q -> val u = q % w; val v = q / w; val x = (u - 160) / 320f + cx; val y = (v - 120) / 320f + cy
            val a = (if (paper) paint(x, y) else 60f + 40f * sin(u * 0.25f + i * 1.7f) * sin(v * 0.2f + i)) + rnd.nextGaussian().toFloat() * 6 + (if (paper && (u - gx) * (u - gx) + (v - 110) * (v - 110) < 400) 60 else 0); val c = a.toInt().coerceIn(0, 255); (c shl 16) or (c shl 8) or c }
        ScanImg(w, h, FloatArray(w * h), rgb, k, Pose(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), floatArrayOf(cx, cy, 0f))) }
    private fun run(paper: Boolean): Pair<IntArray?, String> { val imgs = shots(paper); val n = 160 * 120; var out: IntArray? = null
        val x = FloatArray(n * 3) { val q = it / 3; when (it % 3) { 0 -> (q % 160 - 80) / 320f; 1 -> (q / 160 - 60) / 320f; else -> 1f } }
        val log = ScanPlate.run(sequenceOf(ScanPlate.Job(160, 120, x, BooleanArray(n) { true }, 5, floatArrayOf(0f, 0f, -1f)) { o, _ -> out = o }), imgs, imgs.size, { imgs[it] }) { FloatArray(w * h) { 1f } }; return out to log }

    @Test fun noiseAndGlareRemoved() { val (o, log) = run(true); assertTrue(log, o != null); val im = shots(true)[5]; var a = 0.0; var b = 0.0; var n = 0
        for (v in 20 until 100) for (u in 20 until 140) { val x = (u - 80) / 320f; val y = (v - 60) / 320f; val t = paint(x, y); val own = (im.rgb[((y - im.pose.t[1]) * 320 + 120.5f).toInt() * w + ((x - im.pose.t[0]) * 320 + 160.5f).toInt()] and 255) - t; val e = (o!![v * 160 + u] and 255) - t; a += own * own; b += e * e; n++ }
        println("重ね貼り：真の模様との差 ${sqrt(a / n)} → ${sqrt(b / n)}（1 枚 → 重ねた絵）"); assertTrue("${sqrt(a / n)} ${sqrt(b / n)}", b < 0.15 * a) }
    @Test fun notFlatKept() { val (o, log) = run(false); assertEquals(log, null, o) }
}
