package com.myfilmcamera.lens

import java.util.Locale
import kotlin.math.abs

/**
 * レンズの歪み（実測の校正値）。カメラ（物理カメラ）ごとに1つ。
 *
 * 座標：校正した写真（センサーの向きのまま・4:3 全面）の左上を原点に、横幅を 1 とする。
 * 縦は 0〜aspect（= 縦÷横）。fx・fy・cx・cy もこの単位（OpenCV の値を横幅の画素数で割ったもの）。
 * 歪みは OpenCV と同じ（k1・k2・k3 が放射、p1・p2 が接線）。
 *
 * QR の文字：MFCLENS1;dev=…;cam=…;z=…;off=1;a=…;fx=…;fy=…;cx=…;cy=…;k1=…;k2=…;k3=…;p1=…;p2=…;rms=…
 */
data class LensProfile(
    /** 端末の機種（Build.MODEL）。別の機種の値は使わない */
    val device: String,
    /** 物理カメラの ID（論理カメラしかないときは "-"） */
    val cam: String,
    /** 校正した時のズーム倍率（このカメラの全面が写る倍率） */
    val zoom: Float,
    /** 本体の歪み補正を切って校正したか（使う時も同じにする） */
    val ispOff: Boolean,
    val aspect: Double,
    val fx: Double, val fy: Double, val cx: Double, val cy: Double,
    val k1: Double, val k2: Double, val k3: Double, val p1: Double, val p2: Double,
    /** 校正の誤差 [px]（参考） */
    val rms: Double = Double.NaN,
) {
    fun encode(): String = buildString {
        fun d(v: Double) = String.format(Locale.US, "%.6g", v)
        append(PREFIX).append(";dev=").append(device.replace(";", "")).append(";cam=").append(cam)
        append(";z=").append(String.format(Locale.US, "%.4f", zoom)).append(";off=").append(if (ispOff) 1 else 0)
        append(";a=").append(d(aspect))
        append(";fx=").append(d(fx)).append(";fy=").append(d(fy)).append(";cx=").append(d(cx)).append(";cy=").append(d(cy))
        append(";k1=").append(d(k1)).append(";k2=").append(d(k2)).append(";k3=").append(d(k3))
        append(";p1=").append(d(p1)).append(";p2=").append(d(p2))
        if (!rms.isNaN()) append(";rms=").append(d(rms))
    }

    /** 表示用の短い説明 */
    fun summary(): String = String.format(Locale.US, "k1 %+.3f・k2 %+.3f・%s", k1, k2,
        if (rms.isNaN()) "" else String.format(Locale.US, "誤差 %.2fpx", rms))

    companion object {
        const val PREFIX = "MFCLENS1"

        fun isLensCode(text: String) = text.startsWith("$PREFIX;")

        /** QR の文字から読む。形が違えば null */
        fun parse(text: String): LensProfile? {
            if (!isLensCode(text.trim())) return null
            val kv = text.trim().split(';').drop(1).mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else part.substring(0, i).trim() to part.substring(i + 1).trim()
            }.toMap()
            fun n(k: String): Double? = kv[k]?.toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
            val fx = n("fx") ?: return null
            val fy = n("fy") ?: return null
            val cx = n("cx") ?: return null
            val cy = n("cy") ?: return null
            val a = n("a") ?: 0.75
            val z = n("z") ?: return null
            if (fx <= 0.05 || fy <= 0.05 || fx > 20 || fy > 20) return null
            if (cx !in 0.0..1.0 || cy !in 0.0..a || a !in 0.3..1.5 || z <= 0) return null
            val k1 = n("k1") ?: 0.0
            val k2 = n("k2") ?: 0.0
            val k3 = n("k3") ?: 0.0
            if (abs(k1) > 5 || abs(k2) > 20 || abs(k3) > 50) return null
            return LensProfile(
                device = kv["dev"].orEmpty(), cam = kv["cam"]?.ifEmpty { "-" } ?: "-", zoom = z.toFloat(),
                ispOff = kv["off"] != "0", aspect = a, fx = fx, fy = fy, cx = cx, cy = cy,
                k1 = k1, k2 = k2, k3 = k3, p1 = n("p1") ?: 0.0, p2 = n("p2") ?: 0.0, rms = n("rms") ?: Double.NaN,
            )
        }
    }
}

