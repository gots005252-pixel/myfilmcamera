package com.myfilmcamera.audio

import com.myfilmcamera.audio.dsp.AudioChain
import com.myfilmcamera.audio.dsp.AudioParams
import com.myfilmcamera.audio.dsp.StereoMode
import com.myfilmcamera.audio.dsp.Fft
import com.myfilmcamera.audio.dsp.GainMode
import com.myfilmcamera.audio.dsp.NoiseMode
import com.myfilmcamera.audio.dsp.Resampler
import com.myfilmcamera.audio.dsp.WindMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 音声処理を合成した信号で確かめる。数値は注釈（println）にも出す。
 *  - 風＝左右無関係の低域の雑音、正面の音＝左右同じ、真横＝0.44 ms のずれ、衝撃＝短い山
 */
class AudioChainTest {
    private val fs = 48_000
    private val off = AudioParams(wind = WindMode.OFF, noise = NoiseMode.OFF, lowCutHz = 0, clickSuppress = false,
        width = 100, focus = 0)

    private fun run(chain: AudioChain, l: FloatArray, r: FloatArray, block: Int = 480): Pair<FloatArray, FloatArray> {
        val ol = FloatArray(l.size); val orr = FloatArray(r.size)
        var i = 0
        val bl = FloatArray(block); val br = FloatArray(block); val xl = FloatArray(block); val xr = FloatArray(block)
        while (i < l.size) {
            val n = minOf(block, l.size - i)
            System.arraycopy(l, i, bl, 0, n); System.arraycopy(r, i, br, 0, n)
            chain.process(bl, br, n, xl, xr)
            System.arraycopy(xl, 0, ol, i, n); System.arraycopy(xr, 0, orr, i, n)
            i += n
        }
        return ol to orr
    }

    private fun rms(x: FloatArray, from: Int, to: Int): Double {
        var s = 0.0; for (i in from until to) s += x[i] * x[i].toDouble(); return sqrt(s / (to - from))
    }
    private fun db(x: Double) = 20 * log10(x + 1e-12)

    /** 帯域の大きさ（単純な DFT を数点で：f1〜f2 の 1/3 オクターブおきの平均パワー） */
    private fun bandRms(x: FloatArray, from: Int, to: Int, f1: Double, f2: Double): Double {
        val n = 4096
        val fft = Fft(n)
        val re = FloatArray(n / 2 + 1); val im = FloatArray(n / 2 + 1); val buf = FloatArray(n)
        var acc = 0.0; var cnt = 0
        var s = from
        while (s + n <= to) {
            for (j in 0 until n) buf[j] = x[s + j] * (0.5f - 0.5f * kotlin.math.cos(2 * PI * j / n).toFloat())
            fft.forward(buf, re, im)
            for (k in (f1 * n / fs).toInt()..(f2 * n / fs).toInt()) { acc += re[k] * re[k] + im[k] * im[k].toDouble(); cnt++ }
            s += n
        }
        return sqrt(acc / max(cnt, 1))
    }

    private fun noise(n: Int, seed: Long, amp: Double): FloatArray { val rnd = Random(seed); return FloatArray(n) { (rnd.nextGaussian() * amp).toFloat() } }

    /** 1 次の低域通過を何回か（風に似た、低い音に偏った雑音） */
    private fun lowNoise(n: Int, seed: Long, amp: Double, fc: Double): FloatArray {
        val x = noise(n, seed, amp)
        val a = kotlin.math.exp(-2 * PI * fc / fs).toFloat()
        repeat(3) { var y = 0f; for (i in x.indices) { y = a * y + (1 - a) * x[i]; x[i] = y } }
        // ゆっくりした強弱（突風）
        for (i in x.indices) x[i] *= (1.0 + 0.8 * sin(2 * PI * 0.7 * i / fs)).toFloat()
        return x
    }

    @Test fun fftRoundTripAndAgainstDft() {
        val n = 64
        val fft = Fft(n)
        val rnd = Random(1)
        val x = FloatArray(n) { rnd.nextFloat() - 0.5f }
        val re = FloatArray(n / 2 + 1); val im = FloatArray(n / 2 + 1)
        fft.forward(x, re, im)
        for (k in 0..n / 2) {
            var dr = 0.0; var di = 0.0
            for (j in 0 until n) { dr += x[j] * kotlin.math.cos(2 * PI * k * j / n); di -= x[j] * sin(2 * PI * k * j / n) }
            assertEquals(dr, re[k].toDouble(), 1e-4); assertEquals(di, im[k].toDouble(), 1e-4)
        }
        val y = FloatArray(n)
        fft.inverse(re, im, y)
        for (j in 0 until n) assertEquals(x[j], y[j], 1e-5f)
    }

