package com.myfilmcamera.gallery

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.myfilmcamera.camera.Aspect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.pow

/** 写真の編集内容。元の写真は残し、新しいファイルとして保存する */
data class PhotoEdit(
    /** 時計回りの回転 [deg]（0/90/180/270） */
    val rotation: Int = 0,
    /** 切り抜く縦横比。null = 切り抜かない */
    val crop: Aspect? = null,
    /** 明るさ [EV] */
    val ev: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val mono: Boolean = false,
) {
    val changed: Boolean get() = this != PhotoEdit()
}

object PhotoEditor {
    private const val FOLDER = "DCIM/MyFilmCamera"

    /**
     * 色の行列（4×5、オフセットは 0〜255）。端末側の ColorMatrix と Compose の ColorMatrix の両方に使う。
     * 彩度 → コントラスト（中間 128 を中心に）→ 明るさ（エンコード後の値を 2^(EV/2.2) 倍）の順。
     */
    fun colorMatrix(e: PhotoEdit): FloatArray {
        val s = if (e.mono) 0f else e.saturation
        val lr = 0.2126f; val lg = 0.7152f; val lb = 0.0722f
        val sat = arrayOf(
            floatArrayOf(lr * (1 - s) + s, lg * (1 - s), lb * (1 - s)),
            floatArrayOf(lr * (1 - s), lg * (1 - s) + s, lb * (1 - s)),
            floatArrayOf(lr * (1 - s), lg * (1 - s), lb * (1 - s) + s),
        )
        val k = 2f.pow(e.ev / 2.2f)
        val c = e.contrast
        val off = k * 128f * (1 - c)
        val m = FloatArray(20)
        for (r in 0..2) {
            m[r * 5 + 0] = k * c * sat[r][0]
            m[r * 5 + 1] = k * c * sat[r][1]
            m[r * 5 + 2] = k * c * sat[r][2]
            m[r * 5 + 4] = off
        }
        m[18] = 1f
        return m
    }

    /** 確認用の縮小画像 */
    suspend fun decode(context: Context, uri: Uri, maxDim: Int? = null): Bitmap = withContext(Dispatchers.IO) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (maxDim != null) {
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > maxDim) {
                    val f = maxDim.toFloat() / longest
                    d.setTargetSize((info.size.width * f).toInt(), (info.size.height * f).toInt())
                }
            }
        }
    }

    /** 回転と切り抜き（色はかけない）。元の Bitmap は残す */
    fun geometry(src: Bitmap, e: PhotoEdit): Bitmap {
        val rotated = if (e.rotation % 360 == 0) src
            else Bitmap.createBitmap(src, 0, 0, src.width, src.height, Matrix().apply { postRotate(e.rotation.toFloat()) }, true)
        val a = e.crop ?: return rotated
        val w = rotated.width
        val h = rotated.height
        // 写真の向き（横長・縦長）に合わせて縦横比を当てる
        val (rw, rh) = if (w >= h) a.long to a.short else a.short to a.long
        var cw = w
        var ch = (w.toLong() * rh / rw).toInt()
        if (ch > h) { ch = h; cw = (h.toLong() * rw / rh).toInt() }
        val out = Bitmap.createBitmap(rotated, (w - cw) / 2, (h - ch) / 2, cw, ch)
        if (rotated !== src && out !== rotated) rotated.recycle()
        return out
    }

    /** 色をかけた新しい Bitmap */
    fun applyColor(src: Bitmap, e: PhotoEdit): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(colorMatrix(e))) }
        Canvas(out).drawBitmap(src, Rect(0, 0, src.width, src.height), Rect(0, 0, src.width, src.height), paint)
        return out
    }

    /** 元の解像度で編集をかけ、新しい写真として保存する */
    suspend fun save(context: Context, item: MediaItem, e: PhotoEdit, version: String): Uri = withContext(Dispatchers.Default) {
        val full = decode(context, item.uri)
        val geo = geometry(full, e)
        if (geo !== full) full.recycle()
        val out = applyColor(geo, e)
        geo.recycle()
        try {
            withContext(Dispatchers.IO) { writeJpeg(context, item, out, version) }
        } finally {
            out.recycle()
        }
    }

    private fun writeJpeg(context: Context, item: MediaItem, bitmap: Bitmap, version: String): Uri {
        val resolver = context.contentResolver
        val base = item.name.substringBeforeLast('.')
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "${base}_edit_${now % 100000}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Images.Media.DATE_TAKEN, item.dateMs)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: error("MediaStoreへの登録に失敗")
        try {
            resolver.openOutputStream(uri)?.use { os ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, os)) { "JPEGの書き出しに失敗" }
            } ?: error("出力先を開けません")
            // 撮影情報を元の写真から引き継ぐ
            val srcExif = runCatching {
                resolver.openInputStream(item.uri)?.use { ExifInterface(it) }
            }.getOrNull()
            resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                srcExif?.let { s -> COPY_TAGS.forEach { t -> s.getAttribute(t)?.let { exif.setAttribute(t, it) } } }
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                exif.setAttribute(ExifInterface.TAG_SOFTWARE, "MyFilmCamera $version (edit)")
                exif.saveAttributes()
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (ex: Exception) {
            resolver.delete(uri, null, null)
            throw ex
        }
    }

    private val COPY_TAGS = listOf(
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
    )
}