/**
 * 映像（ある倍率・縦横比で切り出した流れ）の上での補正の写像。
 * 出力の点 q（左上原点、0〜1）→ 理想の正規化座標 n = q·A + B → 歪ませる → 元の映像の点 q' = d·C + D
 */
class LensMapping(
    val ax: Double, val ay: Double, val bx: Double, val by: Double,
    val cx: Double, val cy: Double, val dx: Double, val dy: Double,
    val k1: Double, val k2: Double, val k3: Double, val p1: Double, val p2: Double,
    /** 端まで写すための拡大率（1 より大きいと切り落とす） */
    val fill: Double,
) {
    /** 出力の点 (qx, qy) が元の映像のどこか。out[0], out[1] に書く */
    fun source(qx: Double, qy: Double, out: DoubleArray) {
        val x = qx * ax + bx
        val y = qy * ay + by
        val r2 = x * x + y * y
        val rad = 1 + r2 * (k1 + r2 * (k2 + r2 * k3))
        val xd = x * rad + 2 * p1 * x * y + p2 * (r2 + 2 * x * x)
        val yd = y * rad + p1 * (r2 + 2 * y * y) + 2 * p2 * x * y
        out[0] = xd * cx + dx
        out[1] = yd * cy + dy
    }

    companion object {
        /**
         * @param crop 校正した倍率からどれだけ拡大しているか（ズーム倍率 ÷ 校正の倍率）
         * @param streamAspect 映像の縦÷横（4:3 = 0.75、16:9 = 0.5625。横幅は全面を使う）
         * @return 写像。極端で端まで埋められない時は null
         */
        fun of(p: LensProfile, crop: Double, streamAspect: Double): LensMapping? {
            if (crop <= 0) return null
            val c = crop
            val a = streamAspect
            fun build(s: Double) = LensMapping(
                ax = 1 / (c * p.fx * s), ay = a / (c * p.fy * s),
                bx = (0.5 - 0.5 / c - p.cx) / (p.fx * s), by = (p.aspect / 2 - 0.5 * a / c - p.cy) / (p.fy * s),
                cx = c * p.fx, cy = c * p.fy / a,
                dx = c * (p.cx - 0.5) + 0.5, dy = c * (p.cy - p.aspect / 2) / a + 0.5,
                k1 = p.k1, k2 = p.k2, k3 = p.k3, p1 = p.p1, p2 = p.p2, fill = s,
            )
            // いちばん小さい拡大率で、出力の縁がすべて元の映像の中に収まるもの（黒い縁を出さない）
            val o = DoubleArray(2)
            fun fits(s: Double): Boolean {
                val m = build(s)
                for (i in 0..N_EDGE) {
                    val t = i.toDouble() / N_EDGE
                    for ((qx, qy) in arrayOf(t to 0.0, t to 1.0, 0.0 to t, 1.0 to t)) {
                        m.source(qx, qy, o)
                        if (o[0] < -EPS || o[0] > 1 + EPS || o[1] < -EPS || o[1] > 1 + EPS) return false
                    }
                }
                return true
            }
            if (!fits(MAX_FILL)) return null
            var lo = MIN_FILL
            var hi = MAX_FILL
            if (fits(lo)) return build(lo)
            repeat(40) {
                val mid = (lo + hi) / 2
                if (fits(mid)) hi = mid else lo = mid
            }
            return build(hi)
        }

        private const val N_EDGE = 32
        private const val EPS = 1e-4
        /** 糸巻き・樽の補正で画角が広がる・狭まる範囲 */
        private const val MIN_FILL = 0.85
        private const val MAX_FILL = 1.6
    }
}
