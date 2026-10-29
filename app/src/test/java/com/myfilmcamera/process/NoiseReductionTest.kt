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

    /** デジタルズーム（中央を切り出して2倍に拡大）でノイズの粒が大きくなっても、倍率を渡せば同じように効く */
    @Test
    fun followsDigitalZoom() {
        val s = scene()
        val f = s.f
        fun up(src: ByteArray, sw: Int, sh: Int): ByteArray {
            val out = ByteArray(sw * sh)
            for (y in 0 until sh) for (x in 0 until sw) {
                // 中央 1/2 を双一次で 2 倍に
                val fx = sw / 4 + x / 2.0 - 0.25
                val fy = sh / 4 + y / 2.0 - 0.25
                val x0 = fx.toInt().coerceIn(0, sw - 2); val y0 = fy.toInt().coerceIn(0, sh - 2)
                val ax = fx - x0; val ay = fy - y0
                fun p(xx: Int, yy: Int) = (src[yy * sw + xx].toInt() and 0xFF).toDouble()
                val v = p(x0, y0) * (1 - ax) * (1 - ay) + p(x0 + 1, y0) * ax * (1 - ay) + p(x0, y0 + 1) * (1 - ax) * ay + p(x0 + 1, y0 + 1) * ax * ay
                out[y * sw + x] = (v + 0.5).toInt().coerceIn(0, 255).toByte()
            }
            return out
        }
        val cw = w / 2; val ch = h / 2
        val z = YuvToneProcessor.YuvFrame(w, h, up(f.y, w, h), up(f.u, cw, ch), up(f.v, cw, ch), w, 1, cw, 1)
        val (fixed, _) = NoiseReduction.reduce(z, 1f, 1f)
        val (scaled, prof) = NoiseReduction.reduce(z, 1f, 2f)
        println("zoom profile: $prof")
        // 色のノイズ：上 1/3 の平らな所（ズーム後は上 1/6 → 画面の上 1/3 弱）
        val before = noiseStd(z.u, null, 8, cw - 8, 4, ch / 3 - 8, cw)
        val a1 = noiseStd(fixed.u, null, 8, cw - 8, 4, ch / 3 - 8, cw)
        val a2 = noiseStd(scaled.u, null, 8, cw - 8, 4, ch / 3 - 8, cw)
        // 倍率を渡せば半分以下に減り、渡さない場合より悪くならない（色差は粗い帯域まで扱うので、渡さなくてもある程度は効く）
        assertTrue("before=$before fixed=$a1 scaled=$a2", a2 < before * 0.5 && a2 <= a1 * 1.3)
        assertEquals(2f, NoiseReduction.noiseScale(2f, 1f), 0f)
        assertEquals(1f, NoiseReduction.noiseScale(0.5f, 0.5f), 0f)
        assertEquals(1.4f, NoiseReduction.noiseScale(0.7f, 0.5f), 1e-4f)
    }

    /** 周辺減光の補正（超広角で強い）で四隅ほどノイズが大きい場合も、四隅を測って効かせる */
    @Test
    fun handlesNoiseGrowingTowardCorners() {
        val r = Random(11)
        val ln = blobNoise(r, 0.9)
        val cn = blobNoise(r, 2.0)
        fun gain(x: Int, y: Int): Double {
            val dx = (x + 0.5) / w - 0.5; val dy = (y + 0.5) / h - 0.5
            val a = w.toDouble() / h
            return 1.0 + 2.0 * (dx * dx * a * a + dy * dy) / (0.25 * a * a + 0.25)
        }
        val y = ByteArray(w * h) { (100 + 4.0 * gain(it % w, it / w) * ln[it]).toInt().coerceIn(0, 255).toByte() }
        val cw = w / 2; val ch = h / 2
        val u = ByteArray(cw * ch) { val x = (it % cw) * 2; val yy = (it / cw) * 2; (128 + 5.0 * gain(x, yy) * cn[yy * w + x]).toInt().coerceIn(0, 255).toByte() }
        val cn2 = blobNoise(r, 2.0)
        val v = ByteArray(cw * ch) { val x = (it % cw) * 2; val yy = (it / cw) * 2; (128 + 5.0 * gain(x, yy) * cn2[yy * w + x]).toInt().coerceIn(0, 255).toByte() }
        val f = YuvToneProcessor.YuvFrame(w, h, y, u, v, w, 1, cw, 1)
        val (out, prof) = NoiseReduction.reduce(f, 1f)
        println("vignette profile: $prof")
        assertTrue("radial=${prof!!.radial}", prof.radial in 1.5f..3.5f)
        val cornerBefore = noiseStd(f.y, DoubleArray(w * h) { 100.0 }, 4, 40, 4, 30, w)
        val cornerAfter = noiseStd(out.y, DoubleArray(w * h) { 100.0 }, 4, 40, 4, 30, w)
        assertTrue("corner luma before=$cornerBefore after=$cornerAfter", cornerAfter < cornerBefore * 0.75)
        val cb = noiseStd(f.u, null, 2, 20, 2, 15, cw)
        val ca = noiseStd(out.u, null, 2, 20, 2, 15, cw)
        assertTrue("corner chroma before=$cb after=$ca", ca < cb * 0.5)
        assertEquals(1f, NoiseReduction.radialFactor(2f, 0f, 0f, 4f / 3f), 1e-6f)
        assertEquals(2f, NoiseReduction.radialFactor(2f, 0.35f, 0.35f, 4f / 3f), 1e-4f)
    }

    @Test
    fun offWhenIsoLowAndNoiseInvisible_onWhenNoiseVisible() {
        // ISO が低く、ノイズもほとんどない（1画素の差が 1 未満）→ 何もしない
        val r = Random(2)
        val quiet = ByteArray(w * h) { (100 + r.nextGaussian() * 0.3).toInt().toByte() }
        val c = ByteArray((w / 2) * (h / 2)) { 128.toByte() }
        val q = YuvToneProcessor.YuvFrame(w, h, quiet, c, c.copyOf(), w, 1, w / 2, 1)
        val (out, prof) = NoiseReduction.reduce(q, NoiseReduction.strength(100f))
        assertTrue(out === q && prof == null)
        // ISO が低く出ても、見えるノイズ（むら σ≈5）があればかける（超広角など）
        val s = scene()
        val (out2, prof2) = NoiseReduction.reduce(s.f, NoiseReduction.strength(100f))
        assertTrue(out2 !== s.f && prof2 != null)
    }

    /** 超高感度（細かい帯域のノイズが目安の 2.5 を大きく超える）では、輝度を強めて半分以下に減らす */
    @Test
    fun strongerWhenNoiseIsHigh() {
        val r = Random(21)
        val ln = blobNoise(r, 0.5)
        val cleanY = DoubleArray(w * h) { clean(it % w, it / w) }
        val y = ByteArray(w * h) { (cleanY[it] + 8.0 * ln[it]).toInt().coerceIn(0, 255).toByte() }
        val c = ByteArray((w / 2) * (h / 2)) { 128.toByte() }
        val f = YuvToneProcessor.YuvFrame(w, h, y, c, c.copyOf(), w, 1, w / 2, 1)
        val (out, prof) = NoiseReduction.reduce(f, 1f)
        println("high-ISO profile: $prof")
        val before = noiseStd(f.y, cleanY, 16, w - 16, 8, h / 3 - 8, w)
        val after = noiseStd(out.y, cleanY, 16, w - 16, 8, h / 3 - 8, w)
        assertTrue("high noise before=$before after=$after", after < before * 0.55)
        assertEquals(1f, NoiseReduction.boost(2f), 0f)
        assertEquals(2f, NoiseReduction.boost(5f), 1e-6f)
    }

    /** 高感度の大きな色むら（十数〜数十画素の斑）も、色差だけ粗い帯域まで扱って減らす */
    @Test
    fun reducesLargeChromaBlotches() {
        val r = Random(31)
        val ln = blobNoise(r, 0.9)
        val cb = blobNoise(r, 6.0)
        val cr = blobNoise(r, 6.0)
        val y = ByteArray(w * h) { (90 + 3.0 * ln[it]).toInt().coerceIn(0, 255).toByte() }
        val cw = w / 2; val ch = h / 2
        val u = ByteArray(cw * ch) { val i = (it / cw) * 2 * w + (it % cw) * 2; (128 + 6.0 * cb[i]).toInt().coerceIn(0, 255).toByte() }
        val v = ByteArray(cw * ch) { val i = (it / cw) * 2 * w + (it % cw) * 2; (128 + 6.0 * cr[i]).toInt().coerceIn(0, 255).toByte() }
        val f = YuvToneProcessor.YuvFrame(w, h, y, u, v, w, 1, cw, 1)
        val (out, prof) = NoiseReduction.reduce(f, 1f)
        println("blotch profile: $prof")
        val before = noiseStd(f.u, null, 8, cw - 8, 8, ch - 8, cw)
        val after = noiseStd(out.u, null, 8, cw - 8, 8, ch - 8, cw)
        assertTrue("large chroma blotches before=$before after=$after", after < before * 0.6)
    }

    /** 粗い輝度の形・陰影（24 画素周期、振幅 8）はノイズとみなさず残す（ぼやけない） */
    @Test
    fun keepsCoarseLumaShading() {
        val ww = 1440; val hh = 360
        val r = Random(41)
        val n = DoubleArray(ww * hh) { r.nextGaussian() }
        // 数画素に広がったノイズ（3×3 平均で相関をつける）
        val nb = DoubleArray(ww * hh) { i ->
            val x = i % ww; val y = i / ww; var a = 0.0
            for (dy in -1..1) for (dx in -1..1) a += n[(y + dy).coerceIn(0, hh - 1) * ww + (x + dx).coerceIn(0, ww - 1)]
            a / 3.0
        }
        val cleanY = DoubleArray(ww * hh) { 100.0 + 8.0 * sin(2 * PI * (it % ww) / 24.0) }
        val y = ByteArray(ww * hh) { (cleanY[it] + 6.0 * nb[it]).toInt().coerceIn(0, 255).toByte() }
        val c = ByteArray((ww / 2) * (hh / 2)) { 128.toByte() }
        val f = YuvToneProcessor.YuvFrame(ww, hh, y, c, c.copyOf(), ww, 1, ww / 2, 1)
        val (out, prof) = NoiseReduction.reduce(f, 1f)
        println("coarse shading profile: $prof")
        fun amp(a: ByteArray): Double {
            var acc = 0.0; var rows = 0
            for (yy in 40 until hh - 40 step 4) {
                var re = 0.0; var im = 0.0
                for (x in 48 until ww - 48) { val v = b(a, yy * ww + x); re += v * Math.cos(2 * PI * x / 24.0); im += v * sin(2 * PI * x / 24.0) }
                acc += sqrt(re * re + im * im) / ((ww - 96) / 2.0); rows++
            }
            return acc / rows
        }
        val kept = amp(out.y) / 8.0
        assertTrue("coarse shading kept=$kept", kept > 0.85)
    }

    /** 何回分もの測定の下側 25% をとると、模様で大きく出た回に引っ張られない。保存と読み込みで値が変わらない */
    @Test
    fun robustProfileIgnoresContentAndRoundTrips() {
        fun prof(v: Float) = NoiseReduction.Profile(FloatArray(6) { v }, FloatArray(6) { v }, FloatArray(4) { 1f }, 1.2f)
        val list = List(12) { prof(1f) } + List(8) { prof(5f) }   // 4割は模様で大きく出た
        val r = NoiseReduction.robustProfile(list)
        assertEquals(1f, r.luma[3], 1e-6f)
        val back = NoiseReduction.decode(NoiseReduction.encode(r))!!
        assertEquals(r.luma.toList(), back.luma.toList())
        assertEquals(r.radial, back.radial, 1e-6f)
    }

    @Test
    fun strengthRamps() {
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

class TextureRobustMeasureTest {
    /** 細かい模様が画面の大半を占めても、ノイズを模様の大きさに見積もらない */
    @org.junit.Test
    fun textureDoesNotInflateNoise() {
        val w = 256; val h = 256
        val rnd = java.util.Random(5)
        val sig = 0.01f
        val y = FloatArray(w * h) { i ->
            val x = i % w
            val tex = if (x < w * 7 / 10) 0.15f * kotlin.math.sin(x * 2.1f + (i / w) * 0.7f) else 0f
            0.4f + tex + (rnd.nextGaussian() * sig).toFloat()
        }
        val c = FloatArray(w * h) { 0.5f + (rnd.nextGaussian() * sig).toFloat() }
        val p = NoiseReduction.measure(NoiseReduction.Plane(w, h, y), NoiseReduction.Plane(w, h, c), NoiseReduction.Plane(w, h, c.copyOf()), 4, 4, 1f)
        // いちばん細かい帯域の、白色ノイズの値（[1,2,1] の差の倍率）に対して 2 倍以内
        org.junit.Assert.assertTrue("luma0 ${p.luma[0]}", p.luma[0] < sig * 1.3f)
    }

    /** 2コマの差：全面が模様でも、ノイズだけを測る（1コマで測る値と同じ物差し） */
    @org.junit.Test
    fun temporalSigmaIgnoresTexture() {
        val w = 160; val h = 160
        val rnd = java.util.Random(9)
        val sig = 0.008f
        fun frame(): NoiseReduction.Plane = NoiseReduction.Plane(w, h, FloatArray(w * h) { i ->
            0.4f + 0.2f * kotlin.math.sin((i % w) * 2.3f) * kotlin.math.cos((i / w) * 1.7f) + (rnd.nextGaussian() * sig).toFloat()
        })
        val a = NoiseReduction.band0(frame()); val b = NoiseReduction.band0(frame())
        val t = NoiseReduction.temporalSigma(a, b)!!
        // 平らな絵で1コマから測った値と比べる
        val flat = NoiseReduction.Plane(w, h, FloatArray(w * h) { 0.4f + (rnd.nextGaussian() * sig).toFloat() })
        val ref = NoiseReduction.measure(flat, flat, flat, 3, 3, 1f).luma[0]
        org.junit.Assert.assertEquals(ref, t, ref * 0.25f)
        // 1コマで模様ごと測ると大きく出る（比べるため）
        org.junit.Assert.assertTrue(NoiseReduction.measure(frame(), flat, flat, 3, 3, 1f).luma[0] > t)
    }

    /** ならした2コマの差：白いノイズなら1画素のノイズに戻せる。模様と全体の明るさの差は数えない */
    @org.junit.Test
    fun smoothedDiffSigmaMatchesPixelNoise() {
        val w = 192; val h = 192
        val rnd = java.util.Random(5)
        val sig = 0.01f
        fun frame(off: Float) = NoiseReduction.Plane(w, h, FloatArray(w * h) { i ->
            0.4f + off + 0.2f * kotlin.math.sin((i % w) * 0.9f) * kotlin.math.cos((i / w) * 0.7f) + (rnd.nextGaussian() * sig).toFloat()
        })
        val d = NoiseReduction.smoothedDiffSigma(frame(0f), frame(0.02f))!! * NoiseReduction.PIXEL_SIGMA_FROM_SMOOTHED_DIFF
        org.junit.Assert.assertEquals(sig, d, sig * 0.2f)
    }

    /**
     * 端末の NR の後のような「粗いむら」のノイズ：いちばん細かい帯域で測ると小さく出るが、
     * ならした差（時間方向の判定の物差し）では大きく出る
     */
    @org.junit.Test
    fun blotchyNoiseIsUnderestimatedByFinestBand() {
        val w = 192; val h = 192
        val rnd = java.util.Random(6)
        fun blotchy(): NoiseReduction.Plane {
            val white = FloatArray(w * h) { (rnd.nextGaussian() * 0.03).toFloat() }
            // 5×5 の平均で粗くする
            return NoiseReduction.Plane(w, h, FloatArray(w * h) { i ->
                val x = i % w; val y = i / w; var s = 0f; var n = 0
                for (dy in -2..2) for (dx in -2..2) { val xx = x + dx; val yy = y + dy
                    if (xx in 0 until w && yy in 0 until h) { s += white[yy * w + xx]; n++ } }
                0.4f + s / n
            })
        }
        val a = blotchy(); val b = blotchy()
        val fine = NoiseReduction.temporalSigma(NoiseReduction.band0(a), NoiseReduction.band0(b))!! * 1.6f
        val smoothed = NoiseReduction.smoothedDiffSigma(a, b)!! * NoiseReduction.PIXEL_SIGMA_FROM_SMOOTHED_DIFF
        org.junit.Assert.assertTrue("fine $fine smoothed $smoothed", smoothed > 2f * fine)
    }

    /** 粗い物差し：白いノイズなら 20 画素の平均の揺れ（σ/√20）。模様と全体の明るさの差は数えない */
    @org.junit.Test
    fun coarseDiffSigmaIsAveragedNoise() {
        val w = 192; val h = 192
        val rnd = java.util.Random(7)
        val sig = 0.02f
        fun frame(off: Float) = NoiseReduction.Plane(w, h, FloatArray(w * h) { i ->
            0.4f + off + 0.2f * kotlin.math.sin((i % w) * 0.13f) + (rnd.nextGaussian() * sig).toFloat()
        })
        val c = NoiseReduction.coarseDiffSigma(frame(0f), frame(0.03f))!!
        org.junit.Assert.assertEquals(sig / kotlin.math.sqrt(20f), c, sig / kotlin.math.sqrt(20f) * 0.2f)
    }

    @org.junit.Test
    fun isoCapLimitsInflatedProfile() {
        val p = NoiseReduction.Profile(floatArrayOf(10f / 255, 6f / 255), floatArrayOf(3f / 255), floatArrayOf(1f, 1f, 1f, 1f))
        val c = NoiseReduction.capForIso(p, 125)
        org.junit.Assert.assertTrue(c.luma[0] * 255 < 1.3f)
        org.junit.Assert.assertEquals(c.luma[1] / c.luma[0], 0.6f, 1e-4f)
        // 高感度では上限は大きく、ふつうの値はそのまま
        val q = NoiseReduction.Profile(floatArrayOf(2f / 255), floatArrayOf(1f / 255), floatArrayOf(1f, 1f, 1f, 1f))
        org.junit.Assert.assertEquals(q.luma[0], NoiseReduction.capForIso(q, 3200).luma[0], 0f)
    }

    @org.junit.Test
    fun isMovingSeesPanButNotNoiseOrBrightness() {
        val w = 128; val h = 128
        val rnd = java.util.Random(11)
        val sig = 0.02f
        fun frame(dx: Float, off: Float) = NoiseReduction.Plane(w, h, FloatArray(w * h) { i ->
            val x = i % w + dx; val y = i / w
            0.4f + off + 0.2f * kotlin.math.sin(x * 0.13f) + 0.15f * kotlin.math.sin(y * 0.11f + x * 0.05f) +
                (rnd.nextGaussian() * sig).toFloat()
        })
        val cap = 0.03f
        org.junit.Assert.assertFalse(NoiseReduction.isMoving(frame(0f, 0f), frame(0f, 0f), cap))
        org.junit.Assert.assertFalse(NoiseReduction.isMoving(frame(0f, 0f), frame(0f, 0.05f), cap))
        org.junit.Assert.assertTrue(NoiseReduction.isMoving(frame(0f, 0f), frame(3f, 0f), cap))
    }
}
