package com.myfilmcamera.save

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.myfilmcamera.tone.ToneParams
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 撮影時の条件。EXIFとXMPに書き、後から同じ条件で再現像できるようにする */
data class ShotMeta(
    val tone: ToneParams,
    val userEv: Float,
    val ispEv: Float,
    val digitalGain: Float,
    val meteredGainEv: Float,
    val transferLabel: String,
    val tonemapLabel: String,
    val exposureTimeNs: Long?,
    val iso: Int?,
    val aperture: Float?,
    val focalLengthMm: Float?,
    val exifOrientation: Int,
    val takenAtMillis: Long,
    val mode: String,
    val whiteBalance: String,
    val metering: String,
    /** かけたノイズリダクション（ノイズの標準偏差 0〜1、強さ込み。0 = なし） */
    val noiseSigma: Float = 0f,
    /** 校正用の写真なら、ファイル名に入れる印（カメラ・倍率）。null = 普通の写真 */
    val calib: String? = null,
    /** 歪みの補正（"app"：アプリの校正値、"isp"：本体任せ、"off"：なし） */
    val lens: String = "",
)

object PhotoSaver {

    private const val FOLDER = "DCIM/MyFilmCamera"
    private const val NS = "https://github.com/gots005252-pixel/myfilmcamera/ns/1.0/"

    fun saveJpeg(context: Context, bitmap: Bitmap, meta: ShotMeta, quality: Int = 95): Uri {
        val resolver = context.contentResolver
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(meta.takenAtMillis))
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, if (meta.calib != null) "MFC_CAL_${meta.calib}_$stamp.jpg" else "MFC_$stamp.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Images.Media.DATE_TAKEN, meta.takenAtMillis)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: error("MediaStoreへの登録に失敗")

        try {
            resolver.openOutputStream(uri)?.use { os ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, os)) { "JPEGの書き出しに失敗" }
            } ?: error("出力先を開けません")

            resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                writeExif(exif, meta, appVersion(context))
                exif.saveAttributes()
            }

            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun appVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"

    private fun writeExif(exif: ExifInterface, m: ShotMeta, version: String) {
        val dt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(m.takenAtMillis))
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, m.exifOrientation.toString())
        exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
        exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
        exif.setAttribute(ExifInterface.TAG_SOFTWARE, "MyFilmCamera $version")
        exif.setAttribute(ExifInterface.TAG_DATETIME, dt)
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dt)
        m.exposureTimeNs?.let { exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (it / 1e9).toString()) }
        m.iso?.let { exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, it.toString()) }
        m.aperture?.let { exif.setAttribute(ExifInterface.TAG_F_NUMBER, it.toString()) }
        m.focalLengthMm?.let { exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(it * 1000).toInt()}/1000") }
        exif.setAttribute(ExifInterface.TAG_EXPOSURE_BIAS_VALUE, "${(m.userEv * 100).toInt()}/100")
        exif.setAttribute(ExifInterface.TAG_XMP, xmp(m))
    }

    /** XMPはASCIIのみで書く（プリセットは日本語名ではなくidを書く） */
    private fun xmp(m: ShotMeta): String {
        val t = m.tone
        fun f(v: Float) = String.format(Locale.US, "%.4f", v)
        return buildString {
            append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">")
            append("<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">")
            append("<rdf:Description rdf:about=\"\" xmlns:mfc=\"$NS\"")
            append(" mfc:Pipeline=\"yuv-cpu-v3\"")
            append(" mfc:Preset=\"${t.id}\"")
            append(" mfc:HighlightEv=\"${f(t.highlightEv)}\"")
            append(" mfc:ShadowEv=\"${f(t.shadowEv)}\"")
            append(" mfc:OutBlack=\"${f(t.outBlack)}\"")
            append(" mfc:OutWhite=\"${f(t.outWhite)}\"")
            append(" mfc:MidSlope=\"${f(t.midSlope)}\"")
            append(" mfc:Saturation=\"${f(t.saturation)}\"")
            append(" mfc:ClipFraction=\"${f(t.clip)}\"")
            append(" mfc:NoiseSigma=\"${f(m.noiseSigma * 255f)}\"")
            if (m.lens.isNotEmpty()) append(" mfc:Lens=\"${m.lens}\"")
            m.calib?.let { append(" mfc:Calib=\"$it\"") }
            append(" mfc:UserEv=\"${f(m.userEv)}\"")
            append(" mfc:IspEv=\"${f(m.ispEv)}\"")
            append(" mfc:DigitalGain=\"${f(m.digitalGain)}\"")
            append(" mfc:MeteredGainEv=\"${f(m.meteredGainEv)}\"")
            append(" mfc:Mode=\"${ascii(m.mode)}\"")
            append(" mfc:WhiteBalance=\"${ascii(m.whiteBalance)}\"")
            append(" mfc:Metering=\"${ascii(m.metering)}\"")
            append(" mfc:InputTransfer=\"${ascii(m.transferLabel)}\"")
            append(" mfc:IspTonemap=\"${ascii(m.tonemapLabel)}\"")
            append("/></rdf:RDF></x:xmpmeta>")
        }
    }

    private fun ascii(s: String) = s.filter { it.code in 0x20..0x7E && it != '"' && it != '<' && it != '&' }.trim()
}
