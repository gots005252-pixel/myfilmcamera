package com.myfilmcamera.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 浮動小数点 ↔ 24 bit・16 bit（リトルエンディアン、詰めて並べる）。丸めるときは三角分布のディザ */
class Pcm {
    private var seed = 0x2545F491L

    private fun rnd(): Float {
        seed = (seed * 6364136223846793005L + 1442695040888963407L)
        return ((seed ushr 40).toInt() and 0xFFFFFF) / 16777216f
    }

    /** 三角分布（−1〜+1 LSB） */
    private fun tpdf(): Float = rnd() - rnd()

    fun to24(x: Float, out: ByteArray, at: Int) {
        val v = (x * 8388607f + tpdf()).roundToInt().coerceIn(-8388608, 8388607)
        out[at] = v.toByte(); out[at + 1] = (v shr 8).toByte(); out[at + 2] = (v shr 16).toByte()
    }

    fun to16(x: Float): Short = (x * 32767f + tpdf()).roundToInt().coerceIn(-32768, 32767).toShort()

    companion object {
        fun from24(b: ByteArray, at: Int): Float {
            val v = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or (b[at + 2].toInt() shl 16)
            return v / 8388608f
        }

        /** 24 bit の整数（リトルエンディアン 3 バイト）を 16 bit に、ディザをかけて丸める */
        fun shortFrom24(b: ByteArray, at: Int, pcm: Pcm): Short = pcm.to16(from24(b, at))
    }
}

/**
 * 一定の比で標本化周波数を変える（音の時計と映像の時計のずれを打ち消す）。
 * ratio = 入力の実際の速さ ÷ 出力の速さ（例：入力が 50 ppm 速ければ 1.00005）。
 * 窓付き sinc（16 タップ・位相 512 段の線形補間）。ratio = 1 ならそのまま通す。
 * 入力は [source]（インターリーブ、戻り値は読めたフレーム数、0 で終わり）から順に読む。
 */
class Resampler(private val channels: Int, val ratio: Double, private val source: (FloatArray, Int) -> Int) {
    private val taps = 16
    private val phases = 512
    private val table: FloatArray
    private val bypass = abs(ratio - 1.0) < 1e-9
    private val histLen = 8192
    private val hist = FloatArray(histLen * channels)
    /** hist の中の有効なフレーム数と、その先頭の入力の位置 */
    private var have = 0
    private var histStart = 0L
    private var pos = 0.0          // 次に出すフレームの入力の位置
    private var eof = false
    private val tmp = FloatArray(4096 * channels)

    init {
        val cutoff = 0.97
        table = FloatArray((phases + 1) * taps)
        for (p in 0..phases) for (t in 0 until taps) {
            val x = (t - taps / 2 + 1) - p.toDouble() / phases   // 中心からの距離
            val s = if (abs(x) < 1e-9) cutoff else sin(PI * cutoff * x) / (PI * x)
            val w = kaiser(x / (taps / 2.0), 8.0)
            table[p * taps + t] = (s * w).toFloat()
        }
    }

    private fun kaiser(x: Double, beta: Double): Double {
        if (abs(x) >= 1.0) return 0.0
        return bessel0(beta * sqrt(1 - x * x)) / bessel0(beta)
    }

    private fun bessel0(x: Double): Double {
        var sum = 1.0; var term = 1.0; var k = 1
        while (term > 1e-12 * sum) { term *= (x / (2 * k)) * (x / (2 * k)); sum += term; k++ }
        return sum
    }

    /** 最大 frames フレームを out（インターリーブ）に書き、書いた数を返す。0 = 終わり */
    fun read(out: FloatArray, frames: Int): Int {
        if (bypass) return source(out, frames)
        var done = 0
        while (done < frames) {
            val base = floor(pos).toLong()
            val need = base + taps / 2 + 1   // この位置の計算に要る最後の入力 +1
            while (!eof && histStart + have < need) refill()
            if (histStart + have < need && eof) {
                if (base >= histStart + have) break
            }
            val frac = pos - base
            val pf = frac * phases
            val pi = pf.toInt().coerceAtMost(phases - 1)
            val pw = (pf - pi).toFloat()
            for (c in 0 until channels) {
                var acc = 0f
                for (t in 0 until taps) {
                    val idx = base - taps / 2 + 1 + t
                    val v = if (idx < histStart || idx >= histStart + have) 0f else hist[((idx - histStart).toInt()) * channels + c]
                    val k = table[pi * taps + t] * (1 - pw) + table[(pi + 1) * taps + t] * pw
                    acc += v * k
                }
                out[done * channels + c] = acc
            }
            done++
            pos += ratio
        }
        return done
    }

    private fun refill() {
        // 古い分を捨てる（今の位置より taps 前までは残す）
        val keepFrom = maxOf(histStart, floor(pos).toLong() - taps)
        val drop = (keepFrom - histStart).toInt()
        if (drop > 0) {
            System.arraycopy(hist, drop * channels, hist, 0, (have - drop) * channels)
            have -= drop; histStart += drop
        }
        val room = minOf(histLen - have, tmp.size / channels)
        if (room <= 0) return
        val got = source(tmp, room)
        if (got <= 0) { eof = true; return }
        System.arraycopy(tmp, 0, hist, have * channels, got * channels)
        have += got
    }
}