    @Test fun passThroughKeepsLevelAndDelay() {
        val chain = AudioChain(fs).apply { params = off }
        val n = fs * 2
        val l = FloatArray(n) { (0.3 * sin(2 * PI * 1000 * it / fs)).toFloat() }
        val r = FloatArray(n) { (0.2 * sin(2 * PI * 1000 * it / fs + 0.5)).toFloat() }
        val (ol, orr) = run(chain, l.copyOf(), r.copyOf())
        val d = chain.delay
        var err = 0.0
        for (i in fs until n) { err = max(err, abs(ol[i] - l[i - d]).toDouble()); err = max(err, abs(orr[i] - r[i - d]).toDouble()) }
        // 20 Hz の低域カットは常に入るので、1 kHz で約 1.6° 位相が回る（0.3 × 0.028 ≒ 0.0085）
        val gain = rms(ol, fs, n) / rms(l, fs - d, n - d)
        println("::notice::passThrough max error ${"%.5f".format(err)} (delay $d), gain ${"%.3f".format(db(gain))} dB")
        assertTrue("そのまま通るはず: $err", err < 0.012)
        assertEquals(0.0, db(gain), 0.05)
    }

    @Test fun windIsReducedAndToneKept() {
        val n = fs * 6
        val wl = lowNoise(n, 2, 0.6, 150.0); val wr = lowNoise(n, 3, 0.6, 150.0)
        val tone = FloatArray(n) { (0.05 * sin(2 * PI * 1000 * it / fs)).toFloat() }
        val l = FloatArray(n) { wl[it] + tone[it] }; val r = FloatArray(n) { wr[it] + tone[it] }
        val refChain = AudioChain(fs).apply { params = off }
        val (rl, _) = run(refChain, l.copyOf(), r.copyOf())
        val chain = AudioChain(fs).apply { params = off.copy(wind = WindMode.AUTO, lowCutHz = 40) }
        val (ol, _) = run(chain, l.copyOf(), r.copyOf())
        val lfRef = bandRms(rl, 2 * fs, n, 40.0, 300.0); val lfOut = bandRms(ol, 2 * fs, n, 40.0, 300.0)
        val tRef = bandRms(rl, 2 * fs, n, 950.0, 1050.0); val tOut = bandRms(ol, 2 * fs, n, 950.0, 1050.0)
        println("::notice::wind: low band ${"%.1f".format(db(lfOut / lfRef))} dB, 1 kHz tone ${"%.2f".format(db(tOut / tRef))} dB, wind level ${"%.2f".format(chain.stats.windLevel)}")
        // 「自動」は消し切らず、低い音とつり合わせる（v0.53.3：下げるのは約 3 dB まで）
        assertTrue("風の低域が減るはず", db(lfOut / lfRef) < -2)
        assertTrue("「自動」は深く下げない", db(lfOut / lfRef) > -6)
        assertTrue("1 kHz の音は 2 dB 以内", abs(db(tOut / tRef)) < 2)
        assertTrue(chain.stats.windLevel > 0.3f)
        // 「強」は今までどおり深く抑える
        val strong = AudioChain(fs).apply { params = off.copy(wind = WindMode.STRONG, lowCutHz = 40) }
        val (sl, _) = run(strong, l.copyOf(), r.copyOf())
        val lfStrong = bandRms(sl, 2 * fs, n, 40.0, 300.0)
        println("::notice::wind strong: low band ${"%.1f".format(db(lfStrong / lfRef))} dB")
        assertTrue("「強」は風の低域が 10 dB 以上減るはず", db(lfStrong / lfRef) < -10)
    }

    @Test fun noWindOnCoherentLowSound() {
        // 正面の低い音（左右同じ）を風と取り違えない
        val n = fs * 4
        val s = lowNoise(n, 4, 0.3, 150.0)
        val chain = AudioChain(fs).apply { params = off.copy(wind = WindMode.AUTO) }
        run(chain, s.copyOf(), s.copyOf())
        println("::notice::coherent low sound: wind level ${"%.2f".format(chain.stats.windLevel)}")
        assertTrue(chain.stats.windLevel < 0.1f)
    }

