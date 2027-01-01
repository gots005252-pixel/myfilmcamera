package com.myfilmcamera.scan3d

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 3D スキャンの速いシャッター（v0.73.0）。ARCore の共有カメラで露出をアプリが決めるときの計算だけ（Android に依存しない）。
 *
 * 露出量 E = 露出時間 [s] × ISO を、シャッター TARGET_S（1/250 s）を目標に振り分ける。
 * ISO の上限は ARCore の自動露出が選んだ ISO の ISO_GAIN_MAX 倍（引継書：感度は 5 倍までは照合の数が落ちない）。
 * 上限に当たったら、そのぶんだけシャッターを遅くする（最長 MAX_S）。それでも暗ければ暗いまま撮る（v0.79.1）。
 */
object ScanShutter {
    /** 目標のシャッター。横 1920 で 600 px/s（ふつうに回る速さ）のとき約 2.4 px のぶれ */
    const val TARGET_S = 1f / 250
    const val MIN_S = 1f / 2000
    /** 30 fps の 1 コマより長くしない */
    const val MAX_S = 1f / 30
    const val ISO_GAIN_MAX = 5f
    /** ISO の上限の下限・上限（自動の ISO がごく低い・高いとき） */
    const val ISO_CAP_MIN = 200f
    const val ISO_CAP_MAX = 3200f
    data class Plan(val timeS: Float, val iso: Int)

    /** 自動露出の ISO から、速いシャッターのときの ISO の上限を決める */
    fun isoCap(autoIso: Float, isoMax: Int): Float =
        min((autoIso * ISO_GAIN_MAX).coerceIn(ISO_CAP_MIN, ISO_CAP_MAX), isoMax.toFloat())

    /** 露出量 e を、シャッターと ISO に振り分ける */
    fun split(e: Float, isoMin: Int, isoMax: Int, cap: Float, tMinDev: Float = MIN_S, tMaxDev: Float = MAX_S): Plan {
        val tLo = max(MIN_S, tMinDev); val tHi = min(MAX_S, tMaxDev)
        var t = TARGET_S.coerceIn(tLo, tHi)
        var iso = e / t
        if (iso > cap) { iso = cap; t = (e / iso).coerceAtMost(tHi) }
        // v0.79.1：一番遅いシャッターでも足りないときも ISO の上限は超えない（暗く写し、明るさは仕上げの色合わせで戻す）。
        // 旧：機器の上限（実機 7276）まで上げ、ノイズ除去なしの静止画が照合・色を荒らしていた
        if (iso < isoMin) { iso = isoMin.toFloat(); t = (e / iso).coerceIn(tLo, tHi) }
        return Plan(t, kotlin.math.round(iso).toInt().coerceIn(isoMin, isoMax))
    }
}

/** 静止画の露出と姿勢（v0.75.0、Android に依存しない） */
object ScanStill {
    /** 物の明るさの目標（8 bit の Y の中央値） */
    const val TARGET_LUMA = 100f
    /** プレビューからの露出の倍率の範囲（−2 EV〜＋4 EV） */
    const val RATIO_MIN = 0.25f
    const val RATIO_MAX = 16f

    /** プレビューの露出量 eFrame（露出時間 × ISO）と物の明るさ yObj から、静止画の露出量 */
    fun exposure(eFrame: Float, yObj: Float, yHi: Float = -1f): Float {
        var r = Math.pow((TARGET_LUMA / yObj.coerceAtLeast(4f)).toDouble(), 2.2).toFloat().coerceIn(RATIO_MIN, RATIO_MAX)
        // v0.77.0：物のまわり（箱の写る範囲）の明るい側（90%）が HI_LUMA を超えないように上げ幅を抑える。
        // 実機 Scan_20261213_203446 は +4 EV で静止画の 70〜90% が白とびし、照合も色合わせもできなかった
        if (yHi > 0f) r = min(r, max(1f, Math.pow((HI_LUMA / yHi).toDouble(), 2.2).toFloat()))
        return eFrame * r
    }

    /** 静止画で白とびさせない明るさの上限（8 bit の Y） */
    const val HI_LUMA = 225f

    /** 直方体 lo〜hi の 8 隅を写した範囲 [u0, v0, u1, v1]（画像の幅・高さに対する割合）。写っていなければ null */
    fun rect(w: Int, h: Int, pose: Pose, fx: Float, fy: Float, cx: Float, cy: Float, lo: FloatArray, hi: FloatArray): FloatArray? {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        val c = FloatArray(3)
        for (i in 0 until 8) {
            pose.toCam(if (i and 1 == 0) lo[0] else hi[0], if (i and 2 == 0) lo[1] else hi[1], if (i and 4 == 0) lo[2] else hi[2], c)
            if (c[2] <= 0.05f) return null
            val u = fx * c[0] / c[2] + cx; val v = fy * c[1] / c[2] + cy
            x0 = minOf(x0, u); x1 = maxOf(x1, u); y0 = minOf(y0, v); y1 = maxOf(y1, v)
        }
        return floatArrayOf(x0 / w, y0 / h, x1 / w, y1 / h)
    }

