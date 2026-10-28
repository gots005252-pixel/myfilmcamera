package com.myfilmcamera.process

import android.graphics.Bitmap
import android.media.Image
import com.myfilmcamera.tone.ToneCurve
import com.myfilmcamera.tone.Transfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 撮影画像（YUV_420_888）をトーン処理して8bitのBitmapにする（フェーズ1のCPU経路）。
 *
 * 処理順（仕様書「画像処理パイプライン」）：
 *  1. YUV → RGB（JFIF：BT.601フルレンジ）
 *  2. ISPの伝達関数を外して線形へ
 *  3. デジタルゲイン（ヘッドルーム分の持ち上げ）
 *  4–5. 輝度をEVへ → DR窓で切り捨て → トーンカーブ
 *  6. 色：RGB比を保って輝度だけ置き換え、ハイライトで彩度を落とし、色域内に収める
 *  8. sRGBへエンコード → TPDFディザ → 8bit
 *
 * 式はプレビュー用シェーダ（render/Shaders.kt）と同じ。片方を変えたら両方を揃えること。
 */
class YuvToneProcessor(
    private val curve: ToneCurve,
    inputTransfer: Transfer,
    private val digitalGain: Float,
    /** 緑〜マゼンタの片寄りの補正（G に掛ける。プレビューと同じ値） */
    private val tintG: Float = 1f,
    /** 黒の底の色ずれ（線形、R・G・B）。ISP の出力から差し引く（プレビューと同じ値） */
    private val black: FloatArray = FloatArray(3),
    /** 黒の近くで彩度を落とす強さ 0〜1（高感度ほど強い。プレビューと同じ値） */
    private val darkDesat: Float = 0f,
    /** 本体が場所ごとに掛けている倍率。黒の底のずれは「black × この倍率」として場所ごとに引く（プレビューと同じ） */
    private val shading: ShadingMap? = null,
) {
    private val shadeBuf = ThreadLocal.withInitial { FloatArray(3) }
    @Volatile private var imgW = 1
    @Volatile private var imgH = 1
    private val decodeLut = FloatArray(LUT) { inputTransfer.decode(it / (LUT - 1f)) }

    /** t（0〜1）→ 出力の線形輝度 */
    private val toneLut = FloatArray(LUT) {
        val p = curve.params
        val enc = p.outBlack + (p.outWhite - p.outBlack) * curve.f(it / (LUT - 1f))
        Transfer.decodeSrgb(enc)
    }

    /** sqrt(線形) を添字にした sRGBエンコード（0〜255の実数）。暗部の精度を確保するため */
    private val encodeLut = FloatArray(LUT) {
        val s = it / (LUT - 1f)
        Transfer.encodeSrgb(s * s) * 255f
    }

    private val invRange = 1f / (curve.params.shadowEv + curve.params.highlightEv)
    private val shadowEv = curve.params.shadowEv
    private val baseSat = curve.params.saturation
    private val lumaR = curve.params.lumaR
    private val lumaG = curve.params.lumaG
    private val lumaB = curve.params.lumaB

    /** 撮影画像の生データ。Image はリーダーが閉じると無効になるので、受け取ったらすぐ写し取る */
    class YuvFrame(
        val width: Int, val height: Int,
        val y: ByteArray, val u: ByteArray, val v: ByteArray,
        val yRowStride: Int, val yPixelStride: Int,
        val uvRowStride: Int, val uvPixelStride: Int,
    ) {
        companion object {
            fun copyOf(image: Image): YuvFrame {
                val yp = image.planes[0]
                val up = image.planes[1]
                val vp = image.planes[2]
                fun bytes(b: java.nio.ByteBuffer) = ByteArray(b.remaining()).also { b.duplicate().get(it) }
                return YuvFrame(
                    image.width, image.height, bytes(yp.buffer), bytes(up.buffer), bytes(vp.buffer),
                    yp.rowStride, yp.pixelStride, up.rowStride, up.pixelStride,
                )
            }
        }
    }

    suspend fun process(frame: YuvFrame, seed: Int): Bitmap = coroutineScope {
        val w = frame.width
        val h = frame.height
        imgW = w; imgH = h
        val yBytes = frame.y
        val uBytes = frame.u
        val vBytes = frame.v
        val yRow = frame.yRowStride
        val yPix = frame.yPixelStride
        val uvRow = frame.uvRowStride
        val uvPix = frame.uvPixelStride

        val out = IntArray(w * h)
        val bands = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val bandH = (h + bands - 1) / bands

        (0 until bands).map { b ->
            async(Dispatchers.Default) {
                val y0 = b * bandH
                val y1 = min(h, y0 + bandH)
                val cw = (w + 1) / 2
                val ch = (h + 1) / 2
                for (y in y0 until y1) {
                    // 色差は縦横1/2の解像度。2×2の塊にせず、隣の色差と線形に補間する（色のなだらかさを保つ）
                    val cyf = (y - 0.5f) * 0.5f
                    val cy0 = cyf.toInt().coerceIn(0, ch - 1).let { if (cyf < 0) 0 else it }
                    val cy1 = (cy0 + 1).coerceAtMost(ch - 1)
                    val fy = (cyf - cy0).coerceIn(0f, 1f)
                    val r0 = cy0 * uvRow
                    val r1 = cy1 * uvRow
                    for (x in 0 until w) {
                        val cxf = (x - 0.5f) * 0.5f
                        val cx0 = if (cxf < 0) 0 else cxf.toInt().coerceAtMost(cw - 1)
                        val cx1 = (cx0 + 1).coerceAtMost(cw - 1)
                        val fx = (cxf - cx0).coerceIn(0f, 1f)
                        val a = r0 + cx0 * uvPix
                        val b2 = r0 + cx1 * uvPix
                        val c = r1 + cx0 * uvPix
                        val d = r1 + cx1 * uvPix
                        val wa = (1 - fx) * (1 - fy)
                        val wb = fx * (1 - fy)
                        val wc = (1 - fx) * fy
                        val wd = fx * fy
                        val luma = (yBytes[y * yRow + x * yPix].toInt() and 0xFF).toFloat()
                        val cb = (uBytes[a].toInt() and 0xFF) * wa + (uBytes[b2].toInt() and 0xFF) * wb +
                            (uBytes[c].toInt() and 0xFF) * wc + (uBytes[d].toInt() and 0xFF) * wd - 128f
                        val cr = (vBytes[a].toInt() and 0xFF) * wa + (vBytes[b2].toInt() and 0xFF) * wb +
                            (vBytes[c].toInt() and 0xFF) * wc + (vBytes[d].toInt() and 0xFF) * wd - 128f
                        out[y * w + x] = mapPixel(
                            (luma + 1.402f * cr) / 255f,
                            (luma - 0.344136f * cb - 0.714136f * cr) / 255f,
                            (luma + 1.772f * cb) / 255f,
                            x, y, seed,
                        )
                    }
                }
            }
        }.awaitAll()

        Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun decode(v: Float): Float = decodeLut[(v.coerceIn(0f, 1f) * (LUT - 1)).toInt()]

    private fun mapPixel(rEnc: Float, gEnc: Float, bEnc: Float, x: Int, y: Int, seed: Int): Int {
        // 2–3. 線形化＋ゲイン
        var br = black[0]; var bg = black[1]; var bb = black[2]
        // 周辺で増える分（プレビューの uBlackR と同じ）
        if (black.size >= 6 && (black[3] > 0f || black[4] > 0f || black[5] > 0f)) {
            val dx = (x + 0.5f) / imgW - 0.5f; val dy = (y + 0.5f) / imgH - 0.5f
            val a2 = (imgW.toFloat() / imgH).let { it * it }
            val r2 = (dx * dx * a2 + dy * dy) / (0.25f * a2 + 0.25f)
            br += black[3] * r2; bg += black[4] * r2; bb += black[5] * r2
        }
        val sm = shading
        if (sm != null && (br > 0f || bg > 0f || bb > 0f)) {
            val s = shadeBuf.get()!!
            sm.at((x + 0.5f) / imgW, (y + 0.5f) / imgH, imgH.toFloat() / imgW, s)
            br *= s[0]; bg *= s[1]; bb *= s[2]
        }
        var r = max(decode(rEnc) - br, 0f) * digitalGain
        var g = max(decode(gEnc) - bg, 0f) * digitalGain * tintG
        var b = max(decode(bEnc) - bb, 0f) * digitalGain
        val yIn = lumaR * r + lumaG * g + lumaB * b

        // 4–5. EV → DR窓 → カーブ
        val ev = ln(max(yIn, 1e-7f) / 0.18f) * INV_LN2
        val t = ((ev + shadowEv) * invRange).coerceIn(0f, 1f)
        val yOut = toneLut[(t * (LUT - 1)).toInt()]

        // 6. 色：輝度比で置き換え → 彩度 → 色域
        if (yIn > 1e-7f) {
            val k = yOut / yIn
            r *= k; g *= k; b *= k
        } else {
            r = yOut; g = yOut; b = yOut
        }
        var sat = baseSat
        // ISPで飽和しかけている所は色相がずれるので、彩度を下げて同じ色のまま白へ（シェーダと同じ）
        val mx = max(rEnc, max(gEnc, bEnc))
        if (mx > ToneCurve.CLIP_START) {
            val u = ((mx - ToneCurve.CLIP_START) / (1f - ToneCurve.CLIP_START)).coerceIn(0f, 1f)
            sat *= 1f - ToneCurve.CLIP_DESAT * (u * u * (3f - 2f * u))
        }
        if (t > ToneCurve.HIGHLIGHT_DESAT_START) {
            val a = (t - ToneCurve.HIGHLIGHT_DESAT_START) / (1f - ToneCurve.HIGHLIGHT_DESAT_START)
            sat *= 1f + (ToneCurve.HIGHLIGHT_DESAT_MIN - 1f) * a
        }
        if (darkDesat > 0f && yOut < ToneCurve.DARK_DESAT_Y) {
            val u = yOut / ToneCurve.DARK_DESAT_Y
            sat *= 1f - darkDesat * (1f - u * u * (3f - 2f * u))
        }
        val hi = max(r, max(g, b)) - yOut
        val lo = yOut - min(r, min(g, b))
        val loFit = if (lo > 1e-7f) yOut / lo else 1e9f
        var fit = min(sat, loFit)
        if (hi > 1e-7f) fit = min(fit, (1f - yOut) / hi)
        // 色域に収まらない分は、一部を彩度ではなく明るさで収める（シェーダと同じ）
        sat = min(fit + (sat - fit) * ToneCurve.GAMUT_KEEP, loFit)
        r = yOut + (r - yOut) * sat
        g = yOut + (g - yOut) * sat
        b = yOut + (b - yOut) * sat
        val over = max(r, max(g, b))
        if (over > 1f) { r /= over; g /= over; b /= over }

        // 8. エンコード＋TPDFディザ（±1LSB）
        var hsh = hash(x, y, seed)
        val n1 = (hsh and 0xFFFF) / 65536f
        hsh = hsh ushr 16
        val n2 = (hsh and 0xFFFF) / 65536f
        val dither = n1 + n2 - 1f
        return (0xFF shl 24) or
            (quant(r, dither) shl 16) or
            (quant(g, dither) shl 8) or
            quant(b, dither)
    }

    private fun quant(lin: Float, dither: Float): Int {
        val idx = (sqrt(lin.coerceIn(0f, 1f)) * (LUT - 1)).toInt()
        val v = encodeLut[idx] + dither + 0.5f
        return v.toInt().coerceIn(0, 255)
    }

    private fun hash(x: Int, y: Int, seed: Int): Int {
        var h = x * 374761393 + y * 668265263 + seed * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        return h xor (h ushr 16)
    }

    companion object {
        private const val LUT = 4096
        private val INV_LN2 = 1f / ln(2f)
    }
}