    @Test fun frontDirectivityReducesSideSound() {
        val n = fs * 4
        val delay = 21   // 0.44 ms（15 cm の真横）
        val side = noise(n + delay, 5, 0.05)
        val front = noise(n, 6, 0.05)
        // 真横だけ
        val sl = FloatArray(n) { side[it + delay] }; val sr = FloatArray(n) { side[it] }
        val fl = front.copyOf(); val fr = front.copyOf()
        // 「前方強調」に当たる位置：広がり 50%・絞り 100%
        fun level(front: Boolean, l: FloatArray, r: FloatArray): Double {
            val c = AudioChain(fs).apply { params = if (front) off.copy(width = 50, focus = 100) else off }
            val (ol, orr) = run(c, l.copyOf(), r.copyOf())
            val m = FloatArray(n) { 0.5f * (ol[it] + orr[it]) }
            return bandRms(m, fs, n, 400.0, 1000.0) + 0 * bandRms(orr, fs, n, 400.0, 1000.0)
        }
        val sideNat = level(false, sl, sr); val sideFront = level(true, sl, sr)
        val frontNat = level(false, fl, fr); val frontFront = level(true, fl, fr)
        val sideDb = db(sideFront / sideNat); val frontDb = db(frontFront / frontNat)
        println("::notice::directivity FRONT: side ${"%.1f".format(sideDb)} dB, front ${"%.1f".format(frontDb)} dB")
        assertTrue("真横は正面より 3 dB 以上弱まるはず", sideDb < frontDb - 3)
        assertTrue("正面は 2 dB 以内", frontDb > -2)
    }

    @Test fun stereoImageIsKept() {
        // 左が 5 サンプル先に届く音：処理（自然・雑音除去・風）の後も相互相関の山は 5 のまま
        val n = fs * 3
        val s = noise(n + 5, 7, 0.1)
        val l = FloatArray(n) { s[it + 5] }; val r = FloatArray(n) { s[it] }
        val chain = AudioChain(fs).apply { params = AudioParams() }
        val (ol, orr) = run(chain, l, r)
        var best = 0; var bestV = -1.0
        for (lag in -20..20) {
            var acc = 0.0
            for (i in fs until n - 20) acc += ol[i] * orr[i + lag].toDouble()
            if (acc > bestV) { bestV = acc; best = lag }
        }
        println("::notice::stereo image: correlation peak at lag $best (expected 5)")
        assertEquals(5, best)
    }

    @Test fun noiseReductionDepthAndTone() {
        val n = fs * 8
        val nl = noise(n, 8, 0.003); val nr = noise(n, 9, 0.003)   // 約 −50 dBFS の背景
        val tone = FloatArray(n) { i -> if (i in 5 * fs until 7 * fs) (0.1 * sin(2 * PI * 700 * i / fs)).toFloat() else 0f }
        val l = FloatArray(n) { nl[it] + tone[it] }; val r = FloatArray(n) { nr[it] + tone[it] }
        val ref = run(AudioChain(fs).apply { params = off }, l.copyOf(), r.copyOf()).first
        val chain = AudioChain(fs).apply { params = off.copy(noise = NoiseMode.MID) }
        val out = run(chain, l.copyOf(), r.copyOf()).first
        val nDb = db(rms(out, 3 * fs, 5 * fs) / rms(ref, 3 * fs, 5 * fs))
        val tDb = db(bandRms(out, 5 * fs + 4800, 7 * fs, 680.0, 720.0) / bandRms(ref, 5 * fs + 4800, 7 * fs, 680.0, 720.0))
        // 揺らぎ（ミュージカルノイズ）：雑音だけの区間の 20 ms ごとの大きさのばらつき [dB]
        val frames = (3 * fs until 5 * fs step 960).map { db(rms(out, it, it + 960)) }
        val mean = frames.average(); val sd = sqrt(frames.map { (it - mean) * (it - mean) }.average())
        val refFrames = (3 * fs until 5 * fs step 960).map { db(rms(ref, it, it + 960)) }
        val rm = refFrames.average(); val rsd = sqrt(refFrames.map { (it - rm) * (it - rm) }.average())
        println("::notice::NR mid: noise ${"%.1f".format(nDb)} dB, tone ${"%.2f".format(tDb)} dB, residual fluctuation ${"%.2f".format(sd)} dB (input ${"%.2f".format(rsd)} dB), depth used ${"%.1f".format(chain.stats.nsDepthDb)}")
        assertTrue("雑音は 6 dB 以上減る", nDb < -6)
        assertTrue("雑音は上限（10 dB）より減らない", nDb > -11.5)
        assertTrue("音は 1.5 dB 以内", abs(tDb) < 1.5)
        assertTrue("揺らぎが大きくなりすぎない", sd < rsd + 1.0)
    }

