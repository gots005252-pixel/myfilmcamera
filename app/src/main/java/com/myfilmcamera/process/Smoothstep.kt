package com.myfilmcamera.process

/** a で 0、b で 1 になめらかにつなぐ（3 次のエルミート）。NR・シャープ・時間方向の重みと、プレビューの補正で共通 */
fun smoothstep(a: Float, b: Float, x: Float): Float {
    val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