    /** 範囲 r のまん中 share（縦横とも）の Y の、明るさの順で q の所（0.5＝中央値）。狭すぎれば -1。y は w×h の Y（NV21 の先頭） */
    fun luma(y: ByteArray, w: Int, h: Int, r: FloatArray, share: Float, q: Float): Float {
        val dx = (r[2] - r[0]) * (1 - share) / 2; val dy = (r[3] - r[1]) * (1 - share) / 2
        val ax = ((r[0] + dx) * w).toInt().coerceIn(0, w - 1); val bx = ((r[2] - dx) * w).toInt().coerceIn(0, w - 1)
        val ay = ((r[1] + dy) * h).toInt().coerceIn(0, h - 1); val by = ((r[3] - dy) * h).toInt().coerceIn(0, h - 1)
        if (bx - ax < 4 || by - ay < 4) return -1f
        val hist = IntArray(256); var n = 0
        for (yy in ay..by step 4) for (xx in ax..bx step 4) { hist[y[yy * w + xx].toInt() and 255]++; n++ }
        var acc = 0; for (i in 0 until 256) { acc += hist[i]; if (acc >= n * q) return i.toFloat() }
        return -1f
    }

    /** 範囲 r の物を、露出量 e で写した絵 y から、欲しい露出量（まん中の半分の中央値を TARGET_LUMA に、範囲全体の 90 % 点は HI_LUMA まで） */
    fun want(y: ByteArray, w: Int, h: Int, r: FloatArray, e: Float): Float {
        val m = luma(y, w, h, r, 0.5f, 0.5f); return if (m < 0) -1f else exposure(e, m, luma(y, w, h, r, 1f, 0.9f))
    }

    /**
     * 静止画の姿勢：同じ写真の CPU 画像の姿勢を調整で直した分（baC と arC の差）を、静止画の ARCore の姿勢 arS にも当てる。
     * R' = Rb Rc^T Rs、t' = Rb Rc^T (ts − tc) + tb
     */
    fun transfer(baC: Pose, arC: Pose, arS: Pose): Pose {
        val a = baC.r; val c = arC.r; val s = arS.r
        // m = Rb Rc^T
        val m = FloatArray(9)
        for (i in 0 until 3) for (j in 0 until 3) m[i * 3 + j] = a[i * 3] * c[j * 3] + a[i * 3 + 1] * c[j * 3 + 1] + a[i * 3 + 2] * c[j * 3 + 2]
        val r = FloatArray(9)
        for (i in 0 until 3) for (j in 0 until 3) r[i * 3 + j] = m[i * 3] * s[j] + m[i * 3 + 1] * s[3 + j] + m[i * 3 + 2] * s[6 + j]
        val d = floatArrayOf(arS.t[0] - arC.t[0], arS.t[1] - arC.t[1], arS.t[2] - arC.t[2])
        val t = FloatArray(3) { i -> m[i * 3] * d[0] + m[i * 3 + 1] * d[1] + m[i * 3 + 2] * d[2] + baC.t[i] }
        return Pose(r, t)
    }
}

/**
 * 静止画の露出をそろえる（v0.135.0、Android に依存しない）。1 枚ずつ合わせると、黒いスピーカーで 1.1 段、岩で 0.85 段ばらつき、
 * 同じ所の明るさが写真ごとに変わる。写し終えた静止画で測った「欲しい露出量」の直近 WINDOW 枚の中央値を、HOLD 段までは動かさずに使う
 * （記録での見積もり：切り替え 1〜3 回、ばらつき 0.46・0.35 段）。大きく外れる 1 枚だけは、その写真の欲しい量に寄せる
 */
class ScanExposure {
    private val want = ArrayDeque<Float>(); private val bias = ArrayDeque<Float>()   // log2
    private var held = Float.NaN
    var moved = 0; private set
    private fun med(d: ArrayDeque<Float>) = d.sorted()[d.size / 2]
    private fun log2(x: Float) = ln(x) / ln(2f)

    /** 次の静止画の露出量。w：プレビューで見積もった欲しい量（プレビューの階調は端末まかせなので、静止画で測った分だけ直す） */
    @Synchronized fun next(w: Float): Float {
        if (!(w > 0f) || want.isEmpty()) return w
        val m = med(want); if (held.isNaN() || kotlin.math.abs(m - held) > HOLD) { held = m; moved++ }
        val g = log2(w) + med(bias)
        return 2f.pow(held.coerceIn(g - DARK, g + BRIGHT))
    }

    /** 撮った静止画で測った欲しい露出量 t と、同じ写真をプレビューから見積もったときの量 w */
    @Synchronized fun seen(w: Float, t: Float) {
        if (!(w > 0f) || !(t > 0f)) return
        want.addLast(log2(t)); bias.addLast(log2(t / w))
        while (want.size > WINDOW) { want.removeFirst(); bias.removeFirst() }
    }

    companion object { const val WINDOW = 15; const val HOLD = 0.7f; const val DARK = 1.5f; const val BRIGHT = 1f }
}