    @Test fun quietRoomIsNotProcessed() {
        // 雑音の床が −76 dBFS より小さいときは効かせない
        val n = fs * 3
        val chain = AudioChain(fs).apply { params = off.copy(noise = NoiseMode.HIGH) }
        run(chain, noise(n, 10, 0.00005), noise(n, 11, 0.00005))
        assertTrue(chain.stats.nsDepthDb < 0.5f)
    }

    @Test fun limiterKeepsPeaksUnderCeiling() {
        val n = fs
        val l = FloatArray(n) { i -> if (i > fs / 2) (2.0 * sin(2 * PI * 3000 * i / fs)).toFloat() else (0.1 * sin(2 * PI * 3000 * i / fs)).toFloat() }
        val chain = AudioChain(fs).apply { params = off }
        val (ol, _) = run(chain, l.copyOf(), l.copyOf())
        val peak = ol.maxOf { abs(it) }
        println("::notice::limiter: peak ${"%.4f".format(peak)}")
        assertTrue("−1 dBFS を超えない: $peak", peak <= 0.8913f + 0.002f)
    }

    @Test fun clickAtEventIsSuppressed() {
        val n = fs * 3
        val bg = noise(n, 12, 0.002)
        val l = bg.copyOf(); val r = bg.copyOf()
        // 2 秒目に衝撃（操作の時刻つき）、2.5 秒目に同じ衝撃（時刻なし）
        for (at in intArrayOf(2 * fs, 2 * fs + fs / 2)) for (j in 0 until 300) {
            val v = (0.5 * kotlin.math.exp(-j / 40.0) * sin(2 * PI * 2500 * j / fs)).toFloat()
            l[at + j] += v; r[at + j] += v
        }
        val chain = AudioChain(fs).apply { params = off.copy(clickSuppress = true) }
        chain.addEvent(2L * fs)
        val (ol, _) = run(chain, l, r)
        val d = chain.delay
        val withEvent = rms(ol, 2 * fs + d, 2 * fs + d + 600); val noEvent = rms(ol, 2 * fs + fs / 2 + d, 2 * fs + fs / 2 + d + 600)
        println("::notice::click: with event ${"%.1f".format(db(withEvent / noEvent))} dB vs without; counted ${chain.stats.takeClicks()}")
        assertTrue("操作の時刻の衝撃は 10 dB 以上弱まる", db(withEvent / noEvent) < -10)
    }

    @Test fun autoGainRaisesQuietSoundButNotNoise() {
        val n = fs * 10
        // 背景は −83 dBFS（雑音の床の上限 −60 dBFS まで 23 dB の余裕がある）
        val nl = noise(n, 13, 0.00005)
        // 声に似せて 3 Hz で大きさを上下させた音（約 −40 dBFS）。止まっている音は雑音の床として扱われるため
        val tone = FloatArray(n) { i -> if (i >= 4 * fs) (0.02 * sin(2 * PI * 500 * i / fs) * (0.5 + 0.5 * sin(2 * PI * 3 * i / fs))).toFloat() else 0f }
        val l = FloatArray(n) { nl[it] + tone[it] }
        val chain = AudioChain(fs).apply { params = off.copy(gainMode = GainMode.AUTO) }
        val gains = ArrayList<Float>()
        var i = 0
        val b = 480; val bl = FloatArray(b); val br = FloatArray(b); val xl = FloatArray(b); val xr = FloatArray(b)
        while (i < n) { System.arraycopy(l, i, bl, 0, b); System.arraycopy(l, i, br, 0, b); chain.process(bl, br, b, xl, xr); i += b; if (i % fs == 0) gains += chain.stats.gainDb }
        println("::notice::auto gain per second: ${gains.joinToString(" ") { "%.1f".format(it) }}")
        assertTrue("雑音だけの間は上げない", gains[3] < 1f)
        assertTrue("小さな音は上がる", gains.last() > 10f)
    }

