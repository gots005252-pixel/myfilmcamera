package com.myfilmcamera.camera

import kotlin.math.abs
import kotlin.math.hypot

/** 顔 1 つ。位置と大きさは映像全体に対する割合（0〜1、左上原点）。eyes は目の中心（端末が出さなければ空） */
data class FaceBox(val cx: Float, val cy: Float, val w: Float, val h: Float, val eyes: List<Pair<Float, Float>> = emptyList()) {
    val area: Float get() = w * h
}

/**
 * 端末の顔検出の結果（コマごと）から、露出とピントを合わせる主な顔を決める。
 * 大きく、中央に近い顔を選ぶ。隣の顔へ行き来しないよう、いまの顔より SWITCH 倍勝る顔が出たときだけ替える。
 * 検出は 1〜数コマ抜けることがあるので、HOLD_MS の間は前の位置を保つ
 */
class FaceTracker {
    var faces: List<FaceBox> = emptyList()
        private set
    var main: FaceBox? = null
        private set
    private var seenMs = 0L

    fun update(found: List<FaceBox>, nowMs: Long) {
        if (found.isEmpty()) {
            if (nowMs - seenMs > HOLD_MS) reset()
            return
        }
        faces = found
        seenMs = nowMs
        val best = found.maxBy(::score)
        val prev = main
        // いまの顔の続き：中心が顔の幅ほども動いていない、いちばん近い顔
        val same = prev?.let { p -> found.minBy { dist(it, p) }.takeIf { dist(it, p) < maxOf(p.w, p.h) } }
        val next = if (same == null || score(best) > SWITCH * score(same)) best else same
        // 検出の枠の細かい揺れをならす（別の顔に替わったときはすぐ移す）
        main = if (prev != null && next === same) next.copy(
            cx = mix(prev.cx, next.cx), cy = mix(prev.cy, next.cy), w = mix(prev.w, next.w), h = mix(prev.h, next.h),
        ) else next
    }

    fun reset() { faces = emptyList(); main = null }

    companion object {
        const val HOLD_MS = 600L
        private const val SWITCH = 1.4f
        private fun mix(a: Float, b: Float) = a + (b - a) * 0.4f
        private fun dist(a: FaceBox, b: FaceBox) = hypot(a.cx - b.cx, a.cy - b.cy)
        private fun score(f: FaceBox) = f.area * (1f - 0.6f * (hypot(f.cx - 0.5f, f.cy - 0.5f) / 0.707f).coerceAtMost(1f))

        /** AF の範囲を送り直すほど動いたか（毎コマ送ると AF が落ち着かない） */
        fun moved(from: FaceBox?, to: FaceBox?): Boolean {
            if (from == null || to == null) return from !== to
            return abs(from.cx - to.cx) > 0.25f * from.w || abs(from.cy - to.cy) > 0.25f * from.h || to.w > 1.25f * from.w || to.w < 0.8f * from.w
        }

        /**
         * センサー全面の座標（0〜1）→ 画面に映す映像の座標（0〜1）。focusAt（タッチ AF）の逆。
         * @param rel センサーの向き − 画面の回転 [度]
         * @param k センサーの縦横比 ÷ 映像の縦横比（16:9 の映像は上下が切れている）
         */
        fun sensorToView(sx: Float, sy: Float, rel: Int, k: Float): Pair<Float, Float> {
            val (x, y) = when (rel) {
                90 -> 1f - sy to sx
                180 -> 1f - sx to 1f - sy
                270 -> sy to 1f - sx
                else -> sx to sy
            }
            return x to 0.5f + (y - 0.5f) / k
        }

        fun toView(f: FaceBox, rel: Int, k: Float): FaceBox {
            val (cx, cy) = sensorToView(f.cx, f.cy, rel, k)
            val turned = rel == 90 || rel == 270
            return FaceBox(cx, cy, if (turned) f.h else f.w, (if (turned) f.w else f.h) / k, f.eyes.map { sensorToView(it.first, it.second, rel, k) })
        }
    }
}
