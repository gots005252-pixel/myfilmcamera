package com.myfilmcamera.process

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 実機に近いノイズ（数画素に広がった輝度のむら＋大きな色のむら、暗部ほど大きい）で確かめる。
 * v0.14 の 3×3 方式はこの種のノイズをほとんど減らせなかった。
 */
class NoiseReductionTest {

    private val w = 320
    private val h = 240

    /** ガウスぼかし（σ px）した白色ノイズ。標準偏差 1 に正規化 */
    private fun blobNoise(r: Random, sigma: Double): DoubleArray {
        val n = DoubleArray(w * h) { r.nextGaussian() }
        val rad = (sigma * 3).toInt().coerceAtLeast(1)
        val k = DoubleArray(2 * rad + 1) { val x = it - rad; Math.exp(-0.5 * x * x / (sigma * sigma)) }
        val ks = k.sum(); for (i in k.indices) k[i] /= ks
        val t = DoubleArray(w * h)
        for (y in 0 until h) for (x in 0 until w) { var a = 0.0; for (i in k.indices) a += k[i] * n[y * w + (x + i - rad).coerceIn(0, w - 1)]; t[y * w + x] = a }
        val o = DoubleArray(w * h)
        for (y in 0 until h) for (x in 0 until w) { var a = 0.0; for (i in k.indices) a += k[i] * t[(y + i - rad).coerceIn(0, h - 1) * w + x]; o[y * w + x] = a }
        val sd = sqrt(o.sumOf { it * it } / o.size)
        for (i in o.indices) o[i] /= sd
        return o
    }

    /** 上 1/3：平ら、中 1/3：4px 周期の細かい模様、下 1/3：120 の段差（縦の輪郭） */
    private fun clean(x: Int, y: Int): Double = when {
        y < h / 3 -> 70.0
        y < 2 * h / 3 -> 110.0 + 12.0 * sin(2 * PI * x / 4.0)
        else -> if (x < w / 2) 60.0 else 180.0
    }

    private class Scene(val f: YuvToneProcessor.YuvFrame, val cleanY: DoubleArray)

    private fun scene(seed: Long = 7): Scene {
        val r = Random(seed)
        val ln = blobNoise(r, 0.9)
        val cu = blobNoise(r, 2.0)
        val cv = blobNoise(r, 2.0)
        val cleanY = DoubleArray(w * h) { clean(it % w, it / w) }
        val y = ByteArray(w * h) { (cleanY[it] + 5.0 * ln[it]).toInt().coerceIn(0, 255).toByte() }
        val cw = w / 2
        val ch = h / 2
        val u = ByteArray(cw * ch) { val i = (it / cw) * 2 * w + (it % cw) * 2; (128 + 6.0 * cu[i]).toInt().coerceIn(0, 255).toByte() }
        val v = ByteArray(cw * ch) { val i = (it / cw) * 2 * w + (it % cw) * 2; (128 + 6.0 * cv[i]).toInt().coerceIn(0, 255).toByte() }
        return Scene(YuvToneProcessor.YuvFrame(w, h, y, u, v, w, 1, cw, 1), cleanY)
    }

    private fun b(a: ByteArray, i: Int) = (a[i].toInt() and 0xFF).toDouble()

    private fun noiseStd(a: ByteArray, cleanY: DoubleArray?, x0: Int, x1: Int, y0: Int, y1: Int, stride: Int): Double {
        var s2 = 0.0; var n = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val i = y * stride + x
            val d = b(a, i) - (cleanY?.get(i) ?: 128.0)
            s2 += d * d; n++
        }
        return sqrt(s2 / n)
    }

    /** 4px 周期の模様の振幅（行ごとの DFT の該当成分を平均） */
    private fun textureAmp(a: ByteArray): Double {
        var acc = 0.0; var rows = 0
        for (y in h / 3 + 8 until 2 * h / 3 - 8) {
            var re = 0.0; var im = 0.0
            for (x in 16 until w - 16) { val v = b(a, y * w + x); re += v * Math.cos(2 * PI * x / 4.0); im += v * sin(2 * PI * x / 4.0) }
            acc += sqrt(re * re + im * im) / ((w - 32) / 2.0); rows++
        }
        return acc / rows
    }

    @Test
    fun reducesBlotchyLumaAndChromaNoise() {
        val s = scene()
        val (out, prof) = NoiseReduction.reduce(s.f, 1f)
        println("profile: $prof")
        val before = noiseStd(s.f.y, s.cleanY, 16, w - 16, 8, h / 3 - 8, w)
        val after = noiseStd(out.y, s.cleanY, 16, w - 16, 8, h / 3 - 8, w)
        // 輝度のむらは 2.5〜6 割減らす（ゼロにはしない＝粒状感を残す）
        assertTrue("luma before=$before after=$after", after < before * 0.75 && after > before * 0.4)
        val cw = w / 2
        val cb = noiseStd(s.f.u, null, 8, cw - 8, 8, h / 2 - 8, cw)
        val ca = noiseStd(out.u, null, 8, cw - 8, 8, h / 2 - 8, cw)
        // 色のむらは半分以下に
        assertTrue("chroma before=$cb after=$ca", ca < cb * 0.5)
    }

    @Test
    fun keepsEdgesAndFineTexture() {
        val s = scene()
        val (out, _) = NoiseReduction.reduce(s.f, 1f)
        // 細かい模様（振幅 12）は 7 割以上残る
        val amp = textureAmp(out.y)
        assertTrue("texture amp=$amp", amp > 12.0 * 0.7)
        // 段差（120）は鈍らない
        var step = 0.0; var n = 0
        for (y in 2 * h / 3 + 8 until h - 8) { step += b(out.y, y * w + w / 2 + 1) - b(out.y, y * w + w / 2 - 2); n++ }
        assertTrue("edge=${step / n}", step / n > 105)
    }

    @Test
    fun offBelowIsoStart_andStrengthRamps() {
        val s = scene()
        val (out, prof) = NoiseReduction.reduce(s.f, NoiseReduction.strength(100f))
        assertTrue(out === s.f && prof == null)
        assertEquals(0f, NoiseReduction.strength(200f), 0f)
        assertEquals(1f, NoiseReduction.strength(400f), 0f)
    }

    @Test
    fun levelsScaleWithWidth() {
        assertEquals(4, NoiseReduction.levelsFor(1440))
        assertEquals(4, NoiseReduction.levelsFor(1920))
        assertEquals(5, NoiseReduction.levelsFor(4000))
        assertEquals(4, NoiseReduction.levelsFor(2000))
    }

    @Test
    fun shrinkKeepsLargeAndSuppressesSmall() {
        assertTrue(abs(NoiseReduction.shrink(10f, 1f) - 10f) < 0.2f)
        assertTrue(abs(NoiseReduction.shrink(0.5f, 1f)) < 0.11f)
    }
}
