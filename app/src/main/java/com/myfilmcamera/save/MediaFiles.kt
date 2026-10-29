package com.myfilmcamera.save

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.myfilmcamera.record.Mp4Timecode
import com.myfilmcamera.record.VideoRecorder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 保存先（MediaStore）の共通の手順。写真・動画・編集・切り出しのどれも
 * 「書きかけ（IS_PENDING）で登録 → 書く → 公開、失敗したら消す」の同じ流れで保存する。
 */
object MediaFiles {
    const val PHOTO_DIR = "DCIM/MyFilmCamera"
    const val VIDEO_DIR = "Movies/MyFilmCamera"
    const val DOC_DIR = "Documents/MyFilmCamera"

    /** ファイル名に使う日時（例 20261029_163000） */
    fun stamp(ms: Long = System.currentTimeMillis(), millis: Boolean = false): String =
        SimpleDateFormat(if (millis) "yyyyMMdd_HHmmss_SSS" else "yyyyMMdd_HHmmss", Locale.US).format(Date(ms))

    /** 書きかけのファイルを登録する（まだ一覧には出ない） */
    fun create(context: Context, video: Boolean, name: String, mime: String, takenMs: Long = System.currentTimeMillis()): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) VIDEO_DIR else PHOTO_DIR)
            put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return context.contentResolver.insert(collection(video), values) ?: error("MediaStoreへの登録に失敗")
    }

    /** 書き終えたファイルを公開する */
    fun publish(context: Context, uri: Uri) {
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    /** 書きかけのファイルを消す（失敗・中止のとき） */
    fun discard(context: Context, uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
    }

    /** 登録 → write → 公開。write が失敗したら消して、例外をそのまま投げる */
    inline fun write(context: Context, video: Boolean, name: String, mime: String, takenMs: Long = System.currentTimeMillis(), write: (Uri) -> Unit): Uri {
        val uri = create(context, video, name, mime, takenMs)
        try {
            write(uri)
            publish(context, uri)
            return uri
        } catch (e: Throwable) {
            discard(context, uri)
            throw e
        }
    }

    /** MP4/MOV の箱を位置指定で読み書きする（mode = "r" / "rw"）。開けなければ null */
    inline fun <T> withIo(context: Context, uri: Uri, mode: String = "r", block: (Mp4Timecode.Io) -> T): T? =
        context.contentResolver.openFileDescriptor(uri, mode)?.use { block(VideoRecorder.FdIo(it.fileDescriptor)) }

    fun collection(video: Boolean): Uri =
        if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
}
