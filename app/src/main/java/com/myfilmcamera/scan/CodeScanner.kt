package com.myfilmcamera.scan

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap
import java.util.concurrent.Executors

/** 読み取った内容 */
data class ScanResult(val text: String, val format: String) {
    /** ブラウザなどで開ける内容か（URL・電話・メール・地図） */
    val openable: Boolean
        get() = Regex("^(https?://|tel:|mailto:|geo:|smsto?:)", RegexOption.IGNORE_CASE).containsMatchIn(text.trim())
    /** 表示用の種類 */
    val label: String
        get() = when (format) {
            "QR_CODE" -> "QR"
            "EAN_13" -> "JAN/EAN-13"
            "EAN_8" -> "JAN/EAN-8"
            "UPC_A" -> "UPC-A"
            "UPC_E" -> "UPC-E"
            "CODE_128" -> "Code128"
            "CODE_39" -> "Code39"
            "CODE_93" -> "Code93"
            "CODABAR" -> "NW-7"
            "ITF" -> "ITF"
            "DATA_MATRIX" -> "DataMatrix"
            "PDF_417" -> "PDF417"
            "AZTEC" -> "Aztec"
            else -> format
        }
}

/**
 * QRコード・バーコードの読み取り（ZXing、端末内だけで完結）。
 * プレビューの輝度（画面と同じ向き）を受け取り、別スレッドで読む。読んでいる間に来た画像は捨てる。
 */
class CodeScanner(private val onResult: (ScanResult) -> Unit) {
    private val exec = Executors.newSingleThreadExecutor { Thread(it, "scan").apply { isDaemon = true } }
    @Volatile var busy = false
        private set
    private val reader = MultiFormatReader().apply {
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java)
        hints[DecodeHintType.POSSIBLE_FORMATS] = listOf(
            BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC, BarcodeFormat.PDF_417,
            BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E,
            BarcodeFormat.CODE_128, BarcodeFormat.CODE_39, BarcodeFormat.CODE_93, BarcodeFormat.CODABAR, BarcodeFormat.ITF,
        )
        // 斜め・小さめのコードも探す
        hints[DecodeHintType.TRY_HARDER] = true
        hints[DecodeHintType.CHARACTER_SET] = "UTF-8"
        hints[DecodeHintType.ALSO_INVERTED] = true
        setHints(hints)
    }

    /** 輝度（1画素1バイト、上の行から）を渡す。読み取り中なら何もしない */
    fun submit(luma: ByteArray, w: Int, h: Int) {
        if (busy) return
        busy = true
        exec.execute {
            try {
                decode(luma, w, h)?.let(onResult)
            } finally {
                busy = false
            }
        }
    }

    /** そのままの向きで読めなければ、90°回した画像でも読む（縦向きのバーコード用。この画像形式は ZXing 側で回せない） */
    internal fun decode(luma: ByteArray, w: Int, h: Int): ScanResult? =
        decodeOnce(luma, w, h) ?: decodeOnce(rotate90(luma, w, h), h, w)

    private fun rotate90(src: ByteArray, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) out[x * h + (h - 1 - y)] = src[r + x]
        }
        return out
    }

    private fun decodeOnce(luma: ByteArray, w: Int, h: Int): ScanResult? {
        val src = PlanarYUVLuminanceSource(luma, w, h, 0, 0, w, h, false)
        return try {
            val r = reader.decodeWithState(BinaryBitmap(HybridBinarizer(src)))
            ScanResult(r.text ?: return null, r.barcodeFormat.name)
        } catch (e: NotFoundException) {
            null
        } catch (e: ReaderException) {
            null
        } catch (e: RuntimeException) {
            null
        } finally {
            reader.reset()
        }
    }

    fun close() = exec.shutdownNow()
}