    @Test fun monoInputIsDetected() {
        val n = fs * 3
        val s = lowNoise(n, 14, 0.5, 150.0)
        val chain = AudioChain(fs).apply { params = AudioParams() }
        run(chain, s.copyOf(), s.copyOf())
        assertTrue(chain.stats.monoInput)
    }

    @Test fun calibrationLearnsMicDifference() {
        val n = fs * 14
        val l = noise(n, 15, 0.003)
        val rr = noise(n, 16, 0.003)
        // 拡散音らしく左右を少し相関させ、右を 3 dB 低くする
        val r = FloatArray(n) { ((0.5f * l[it] + 0.866f * rr[it]) * 0.708f) }
        val chain = AudioChain(fs).apply { params = off }
        run(chain, l, r)
        val mid = chain.calibration.slice(6..16).average()
        println("::notice::calibration learned ${"%.2f".format(mid)} dB (expected 3.0), ${"%.1f".format(chain.stats.calibSeconds)} s")
        assertEquals(3.0, mid, 0.7)
    }

    @Test fun resamplerRatio() {
        val n = fs * 2
        val src = FloatArray(n * 2) { val i = it / 2; (0.5 * sin(2 * PI * 1000 * i / fs)).toFloat() }
        var p = 0
        val rs = Resampler(2, 1.0001) { out, frames -> val k = minOf(frames, n - p); System.arraycopy(src, p * 2, out, 0, k * 2); p += k; k }
        val out = FloatArray(n * 2 + 1000)
        var got = 0
        val buf = FloatArray(4800 * 2)
        while (true) { val g = rs.read(buf, 4800); if (g == 0) break; System.arraycopy(buf, 0, out, got * 2, g * 2); got += g }
        println("::notice::resampler 100 ppm: in $n frames, out $got frames")
        assertEquals(n / 1.0001, got.toDouble(), 20.0)
        // 振幅はほぼ同じ
        var pk = 0f; for (i in fs until fs + 4800) pk = max(pk, abs(out[i * 2]))
        assertEquals(0.5f, pk, 0.01f)
    }

    @Test fun msDecodesSideByLevelAndKeepsFront() {
        val n = fs * 3
        val delay = 21   // 真横（左）：左のマイクに 0.44 ms 先に届く
        val src = noise(n + delay, 21, 0.05)
        val sl = FloatArray(n) { src[it + delay] }; val sr = FloatArray(n) { src[it] }
        val front = noise(n, 22, 0.05)
        val ms = off.copy(stereo = StereoMode.MS, width = 100, focus = 0)
        fun bandDb(x: FloatArray) = db(bandRms(x, fs, n, 300.0, 1000.0))
        // 真横の音：左右の大きさの差（AB のままだと時間差だけで大きさはほぼ同じ）
        val (al, ar) = run(AudioChain(fs).apply { params = off }, sl.copyOf(), sr.copyOf())
        val (ml, mr) = run(AudioChain(fs).apply { params = ms }, sl.copyOf(), sr.copyOf())
        val abDiff = bandDb(al) - bandDb(ar); val msDiff = bandDb(ml) - bandDb(mr)
        // 正面の音：左右同じ、大きさも変わらない
        val (fl, fr) = run(AudioChain(fs).apply { params = ms }, front.copyOf(), front.copyOf())
        val frontDiff = bandDb(fl) - bandDb(fr)
        val frontGain = bandDb(fl) - db(bandRms(front, fs, n, 300.0, 1000.0))
        // MS のまま：正面の音の S（右）は M（左）よりずっと小さい
        // （左右がまったく同じだとモノラルの入力とみなされ MS のままにしないので、−40 dB の別々の雑音を足す）
        val e1 = noise(n, 23, 0.0005); val e2 = noise(n, 24, 0.0005)
        val (rl, rr) = run(AudioChain(fs).apply { params = ms.copy(msRaw = true) }, FloatArray(n) { front[it] + e1[it] }, FloatArray(n) { front[it] + e2[it] })
        val sRaw = bandDb(rr) - bandDb(rl)
        // 幅 0 はモノラル
        val (zl, zr) = run(AudioChain(fs).apply { params = ms.copy(width = 0) }, sl.copyOf(), sr.copyOf())
        var maxd = 0f; for (i in fs until n) maxd = max(maxd, abs(zl[i] - zr[i]))
        println("::notice::MS: side L-R AB ${"%.1f".format(abDiff)} dB -> MS ${"%.1f".format(msDiff)} dB; front L-R ${"%.2f".format(frontDiff)} dB, front gain ${"%.2f".format(frontGain)} dB; raw S/M (front) ${"%.1f".format(sRaw)} dB; width0 max |L-R| $maxd")
        assertTrue("真横の音は左が大きくなる", msDiff > 6.0 && msDiff > abDiff + 4.0)
        assertTrue("正面は真ん中", abs(frontDiff) < 0.5)
        assertTrue("正面の大きさは変わらない", abs(frontGain) < 1.0)
        assertTrue("正面の音の S は小さい", sRaw < -30.0)
        assertTrue("幅 0 はモノラル", maxd < 1e-5f)
    }

