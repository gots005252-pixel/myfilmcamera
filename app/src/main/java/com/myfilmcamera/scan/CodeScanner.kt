package com.myfilmcamera.scan

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
 * QRコード・バーコードの読み取り。プレビューの輝度（画面と同じ向き）を受け取り、別スレッドで読む。
 * 読んでいる間に来た画像は捨てる。
 *
 *  - 主：ML Kit（Google Play 開発者サービスの読み取り。ぼけ・傾き・小さいコードに強く速い。端末内で処理）
 *  - 予備：ZXing（Play 開発者サービスの部品が使えないとき）
 */
/** @param useMlKit false なら ZXing だけを使う（単体テスト用） */
class CodeScanner(useMlKit: Boolean, private val onResult: (ScanResult) -> Unit) {
    private val exec = Executors.newSingleThreadExecutor { Thread(it, "scan").apply { isDaemon = true } }
    @Volatile var busy = false
        private set
    /** 解析した回数（画面の案内に出す。0 のままなら映像が届いていない） */
    @Volatile var attempts = 0
        private set
    /** いま使っている読み取りの名前 */
    @Volatile var engine = if (useMlKit) "ML Kit" else "ZXing"
        private set

    private val ml = if (!useMlKit) null else run {
        runCatching {
            BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build())
        }.getOrNull()
    }
    @Volatile private var mlUsable = ml != null

    private val reader = MultiFormatReader().apply {
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java)
        hints[DecodeHintType.POSSIBLE_FORMATS] = listOf(
            BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC, BarcodeFormat.PDF_417,
            BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E,
            BarcodeFormat.CODE_128, BarcodeFormat.CODE_39, BarcodeFormat.CODE_93, BarcodeFormat.CODABAR, BarcodeFormat.ITF,
        )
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
                attempts++
                val r = if (mlUsable) decodeMl(luma, w, h) else decodeZxing(luma, w, h)
                r?.let(onResult)
            } catch (t: Throwable) {
                // 読み取りの失敗でカメラを止めない
            } finally {
                busy = false
            }
        }
    }

    private fun decodeMl(luma: ByteArray, w: Int, h: Int): ScanResult? {
        val client = ml ?: return decodeZxing(luma, w, h)
        val ew = w and 1.inv()
        val eh = h and 1.inv()
        // 輝度だけの画像を NV21（色差は無彩色）として渡す
        val nv21 = ByteArray(ew * eh * 3 / 2)
        for (y in 0 until eh) System.arraycopy(luma, y * w, nv21, y * ew, ew)
        java.util.Arrays.fill(nv21, ew * eh, nv21.size, 128.toByte())
        return try {
            val list = Tasks.await(client.process(InputImage.fromByteArray(nv21, ew, eh, 0, InputImage.IMAGE_FORMAT_NV21)), 3, TimeUnit.SECONDS)
            val b = list.firstOrNull { !it.rawValue.isNullOrEmpty() } ?: return null
            ScanResult(b.rawValue!!, mlFormat(b.format))
        } catch (e: ExecutionException) {
            // 部品が未導入・使えない端末は ZXing に切り替える
            val c = (e.cause as? MlKitException)?.errorCode
            if (c == MlKitException.UNAVAILABLE || c == MlKitException.NOT_ENOUGH_SPACE || e.cause !is MlKitException) {
                mlUsable = false
                engine = "ZXing"
            }
            decodeZxing(luma, w, h)
        }
    }

    private fun mlFormat(f: Int): String = when (f) {
        Barcode.FORMAT_QR_CODE -> "QR_CODE"
        Barcode.FORMAT_EAN_13 -> "EAN_13"
        Barcode.FORMAT_EAN_8 -> "EAN_8"
        Barcode.FORMAT_UPC_A -> "UPC_A"
        Barcode.FORMAT_UPC_E -> "UPC_E"
        Barcode.FORMAT_CODE_128 -> "CODE_128"
        Barcode.FORMAT_CODE_39 -> "CODE_39"
        Barcode.FORMAT_CODE_93 -> "CODE_93"
        Barcode.FORMAT_CODABAR -> "CODABAR"
        Barcode.FORMAT_ITF -> "ITF"
        Barcode.FORMAT_DATA_MATRIX -> "DATA_MATRIX"
        Barcode.FORMAT_PDF417 -> "PDF_417"
        Barcode.FORMAT_AZTEC -> "AZTEC"
        else -> "UNKNOWN"
    }

    /** ZXing：そのままの向きで読めなければ、90°回した画像でも読む（縦向きのバーコード用。この画像形式は ZXing 側で回せない） */
    internal fun decodeZxing(luma: ByteArray, w: Int, h: Int): ScanResult? =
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

    fun close() {
        runCatching { ml?.close() }
        exec.shutdownNow()
    }
}
