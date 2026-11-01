package com.myfilmcamera.audio.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 実数の FFT（大きさ n は 2 のべき）。n/2 点の複素 FFT に詰めて計算する。
 * 結果は re[0..n/2]・im[0..n/2]（n/2+1 本のビン）。
 */
class Fft(val n: Int) {
    private val half = n / 2
    private val bits = Integer.numberOfTrailingZeros(half)
    private val rev = IntArray(half) { Integer.reverse(it) ushr (32 - bits) }
    private val cosT = FloatArray(half / 2) { cos(-2.0 * PI * it / half).toFloat() }
    private val sinT = FloatArray(half / 2) { sin(-2.0 * PI * it / half).toFloat() }
    /** 実数→複素の分け方に使う回転（e^{-i 2πk/n}） */
    private val wr = FloatArray(half + 1) { cos(-2.0 * PI * it / n).toFloat() }
    private val wi = FloatArray(half + 1) { sin(-2.0 * PI * it / n).toFloat() }
    private val zr = FloatArray(half)
    private val zi = FloatArray(half)

    init { require(n >= 4 && n and (n - 1) == 0) }

    /** 時間領域 x[0..n) → re, im [0..n/2] */
    fun forward(x: FloatArray, re: FloatArray, im: FloatArray) {
        for (i in 0 until half) { zr[i] = x[2 * i]; zi[i] = x[2 * i + 1] }
        complex(zr, zi, inverse = false)
        // 詰めた複素の結果を、実数の n 点の結果に直す
        for (k in 0..half) {
            val k1 = if (k == half) 0 else k
            val k2 = if (k == 0) 0 else half - k
            val ar = zr[k1]; val ai = zi[k1]
            val br = zr[k2]; val bi = -zi[k2]          // conj(Z[n/2-k])
            val er = 0.5f * (ar + br); val ei = 0.5f * (ai + bi)     // 偶数の成分
            val orr = 0.5f * (ai - bi); val oi = -0.5f * (ar - br)   // 奇数の成分（-i/2 (A - B)）
            re[k] = er + wr[k] * orr - wi[k] * oi
            im[k] = ei + wr[k] * oi + wi[k] * orr
        }
    }

    /** re, im [0..n/2] → 時間領域 x[0..n)（1/n で割る） */
    fun inverse(re: FloatArray, im: FloatArray, x: FloatArray) {
        for (k in 0 until half) {
            val ar = re[k]; val ai = im[k]
            val br = re[half - k]; val bi = -im[half - k]     // conj(X[n/2-k])
            val er = 0.5f * (ar + br); val ei = 0.5f * (ai + bi)
            // 奇数の成分 = (A - B)/2 · e^{+i 2πk/n}
            val dr = 0.5f * (ar - br); val di = 0.5f * (ai - bi)
            val orr = dr * wr[k] + di * wi[k]     // × conj(w)
            val oi = di * wr[k] - dr * wi[k]
            // Z = E + i O
            zr[k] = er - oi
            zi[k] = ei + orr
        }
        complex(zr, zi, inverse = true)
        val s = 1f / half
        for (i in 0 until half) { x[2 * i] = zr[i] * s; x[2 * i + 1] = zi[i] * s }
    }

    private fun complex(r: FloatArray, i: FloatArray, inverse: Boolean) {
        for (a in 0 until half) {
            val b = rev[a]
            if (b > a) {
                var t = r[a]; r[a] = r[b]; r[b] = t
                t = i[a]; i[a] = i[b]; i[b] = t
            }
        }
        var size = 2
        while (size <= half) {
            val h = size / 2
            val step = half / size
            var start = 0
            while (start < half) {
                var k = 0
                for (j in start until start + h) {
                    val c = cosT[k]
                    val s = if (inverse) -sinT[k] else sinT[k]
                    val l = j + h
                    val tr = r[l] * c - i[l] * s
                    val ti = r[l] * s + i[l] * c
                    r[l] = r[j] - tr; i[l] = i[j] - ti
                    r[j] += tr; i[j] += ti
                    k += step
                }
                start += size
            }
            size *= 2
        }
    }
}