    /** 声に似せた音（3 Hz で大きさを上下）：amp は全振幅 */
    private fun speechLike(n: Int, amp: Double, seed: Long, bgAmp: Double = 0.0003): FloatArray {
        val bg = noise(n, seed, bgAmp)
        return FloatArray(n) { i -> (amp * sin(2 * PI * 500 * i / fs) * (0.5 + 0.5 * sin(2 * PI * 3 * i / fs))).toFloat() + bg[i] }
    }

    @Test fun autoGainTargetsLevelWithinPeakAndNoiseLimits() {
        // 1) 小さい声・大きい声とも −20 dBFS 付近へ（背景はとても静か：−90 dBFS）
        for ((name, amp) in listOf("quiet" to 0.006, "loud" to 0.5)) {
            val n = fs * 14
            val x = speechLike(n, amp, 31, bgAmp = 0.00003)
            val chain = AudioChain(fs).apply { params = off.copy(gainMode = GainMode.AUTO) }
            val (ol, _) = run(chain, x.copyOf(), x.copyOf())
            val outDb = db(rms(ol, 10 * fs, n)) + 3.01
            val inDb = db(rms(x, 10 * fs, n)) + 3.01
            println("::notice::auto $name: in ${"%.1f".format(inDb)} -> out ${"%.1f".format(outDb)} dBFS (gain ${"%.1f".format(chain.stats.gainDb)} dB)")
            // 大きい声は −20 dBFS へ下げる。小さい声は足りない分の半分だけ上げる（遠近を残す）
            val expect = if (inDb > -20.0) -20.0 else inDb + 0.5 * (-20.0 - inDb)
            assertEquals(expect, outDb, 3.0)
        }
        // 2) 背景が −70 dBFS なら、雑音の床が −60 dBFS を超えるほどは上げない（静かな部屋のサーッを持ち上げない）
        val n = fs * 14
        val x = speechLike(n, 0.006, 32, bgAmp = 0.0003)
        val chain = AudioChain(fs).apply { params = off.copy(gainMode = GainMode.AUTO) }
        run(chain, x.copyOf(), x.copyOf())
        val floorOut = chain.stats.noiseDb - chain.stats.nsDepthDb + chain.stats.gainDb
        println("::notice::auto with -70 dBFS background: gain ${"%.1f".format(chain.stats.gainDb)} dB, noise floor after gain ${"%.1f".format(floorOut)} dBFS")
        assertTrue("雑音の床は −60 dBFS 以下", floorOut < -59f)
        // 3) 静かな所で上げたあと急に大きな音：その場で下げ、リミッターで −1 dBFS に収まる
        val m = fs * 10
        val y = speechLike(m, 0.006, 33, bgAmp = 0.00003)
        for (i in 7 * fs until 7 * fs + fs / 2) y[i] += (0.9 * sin(2 * PI * 300 * i / fs)).toFloat()
        val c2 = AudioChain(fs).apply { params = off.copy(gainMode = GainMode.AUTO) }
        val (yl, _) = run(c2, y.copyOf(), y.copyOf())
        val pk = (6 * fs until m).maxOf { abs(yl[it]) }
        println("::notice::auto sudden loud: peak ${"%.3f".format(pk)}")
        assertTrue("急に大きな音でも −1 dBFS を超えない", pk <= 0.8913f + 0.002f)
    }

