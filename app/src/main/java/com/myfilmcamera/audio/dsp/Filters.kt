package com.myfilmcamera.audio.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 2 次の IIR（直接形 II 転置）。係数は a0 で割ってある */
class Biquad {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
    private var z1 = 0.0; private var z2 = 0.0

    fun process(x: Float): Float {
        val xd = x.toDouble()
        val y = b0 * xd + z1
        z1 = b1 * xd - a1 * y + z2
        z2 = b2 * xd - a2 * y
        return y.toFloat()
    }

    fun reset() { z1 = 0.0; z2 = 0.0 }

    /** 2 次のバターワースの低域カット */
    fun highPass(fc: Double, fs: Double) = set(fc, fs, 1 / sqrt(2.0)) { _, cw -> doubleArrayOf((1 + cw) / 2, -(1 + cw), (1 + cw) / 2) }

    /** ノッチ（その周波数だけ削る） */
    fun notch(fc: Double, fs: Double, q: Double) = set(fc, fs, q) { _, cw -> doubleArrayOf(1.0, -2 * cw, 1.0) }

    private fun set(fc: Double, fs: Double, q: Double, b: (Double, Double) -> DoubleArray) {
        val w = 2 * PI * fc / fs
        val cw = cos(w)
        val alpha = sin(w) / (2 * q)
        val a0 = 1 + alpha
        val bb = b(w, cw)
        b0 = bb[0] / a0; b1 = bb[1] / a0; b2 = bb[2] / a0
        a1 = -2 * cw / a0; a2 = (1 - alpha) / a0
    }
}

/**
 * 電源のハム（50/60 Hz と倍音）の見張りと除去。
 * 1 秒ごとに 50・60 Hz とその両隣の強さを測り、15 dB 以上の山が 10 秒続いたら、
 * 基本と倍音（1 kHz まで、最大 6 本）を細いノッチで削る。10 秒続けて山が消えたら外す。
 */
class HumRemover(private val fs: Double) {
    private val ch = 2
    private val notches = Array(ch) { Array(6) { Biquad() } }
    private var nNotch = 0
    /** 削っている基本の周波数（0 = 削っていない） */
    var activeHz = 0
        private set
    private var candidate = 0
    private var streak = 0
    private val probes = doubleArrayOf(50.0, 60.0, 43.0, 57.0, 67.0)
    private val s1 = DoubleArray(probes.size); private val s2 = DoubleArray(probes.size)
    private val coef = DoubleArray(probes.size) { 2 * cos(2 * PI * probes[it] / fs) }
    private var count = 0
    private val block = fs.toInt()

    /** L・R を同じ位置で受け取り、ハムを削る（enabled = false なら見張りだけ） */
    fun process(l: FloatArray, r: FloatArray, n: Int, enabled: Boolean) {
        for (i in 0 until n) {
            val m = 0.5 * (l[i] + r[i])
            for (p in probes.indices) { val s0 = m + coef[p] * s1[p] - s2[p]; s2[p] = s1[p]; s1[p] = s0 }
            if (++count >= block) decide()
            if (enabled && nNotch > 0) {
                var a = l[i]; var b = r[i]
                for (k in 0 until nNotch) { a = notches[0][k].process(a); b = notches[1][k].process(b) }
                l[i] = a; r[i] = b
            }
        }
    }

    private fun decide() {
        val pw = DoubleArray(probes.size) { s1[it] * s1[it] + s2[it] * s2[it] - coef[it] * s1[it] * s2[it] }
        s1.fill(0.0); s2.fill(0.0); count = 0
        val ref = (pw[2] + pw[3] + pw[4]) / 3 + 1e-12
        val hum = when {
            pw[1] > 30 * ref && pw[1] >= pw[0] -> 60
            pw[0] > 30 * ref -> 50
            else -> 0
        }
        if (hum == candidate) streak++ else { candidate = hum; streak = 1 }
        if (streak >= 10 && candidate != activeHz) setActive(candidate)
    }

    private fun setActive(hz: Int) {
        activeHz = hz
        nNotch = if (hz == 0) 0 else minOf(6, 1000 / hz)
        for (c in 0 until ch) for (k in 0 until nNotch) { notches[c][k].notch(hz * (k + 1.0), fs, 30.0); notches[c][k].reset() }
    }
}
