package com.myfilmcamera.scan

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** プレビューから渡すのと同じ形（1280×960 の輝度、コードは画面の一部、ノイズあり）で読めるか */
class CodeScannerTest {

    private fun frame(text: String, format: BarcodeFormat, cw: Int, ch: Int, rotate90: Boolean = false): ByteArray {
        val w = 1280; val h = 960
        val m = MultiFormatWriter().encode(text, format, cw, ch, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
        val r = Random(3)
        val img = ByteArray(w * h) { (150 + r.nextGaussian() * 6).toInt().coerceIn(0, 255).toByte() }
        val ox = (w - (if (rotate90) ch else cw)) / 2
        val oy = (h - (if (rotate90) cw else ch)) / 2
        for (y in 0 until m.height) for (x in 0 until m.width) {
            val px = if (rotate90) y else x
            val py = if (rotate90) x else y
            val v = if (m[x, y]) 30 else 220
            img[(oy + py) * w + ox + px] = (v + r.nextGaussian() * 6).toInt().coerceIn(0, 255).toByte()
        }
        return img
    }

    @Test
    fun readsQrCode() {
        val s = CodeScanner(false) {}
        val r = s.decodeZxing(frame("https://example.com/日本語", BarcodeFormat.QR_CODE, 300, 300), 1280, 960)
        assertEquals("https://example.com/日本語", r?.text)
        assertEquals("QR", r?.label)
        assertTrue(r!!.openable)
    }

    @Test
    fun readsJanBarcodeHorizontalAndVertical() {
        val s = CodeScanner(false) {}
        val r = s.decodeZxing(frame("4901234567894", BarcodeFormat.EAN_13, 400, 160), 1280, 960)
        assertEquals("4901234567894", r?.text)
        assertEquals("JAN/EAN-13", r?.label)
        val v = s.decodeZxing(frame("4901234567894", BarcodeFormat.EAN_13, 400, 160, rotate90 = true), 1280, 960)
        assertEquals("4901234567894", v?.text)
    }

    @Test
    fun emptyFrameGivesNothing() {
        val s = CodeScanner(false) {}
        val r = Random(1)
        assertEquals(null, s.decodeZxing(ByteArray(1280 * 960) { (128 + r.nextGaussian() * 10).toInt().toByte() }, 1280, 960))
    }
}