    @Test fun loudSteadyAmbienceIsNotTreatedAsHiss() {
        // 車の走る音のような、2 本でそろった低い連続音（−40 dBFS 前後、少しずつ大きくなる）。
        // 自動の音量で下げ過ぎない・「弱」の雑音除去で消さない・風の「自動」で低域を切らない（v0.53.1）
        val n = fs * 12
        val rnd = java.util.Random(41)
        // 200 Hz の 1 次の低域通過（車のゴーという音）
        val a = kotlin.math.exp(-2 * PI * 200.0 / fs).toFloat(); var y = 0f
        val base = FloatArray(n) { y = a * y + (1 - a) * (rnd.nextGaussian() * 0.3).toFloat(); y }
        val l = FloatArray(n) { base[it] * (0.5f + 0.5f * it / n) }
        val r = FloatArray(n) { if (it >= 10) l[it - 10] else 0f }   // 約 7 cm 分の時間差
        val chain = AudioChain(fs).apply { params = AudioParams(gainMode = GainMode.AUTO, noise = NoiseMode.LOW, wind = WindMode.AUTO, lowCutHz = 40, clickSuppress = false) }
        val (ol, _) = run(chain, l.copyOf(), r.copyOf())
        val inDb = db(rms(l, 9 * fs, 11 * fs)); val outDb = db(rms(ol, 9 * fs, 11 * fs))
        println("::notice::steady ambience: in ${"%.1f".format(inDb)} out ${"%.1f".format(outDb)} gain ${"%.1f".format(chain.stats.gainDb)} ns ${"%.1f".format(chain.stats.nsDepthDb)} wind ${"%.2f".format(chain.stats.windLevel)}")
        assertTrue("周りの大きな音を理由に下げない", chain.stats.gainDb > -1f)
        assertTrue("「弱」はサーッという音だけ", chain.stats.nsDepthDb < 1f)
        assertTrue("低い音を残す", outDb > inDb - 3.0)
    }

    @Test fun msDoesNotBoostIncoherentLowSound() {
        // 風・マイクのサーッという音のように 2 本で似ていない低い音は、MS の S の持ち上げ（最大 ×4）を受けない（v0.53.5）
        val n = fs * 6
        val wl = lowNoise(n, 7, 0.02, 300.0); val wr = lowNoise(n, 8, 0.02, 300.0)
        val ab = AudioChain(fs).apply { params = off.copy(stereo = StereoMode.AB) }
        val ms = AudioChain(fs).apply { params = off.copy(stereo = StereoMode.MS) }
        val (al, ar) = run(ab, wl.copyOf(), wr.copyOf())
        val (ml, mr) = run(ms, wl.copyOf(), wr.copyOf())
        val side = { l: FloatArray, r: FloatArray -> bandRms(FloatArray(n) { 0.5f * (l[it] - r[it]) }, 2 * fs, n, 80.0, 300.0) }
        val d = db(side(ml, mr) / side(al, ar))
        println("::notice::MS incoherent low: side 80-300 Hz MS vs AB ${"%.1f".format(d)} dB")
        assertTrue("似ていない低い音を S で持ち上げない", d < 2.0)
    }

    @Test fun msDoesNotSpreadMicMismatchToSides() {
        // 2 本の低い音の感度が 8 dB 違う（正面の音でも L≠R）。その差が S に漏れても、持ち上げて M より大きくしない（v0.54.1）。
        // 直す前は S が M より 4 dB 大きくなり、正面の声の低い成分が左右に逆向きに広がってこもった
        val n = fs * 6
        val x = lowNoise(n, 11, 0.05, 400.0)
        val l = x.copyOf(); val r = FloatArray(n) { 0.4f * x[it] }
        val ms = AudioChain(fs).apply { params = off.copy(stereo = StereoMode.MS) }
        val (ol, or) = run(ms, l, r)
        val m = FloatArray(n) { 0.5f * (ol[it] + or[it]) }; val sd = FloatArray(n) { 0.5f * (ol[it] - or[it]) }
        val d = db(bandRms(sd, 2 * fs, n, 120.0, 400.0) / bandRms(m, 2 * fs, n, 120.0, 400.0))
        println("::notice::MS mic mismatch: S/M 120-400 Hz ${"%.1f".format(d)} dB (raw −7.4 dB)")
        assertTrue("S は M の 0.7 倍まで", d < -2.5)
    }
}
