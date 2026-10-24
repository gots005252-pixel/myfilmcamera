package com.myfilmcamera.process

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

class NoiseReductionTest {

    private fun frame(w: Int, h: Int, luma: (Int, Int) -> Double, sigma: Double, seed: Long = 1): YuvToneProcessor.YuvFrame {
        val r = Random(seed)
        val y = ByteArray(w * h) { i -> (luma(i % w, i / w) + r.nextGaussian() * sigma).toInt().coerceIn(0, 255).toByte() }
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        val u = ByteArray(cw * ch) { (128 + r.nextGaussian() * sigma).toInt().coerceIn(0, 255).toByte() }
        val v = ByteArray(cw * ch) { (128 + r.nextGaussian() * sigma).toInt().coerceIn(0, 255).toByte() }
        return YuvToneProcessor.YuvFrame(w, h, y, u, v, w, 1, cw, 1)
    }

    private fun std(b: ByteArray, w: Int, x0: Int, x1: Int, h: Int): Double {
        var s = 0.0; var s2 = 0.0; var n = 0
        for (y in 2 until h - 2) for (x in x0 until x1) { val v = (b[y * w + x].toInt() and 0xFF).toDouble(); s += v; s2 += v * v; n++ }
        val m = s / n
        return sqrt(s2 / n - m * m)
    }

    @Test
    fun estimatesNoiseOnFlatAndTexturedImages() {
        val flat = frame(256, 256, { _, _ -> 100.0 }, 4.0)
        assertEquals(4.0, NoiseReduction.estimateSigma(flat.y, 256, 256, 256, 1, 1) * 255.0, 0.6)
        // 輪郭（縦縞）が混じっても、中央値なので大きくは引っ張られない
        val edges = frame(256, 256, { x, _ -> if ((x / 16) % 2 == 0) 60.0 else 180.0 }, 4.0)
        assertEquals(4.0, NoiseReduction.estimateSigma(edges.y, 256, 256, 256, 1, 1) * 255.0, 0.8)
    }

    @Test
    fun reducesNoiseButKeepsGrainAndEdges() {
        val w = 128; val h = 64
        val f = frame(w, h, { x, _ -> if (x < w / 2) 60.0 else 180.0 }, 5.0)
        val sigma = NoiseReduction.estimateSigma(f.y, w, h, w, 1, 1)
        val out = NoiseReduction.reduce(f, sigma)
        val before = std(f.y, w, 4, w / 2 - 4, h)
        val after = std(out.y, w, 4, w / 2 - 4, h)
        // 平らな所のノイズは減るが、ゼロにはしない（粒状感を残す）
        assertTrue("before=$before after=$after", after < before * 0.75 && after > before * 0.3)
        // 輪郭（120 の段差）はそのまま
        for (y in 2 until h - 2) {
            val l = out.y[y * w + w / 2 - 2].toInt() and 0xFF
            val r = out.y[y * w + w / 2 + 1].toInt() and 0xFF
            assertTrue(abs(r - l) > 100)
        }
        // 色のノイズはしっかり減る
        val cw = w / 2
        assertTrue(std(out.u, cw, 2, cw - 2, h / 2) < std(f.u, cw, 2, cw - 2, h / 2) * 0.6)
    }

    @Test
    fun strengthRampsWithIso() {
        assertEquals(0f, NoiseReduction.strength(200f), 0f)
        assertEquals(0f, NoiseReduction.strength(400f), 0f)
        assertEquals(1f, NoiseReduction.strength(800f), 0f)
        assertEquals(1f, NoiseReduction.strength(3200f), 0f)
    }
}
