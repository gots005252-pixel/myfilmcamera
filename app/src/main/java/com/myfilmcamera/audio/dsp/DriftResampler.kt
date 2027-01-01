package com.myfilmcamera.audio.dsp

/**
 * ステレオの音を、ごくわずかに（±MAX）速く・遅く読み直す。イヤホンで聞く音だけに使う。
 * 録る側と鳴らす側の時計のずれを、音を捨てる・無音を足す（プチッと鳴る）代わりに、これで吸う
 */
class DriftResampler {
    private var x = FloatArray(0)
    private val tail = FloatArray(6)   // 前の回の最後の 3 フレーム
    private var pos = 1.0
    var out = FloatArray(0)
        private set

    fun reset() { tail.fill(0f); pos = 1.0 }

    /** @param ratio 入力をどれだけ速く読むか（1 より大きい = 出力が短い）。書けたフレーム数を返す。中身は out */
    fun process(buf: FloatArray, frames: Int, ratio: Double): Int {
        val r = ratio.coerceIn(1 - MAX, 1 + MAX)
        val n = frames + 3
        if (x.size < n * 2) x = FloatArray(n * 2)
        if (out.size < (frames + 8) * 2 + frames / 50) out = FloatArray((frames + 8) * 2 + frames / 50)
        tail.copyInto(x)
        buf.copyInto(x, 6, 0, frames * 2)
        var k = 0
        while (pos.toInt() + 2 < n) {
            val i = pos.toInt()
            val t = (pos - i).toFloat()
            for (c in 0..1) {
                val a = x[2 * i - 2 + c]; val b = x[2 * i + c]; val d = x[2 * i + 2 + c]; val e = x[2 * i + 4 + c]
                // 3 次（Catmull-Rom）
                out[2 * k + c] = b + 0.5f * t * (d - a + t * (2 * a - 5 * b + 4 * d - e + t * (3 * (b - d) + e - a)))
            }
            k++
            pos += r
        }
        pos -= frames
        x.copyInto(tail, 0, frames * 2, n * 2)
        return k
    }

    companion object { const val MAX = 0.004 }
}
