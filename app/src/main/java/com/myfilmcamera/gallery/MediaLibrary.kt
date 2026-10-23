package com.myfilmcamera.gallery

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 撮影した写真・動画の1件 */
data class MediaItem(
    val uri: Uri,
    val video: Boolean,
    val name: String,
    val dateMs: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
)

/** このアプリの保存先（DCIM/MyFilmCamera・Movies/MyFilmCamera）にある写真・動画 */
object MediaLibrary {
    private const val PHOTO_DIR = "DCIM/MyFilmCamera"
    private const val VIDEO_DIR = "Movies/MyFilmCamera"

    suspend fun list(context: Context): List<MediaItem> = withContext(Dispatchers.IO) {
        (query(context, video = false) + query(context, video = true)).sortedByDescending { it.dateMs }
    }

    private fun query(context: Context, video: Boolean): List<MediaItem> {
        val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.WIDTH)
            add(MediaStore.MediaColumns.HEIGHT)
            if (video) add(MediaStore.Video.Media.DURATION)
        }.toTypedArray()
        val list = ArrayList<MediaItem>()
        runCatching {
            context.contentResolver.query(
                collection, projection,
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("${if (video) VIDEO_DIR else PHOTO_DIR}%"),
                null,
            )?.use { c ->
                val id = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val name = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val taken = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
                val added = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val w = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
                val h = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
                val dur = if (video) c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION) else -1
                while (c.moveToNext()) {
                    val date = c.getLong(taken).takeIf { it > 0 } ?: (c.getLong(added) * 1000)
                    list += MediaItem(
                        uri = ContentUris.withAppendedId(collection, c.getLong(id)),
                        video = video,
                        name = c.getString(name) ?: "",
                        dateMs = date,
                        durationMs = if (dur >= 0) c.getLong(dur) else 0L,
                        width = c.getInt(w),
                        height = c.getInt(h),
                    )
                }
            }
        }
        return list
    }

    suspend fun thumbnail(context: Context, item: MediaItem, px: Int): Bitmap? = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.loadThumbnail(item.uri, Size(px, px * 3 / 4), null) }.getOrNull()
    }
}
